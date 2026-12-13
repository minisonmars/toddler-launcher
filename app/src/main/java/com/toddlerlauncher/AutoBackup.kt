package com.toddlerlauncher

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Automatic backup: a parent picks one file once with Android's file picker (for example in
 * Google Drive), and the settings are written to it a few seconds after any change. The file
 * stays where the parent chose; this app never signs in to anything itself.
 * Its own details are kept apart from the settings, so they aren't in the backup.
 */
object AutoBackup {

    private const val PREFS = "autobackup"
    private const val DELAY_MS = 5_000L

    private val main = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private val writeLater = Runnable { appCtx?.let { c -> Thread { write(c) }.start() } }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Kept here so Android doesn't forget the listener (it only holds a weak reference). */
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** Called when the app starts: watches the settings, and finishes a backup the app was closed before saving. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || Settings.isTransient(key)) return@OnSharedPreferenceChangeListener
            Sync.noteChange(app, key)
            changed(app)
        }
        listener = l
        Settings(app).registerListener(l)
        if (isOn(app) && prefs(app).getBoolean("dirty", false)) main.postDelayed(writeLater, DELAY_MS)
    }

    /** A setting changed: save in a few seconds (several changes close together make one save). */
    fun changed(ctx: Context) {
        if (!isOn(ctx)) return
        prefs(ctx).edit().putBoolean("dirty", true).apply()
        main.removeCallbacks(writeLater)
        main.postDelayed(writeLater, DELAY_MS)
    }

    fun isOn(ctx: Context) = uri(ctx) != null

    fun uri(ctx: Context): Uri? = prefs(ctx).getString("uri", null)?.let { Uri.parse(it) }

    fun fileName(ctx: Context): String = prefs(ctx).getString("name", "") ?: ""

    /** The file picker's answer: keep permission to write there, then save straight away. */
    fun chosen(ctx: Context, uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: Exception) {
        }
        val old = uri(ctx)
        if (old != null && old != uri) release(ctx, old)
        prefs(ctx).edit().putString("uri", uri.toString()).putString("name", displayName(ctx, uri))
            .remove("error").putBoolean("dirty", true).apply()
    }

    fun turnOff(ctx: Context) {
        uri(ctx)?.let { release(ctx, it) }
        prefs(ctx).edit().clear().apply()
    }

    private fun release(ctx: Context, uri: Uri) {
        try {
            ctx.contentResolver.releasePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
        }
    }

    /** Writes the backup now. Call off the main thread. Returns an error message, or null. */
    @Synchronized
    fun write(ctx: Context): String? {
        val uri = uri(ctx) ?: return "Automatic backup is off"
        val p = prefs(ctx)
        p.edit().putBoolean("dirty", false).apply()
        return try {
            val bytes = Backup.text(ctx).toByteArray()
            ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
            p.edit().putLong("lastOk", System.currentTimeMillis()).remove("error").apply()
            null
        } catch (e: SecurityException) {
            fail(p, "This app isn't allowed to write to the backup file any more. Choose it again.")
        } catch (e: Exception) {
            fail(p, "Couldn't save the backup: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun fail(p: SharedPreferences, msg: String): String {
        p.edit().putString("error", msg).putLong("errorAt", System.currentTimeMillis()).putBoolean("dirty", true).apply()
        return msg
    }

    /** A line for the parent area: where it saves and when it last did. */
    fun status(ctx: Context): String {
        val p = prefs(ctx)
        if (!isOn(ctx)) return "Automatic backup is off."
        val name = fileName(ctx).ifEmpty { "the file you chose" }
        val last = p.getLong("lastOk", 0L)
        val error = p.getString("error", null)
        return buildString {
            append("Saving to \"$name\" a few seconds after each change.")
            append(if (last > 0) " Last saved ${stamp(last)}." else " Not saved yet.")
            if (error != null) append("\n$error")
        }
    }

    fun hasError(ctx: Context) = isOn(ctx) && prefs(ctx).getString("error", null) != null

    fun stamp(ms: Long): String {
        val day = SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date(ms))
        val today = SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date())
        val time = SimpleDateFormat("HH:mm", Locale.UK).format(Date(ms))
        return if (day == today) "today at $time" else "$day at $time"
    }

    private fun displayName(ctx: Context, uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: ""
    } catch (e: Exception) {
        ""
    }
}
