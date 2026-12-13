package com.toddlerlauncher

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import kotlin.math.abs

/** The toddler home screen: only the allowed apps, plus a hidden-in-plain-sight parent button. */
class MainActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var root: FrameLayout
    private lateinit var wallImage: ImageView
    private lateinit var dim: View
    private lateinit var grid: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var dots: PageDots
    private lateinit var prev: RoundIconButton
    private lateinit var next: RoundIconButton
    private lateinit var gear: HoldButton
    private lateinit var update: RoundIconButton
    private lateinit var banner: TextView
    private lateinit var empty: TextView
    private lateinit var lockView: LinearLayout
    private lateinit var lockApps: LinearLayout
    private lateinit var remoteIcon: RoundIconButton
    private lateinit var qrButton: RoundIconButton
    private lateinit var nameView: ChildNameView

    /** Changes made from the remote page show straight away. */
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "remoteSeenAt" -> refresher.post {
                remoteIcon.visibility = if (settings.remoteConnected()) View.VISIBLE else View.GONE
            }
            "parentUntil", "installingUntil", "returnTo", "returnUntil", "setupShown", "updateCheckedAt" -> {}
            else -> {
                refresher.removeCallbacks(fullRefresh)
                refresher.postDelayed(fullRefresh, 300)
            }
        }
    }
    private val fullRefresh = Runnable {
        if (!isFinishing && hasWindowFocus()) {
            applyWindowOptions()
            applyWallpaper()
            placeCornerButtons()
            // Android (or the phone's battery saver) can switch Toddler Guard off by itself, so say so
        // here where a parent will notice it, rather than only in the parent area
        val guardLost = settings.guardOn && !Device.isGuardEnabled(this)
        banner.text = when {
            settings.isPaused() -> "Protection paused. Hold the gear to switch it back on."
            guardLost -> "Toddler Guard has been switched off by the phone. Hold the gear, then Protection, to switch it back on."
            else -> ""
        }
        banner.visibility = if (settings.isPaused() || guardLost) View.VISIBLE else View.GONE
            apps = Apps.allowed(this, settings)
            showPage(page)
        }
    }
    private lateinit var lockIcon: RoundIconButton
    private lateinit var lockText: TextView
    private lateinit var usage: Usage
    private var ruleState = ""
    private val refresher = android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshTick = object : Runnable {
        override fun run() {
            if (ruleSignature() != ruleState) showPage(page)
            refresher.postDelayed(this, 20_000)
        }
    }

    private var apps = listOf<AppEntry>()
    private var page = 0
    private var lastLaunchAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var wallShown = ""

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        usage = Usage(this)

        root = FrameLayout(this)
        wallImage = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        root.addView(wallImage, FrameLayout.LayoutParams(-1, -1))
        dim = View(this).apply { setBackgroundColor(Color.argb(70, 0, 0, 0)) }
        root.addView(dim, FrameLayout.LayoutParams(-1, -1))

        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(grid, FrameLayout.LayoutParams(-1, -1).apply {
            topMargin = dp(80)
            bottomMargin = dp(88)
            leftMargin = dp(8)
            rightMargin = dp(8)
        })

        empty = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            setPadding(dp(32), 0, dp(32), 0)
        }
        root.addView(empty, FrameLayout.LayoutParams(-1, -1))

        // "Time's up" / "Sleep time" screen, over the apps but under the parent button
        lockIcon = RoundIconButton(this, Icon.MOON, Ui.SHADE).apply { isClickable = false; isFocusable = false }
        lockText = TextView(this).apply {
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            setPadding(0, dp(16), 0, 0)
        }
        lockView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(200, 10, 10, 40))
            isClickable = true // swallows taps so the apps underneath can't be opened
            addView(lockIcon, LinearLayout.LayoutParams(dp(160), dp(160)))
            addView(lockText)
            visibility = View.GONE
        }
        // Apps that are always allowed still show (and work) on the lock screen
        lockApps = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, 0)
        }
        lockView.addView(lockApps, LinearLayout.LayoutParams(-1, dp(150)))
        root.addView(lockView, FrameLayout.LayoutParams(-1, -1))

        // Page arrows and dots along the bottom
        prev = RoundIconButton(this, Icon.ARROW_LEFT, Ui.SHADE).apply {
            contentDescription = "Previous page"
            setOnClickListener { showPage(page - 1) }
        }
        next = RoundIconButton(this, Icon.ARROW_RIGHT, Ui.SHADE).apply {
            contentDescription = "Next page"
            setOnClickListener { showPage(page + 1) }
        }
        dots = PageDots(this)
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(prev, LinearLayout.LayoutParams(dp(68), dp(68)))
            addView(dots, LinearLayout.LayoutParams(dp(140), dp(24)))
            addView(next, LinearLayout.LayoutParams(dp(68), dp(68)))
        }
        root.addView(bottomBar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(12)
        })

        // Parent button: does nothing on a tap, opens the PIN or pattern after a long hold
        gear = HoldButton(this, Icon.GEAR, Ui.SHADE).apply {
            contentDescription = "Parent area (hold)"
            onHeld = { Gate.ask(this@MainActivity, settings) { openParent() } }
        }
        root.addView(gear, FrameLayout.LayoutParams(dp(60), dp(60)))

        // Update button on the home screen, only while the app is being built
        update = RoundIconButton(this, Icon.DOWNLOAD, Ui.SHADE).apply {
            contentDescription = "App updates"
            setOnClickListener { Updater.showDialog(this@MainActivity, settings) }
        }
        root.addView(update, FrameLayout.LayoutParams(dp(60), dp(60)))

        // QR code for the remote parent page, next to the update button
        qrButton = RoundIconButton(this, Icon.QR, Ui.SHADE).apply {
            contentDescription = "QR code for remote parent access"
            setOnClickListener { showRemoteQr() }
        }
        root.addView(qrButton, FrameLayout.LayoutParams(dp(48), dp(48)))

        banner = TextView(this).apply {
            text = "Protection paused. Hold the gear to switch it back on."
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Ui.ORANGE)
                cornerRadius = dp(16).toFloat()
            }
        }
        // The child's name, along the top
        nameView = ChildNameView(this)
        root.addView(nameView, FrameLayout.LayoutParams(-1, dp(76), Gravity.TOP).apply {
            topMargin = dp(3)
            leftMargin = dp(84)
            rightMargin = dp(84)
        })

        // Small icon while a parent is connected from the remote page
        remoteIcon = RoundIconButton(this, Icon.REMOTE, Ui.SHADE).apply {
            isClickable = false
            isFocusable = false
            contentDescription = "A parent is connected remotely"
            visibility = View.GONE
        }
        root.addView(remoteIcon, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP))

        root.addView(banner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(76)
            leftMargin = dp(80)
            rightMargin = dp(80)
        })

        setContentView(root.fitSystemBars())
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Connect.onPermissionResult(this, requestCode, grantResults)
    }

    override fun onResume() {
        super.onResume()
        // Back on the toddler screen, so the parent area is over and the guard is on duty again
        // (unless an update is installing: Android's install and Play Protect screens come and go)
        if (!settings.isInstalling()) settings.endParentMode()

        // Using another home screen for a while: Home goes straight on to it. Opening
        // Toddler Launcher from its app icon instead ends that and brings the toddler screen back.
        if (settings.usingOtherHome()) {
            if (intent?.hasCategory(Intent.CATEGORY_HOME) == true) {
                if (openOtherHome()) return
            } else {
                settings.stopOtherHome()
                Ui.toast(this, "Back to the toddler screen. Protection is on again.")
            }
        } else if (settings.otherHome.isNotEmpty()) {
            settings.stopOtherHome() // the time ran out
        }

        // Just chose this as the home app from setup or the parent area: go back there
        val back = settings.returnTo
        if (back.isNotEmpty()) {
            settings.returnTo = ""
            if (System.currentTimeMillis() < settings.returnUntil && Device.isDefaultHome(this)) {
                try {
                    settings.startParentMode()
                    startActivity(Intent(this, Class.forName(back)))
                    return
                } catch (e: Exception) {
                }
            }
        }

        if (!settings.setupShown) {
            settings.setupShown = true
            settings.startParentMode()
            startActivity(Intent(this, SetupActivity::class.java))
            return
        }

        RemoteService.sync(this)
        Updater.checkInBackground(this)
        applyWindowOptions()
        applyWallpaper()
        placeCornerButtons()
        banner.visibility = if (settings.isPaused()) View.VISIBLE else View.GONE

        apps = Apps.allowed(this, settings)
        showPage(page)

        if (settings.pinScreen && !Device.isScreenPinned(this)) {
            try {
                startLockTask()
            } catch (e: Exception) {
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun openOtherHome(): Boolean {
        val cn = ComponentName.unflattenFromString(settings.otherHome) ?: return false
        // Some home apps (Xiaomi's especially) close straight away when they aren't the phone's
        // chosen home app, which sent Home back here, then back there, over and over: the screen
        // flickered between the two. After a few quick bounces, give up and show the toddler screen.
        val now = SystemClock.elapsedRealtime()
        homeBounces = homeBounces.filter { now - it < 15_000L } + now
        if (homeBounces.size > 3) {
            homeBounces = emptyList()
            settings.stopOtherHome()
            Ui.toast(this, "That home screen wouldn't stay open, so the toddler screen is back and protection is on")
            return false
        }
        return try {
            startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(cn)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (e: Exception) {
            settings.stopOtherHome()
            false
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyWindowOptions()
    }

    @Deprecated("Framework callback")
    override fun onBackPressed() {
        // Back does nothing on the toddler screen
    }

    private fun openParent() {
        Device.unpin(this)
        settings.startParentMode()
        startActivity(Intent(this, ParentActivity::class.java))
    }

    // ---------- Screen options ----------

    @Suppress("DEPRECATION")
    private fun applyWindowOptions() {
        requestedOrientation = when (settings.orientation) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
        if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (settings.hideBars) {
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window.decorView.systemUiVisibility = 0
        }
    }

    private fun applyWallpaper() {
        val photo = File(filesDir, WALLPAPER_FILE)
        val key = settings.wallpaper + "|" + settings.dimPhoto + "|" + photo.lastModified()
        if (key == wallShown) return
        wallShown = key
        if (settings.wallpaper == "photo" && photo.exists()) {
            val dm = resources.displayMetrics
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(photo.path, bounds)
            var sample = 1
            val target = maxOf(dm.widthPixels, dm.heightPixels)
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
            val bmp = BitmapFactory.decodeFile(photo.path, BitmapFactory.Options().apply { inSampleSize = sample })
            wallImage.setImageBitmap(bmp)
            root.background = null
            root.setBackgroundColor(Color.BLACK)
            dim.visibility = if (settings.dimPhoto) View.VISIBLE else View.GONE
        } else {
            wallImage.setImageDrawable(null)
            val w = Settings.WALLPAPERS.firstOrNull { it.first == settings.wallpaper }?.second
                ?: Settings.WALLPAPERS.first().second
            root.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(w.second, w.third))
            dim.visibility = View.GONE
        }
    }

    /** Shows the remote parent page's address as a QR code, to scan with a parent's phone. */
    private fun showRemoteQr() {
        if (!settings.remoteOn) {
            settings.remoteOn = true
            RemoteService.sync(this)
        }
        val addresses = RemoteServer.addresses()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        if (addresses.isEmpty()) {
            col.addView(TextView(this).apply {
                text = "This device isn't on a network right now. Connect it to Wi-Fi or to your phone's hotspot."
                textSize = 16f
            })
        }
        val size = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) - dp(120)
        for (a in addresses) {
            val url = Connect.addressUrl(settings, a)
            Qr.bitmap(url, size.coerceAtMost(dp(300)))?.let { bmp ->
                col.addView(android.widget.ImageView(this).apply {
                    setImageBitmap(bmp)
                    contentDescription = "QR code for $url"
                })
            }
            col.addView(TextView(this).apply {
                text = "http://$a:${RemoteServer.PORT}"
                textSize = 18f
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(12))
            })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Connect a parent's phone")
            .setMessage("On the same Wi-Fi, the Toddler Parent app finds this device by itself. Or scan this code " +
                "with the app (or your phone's camera for the web page), then enter the parent PIN.")
            .setView(android.widget.ScrollView(this).apply { addView(col) })
            .setPositiveButton("Close", null)
            .setNeutralButton("No Wi-Fi? Connect directly") { _, _ -> Connect.direct(this) }
            .show()
    }

    private fun placeCornerButtons() {
        val corner = settings.gearCorner
        val top = corner.startsWith("t")
        val right = corner.endsWith("r")
        val vertical = if (top) Gravity.TOP else Gravity.BOTTOM
        (gear.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = vertical or (if (right) Gravity.END else Gravity.START)
            setMargins(dp(12), dp(12), dp(12), dp(12))
        }
        // The update button sits in the other corner along the same edge, the QR button next to it
        val showUpdate = settings.showUpdateOnHome && !Store.PLAY
        val showQr = settings.showQrOnHome
        val otherSide = if (right) Gravity.START else Gravity.END
        (update.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = vertical or otherSide
            setMargins(dp(12), dp(12), dp(12), dp(12))
        }
        (qrButton.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = vertical or otherSide
            val side = if (showUpdate) dp(80) else dp(12)
            setMargins(side, dp(18), side, dp(18))
        }
        // Remote icon along the top, on the parent button's side (next to it if the button is at the top)
        (remoteIcon.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.TOP or (if (right) Gravity.END else Gravity.START)
            val side = if (top) dp(80) else dp(12)
            setMargins(side, dp(23), side, 0)
        }
        // The child's name sits in the middle of the screen: the same gap on both sides,
        // wide enough to clear whatever is along the top
        nameView.name = settings.childName
        nameView.spacing = Settings.nameSpacingEm(settings.nameSpacing)
        nameView.colours = Settings.nameColourSet(settings.nameColours)
        nameView.action = settings.nameAction
        nameView.visibility = if (settings.childName.isBlank()) View.GONE else View.VISIBLE
        var gearSide = 0
        if (top) gearSide = dp(72)
        if (settings.remoteOn) gearSide = if (top) dp(116) else dp(48)
        var otherEdge = 0
        if (top) {
            if (showUpdate) otherEdge = dp(72)
            if (showQr) otherEdge = (if (showUpdate) dp(80) else dp(12)) + dp(48)
        }
        val gap = maxOf(gearSide, otherEdge, dp(12)) + dp(8)
        (nameView.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = gap
            rightMargin = gap
        }
        nameView.requestLayout()
        remoteIcon.requestLayout()
        gear.holdMs = settings.holdSeconds * 1000L
        update.visibility = if (showUpdate) View.VISIBLE else View.GONE
        // Orange when a new version is waiting
        update.fill = if (Updater.available(this) != null) Ui.ORANGE else Ui.SHADE
        qrButton.visibility = if (showQr) View.VISIBLE else View.GONE
        qrButton.requestLayout()
        gear.requestLayout()
        update.requestLayout()
    }

    // ---------- The grid of apps ----------

    private fun isLandscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** The grid as set by the parent, swapped round when the screen is sideways (if that's switched on). */
    private fun gridCols() = (if (isLandscape() && settings.swapWhenSideways) settings.rows else settings.columns).coerceAtLeast(1)
    private fun gridRows() = (if (isLandscape() && settings.swapWhenSideways) settings.columns else settings.rows).coerceAtLeast(1)

    /** Sideways there is little height, so the corner buttons sit beside the grid instead of above and below it. */
    private fun placeGrid() {
        (grid.layoutParams as FrameLayout.LayoutParams).apply {
            if (isLandscape()) {
                topMargin = if (settings.childName.isBlank()) dp(12) else dp(80)
                bottomMargin = if (pageCount() > 1) dp(84) else dp(12)
                leftMargin = dp(80)
                rightMargin = dp(80)
            } else {
                topMargin = dp(80)
                bottomMargin = dp(88)
                leftMargin = dp(8)
                rightMargin = dp(8)
            }
        }
        grid.requestLayout()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        showPage(page)
    }

    private fun perPage() = gridRows() * gridCols()
    private fun pageCount() = ((apps.size + perPage() - 1) / perPage()).coerceAtLeast(1)

    /** Screen-time rules only apply while protection is on. */
    private fun rulesApply() = settings.guardOn && !settings.isPaused()

    private fun currentBlock(): Rules.Block? = if (rulesApply()) Rules.block(settings, usage) else null

    private fun appBlocked(pkg: String) = rulesApply() && Rules.appBlocked(settings, usage, pkg)

    private fun ruleSignature(): String =
        currentBlock().toString() + "|" + settings.remoteConnected() + "|" + apps.filter { appBlocked(it.pkg) }.joinToString(",") { it.pkg }

    override fun onPause() {
        super.onPause()
        refresher.removeCallbacks(refreshTick)
    }

    override fun onStart() {
        super.onStart()
        settings.registerListener(prefsListener)
    }

    override fun onStop() {
        super.onStop()
        settings.unregisterListener(prefsListener)
    }

    private fun showPage(p: Int) {
        page = p.coerceIn(0, pageCount() - 1)
        grid.removeAllViews()
        ruleState = ruleSignature()
        remoteIcon.visibility = if (settings.remoteConnected()) View.VISIBLE else View.GONE
        refresher.removeCallbacks(refreshTick)
        refresher.postDelayed(refreshTick, 20_000)

        when (currentBlock()) {
            Rules.Block.LOCKED -> {
                lockView.visibility = View.VISIBLE
                lockIcon.icon = Icon.PAUSE
                lockText.text = "Break time"
            }
            Rules.Block.HOURS -> {
                lockView.visibility = View.VISIBLE
                lockIcon.icon = Icon.MOON
                lockText.text = "Sleep time"
            }
            Rules.Block.DAILY -> {
                lockView.visibility = View.VISIBLE
                lockIcon.icon = Icon.HOURGLASS
                lockText.text = "Time's up for today"
            }
            null -> lockView.visibility = View.GONE
        }
        lockApps.removeAllViews()
        if (lockView.visibility == View.VISIBLE) {
            for (app in apps.filter { settings.isExempt(it.pkg) }.take(4)) {
                lockApps.addView(AppTile(this, app, true, 0.8f).apply {
                    if (appBlocked(app.pkg)) greyed = true
                    setOnClickListener { open(app) }
                }, LinearLayout.LayoutParams(dp(120), -1).apply { setMargins(dp(8), 0, dp(8), 0) })
            }
        }

        if (apps.isEmpty()) {
            empty.visibility = View.VISIBLE
            empty.text = "No apps chosen yet.\n\nHold the gear button for ${settings.holdSeconds} seconds, " +
                "enter the parent code, then choose the apps your child can use."
        } else {
            empty.visibility = View.GONE
        }

        val sizeFactor = when (settings.iconSize) {
            "small" -> 0.55f
            "medium" -> 0.72f
            else -> 0.9f
        }
        val cols = gridCols()
        val rows = gridRows()
        val start = page * perPage()
        for (r in 0 until rows) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until cols) {
                val i = start + r * cols + c
                val cell: View = if (i < apps.size) {
                    AppTile(this, apps[i], settings.showNames, sizeFactor).apply {
                        if (appBlocked(app.pkg)) greyed = true // its time is used up for today
                        setOnClickListener { open(app) }
                    }
                } else {
                    View(this)
                }
                row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        placeGrid()
        val many = pageCount() > 1
        bottomBar.visibility = if (many) View.VISIBLE else View.INVISIBLE
        prev.visibility = if (page > 0) View.VISIBLE else View.INVISIBLE
        next.visibility = if (page < pageCount() - 1) View.VISIBLE else View.INVISIBLE
        dots.count = pageCount()
        dots.current = page
    }

    private fun open(app: AppEntry) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchAt < 1500) return // little fingers often tap twice
        lastLaunchAt = now
        if ((currentBlock() != null && !settings.isExempt(app.pkg)) || appBlocked(app.pkg)) {
            showPage(page)
            return
        }
        Device.unpin(this) // screen pinning would stop the app opening
        if (!Apps.launch(this, app.pkg)) Ui.toast(this, "${app.label} couldn't be opened")
    }

    /** A quick sideways swipe also changes page. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downAt = SystemClock.uptimeMillis()
            }
            MotionEvent.ACTION_UP -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > dp(90) && abs(dx) > abs(dy) * 1.5f && SystemClock.uptimeMillis() - downAt < 700) {
                    showPage(if (dx < 0) page + 1 else page - 1)
                    ev.action = MotionEvent.ACTION_CANCEL
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    companion object {
        const val WALLPAPER_FILE = "wallpaper.jpg"
        // Times Home was passed on to the other home app, to spot a loop
        private var homeBounces = listOf<Long>()
    }
}
