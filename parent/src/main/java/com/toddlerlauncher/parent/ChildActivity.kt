package com.toddlerlauncher.parent

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

/** Everything a parent can change on one child device, the same as its parent area. */
class ChildActivity : Activity() {

    private lateinit var rows: Rows
    private lateinit var child: Child
    private var st: JSONObject? = null
    private var problem = ""
    private var busy = false
    private val handler = Handler(Looper.getMainLooper())
    private val keepAlive = object : Runnable {
        override fun run() {
            load(quiet = true)
            handler.postDelayed(this, 45_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = Store.get(this, intent.getStringExtra("id") ?: "")
        if (c == null) {
            finish()
            return
        }
        child = c
        rows = Rows(this, Ui.page(this))
        build()
    }

    override fun onResume() {
        super.onResume()
        Finder.start(this)
        handler.post(keepAlive)
    }

    override fun onPause() {
        handler.removeCallbacks(keepAlive)
        // Tell the toddler device we've gone, so its "parent connected" icon goes
        val c = child
        Thread { try { Net.call(applicationContext, c, "/api/bye") } catch (e: Exception) {} }.start()
        super.onPause()
    }

    /** Runs a request in the background, then reloads the screen. */
    private fun act(path: String, body: JSONObject = JSONObject(), done: String = "Done", reload: Boolean = true) {
        Thread {
            val msg = try {
                val r = Net.call(this, child, path, body)
                if (path in SYNC_PATHS && Sync.isSynced(this, child.id)) Sync.soon(applicationContext)
                r.optString("message", done)
            } catch (e: LinkError) {
                e.message ?: "Something went wrong"
            } catch (e: Exception) {
                "Something went wrong: ${e.message}"
            }
            runOnUiThread {
                if (!isFinishing) {
                    Ui.toast(this, msg)
                    if (reload) handler.postDelayed({ load() }, 400)
                }
            }
        }.start()
    }

    private fun load(quiet: Boolean = false) {
        if (busy) return
        busy = true
        if (!quiet && st == null) build()
        Thread {
            var s: JSONObject? = null
            var p = ""
            try {
                s = Net.call(this, child, "/api/state")
            } catch (e: LinkError) {
                p = e.message ?: ""
            } catch (e: Exception) {
                p = "Something went wrong: ${e.message}"
            }
            runOnUiThread {
                busy = false
                if (isFinishing) return@runOnUiThread
                problem = p
                if (s != null) {
                    if (st == null) afterConnect()
                    // Only redraw when something changed, so the screen doesn't jump while you use it
                    val changed = st?.toString() != s.toString()
                    st = s
                    val n = s.optString("name")
                    if (n.isNotEmpty() && n != child.name) {
                        child.name = n
                        Store.save(this, child)
                    }
                    if (changed || !quiet) build()
                } else if (!quiet || st == null) build()
            }
        }.start()
    }

    /** null = the menu; otherwise the key of the section on screen (same as the launcher's parent area). */
    private var section: String? = null

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (section != null) {
            section = null
            build()
            (rows.col.parent as? android.widget.ScrollView)?.let { sv -> sv.post { sv.scrollTo(0, 0) } }
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun open(key: String) {
        section = key
        build()
        (rows.col.parent as? android.widget.ScrollView)?.let { sv -> sv.post { sv.scrollTo(0, 0) } }
    }

    private fun build() {
        // Keep the scroll position when the screen is refreshed
        val scroll = rows.col.parent as? android.widget.ScrollView
        val y = scroll?.scrollY ?: 0
        scroll?.post { scroll.scrollTo(0, y) }
        rows.clear()
        val s = st
        if (s == null) {
            rows.title(child.name)
            if (problem.isEmpty()) rows.note("Connecting...")
            else {
                rows.note(problem, Ui.RED, 16f)
                rows.button("Try again") { load() }
            }
            footer()
            return
        }
        val key = section
        if (key == null) buildMenu(s) else {
            val def = com.toddlerlauncher.Sections.get(key)
            rows.title(def?.title ?: key)
            rows.button("Back") { section = null; build() }
            if (problem.isNotEmpty()) rows.note(problem, Ui.RED)
            when (key) {
                "checks" -> buildChecks(s)
                "apps" -> buildApps(s)
                "recommended" -> rows.note("Install, update and open recommended apps from the parent area on the toddler device itself: Android only lets an app install other apps with someone tapping on that device.")
                "time" -> buildTime(s)
                "report" -> buildReport(s)
                "look" -> buildLook(s)
                "code" -> buildCode(s)
                "protect" -> buildProtect(s)
                "volume" -> buildVolume(s)
                "connect" -> buildConnect(s)
                "remote" -> buildRemote(s)
                "updates" -> buildUpdates(s)
                "device" -> buildDevice(s)
            }
        }
    }

    private fun buildMenu(s: JSONObject) {
        rows.title(child.name, "${s.optString("device")} · version ${s.optString("version")}")
        if (problem.isNotEmpty()) rows.note(problem, Ui.RED)
        connection(s)

        // Now: the quick things, before the sections
        rows.header("Now")
        nowStatus(s)
        rows.buttons(
            "+15 minutes" to { act("/api/bonus", JSONObject().put("min", 15), "15 minutes added") },
            "+30 minutes" to { act("/api/bonus", JSONObject().put("min", 30), "30 minutes added") },
        )
        if (s.optBoolean("lockedNow")) rows.button("End break time") { act("/api/lock", JSONObject().put("on", false), "Break time is over") }
        else rows.button("Break time now") { act("/api/lock", JSONObject().put("on", true), "Break time") }
        rows.button("Refresh") { load() }

        rows.header("Parent area")
        val secs = s.optJSONArray("sections")
        if (secs != null) {
            for (i in 0 until secs.length()) {
                val o = secs.getJSONObject(i)
                val def = com.toddlerlauncher.Sections.get(o.optString("key")) ?: continue
                rows.menuItem(def.title, o.optString("subtitle"), o.optBoolean("warn"), def.icon, def.colour) { open(def.key) }
            }
        } else {
            rows.note("Update Toddler Launcher on the toddler device to see its parent area here.", Ui.ORANGE)
        }
        footer()
    }

    private fun nowStatus(s: JSONObject) {
        val allowance = s.optString("allowance")
        rows.big("Today: ${s.optString("usedToday")}" + if (allowance != "No limit") " of $allowance" else "")
        if (s.optInt("bonus") > 0) rows.note("Including ${s.optInt("bonus")} extra minutes today.")
        if (s.optString("block").isNotEmpty()) rows.note("Toddler screen: ${s.optString("block")}", Ui.ORANGE)
        if (s.optBoolean("paused")) rows.note(s.optString("pausedText"), Ui.ORANGE)
        if (!s.optBoolean("guardEnabled", true)) rows.note("Toddler Guard is off in Android, so limits and blocking are not working.", Ui.RED)
    }

    /** The settings of one section, under the same headings as on the device. [extra] adds things after a heading's settings. */
    private fun schemaSection(s: JSONObject, key: String, extra: (String) -> Unit = {}) {
        val settings = s.optJSONArray("settings") ?: JSONArray()
        val items = (0 until settings.length()).map { settings.getJSONObject(it) }.filter { it.optString("section") == key }
        val hoursOn = items.firstOrNull { it.optString("key") == "hoursOn" }?.optString("value") == "true"
        var header: String? = null
        for (item in items) {
            val h = item.optString("header")
            if (h != header) {
                if (header != null) extra(header)
                header = h
                rows.header(h)
                extra("before:$h")
            }
            if (h == "Allowed hours" && item.optString("key") != "hoursOn" && !hoursOn) continue
            settingRow(item)
        }
        if (header != null) extra(header)
    }

    private fun buildChecks(s: JSONObject) {
        val checks = s.optJSONArray("checks") ?: JSONArray()
        for (i in 0 until checks.length()) {
            val c = checks.getJSONObject(i)
            rows.check(c.optString("title"), c.optBoolean("done"))
        }
        rows.note("To fix a cross, open Protection and lock-down checks in the parent area on the toddler device: these are Android settings that only someone at that device can change.")
    }

    private fun buildApps(s: JSONObject) {
        val apps = s.optJSONArray("apps") ?: JSONArray()
        val limits = pairs(s.optJSONArray("appLimitOptions"))
        rows.header("Allowed apps")
        rows.note("Switch on the apps your child can use.")
        for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            val pkg = a.optString("pkg")
            rows.switchRow(a.optString("label"), a.optBoolean("allowed")) { on ->
                act("/api/app", JSONObject().put("pkg", pkg).put("allowed", on), if (on) "Allowed" else "Removed")
            }
        }
        rows.header("Daily time limit for each app")
        var any = false
        for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            if (!a.optBoolean("allowed")) continue
            any = true
            val pkg = a.optString("pkg")
            rows.choiceRow("${a.optString("label")} (today: ${a.optString("today")})", limits, a.optInt("limit").toString()) {
                act("/api/app", JSONObject().put("pkg", pkg).put("limit", it.toInt()), "Saved", reload = false)
            }
        }
        if (!any) rows.note("No apps allowed yet.")
        rows.header("Always allowed")
        rows.note("These keep working when the day's time is used up, outside the allowed hours and at break time, " +
            "and their time doesn't count towards the daily limit. Their own limit above still applies.")
        for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            if (!a.optBoolean("allowed")) continue
            val pkg = a.optString("pkg")
            rows.switchRow(a.optString("label"), a.optBoolean("exempt")) { on ->
                act("/api/app", JSONObject().put("pkg", pkg).put("exempt", on), if (on) "Always allowed" else "Follows the rules again")
            }
        }
    }

