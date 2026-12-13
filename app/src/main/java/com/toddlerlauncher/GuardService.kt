package com.toddlerlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast

/**
 * Toddler Guard. Android tells it whenever a new window comes to the front.
 * If it belongs to an app that isn't allowed, it sends the child back to the
 * toddler home screen. If the notification shade or quick settings are pulled
 * down, it closes them again.
 *
 * It stands aside while a parent is in the parent area, and while protection is paused.
 */
class GuardService : AccessibilityService() {

    private lateinit var settings: Settings
    private var keyboards = setOf<String>()
    private var keyboardsCheckedAt = 0L
    private var lastActionAt = 0L

    private lateinit var usage: Usage
    private val handler = Handler(Looper.getMainLooper())
    private var foreground: String? = null
    private var lastTickAt = 0L
    private val warned = HashSet<String>()

    private fun isActive() =
        settings.guardOn && !settings.inParentMode() && !settings.isPaused() && !settings.isInstalling()

    override fun onServiceConnected() {
        // Anything that goes wrong here must not crash the app: Android then marks the guard as
        // "not working" and, on Xiaomi/POCO phones especially, may not start it again by itself
        try {
            connect()
        } catch (e: Exception) {
            lastError = "Starting: " + e.javaClass.simpleName
            if (!::settings.isInitialized) settings = Settings(this)
            if (!::usage.isInitialized) usage = Usage(this)
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
        }
    }

    private fun connect() {
        current = this
        settings = Settings(this)
        usage = Usage(this)
        // Just updated ourselves: the install is over, so protection is straight back on
        if (settings.installingFrom.isNotEmpty() && settings.installingFrom != Updater.installedVersion(this)) {
            settings.installingUntil = 0L
            settings.installingFrom = ""
            settings.endParentMode()
        }
        showBlocker(isActive() && settings.blockPullDown)
        lastTickAt = SystemClock.elapsedRealtime()
        handler.postDelayed(tick, TICK_MS)
        manageRemote()
        // Volume changes: pull the media volume back down to the cap straight away
        contentResolver.registerContentObserver(
            android.provider.Settings.System.CONTENT_URI, true, volumeObserver
        )
    }

