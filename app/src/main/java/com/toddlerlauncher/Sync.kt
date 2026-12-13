package com.toddlerlauncher

import android.content.Context
import android.util.Base64
import org.json.JSONObject

/**
 * This device's side of keeping settings the same on several devices. The Toddler Parent app
 * does the syncing: it asks each device what it has and when each group last changed, then
 * sends the newest group to the others. Here we remember when each setting last changed.
 */
object Sync {

    private const val PREFS = "synctimes"

    /** Settings being written by a sync, with the time they were changed on the other device. */
    private val incoming = HashMap<String, Long>()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** A setting changed (on the main thread, from the settings listener). */
    fun noteChange(ctx: Context, key: String) {
        if (SyncParts.partOf(key) == null) return
        val t = synchronized(incoming) { incoming.remove(key) } ?: System.currentTimeMillis()
        prefs(ctx).edit().putLong(key, t).apply()
    }

    private fun partTime(ctx: Context, part: SyncParts.Part): Long {
        val p = prefs(ctx)
        return part.keys.maxOf { p.getLong(it, 0L) }
    }

    /** What this device has for each group, and when it last changed. */
    fun state(ctx: Context): JSONObject {
        val s = Settings(ctx)
        val parts = JSONObject()
        for (part in SyncParts.ALL) {
            val values = JSONObject()
            for (k in part.keys) s.typedValue(k)?.let { values.put(k, it) }
            parts.put(part.key, JSONObject().put("time", partTime(ctx, part)).put("values", values))
        }
        val photo = if (Backup.photoFile(ctx).exists()) Backup.photoHash(ctx) else ""
        return JSONObject().put("parts", parts).put("photoHash", photo).put("clock", System.currentTimeMillis())
    }

    /** The wallpaper photo, for copying to another device. */
    fun photo(ctx: Context): JSONObject =
        JSONObject().put("photo", Backup.photoBase64(ctx) ?: "").put("photoHash", Backup.photoHash(ctx))

    /**
     * Takes groups from another device. Each group is only used if it changed there more
     * recently than here (or "force" is set, when a parent copies one device to the others).
     * Call on the main thread. Returns how many groups changed.
     */
    fun apply(ctx: Context, req: JSONObject): Int {
        val s = Settings(ctx)
        val parts = req.optJSONObject("parts") ?: return 0
        val force = req.optBoolean("force")
        val photo = req.optString("photo")
        if (photo.isNotEmpty()) {
            try {
                Backup.savePhoto(ctx, Base64.decode(photo, Base64.DEFAULT))
            } catch (e: Exception) {
            }
        }
        var n = 0
        val p = prefs(ctx).edit()
        for (key in parts.keys()) {
            val part = SyncParts.get(key) ?: continue
            val o = parts.optJSONObject(key) ?: continue
            val time = o.optLong("time")
            if (!force && time <= partTime(ctx, part)) continue
            val values = o.optJSONObject("values") ?: JSONObject()
            val writes = HashMap<String, JSONObject?>()
            for (k in part.keys) {
                val want = values.optJSONObject(k)
                if (want?.toString() != s.typedValue(k)?.toString()) writes[k] = want
                p.putLong(k, time)
            }
            synchronized(incoming) { for (k in writes.keys) incoming[k] = time }
            s.putTypedValues(writes)
            n++
        }
        p.apply()
        return n
    }
}