    private fun buildTime(s: JSONObject) {
        if (!s.optBoolean("guardEnabled", true)) rows.note("Toddler Guard is off in Android, so screen time can't be counted or limited. Switch it on from Protection on the device.", Ui.RED)
        schemaSection(s, "time") { h ->
            when (h) {
                "before:Daily limit" -> rows.note("Counts time spent inside the apps, not on the toddler home screen.")
                "Daily limit" -> {
                    nowStatus(s)
                    rows.buttons(
                        "Give 15 more minutes today" to { act("/api/bonus", JSONObject().put("min", 15), "15 minutes added") },
                        "+30 minutes" to { act("/api/bonus", JSONObject().put("min", 30), "30 minutes added") },
                    )
                    rows.note("Extra time is added to the daily limit and to each app's limit, for today only.")
                    rows.header("Break time")
                    if (s.optBoolean("lockedNow")) rows.button("End break time") { act("/api/lock", JSONObject().put("on", false), "Break time is over") }
                    else rows.button("Break time now") { act("/api/lock", JSONObject().put("on", true), "Break time") }
                    rows.note("Locks the toddler screen and every app until you end it.")
                }
                "before:Allowed hours" -> rows.note("Outside these times the toddler screen shows \"Sleep time\" and no apps open.")
            }
        }
    }

