package com.toddlerlauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A backup of this device's settings: everything a parent set up (allowed apps, limits, look,
 * the PIN or pattern as scrambled codes) and the wallpaper photo. The usage history and the
 * parent phones paired with it aren't included. The same file is used by "Save settings to a
 * file", automatic backup and the Toddler Parent app.
 */
object Backup {

    const val APP = "toddler-launcher"
    private const val FORMAT = 2
    private const val PHOTO_MAX_SIDE = 1920

    fun build(ctx: Context, withPhoto: Boolean = true): JSONObject {
        val s = Settings(ctx)
        val o = JSONObject()
            .put("app", APP)
            .put("format", FORMAT)
            .put("savedAt", System.currentTimeMillis())
            .put("version", Updater.installedVersion(ctx))
            .put("deviceId", s.deviceId)
            .put("device", s.childName.ifBlank { Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL })
            .put("settings", s.settingsJson())
        if (withPhoto) photoBase64(ctx)?.let { o.put("wallpaperPhoto", it) }
        return o
    }

    fun text(ctx: Context): String = build(ctx).toString(1)

    /** Checks it's one of our backups (older ones only had settings). */
    fun isBackup(o: JSONObject) = o.optString("app") == APP && o.optJSONObject("settings") != null

    /** Puts a backup back. Returns an error message, or null when it worked. */
    fun restore(ctx: Context, text: String): String? {
        val o = try {
            JSONObject(text)
        } catch (e: Exception) {
            return "That isn't a Toddler Launcher backup"
        }
        return restore(ctx, o)
    }

    fun restore(ctx: Context, o: JSONObject): String? {
        if (!isBackup(o)) return "That isn't a Toddler Launcher backup"
        val s = Settings(ctx)
        val photo = o.optString("wallpaperPhoto")
        if (photo.isNotEmpty()) {
            try {
                savePhoto(ctx, Base64.decode(photo, Base64.DEFAULT))
            } catch (e: Exception) {
                return "The wallpaper photo in that backup couldn't be read"
            }
        }
        s.importSettings(o.getJSONObject("settings"))
        if (photo.isNotEmpty()) s.wallpaperAt = System.currentTimeMillis()
        return null
    }

    fun photoFile(ctx: Context) = File(ctx.filesDir, MainActivity.WALLPAPER_FILE)

    /** The wallpaper photo, made smaller if it's big, as text for the backup file. */
    fun photoBase64(ctx: Context): String? {
        val bytes = photoBytes(ctx) ?: return null
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun photoBytes(ctx: Context): ByteArray? {
        val f = photoFile(ctx)
        if (!f.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            if (f.length() < 1_500_000 && maxOf(bounds.outWidth, bounds.outHeight) <= PHOTO_MAX_SIDE) return f.readBytes()
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_MAX_SIDE) sample *= 2
            val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
            out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    /** Saves a wallpaper photo (from a backup or another device) for the toddler screen. */
    fun savePhoto(ctx: Context, bytes: ByteArray) {
        val tmp = File(ctx.filesDir, MainActivity.WALLPAPER_FILE + ".new")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(photoFile(ctx))) {
            photoFile(ctx).writeBytes(bytes)
            tmp.delete()
        }
    }

    /**
     * A short fingerprint of the photo as it would be sent (after making it smaller), so syncing
     * only sends it when the other device's differs. Remembered until the photo changes.
     */
    @Synchronized
    fun photoHash(ctx: Context): String {
        val f = photoFile(ctx)
        if (!f.exists()) return ""
        val stamp = f.lastModified().toString() + "/" + f.length()
        if (stamp == hashStamp) return hashValue
        val bytes = photoBytes(ctx) ?: return ""
        hashValue = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .take(12).joinToString("") { "%02x".format(it) }
        hashStamp = stamp
        return hashValue
    }

    private var hashStamp = ""
    private var hashValue = ""
}
