package com.toddlerlauncher.parent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.toddlerlauncher.SyncParts
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps chosen settings the same on several toddler devices, through this phone. For each group
 * of settings the device where it was changed most recently wins, and that group is copied to
 * the others. This phone keeps the newest of each group too, so a device that is off or away gets
 * it the next time this app reaches it, even if the other device isn't around then.
 */
object Sync {

    private const val PREFS = "sync"
    private val running = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private val later = Runnable { appCtx?.let { c -> Thread { run(c) }.start() } }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The devices kept the same (their ids). */
    fun devices(ctx: Context): Set<String> =
        prefs(ctx).getString("devices", "")!!.split(',').filter { it.isNotBlank() }.toSet()

    fun setDevice(ctx: Context, id: String, on: Boolean) {
        val set = devices(ctx).toMutableSet()
        if (on) set.add(id) else set.remove(id)
        prefs(ctx).edit().putString("devices", set.joinToString(",")).apply()
    }

    fun isSynced(ctx: Context, id: String) = devices(ctx).size >= 2 && id in devices(ctx)

    /** The groups of settings kept the same. */
    fun parts(ctx: Context): Set<String> {
        val saved = prefs(ctx).getString("parts", null)
            ?: return SyncParts.ALL.filter { it.defaultOn }.map { it.key }.toSet()
        return saved.split(',').filter { it.isNotBlank() }.toSet()
    }

    fun setPart(ctx: Context, key: String, on: Boolean) {
        val set = parts(ctx).toMutableSet()
        if (on) set.add(key) else set.remove(key)
        prefs(ctx).edit().putString("parts", set.joinToString(",")).apply()
    }

    fun lastResult(ctx: Context): String {
        val p = prefs(ctx)
        val at = p.getLong("lastAt", 0L)
        if (at == 0L) return "Not synced yet."
        return "Last synced ${Backups.stamp(at)}: ${p.getString("last", "")}"
    }

    /** Sync in a few seconds (several changes close together make one sync). */
    fun soon(ctx: Context, delayMs: Long = 3_000L) {
        appCtx = ctx.applicationContext
        main.removeCallbacks(later)
        main.postDelayed(later, delayMs)
    }

    /**
     * Syncs the chosen devices it can reach. With [copyFrom] set, that device's chosen settings
     * are copied to all the others, whatever changed more recently. Call off the main thread.
     * Returns a line saying what happened.
     */
    fun run(ctx: Context, copyFrom: String? = null): String {
        val ids = devices(ctx)
        if (ids.size < 2) return "Choose at least two devices to keep the same."
        if (!running.compareAndSet(false, true)) return "Already syncing, try again in a moment."
        try {
            val children = Store.list(ctx).filter { it.id in ids }
            val states = LinkedHashMap<String, JSONObject>()
            val missed = mutableListOf<String>()
            for (c in children) {
                try {
                    states[c.id] = Net.call(ctx, c, "/api/sync/get")
                } catch (e: Exception) {
                    missed.add(c.name)
                }
            }
            if (copyFrom != null && copyFrom !in states) {
                return save(ctx, "couldn't reach ${children.firstOrNull { it.id == copyFrom }?.name ?: "that device"}, nothing copied.")
            }
            val parts = parts(ctx)
            val cache = cache(ctx)
            val now = System.currentTimeMillis()
            // The newest of each group: from the cache on this phone or a device
            val best = HashMap<String, Pair<JSONObject, String>>() // part -> (time + values, where from)
            for (part in SyncParts.ALL.filter { it.key in parts }) {
                if (copyFrom != null) {
                    val o = states[copyFrom]!!.optJSONObject("parts")?.optJSONObject(part.key) ?: continue
                    best[part.key] = JSONObject().put("time", now).put("values", o.optJSONObject("values") ?: JSONObject()) to copyFrom
                    continue
                }
                var top: Pair<JSONObject, String>? = cache.optJSONObject(part.key)?.let { it to "cache" }
                for ((id, st) in states) {
                    val o = st.optJSONObject("parts")?.optJSONObject(part.key) ?: continue
                    if (o.optLong("time") > (top?.first?.optLong("time") ?: 0L)) top = o to id
                }
                if (top != null && top.first.optLong("time") > 0L) best[part.key] = top
            }
            for ((k, v) in best) cache.put(k, JSONObject().put("time", v.first.optLong("time")).put("values", v.first.optJSONObject("values")))
            prefs(ctx).edit().putString("cache", cache.toString()).apply()

            // The wallpaper photo goes with "Look and layout"
            val look = best["look"]
            val wantPhoto = look != null && look.first.optJSONObject("values")?.optJSONObject("wallpaper")?.optString("v") == "photo"
            if (wantPhoto && look!!.second != "cache") {
                val from = look.second
                val hash = states[from]?.optString("photoHash") ?: ""
                if (hash.isNotEmpty() && hash != prefs(ctx).getString("photoHash", "")) {
                    try {
                        val r = Net.call(ctx, children.first { it.id == from }, "/api/sync/photo")
                        val photo = r.optString("photo")
                        if (photo.isNotEmpty()) {
                            photoFile(ctx).writeText(photo)
                            prefs(ctx).edit().putString("photoHash", r.optString("photoHash")).apply()
                        }
                    } catch (e: Exception) {
                    }
                }
            }
            val photoHash = prefs(ctx).getString("photoHash", "") ?: ""

            var updated = 0
            val failed = mutableListOf<String>()
            for ((id, st) in states) {
                val c = children.first { it.id == id }
                val send = JSONObject()
                for ((k, v) in best) {
                    if (copyFrom != null && id == copyFrom) continue
                    val theirs = st.optJSONObject("parts")?.optJSONObject(k)?.optLong("time") ?: 0L
                    if (copyFrom != null || theirs < v.first.optLong("time")) send.put(k, JSONObject().put("time", v.first.optLong("time")).put("values", v.first.optJSONObject("values")))
                }
                val needPhoto = wantPhoto && photoHash.isNotEmpty() && st.optString("photoHash") != photoHash && id != copyFrom && photoFile(ctx).exists()
                if (send.length() == 0 && !needPhoto) continue
                val body = JSONObject().put("parts", send).put("force", copyFrom != null)
                if (needPhoto) body.put("photo", photoFile(ctx).readText())
                try {
                    Net.call(ctx, c, "/api/sync/put", body)
                    updated++
                } catch (e: Exception) {
                    failed.add(c.name)
                }
            }
            val line = buildString {
                append(if (updated == 0) "already the same" else "updated $updated device" + if (updated > 1) "s" else "")
                if (missed.isNotEmpty()) append("; couldn't reach ${missed.joinToString(", ")} (it gets the changes next time)")
                if (failed.isNotEmpty()) append("; couldn't update ${failed.joinToString(", ")}")
                append(".")
            }
            return save(ctx, line)
        } finally {
            running.set(false)
        }
    }

    private fun save(ctx: Context, line: String): String {
        prefs(ctx).edit().putLong("lastAt", System.currentTimeMillis()).putString("last", line).apply()
        return line.replaceFirstChar { it.uppercase() }
    }

    private fun cache(ctx: Context): JSONObject = try {
        JSONObject(prefs(ctx).getString("cache", "{}")!!)
    } catch (e: Exception) {
        JSONObject()
    }

    private fun photoFile(ctx: Context) = File(ctx.filesDir, "sync-photo.txt")
}