    private fun buildReport(s: JSONObject) {
        val days = s.optJSONArray("reportDays") ?: JSONArray()
        val dayNames = (0 until days.length()).map { days.optString(it) }.map { if (it == "Yesterday") "Yest." else it }
        val report = s.optJSONArray("report") ?: JSONArray()
        val table = mutableListOf(com.toddlerlauncher.ReportTable.Row(listOf("App") + dayNames + "7-day avg", bold = true))
        for (i in 0 until report.length()) {
            val r = report.getJSONObject(i)
            val d = r.optJSONArray("days") ?: JSONArray()
            val total = r.optBoolean("total")
            table += com.toddlerlauncher.ReportTable.Row(listOf(r.optString("label")) + dayNames.indices.map { d.optString(it) } + r.optString("avg"),
                bold = total, shaded = total)
        }
        rows.col.addView(com.toddlerlauncher.ReportTable.build(this, table), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, Ui.dp(this@ChildActivity, 8), 0, Ui.dp(this@ChildActivity, 8))
        })
        rows.note("Time in apps in toddler mode. The average is the last 7 days divided by 7.")
    }

    private fun buildLook(s: JSONObject) {
        schemaSection(s, "look") { h ->
            if (h == "before:Child's name") {
                rows.button(if (s.optString("childName").isBlank()) "Set your child's name" else "Name: ${s.optString("childName")}") {
                    askText("Child's name", "Shown at the top of the toddler screen in colourful letters. Leave it empty to hide it.", s.optString("childName")) {
                        act("/api/name", JSONObject().put("name", it), "Name saved")
                    }
                }
            }
            if (h == "Wallpaper") rows.note("To use a photo, choose it on the toddler device (Look and layout > Choose a photo).")
        }
    }

    private fun buildCode(s: JSONObject) {
        rows.header("Code")
        if (s.optBoolean("defaultPin")) rows.note("Still using the default PIN 0000.", Ui.RED)
        rows.note("Opens the parent area with: " + (if (s.optString("lockType") == "pattern") "pattern" else "PIN") +
            ". The pattern and recovery word are set on the device.")
        rows.button("Change PIN") { askPin() }
        schemaSection(s, "code")
    }

    private fun buildProtect(s: JSONObject) {
        rows.header("Lock-down checks")
        buildChecks(s)
        schemaSection(s, "protect") { h ->
            if (h == "Toddler Guard") {
                if (s.has("guardStatus")) rows.note("Status: " + s.optString("guardStatus"))
                if (s.optBoolean("paused")) {
                    rows.note(s.optString("pausedText"), Ui.ORANGE)
                    rows.button("Switch protection back on") { act("/api/pause", JSONObject().put("min", 0), "Protection on") }
                } else rows.buttons(
                    "Pause 15 min" to { act("/api/pause", JSONObject().put("min", 15), "Paused") },
                    "Pause 1 hour" to { act("/api/pause", JSONObject().put("min", 60), "Paused") },
                )
            }
        }
    }

    private fun buildVolume(s: JSONObject) {
        rows.header("Volume now: ${s.optInt("volume")}%")
        rows.note("Music, videos and games on the toddler device.")
        rows.buttons(
            "Louder" to { act("/api/volume", JSONObject().put("step", 10)) },
            "Quieter" to { act("/api/volume", JSONObject().put("step", -10)) },
        )
        rows.button("Mute") { act("/api/volume", JSONObject().put("percent", 0)) }
        val choices = pairs(s.optJSONArray("volumeChoices"))
        if (choices.isNotEmpty()) rows.choiceRow("Set the volume to", choices, s.optString("volumeChoice")) {
            act("/api/volume", JSONObject().put("percent", it.toInt()))
        }
        schemaSection(s, "volume") { h ->
            if (h == "Highest volume") rows.note("If the volume is turned up past this, it's turned straight back down. Needs Toddler Guard.")
        }
    }

    private fun buildConnect(s: JSONObject) {
        fun onOff(b: Boolean, on: String = "on", off: String = "off") = if (b) on else off
        rows.header("Wi-Fi: " + onOff(s.optBoolean("wifiOn")))
        rows.header("Mobile data: " + onOff(s.optBoolean("mobileData"), "in use", "not in use"))
        rows.header("Bluetooth: " + onOff(s.optBoolean("bluetoothOn")))
        rows.header("Aeroplane mode: " + onOff(s.optBoolean("airplaneOn")))
        rows.note("Android doesn't let apps switch these, so they can only be changed on the device.")
        rows.header("Wi-Fi networks")
        if (!s.optBoolean("wifiSupported")) {
            rows.note("Adding networks needs Android 10 or newer on the toddler device.")
        } else {
            rows.note("Add a network and the toddler device joins it by itself whenever it's in range.")
            rows.button("Add a Wi-Fi network") { askWifi() }
            val nets = s.optJSONArray("wifiNetworks") ?: JSONArray()
            for (i in 0 until nets.length()) {
                val n = nets.optString(i)
                rows.item(n, "Tap to remove") {
                    AlertDialog.Builder(this).setTitle("Remove \"$n\"?")
                        .setPositiveButton("Remove") { _, _ -> act("/api/wifi/remove", JSONObject().put("ssid", n)) }
                        .setNegativeButton("Cancel", null).show()
                }
            }
        }
    }

    private fun buildRemote(s: JSONObject) {
        connection(s)
        waysToConnect()

        rows.header("Web page")
        rows.note("Anyone on the same Wi-Fi as the toddler device can open this in a browser and log in with the parent PIN.")
        val addrs = s.optJSONArray("addresses") ?: JSONArray()
        if (addrs.length() == 0) rows.note("The toddler device isn't on a network right now.", Ui.ORANGE)
        for (i in 0 until addrs.length()) {
            val a = addrs.optString(i)
            val url = "http://$a:${com.toddlerlauncher.link.Link.PORT}"
            rows.note(url, size = 20f).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextIsSelectable(true) }
            rows.buttons(
                "QR code" to { showQr(url) },
                "Open" to { openUrl(url) },
                "Share" to { share(url) },
            )
        }

        rows.header("Paired phones")
        val names = s.optJSONArray("pairedNames") ?: JSONArray()
        for (i in 0 until names.length()) rows.note(names.optString(i), size = 16f)
        rows.note("Remove other phones from Parent area > Remote access on the device.")
        rows.header("This phone")
        rows.button("Unpair this phone") { unpair() }
    }

    /** The addresses (Wi-Fi networks) and private Wi-Fi saved for this device: all tried in turn. */
    private fun waysToConnect() {
        rows.header("Ways to connect")
        rows.note("This app tries each of these until one answers, so one saved device works on all your Wi-Fi networks.")
        val time = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.UK)
        for (r in synchronized(child.routes) { child.routes.toList() }.sortedByDescending { it.lastOk }) {
            val last = if (r.lastOk > 0) "last worked ${time.format(java.util.Date(r.lastOk))}" else "not used yet"
            rows.item(r.label, "${r.host}:${r.port}  ·  $last. Tap to rename or remove") { editRoute(r) }
        }
        if (child.ssid.isNotEmpty()) {
            rows.item("Private Wi-Fi \"${child.ssid}\"", "Its own Wi-Fi from \"Connect directly\". Tap to remove") {
                AlertDialog.Builder(this).setTitle("Remove the private Wi-Fi?")
                    .setMessage("You can add it again by scanning its \"Connect directly\" QR code.")
                    .setPositiveButton("Remove") { _, _ ->
                        child.ssid = ""; child.pass = ""; child.sec = ""
                        Store.save(this, child)
                        build()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        rows.button("Add another way to connect") { startActivity(android.content.Intent(this, AddActivity::class.java)) }
        rows.note("On another Wi-Fi, scan the QR code from the toddler device's Remote access: it's added here, with no PIN needed.")
    }

    private fun editRoute(r: Route) {
        val field = EditText(this).apply {
            setText(r.label)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        AlertDialog.Builder(this).setTitle("${r.host}:${r.port}")
            .setMessage("Give it a name, for example Home or Grandma's.")
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ ->
                r.label = field.text.toString().trim().ifEmpty { Route.defaultLabel(r.host) }
                Store.save(this, child)
                build()
            }
            .setNeutralButton("Remove") { _, _ ->
                synchronized(child.routes) { child.routes.remove(r) }
                Store.save(this, child)
                build()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showQr(url: String) {
        val size = minOf(resources.displayMetrics.widthPixels - Ui.dp(this, 48), Ui.dp(this, 420))
        val bmp = com.toddlerlauncher.Qr.bitmap("$url/?id=${child.id}", size) ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(this@ChildActivity, 16), Ui.dp(this@ChildActivity, 16), Ui.dp(this@ChildActivity, 16), 0)
            addView(android.widget.ImageView(this@ChildActivity).apply { setImageBitmap(bmp); contentDescription = "QR code for $url" },
                LinearLayout.LayoutParams(size, size))
            addView(android.widget.TextView(this@ChildActivity).apply {
                text = url
                textSize = 18f
                gravity = android.view.Gravity.CENTER
                setPadding(0, Ui.dp(this@ChildActivity, 8), 0, 0)
            })
        }
        AlertDialog.Builder(this).setTitle("Scan with a phone's camera").setView(box).setPositiveButton("Close", null).show()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (e: Exception) {
            Ui.toast(this, "No web browser found")
        }
    }

    private fun share(url: String) {
        val text = "Toddler Launcher remote page for ${child.name}: $url (open it on the same Wi-Fi, then enter the parent PIN)"
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_TEXT, text)
        try {
            startActivity(android.content.Intent.createChooser(send, "Share the address"))
        } catch (e: Exception) {
            Ui.toast(this, "Nothing to share with")
        }
    }

    private fun buildUpdates(s: JSONObject) {
        rows.header("App updates")
        rows.note("The toddler device has version ${s.optString("version")}.", size = 16f)
        val v = s.optString("latestVersion")
        if (v.isNotEmpty()) rows.note("Version $v is ready. Install it from Updates and backup on the device (Android asks someone there to confirm).", Ui.RED)
        else rows.note("It's up to date (as of its last check).")
        rows.button("Updates for this app (Toddler Parent)") { Updater.showDialog(this) }
        rows.header("Automatic backup on the device")
        rows.note(s.optString("autoBackup", "Update Toddler Launcher on the device to see this."))
        rows.note("Choosing where it backs up (for example Google Drive) is done on the device itself.")

        rows.header("Copies on this phone")
        val mine = Backups.forDevice(this, child.id)
        rows.note(
            "This phone keeps a copy of ${child.name}'s settings each time it connects (when something changed), " +
                "including the wallpaper photo. " +
                (if (mine.isEmpty()) "No copies yet." else "Newest copy: ${Backups.stamp(mine.first().savedAt)} (${mine.size} kept).")
        )
        rows.button(if (backingUp) "Backing up..." else "Back up now") { if (!backingUp) backUp(quiet = false) }
        rows.button("Restore a saved copy to ${child.name}") { pickCopy() }
        rows.button("Save a copy to a file (for example Google Drive)") { saveToFile() }
        rows.button("Restore from a file") { openFile() }
        rows.note("After a reset: set up Toddler Launcher, turn on remote access, pair this phone again, then use \"Restore a saved copy\". Copies from your other devices are listed too, so you can copy one device's settings to another.")

        rows.header("Keep devices the same")
        rows.note(
            if (Sync.isSynced(this, child.id)) "On for ${child.name}. ${Sync.lastResult(this)}"
            else "Keep chosen settings (apps, limits, screen time, parent code...) the same on several devices."
        )
        rows.button("Sync settings with other devices") { startActivity(Intent(this, SyncActivity::class.java)) }
    }

    // ---------- Backups ----------

    private var backingUp = false
    private var backedUp = false

    /** Just connected: keep a copy of the settings, and sync with the other devices. */
    private fun afterConnect() {
        if (!backedUp) {
            backedUp = true
            backUp(quiet = true)
        }
        if (Sync.isSynced(this, child.id)) Sync.soon(applicationContext, 500)
    }

    private fun backUp(quiet: Boolean) {
        backingUp = true
        if (!quiet) build()
        Thread {
            val msg = try {
                if (Backups.fetch(this, child)) "Copy saved on this phone" else "Nothing changed since the last copy"
            } catch (e: LinkError) {
                e.message ?: "Something went wrong"
            } catch (e: Exception) {
                "Something went wrong: ${e.message}"
            }
            runOnUiThread {
                backingUp = false
                if (isFinishing) return@runOnUiThread
                if (!quiet) Ui.toast(this, msg)
                if (section == "updates") build()
            }
        }.start()
    }

    private fun pickCopy() {
        val copies = Backups.list(this)
        if (copies.isEmpty()) {
            Ui.toast(this, "No copies saved on this phone yet")
            return
        }
        AlertDialog.Builder(this).setTitle("Restore which copy?")
            .setItems(copies.map { it.label() }.toTypedArray()) { _, i ->
                val c = copies[i]
                try {
                    confirmRestore(c.read(), c.label())
                } catch (e: Exception) {
                    Ui.toast(this, "That copy couldn't be read")
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmRestore(backup: org.json.JSONObject, what: String) {
        AlertDialog.Builder(this).setTitle("Restore to ${child.name}?")
            .setMessage("${child.name}'s settings will be replaced with $what: allowed apps, limits, look, wallpaper and parent code. Usage history and paired phones stay as they are.")
            .setPositiveButton("Restore") { _, _ -> act("/api/restore", JSONObject().put("backup", backup), "Settings restored") }
            .setNegativeButton("Cancel", null).show()
    }

    private fun saveToFile() {
        val name = "toddler-launcher-" + child.name.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').lowercase() + ".json"
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json").putExtra(Intent.EXTRA_TITLE, name)
        try {
            startActivityForResult(i, REQ_SAVE)
        } catch (e: Exception) {
            Ui.toast(this, "No app found to save files")
        }
    }

    private fun openFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try {
            startActivityForResult(i, REQ_OPEN)
        } catch (e: Exception) {
            Ui.toast(this, "No app found to open files")
        }
    }

    @Deprecated("Framework callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_SAVE -> Thread {
                // A fresh copy if the device can be reached, otherwise the newest one kept here
                val msg = try {
                    try {
                        Backups.fetch(this, child)
                    } catch (e: Exception) {
                    }
                    val copy = Backups.forDevice(this, child.id).firstOrNull()
                    if (copy == null) "No copy of ${child.name}'s settings yet" else {
                        contentResolver.openOutputStream(uri, "wt")!!.use { it.write(copy.file.readBytes()) }
                        "Saved"
                    }
                } catch (e: Exception) {
                    "Couldn't save: ${e.message}"
                }
                runOnUiThread { Ui.toast(this, msg) }
            }.start()
            REQ_OPEN -> {
                try {
                    val o = JSONObject(contentResolver.openInputStream(uri)!!.use { it.bufferedReader().readText() })
                    if (!Backups.isBackup(o)) Ui.toast(this, "That isn't a Toddler Launcher backup")
                    else confirmRestore(o, "the backup from ${o.optString("device", "the file")}" +
                        (if (o.has("savedAt")) " (${Backups.stamp(o.optLong("savedAt"))})" else ""))
                } catch (e: Exception) {
                    Ui.toast(this, "That isn't a Toddler Launcher backup")
                }
            }
        }
    }

    private fun buildDevice(s: JSONObject) {
        rows.header("About")
        rows.note("${s.optString("device")}, Android ${s.optString("android")}", size = 16f)
        if (s.has("battery")) rows.note("Battery ${s.optInt("battery")}%" + if (s.optBoolean("charging")) " (charging)" else "")
        rows.note(if (s.optBoolean("defaultHome", true)) "Toddler Launcher is the home app." else "Toddler Launcher is NOT the home app.",
            if (s.optBoolean("defaultHome", true)) Ui.GREY else Ui.RED)
        rows.note("Using your normal home screen for a while, changing the home app and uninstalling are done on the device.")
    }

    /** How the two are connected, and other details that help when something isn't working. */
    private fun connection(s: JSONObject) {
        rows.header("Connection")
        val c = Net.lastConn[child.id]
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.UK)
        if (c != null) {
            val how = when (c.via) {
                "direct" -> "Directly, over its private Wi-Fi \"${Direct.ssid}\""
                "found" -> "Same Wi-Fi (found automatically)"
                else -> "Same Wi-Fi (last address that worked)"
            }
            rows.note(how, Ui.GREEN, 16f)
            rows.note("Address ${c.host}:${c.port}  ·  answered in ${c.ms} ms  ·  updated ${time.format(java.util.Date(c.at))}")
        }
        rows.note("Locked with this phone's own key (AES-256). Check code ${com.toddlerlauncher.link.Link.checkCode(child.key)}")
        val phone = Net.myAddresses()
        if (phone.isNotEmpty()) rows.note("This phone: " + phone.joinToString(", "))
        val bits = mutableListOf<String>()
        bits.add("Android ${s.optString("android", "?")}")
        if (s.has("battery")) bits.add("battery ${s.optInt("battery")}%" + if (s.optBoolean("charging")) " (charging)" else "")
        val addrs = s.optJSONArray("addresses")
        if (addrs != null && addrs.length() > 0) bits.add("addresses " + (0 until addrs.length()).joinToString(", ") { addrs.optString(it) })
        if (s.optBoolean("direct")) bits.add("private Wi-Fi on (\"${s.optString("directSsid")}\")")
        bits.add("${s.optInt("pairedPhones")} paired phone" + if (s.optInt("pairedPhones") == 1) "" else "s")
        if (s.has("defaultHome")) bits.add(if (s.optBoolean("defaultHome")) "is the home app" else "NOT the home app")
        bits.add(if (s.optBoolean("guardEnabled")) "Toddler Guard on" else "Toddler Guard OFF")
        rows.note("Toddler device: " + bits.joinToString("  ·  "))
        if (s.has("guardStatus")) rows.note("Toddler Guard: " + s.optString("guardStatus"),
            if (s.optString("guardStatus").startsWith("Working")) Ui.GREY else Ui.ORANGE)
        val skew = (s.optLong("clock") - System.currentTimeMillis()) / 1000
        if (s.has("clock") && kotlin.math.abs(skew) > 60) {
            rows.note("The two clocks are ${kotlin.math.abs(skew) / 60} minutes apart. Over 10 minutes and they can't talk, so check the time on both.", Ui.ORANGE)
        }
    }

    private fun footer() {
        rows.header("This phone")
        rows.button("Unpair this phone") { unpair() }
    }

    private fun unpair() {
        AlertDialog.Builder(this).setTitle("Unpair from ${child.name}?")
            .setMessage("You'll need the parent PIN to pair again.")
            .setPositiveButton("Unpair") { _, _ ->
                Thread {
                    try { Net.call(this, child, "/api/unpair") } catch (e: Exception) {}
                    Store.remove(this, child.id)
                    runOnUiThread { finish() }
                }.start()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pairs(arr: JSONArray?): List<Pair<String, String>> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { val p = arr.getJSONArray(it); p.optString(0) to p.optString(1) }
    }

    private fun settingRow(item: JSONObject) {
        val key = item.optString("key")
        val label = item.optString("label")
        val value = item.optString("value")
        val type = item.optString("type")
        fun set(v: Any) = act("/api/set", JSONObject().put("key", key).put("value", v), "Saved", reload = key == "hoursOn" || type == "time")
        when (item.optString("type")) {
            "bool" -> rows.switchRow(label, value == "true") { set(it) }
            "time" -> {
                val m = value.toIntOrNull() ?: 0
                rows.button("$label: %02d:%02d".format(m / 60, m % 60)) {
                    TimePickerDialog(this, { _, h, mm -> set((h * 60 + mm).toString()) }, m / 60, m % 60, true).show()
                }
            }
            else -> {
                val opts = pairs(item.optJSONArray("options"))
                if (opts.isNotEmpty()) rows.choiceRow(label, opts, value) { set(it) }
            }
        }
    }

    private fun askText(title: String, message: String, current: String, onSave: (String) -> Unit) {
        val field = EditText(this).apply {
            setText(current)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setView(padded(field))
            .setPositiveButton("Save") { _, _ -> onSave(field.text.toString().trim()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askWifi() {
        val ssid = EditText(this).apply { hint = "Network name" }
        val pass = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ssid)
            addView(pass)
        }
        AlertDialog.Builder(this).setTitle("Add a Wi-Fi network")
            .setView(padded(box))
            .setPositiveButton("Add") { _, _ ->
                act("/api/wifi/add", JSONObject().put("ssid", ssid.text.toString().trim()).put("password", pass.text.toString()))
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun askPin() {
        fun pinField(h: String) = EditText(this).apply {
            hint = h
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val cur = pinField("Current PIN")
        val new = pinField("New PIN (4 to 8 digits)")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(cur)
            addView(new)
        }
        AlertDialog.Builder(this).setTitle("Change the parent PIN")
            .setMessage("This phone stays paired.")
            .setView(padded(box))
            .setPositiveButton("Change") { _, _ ->
                act("/api/pin", JSONObject().put("current", cur.text.toString()).put("new", new.text.toString()), "PIN changed")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun padded(v: android.view.View) = android.widget.FrameLayout(this).apply {
        setPadding(Ui.dp(this@ChildActivity, 24), 0, Ui.dp(this@ChildActivity, 24), 0)
        addView(v)
    }

    companion object {
        private const val REQ_SAVE = 51
        private const val REQ_OPEN = 52

        /** Requests that change settings, after which synced devices are brought into line. */
        private val SYNC_PATHS = setOf("/api/set", "/api/app", "/api/pin", "/api/name", "/api/restore")
    }
}
