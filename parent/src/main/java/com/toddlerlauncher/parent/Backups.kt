package com.toddlerlauncher.parent

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Copies of each toddler device's settings, kept on this phone. A copy is saved each time the
 * app connects to a device, but only when something changed since the last copy. The newest
 * [KEEP] copies of each device are kept, so a device can be put back after a reset, or its
 * settings copied to another device.
 */
object Backups {

    private const val KEEP = 10

    class Copy(val file: File, val deviceId: String, val device: String, val savedAt: Long) {
        fun label(): String = "$device · ${stamp(savedAt)}"
        fun read(): JSONObject = JSONObject(file.readText())
    }

    private fun root(ctx: Context) = File(ctx.filesDir, "backups")

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "unknown" }

    /** Every saved copy, newest first. */
    fun list(ctx: Context): List<Copy> {
        val out = mutableListOf<Copy>()
        root(ctx).listFiles()?.forEach { dir ->
            dir.listFiles()?.filter { it.name.endsWith(".json") }?.forEach { f ->
                try {
                    val o = JSONObject(f.readText())
                    out.add(Copy(f, o.optString("deviceId", dir.name), o.optString("device", "Toddler device"), o.optLong("savedAt", f.lastModified())))
                } catch (e: Exception) {
                }
            }
        }
        return out.sortedByDescending { it.savedAt }
    }

    fun forDevice(ctx: Context, id: String) = list(ctx).filter { it.deviceId == id }

    /** Is it one of Toddler Launcher's backups? */
    fun isBackup(o: JSONObject) = o.optString("app") == "toddler-launcher" && o.optJSONObject("settings") != null

    /** Asks the device for its settings and keeps a copy if anything changed. Call off the main thread. */
    fun fetch(ctx: Context, child: Child): Boolean {
        val o = Net.call(ctx, child, "/api/backup")
        if (!isBackup(o)) throw LinkError("Update Toddler Launcher on ${child.name} to back it up from here.")
        return save(ctx, child.id, o)
    }

    /** Saves a copy for that device. Returns false when it's the same as the newest copy. */
    @Synchronized
    fun save(ctx: Context, deviceId: String, o: JSONObject): Boolean {
        val dir = File(root(ctx), safe(deviceId)).apply { mkdirs() }
        val newest = forDevice(ctx, deviceId).firstOrNull()
        if (newest != null && fingerprint(newest.read()) == fingerprint(o)) return false
        if (!o.has("deviceId")) o.put("deviceId", deviceId)
        val at = o.optLong("savedAt", System.currentTimeMillis())
        File(dir, "$at.json").writeText(o.toString())
        forDevice(ctx, deviceId).drop(KEEP).forEach { it.file.delete() }
        return true
    }

    /** What's in a backup, leaving out when it was made, to spot copies that are the same. */
    private fun fingerprint(o: JSONObject): String {
        val text = (o.optJSONObject("settings")?.toString() ?: "") + "|" + o.optString("wallpaperPhoto").length + "|" +
            o.optString("wallpaperPhoto").hashCode()
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun stamp(ms: Long): String {
        val day = SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date(ms))
        val today = SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date())
        val time = SimpleDateFormat("HH:mm", Locale.UK).format(Date(ms))
        return if (day == today) "today $time" else "$day $time"
    }
}
