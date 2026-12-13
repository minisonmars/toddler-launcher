package com.toddlerlauncher

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Application
import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Starts before anything else in the app, so that a crash anywhere (in the toddler screen,
 * Toddler Guard or the remote page) is written down before Android closes the app.
 * Android marks an accessibility service as "not working" when its app crashes or is killed,
 * so this is how we find out why Toddler Guard got switched off.
 */
class LauncherApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Problems.install(this)
        AutoBackup.start(this)
    }
}

/** A small log of crashes and of the reasons Android gave for stopping the app. */
object Problems {

    private const val PREFS = "problems"

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                record(app, e)
            } catch (ignored: Throwable) {
            }
            previous?.uncaughtException(thread, e)
        }
    }

    private fun record(ctx: Context, e: Throwable) {
        val where = (e.cause ?: e).stackTrace.firstOrNull { it.className.startsWith("com.toddlerlauncher") }
            ?: e.stackTrace.firstOrNull()
        val line = stamp(System.currentTimeMillis()) + ": " + e.javaClass.simpleName +
            (e.message?.let { ": " + it.take(160) } ?: "") +
            (where?.let { " (in ${it.className.substringAfterLast('.')}.${it.methodName}, line ${it.lineNumber})" } ?: "")
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = p.getString("crashes", "")!!.split("\n").filter { it.isNotBlank() }
        // commit, not apply: the app is about to close
        p.edit().putString("crashes", (listOf(line) + old).take(5).joinToString("\n")).commit()
    }

    /** The app's own crashes, newest first. */
    fun crashes(ctx: Context): List<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("crashes", "")!!
            .split("\n").filter { it.isNotBlank() }

    /** Why Android stopped the app the last few times, newest first, in plain words (Android 11 and newer). */
    fun stops(ctx: Context, max: Int = 6): List<String> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        return try {
            val am = ctx.getSystemService(ActivityManager::class.java)
            am.getHistoricalProcessExitReasons(ctx.packageName, 0, 15)
                // Our own updates and the parent pressing Stop are normal
                .filter { it.reason != ApplicationExitInfo.REASON_PACKAGE_UPDATED && it.reason != ApplicationExitInfo.REASON_USER_REQUESTED }
                .take(max)
                .map { stamp(it.timestamp) + ": " + reason(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** The newest problem in the last week, for the short status line, or "" if none. */
    fun latest(ctx: Context): String {
        val week = System.currentTimeMillis() - 7 * 24 * 3600_000L
        var best = ""
        var bestAt = 0L
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val am = ctx.getSystemService(ActivityManager::class.java)
                am.getHistoricalProcessExitReasons(ctx.packageName, 0, 15).firstOrNull {
                    it.reason != ApplicationExitInfo.REASON_PACKAGE_UPDATED && it.reason != ApplicationExitInfo.REASON_USER_REQUESTED &&
                        it.reason != ApplicationExitInfo.REASON_EXIT_SELF
                }?.let {
                    if (it.timestamp > week) {
                        best = stamp(it.timestamp) + " " + reason(it); bestAt = it.timestamp
                    }
                }
            } catch (e: Exception) {
            }
        }
        if (bestAt == 0L) crashes(ctx).firstOrNull()?.let { best = "crash " + it }
        return best
    }

    private fun reason(i: ApplicationExitInfo): String = when (i.reason) {
        ApplicationExitInfo.REASON_CRASH -> "the app crashed"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "the app crashed (native)"
        ApplicationExitInfo.REASON_ANR -> "the app froze and was closed"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android to free memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "closed by Android for using too much battery"
        ApplicationExitInfo.REASON_SIGNALED -> "closed by the phone (often its battery saver or memory cleaner)"
        ApplicationExitInfo.REASON_OTHER -> "closed by the phone (often its battery saver or memory cleaner)"
        ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped or cleared from recent apps"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "a permission was changed"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "something it depends on stopped"
        ApplicationExitInfo.REASON_FREEZER -> "frozen by Android"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
        else -> "stopped (code ${i.reason})"
    } + (i.description?.takeIf { it.isNotBlank() }?.let { " [" + it.take(80) + "]" } ?: "")

    private fun stamp(t: Long) = SimpleDateFormat("d MMM HH:mm", Locale.UK).format(Date(t))
}