    private val volumeObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            enforceVolume()
        }
    }

    /** Every few seconds: count time in the app on screen and apply the screen-time rules. */
    private val tick = object : Runnable {
        override fun run() {
            try {
                tickOnce()
            } catch (e: Exception) {
                lastError = "Check: " + e.javaClass.simpleName
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private var remoteWanted: String? = null
    private var remoteSyncedAt = 0L

    /** The remote parent page runs in its own service (see RemoteService) while it's switched on. */
    private fun manageRemote() {
        // The keep-awake service runs while the guard is on (and for remote access); see RemoteService
        val want = "${settings.guardOn}|${settings.remoteOn}"
        val now = SystemClock.elapsedRealtime()
        if (want != remoteWanted || now - remoteSyncedAt > 60_000) {
            remoteWanted = want
            remoteSyncedAt = now
            RemoteService.sync(this)
        }
        showRemoteBadge(settings.remoteConnected() && foreground != packageName)
    }

    // Small "parent connected" icon at the top of the screen, over the child's apps too
    private var badge: View? = null

    private fun showRemoteBadge(show: Boolean) {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val current = badge
        if (show && current == null) {
            val size = (36 * resources.displayMetrics.density).toInt()
            val v = RoundIconButton(this, Icon.REMOTE, Ui.SHADE)
            val lp = WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.y = (6 * resources.displayMetrics.density).toInt()
            try {
                wm.addView(v, lp)
                badge = v
            } catch (e: Exception) {
            }
        } else if (!show && current != null) {
            try {
                wm.removeView(current)
            } catch (e: Exception) {
            }
            badge = null
        }
    }

    private fun tickOnce() {
        lastTickWall = System.currentTimeMillis()
        manageRemote()
        val now = SystemClock.elapsedRealtime()
        val elapsed = ((now - lastTickAt) / 1000).coerceIn(0, TICK_MS / 1000 + 5)
        lastTickAt = now
        val active = isActive()
        showBlocker(active && settings.blockPullDown)
        if (!active) return
        enforceVolume()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val fg = foreground ?: return
        if (!pm.isInteractive) return
        if (fg != packageName && !settings.isAllowed(fg)) {
            // Not an allowed app but still on screen (it slipped past): send the child home
            if (fg != "com.android.systemui" && !isKeyboard(fg) && !isPermissionDialog(fg)) {
                lastClosed = "$fg (still on screen) at " + hm(System.currentTimeMillis())
                goHome()
            }
            return
        }
        usage.add(fg, elapsed)
        if (fg == packageName) return

        if (Rules.blockedNow(settings, usage, fg)) {
            stopMedia()
            goHome()
            return
        }
        if (settings.warnings) {
            val left = minOf(if (settings.isExempt(fg)) Long.MAX_VALUE else Rules.dailyLeftSec(settings, usage), Rules.appLeftSec(settings, usage, fg))
            val key = java.time.LocalDate.now().toString() + "|" + (if (left == Rules.dailyLeftSec(settings, usage)) "all" else fg) +
                "|" + (settings.dailyLimitMin + settings.bonusToday() + settings.appLimitMin(fg))
            if (left in 1L..300L && warned.add(key)) {
                Toast.makeText(this, "5 minutes left", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun enforceVolume() {
        if (!::settings.isInitialized) return
        val cap = settings.volumeCap
        if (cap <= 0 || !isActive()) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val allowed = (max * cap + 50) / 100
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) > allowed) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, allowed, 0)
            }
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        if (current === this) current = null
        handler.removeCallbacksAndMessages(null)
        showRemoteBadge(false)
        try {
            contentResolver.unregisterContentObserver(volumeObserver)
        } catch (e: Exception) {
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        try {
            handleEvent(event)
        } catch (e: Exception) {
            lastError = "Event: " + e.javaClass.simpleName
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (!::settings.isInitialized) settings = Settings(this)
        if (!::usage.isInitialized) usage = Usage(this)
        val active = isActive()
        showBlocker(active && settings.blockPullDown)
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        // Our own little windows (the pull-down strip, the remote icon, toasts) also send this event.
        // They must not count as "the launcher is on screen", or the screen-time rules stop applying
        // to the app that's really there. Only our real screens (activities) count.
        if (pkg == packageName && !cls.endsWith("Activity")) return
        if (cls.startsWith("android.widget.Toast")) return
        // Pop-ups and floating windows that another app puts over the one on screen (the phone's
        // video toolbox or floating buttons, Google sign-in or cast pop-ups, picture-in-picture...)
        // are not a new app being opened. Closing for them shut YouTube Kids as soon as a video played.
        if (pkg != packageName && pkg != "com.android.systemui" && !isAppScreen(pkg, cls)) {
            lastIgnored = "$pkg/$cls"
            return
        }
        if (pkg != "com.android.systemui" && !isKeyboard(pkg) && !isPermissionDialog(pkg)) foreground = pkg
        lastEventAt = System.currentTimeMillis()
        showRemoteBadge(settings.remoteConnected() && foreground != packageName)
        if (!active) return

        if (pkg == packageName || isKeyboard(pkg) || isPermissionDialog(pkg)) return
        // Outside the allowed hours, at break time, or when the day's time is used up, no app is
        // allowed: every app is treated like one that was never allowed and closed straight away.
        val timeBlocked = Rules.blockedNow(settings, usage, pkg)
        if (settings.isAllowed(pkg) && !timeBlocked) return
        if (timeBlocked && pkg != "com.android.systemui") {
            stopMedia()
            goHome()
            return
        }

        if (pkg == "com.android.systemui") {
            // Notification shade, quick settings, volume panel, lock screen... only the shade needs closing
            closeShade()
            return
        }

        // Anything else (another app, Settings, the phone's own home screen or recent apps): go home
        val now = SystemClock.elapsedRealtime()
        if (now - lastActionAt < 300) return
        lastActionAt = now
        noteClosed(pkg, cls)
        goHome()
    }

    private fun noteClosed(pkg: String, cls: String) {
        lastClosed = "$pkg/$cls at " + hm(System.currentTimeMillis())
    }

    private val screenCache = HashMap<String, Boolean>()

    /**
     * True when the window is a real screen (an activity) of an app, or of a home screen or the
     * phone's Settings, which must always be blocked. False for floating windows, pop-ups and
     * overlays drawn by other apps on top of an allowed app.
     */
    private fun isAppScreen(pkg: String, cls: String): Boolean {
        val key = "$pkg/$cls"
        screenCache[key]?.let { return it }
        val pm = packageManager
        val result = when {
            pkg == "android" -> true // Android's own "choose an app" and similar screens
            pkg.endsWith(".settings") || isHomeApp(pkg) -> true
            cls.isEmpty() -> true
            else -> try {
                pm.getActivityInfo(android.content.ComponentName(pkg, cls), 0)
                true
            } catch (e: Exception) {
                val visible = try {
                    pm.getPackageInfo(pkg, 0); true
                } catch (e2: Exception) {
                    false
                }
                if (visible) {
                    // We can see the app and this window isn't one of its screens: an overlay
                    false
                } else {
                    // Hidden from us, so judge by the window's kind: plain views and dialogs are pop-ups
                    !(cls.startsWith("android.widget.") || cls.startsWith("android.view.") ||
                        cls.startsWith("android.app.Dialog") || cls.startsWith("android.app.AlertDialog") ||
                        cls.endsWith("Layout") || cls.endsWith("View") || cls.endsWith("Window"))
                }
            }
        }
        if (screenCache.size > 300) screenCache.clear()
        screenCache[key] = result
        return result
    }

    private var homeApps = setOf<String>()
    private var homeAppsCheckedAt = 0L

    private fun isHomeApp(pkg: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - homeAppsCheckedAt > 60_000) {
            homeAppsCheckedAt = now
            homeApps = try {
                packageManager.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0
                ).map { it.activityInfo.packageName }.toSet()
            } catch (e: Exception) {
                emptySet()
            }
        }
        return homeApps.contains(pkg)
    }

    /** Pauses whatever is playing (a video carrying on behind the home screen). */
    private fun stopMedia() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (am.isMusicActive) {
                am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
                am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE))
            }
        } catch (e: Exception) {
        }
    }

    private fun goHome() {
        if (Device.isDefaultHome(this)) {
            performGlobalAction(GLOBAL_ACTION_HOME)
        } else {
            // Not the home app yet, so open the toddler screen directly
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            } catch (e: Exception) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun closeShade() {
        if (Build.VERSION.SDK_INT >= 31) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            try {
                sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
            } catch (e: Exception) {
            }
        }
    }

    /** On-screen keyboards must be allowed so the child's apps can still show them. */
    private fun isKeyboard(pkg: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - keyboardsCheckedAt > 60_000) {
            keyboardsCheckedAt = now
            keyboards = try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.enabledInputMethodList.map { it.packageName }.toSet()
            } catch (e: Exception) {
                emptySet()
            }
        }
        return keyboards.contains(pkg)
    }

    /** Android's own "Allow this app to use the camera?" style pop-ups, so allowed apps keep working. */
    private fun isPermissionDialog(pkg: String) = pkg.endsWith("permissioncontroller")

    // ---------- Invisible strip over the status bar, so a swipe down there does nothing ----------

    private var blocker: View? = null

    private fun showBlocker(show: Boolean) {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val current = blocker
        if (show && current == null) {
            val v = View(this)
            v.setOnTouchListener { _, _ -> true } // swallow every touch
            val id = resources.getIdentifier("status_bar_height", "dimen", "android")
            val barH = if (id > 0) resources.getDimensionPixelSize(id) else 0
            val height = maxOf(barH, (24 * resources.displayMetrics.density).toInt()) +
                (8 * resources.displayMetrics.density).toInt()
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSPARENT
            )
            lp.gravity = Gravity.TOP
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            try {
                wm.addView(v, lp)
                blocker = v
            } catch (e: Exception) {
            }
        } else if (!show && current != null) {
            try {
                wm.removeView(current)
            } catch (e: Exception) {
            }
            blocker = null
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        showBlocker(false)
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    companion object {
        private const val TICK_MS = 5_000L

        // For the "Toddler Guard status" line in the parent app and web page
        @Volatile var lastTickWall = 0L
        @Volatile var lastEventAt = 0L
        @Volatile var current: GuardService? = null
        // Last thing the guard closed, and last pop-up it let through, to help track down problems
        @Volatile var lastClosed = ""
        @Volatile var lastIgnored = ""
        // Last error the guard caught (and survived)
        @Volatile var lastError = ""

        /** What the guard is doing right now, in plain words, to help when something isn't working. */
        fun status(ctx: Context): String {
            val s = Settings(ctx)
            val g = current
            val now = System.currentTimeMillis()
            val problem = Problems.latest(ctx)
            return when {
                !Device.isGuardEnabled(ctx) -> "Off in Android's accessibility settings" +
                    (if (problem.isNotEmpty()) ". Last app stop: $problem" else "")
                g == null || lastTickWall == 0L -> "Switched on, but not running yet (open the toddler screen once)"
                !s.guardOn -> "Switched off in the parent area"
                s.inParentMode() -> "Standing aside: parent area open (until " + hm(s.parentUntil) + ")"
                s.isPaused() -> "Standing aside: protection paused"
                s.isInstalling() -> "Standing aside: an update is installing (until " + hm(s.installingUntil) + ")"
                now - lastTickWall > 60_000L -> "Not checking: last check ${(now - lastTickWall) / 1000} s ago (the phone may be freezing the app)"
                else -> "Working: checked ${(now - lastTickWall) / 1000} s ago. On screen: " + (g.foreground ?: "unknown")
            } + (if (lastClosed.isNotEmpty()) ". Last closed: $lastClosed" else "") +
                (if (lastIgnored.isNotEmpty()) ". Last pop-up let through: $lastIgnored" else "") +
                (if (lastError.isNotEmpty()) ". Last error caught: $lastError" else "")
        }

        private fun hm(t: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.UK).format(java.util.Date(t))
    }
}
