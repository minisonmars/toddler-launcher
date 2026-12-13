package com.toddlerlauncher

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/** The parent area. Every change is saved and applied straight away. */
class ParentActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var scroll: ScrollView
    private lateinit var col: LinearLayout

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }
        scroll = ScrollView(this).apply { addView(col) }
        setContentView(scroll.fitSystemBars())
    }

    override fun onResume() {
        super.onResume()
        settings.startParentMode()
        build()
        // Opening the parent area checks for a new version (at most every 6 hours otherwise)
        if (section.isEmpty()) {
            val before = settings.latestVersion
            Updater.checkInBackground(this, force = true) {
                if (!isFinishing && settings.latestVersion != before) build()
            }
        }
    }

    private val section get() = intent.getStringExtra(SECTION) ?: ""

    private fun open(section: String) {
        startActivity(Intent(this, ParentActivity::class.java).putExtra(SECTION, section))
    }

    private fun build() {
        val y = scroll.scrollY
        col.removeAllViews()
        val rows = Rows(this, col)
        when (section) {
            "apps" -> buildApps(rows)
            "time" -> buildTime(rows)
            "report" -> buildReport(rows)
            "look" -> buildLook(rows)
            "code" -> buildCode(rows)
            "protect", "checks" -> buildProtect(rows)
            "volume" -> buildVolume(rows)
            "connect" -> buildConnect(rows)
            "updates" -> buildUpdates(rows)
            "device" -> buildDevice(rows)
            "recommended" -> buildRecommended(rows)
            "remote" -> buildRemote(rows)
            else -> buildMenu(rows)
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun sectionTitle(rows: Rows, text: String) {
        rows.title(text)
        rows.button("Back") { finish() }
    }

    // ---------- The main menu ----------

    private fun buildMenu(rows: Rows) {
        rows.title("Parent area")
        rows.button("Back to the toddler screen") { closeParentArea() }

        for (d in Store.sections) {
            val line = ParentMenu.line(this, d.key)
            rows.menuItem(d.title, line.subtitle, warn = line.warn, icon = d.icon, colour = d.colour) {
                open(d.key)
            }
        }
    }

    private fun closeParentArea() {
        // Back to the toddler screen, closing every parent screen on the way
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    // ---------- Apps ----------

    private fun buildApps(rows: Rows) {
        sectionTitle(rows, "Apps")
        rows.button("Choose allowed apps (${settings.allowed.size} chosen)") {
            startActivity(Intent(this, AppPickerActivity::class.java))
        }
        rows.header("Daily time limit for each app")
        rows.note("Once an app's time is used up, it shows faded on the toddler screen until tomorrow.")
        val u = Usage(this)
        val list = Apps.allowed(this, settings)
        if (list.isEmpty()) rows.note("Choose some apps first.")
        for (app in list) {
            val used = Usage.format(u.seconds(LocalDate.now(), app.pkg))
            rows.choiceRow("${app.label} (today: $used)", Settings.APP_LIMITS, settings.appLimitMin(app.pkg).toString()) {
                settings.setAppLimit(app.pkg, it.toInt())
            }
        }
        rows.header("Always allowed")
        rows.note("These keep working when the day's time is used up, outside the allowed hours and at break time, " +
            "and their time doesn't count towards the daily limit. Their own limit above still applies.")
        for (app in list) {
            rows.switchRow(app.label, settings.isExempt(app.pkg)) { on -> settings.setExempt(app.pkg, on); on }
        }
    }

    // ---------- Screen time ----------

    private fun buildTime(rows: Rows) {
        sectionTitle(rows, "Screen time")
        val u = Usage(this)
        if (!Device.isGuardEnabled(this)) {
            rows.note("Toddler Guard is off in Android, so screen time can't be counted or limited. " +
                "Switch it on from Protection and lock-down checks.").setTextColor(Ui.RED)
        }
        rows.header("Daily limit")
        rows.note("Counts time spent inside the apps, not on the toddler home screen.")
        rows.choiceRow("Total time in apps per day", Settings.DAILY_LIMITS, settings.dailyLimitMin.toString()) {
            settings.dailyLimitMin = it.toInt()
            col.post { build() }
        }
        val used = u.countedSeconds(LocalDate.now(), settings)
        rows.note(
            "Used today: " + Usage.format(used) +
                (if (settings.dailyLimitMin > 0) ", allowed " + Usage.format(Rules.dailyAllowanceSec(settings)) else "") +
                (if (settings.bonusToday() > 0) " (including ${settings.bonusToday()} min extra)" else "")
        )
        rows.button("Give 15 more minutes today") {
            settings.addBonus(15)
            Ui.toast(this, "15 extra minutes added for today")
            build()
        }
        rows.note("Extra time is added to the daily limit and to each app's limit, for today only.")
        rows.switchRow("\"5 minutes left\" warning", settings.warnings) { on -> settings.warnings = on; on }

        rows.header("Allowed hours")
        rows.note("Outside these times the toddler screen shows \"Sleep time\" and no apps open.")
        rows.switchRow("Only allow use between set times", settings.hoursOn) { on ->
            settings.hoursOn = on
            col.post { build() }
            on
        }
        if (settings.hoursOn) {
            timeButton(rows, "Monday to Friday from", settings.weekdayStart) { settings.weekdayStart = it }
            timeButton(rows, "Monday to Friday until", settings.weekdayEnd) { settings.weekdayEnd = it }
            timeButton(rows, "Saturday and Sunday from", settings.weekendStart) { settings.weekendStart = it }
            timeButton(rows, "Saturday and Sunday until", settings.weekendEnd) { settings.weekendEnd = it }
        }
    }

    private fun timeButton(rows: Rows, label: String, minutes: Int, onSet: (Int) -> Unit) {
        rows.button("$label  ${Rules.hhmm(minutes)}") {
            TimePickerDialog(this, { _, h, m ->
                onSet(h * 60 + m)
                build()
            }, minutes / 60, minutes % 60, true).show()
        }
    }

    // ---------- Usage report ----------

    private fun buildReport(rows: Rows) {
        sectionTitle(rows, "Usage report")
        rows.note("Time on screen in toddler mode. Time while you're in the parent area or protection is paused isn't counted.")
        val u = Usage(this)
        val today = LocalDate.now()
        val days = (0..2).map { today.minusDays(it.toLong()) }
        val week = (0..6).map { today.minusDays(it.toLong()) }
        val dayName = DateTimeFormatter.ofPattern("EEE", Locale.UK)

        val pkgs = week.flatMap { u.packages(it) }.toSet()
        val names = HashMap<String, String>()
        for (pkg in pkgs) {
            names[pkg] = if (pkg == packageName) "Home screen" else try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (e: Exception) {
                pkg
            }
        }

        val table = mutableListOf(ReportTable.Row(listOf("App", "Today", "Yest.", dayName.format(days[2]), "7-day avg"), bold = true))
        val appPkgs = pkgs.filter { it != packageName }
            .sortedByDescending { p -> week.sumOf { u.seconds(it, p) } }
        for (pkg in appPkgs) {
            table += ReportTable.Row(listOf(names[pkg] ?: pkg) + days.map { short(u.seconds(it, pkg)) } +
                short(week.sumOf { u.seconds(it, pkg) } / 7))
        }
        table += ReportTable.Row(listOf("All apps") + days.map { short(u.appSeconds(it)) } + short(week.sumOf { u.appSeconds(it) } / 7),
            bold = true, shaded = true)
        if (pkgs.contains(packageName)) {
            table += ReportTable.Row(listOf("Home screen") + days.map { short(u.seconds(it, packageName)) } +
                short(week.sumOf { u.seconds(it, packageName) } / 7))
        }
        col.addView(ReportTable.build(this, table), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(8), 0, dp(8)) })
        if (pkgs.isEmpty()) rows.note("Nothing recorded yet. Counting needs Toddler Guard switched on.")
        rows.note("The 7-day average is the total for the last 7 days (including today) divided by 7.")
        rows.button("Clear the usage history") {
            AlertDialog.Builder(this).setTitle("Clear usage history?")
                .setMessage("This also resets today's screen time.")
                .setPositiveButton("Clear") { _, _ -> u.clearAll(); build() }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun short(secs: Long): String {
        val m = (secs + 30) / 60
        return if (m < 60) "${m}m" else String.format(Locale.UK, "%dh%02d", m / 60, m % 60)
    }

    // ---------- Look and layout ----------

    private fun buildLook(rows: Rows) {
        sectionTitle(rows, "Look and layout")
        rows.header("Child's name")
        rows.button(if (settings.childName.isBlank()) "Set your child's name" else "Name: ${settings.childName}") {
            val field = android.widget.EditText(this).apply {
                setText(settings.childName)
                hint = "Name (up to 20 letters)"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
            }
            AlertDialog.Builder(this)
                .setTitle("Child's name")
                .setMessage("Shown at the top of the toddler screen in colourful letters. Leave it empty to hide it.")
                .setView(android.widget.FrameLayout(this).apply {
                    setPadding(dp(24), dp(8), dp(24), 0)
                    addView(field)
                })
                .setPositiveButton("Save") { _, _ ->
                    settings.childName = field.text.toString().trim()
                    build()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        rows.choiceRow("Space between letters", Settings.NAME_SPACINGS, settings.nameSpacing) {
            settings.nameSpacing = it
        }
        rows.choiceRow("Colours", Settings.NAME_COLOURS, settings.nameColours) {
            settings.nameColours = it
        }
        rows.choiceRow("When the name is touched", Settings.NAME_ACTIONS, settings.nameAction) {
            settings.nameAction = it
        }
        rows.note("Tap the name on the toddler screen to see it move.")
        rows.header("Grid")
        rows.choiceRow("Columns (across)", Settings.GRID_SIZES, settings.columns.toString()) {
            settings.columns = it.toInt()
        }
        rows.choiceRow("Rows (down)", Settings.GRID_SIZES, settings.rows.toString()) { settings.rows = it.toInt() }
        rows.note("If there are more apps than fit, they go onto extra pages with arrows.")
        rows.switchRow("Swap rows and columns when sideways", settings.swapWhenSideways) { on ->
            settings.swapWhenSideways = on
            on
        }
        rows.note("Set the grid for the device held upright. Turned sideways, 5 rows of 3 become 3 rows of 5.")
        rows.header("Icons")
        rows.choiceRow("Icon size", Settings.ICON_SIZES, settings.iconSize) { settings.iconSize = it }
        rows.switchRow("Show app names", settings.showNames) { on -> settings.showNames = on; on }

        rows.header("Wallpaper")
        val walls = Settings.WALLPAPERS.map { it.first to it.second.first } + ("photo" to "My photo")
        rows.choiceRow("Background", walls, settings.wallpaper) {
            if (it == "photo" && !File(filesDir, MainActivity.WALLPAPER_FILE).exists()) pickPhoto()
            else settings.wallpaper = it
        }
        rows.button("Choose a photo") { pickPhoto() }
        rows.switchRow("Darken the photo a little", settings.dimPhoto) { on -> settings.dimPhoto = on; on }
        rows.note("Helps the app names stand out on a bright photo.")

        rows.header("Screen")
        rows.choiceRow("Screen direction", Settings.ORIENTATIONS, settings.orientation) { settings.orientation = it }
        rows.switchRow("Hide the status and navigation bars", settings.hideBars) { on -> settings.hideBars = on; on }
        rows.switchRow("Keep the screen on", settings.keepScreenOn) { on -> settings.keepScreenOn = on; on }
    }

    // ---------- Parent code and button ----------

    private fun buildCode(rows: Rows) {
        sectionTitle(rows, "Parent code and button")
        rows.header("Code")
        rows.note(
            when {
                settings.isDefaultPin() -> "Still using the default PIN ${Settings.DEFAULT_PIN}. Please change it."
                else -> "Your own PIN is set."
            } + if (settings.hasPattern()) " A pattern is set." else ""
        )
        rows.choiceRow("Open the parent area with", Settings.LOCK_TYPES, settings.lockType) {
            if (it == "pattern" && !settings.hasPattern()) Gate.changePattern(this, settings) { build() }
            else settings.lockType = it
        }
        rows.button("Change PIN") { Gate.changePin(this, settings) { build() } }
        rows.button(if (settings.hasPattern()) "Change pattern" else "Set a pattern") {
            Gate.changePattern(this, settings) { build() }
        }
        rows.button(if (settings.hasRecoveryWord()) "Change recovery word" else "Set a recovery word") {
            Gate.changeRecoveryWord(this, settings) { build() }
        }
        rows.note("The recovery word resets a forgotten PIN or pattern (\"Forgot?\" on the PIN box).")

        rows.header("Parent button")
        rows.choiceRow("Corner", Settings.CORNERS, settings.gearCorner) { settings.gearCorner = it }
        rows.choiceRow("Hold for", Settings.HOLD_TIMES, settings.holdSeconds.toString()) {
            settings.holdSeconds = it.toInt()
        }
        rows.switchRow("Show the \"connect a parent's phone\" button (QR code) on the toddler screen", settings.showQrOnHome) { on ->
            settings.showQrOnHome = on
            on
        }
        if (!Store.PLAY) { // the Play version is updated by Google Play
            rows.switchRow("Show the update button on the toddler screen", settings.showUpdateOnHome) { on ->
                settings.showUpdateOnHome = on
                on
            }
            rows.note("Handy while the app is being built. Switch it off once things settle down.")
        }
    }

    // ---------- Protection ----------

    private fun buildProtect(rows: Rows) {
        sectionTitle(rows, "Protection and lock-down checks")
        rows.header("Lock-down checks")
        rows.note("A green tick means a step is done. If something gets switched off later, it shows a red cross here.")
        Checklist.addSteps(this, rows, settings) { build() }

        rows.header("Toddler Guard")
        rows.switchRow("Use Toddler Guard", settings.guardOn) { on -> settings.guardOn = on; on }
        rows.note("Status: " + GuardService.status(this))
        rows.note("Off = the guard stays installed but lets everything through, and screen-time limits stop.")
        val stops = Problems.stops(this)
        val crashes = Problems.crashes(this)
        if (stops.isNotEmpty() || crashes.isNotEmpty()) {
            rows.header("Problem log")
            rows.note("If Toddler Guard keeps getting switched off, this shows why the app was last stopped. " +
                "\"Closed by the phone\" usually means the phone's battery saver or memory cleaner: see the steps for Xiaomi, Redmi and POCO phones in the README.")
            if (stops.isNotEmpty()) rows.note("Why Android last stopped the app:\n" + stops.joinToString("\n"))
            if (crashes.isNotEmpty()) rows.note("App crashes:\n" + crashes.joinToString("\n"))
        }
        if (settings.isPaused()) {
            val until = if (settings.pausedUntil == Long.MAX_VALUE) "until you switch it back on"
            else "until " + SimpleDateFormat("HH:mm", Locale.UK).format(Date(settings.pausedUntil))
            rows.note("Protection is paused $until.").setTextColor(Ui.RED)
            rows.button("Switch protection back on") {
                settings.stopOtherHome()
                build()
            }
        } else {
            rows.button("Pause protection...") { askPause() }
        }
        rows.note("Pausing lets you use the device normally. The toddler screen shows an orange reminder.")
        rows.switchRow("Block pulling down notifications and quick settings", settings.blockPullDown) { on ->
            settings.blockPullDown = on
            on
        }
        rows.note(
            "Puts an invisible strip over the top edge so a swipe there does nothing. If the shade still " +
                "comes down (some phones let it), Toddler Guard closes it straight away."
        )

        rows.header("Screen pinning (optional)")
        rows.note(
            "Android's screen pinning locks the toddler screen in place, so even Home and Back do nothing. " +
                "Opening one of the allowed apps unpins it (Android only lets one app be pinned), and it pins " +
                "again when your child comes back. Android asks to confirm each time it pins, so this suits " +
                "a child who mostly uses the home screen itself. To use it, switch on Screen pinning (or App " +
                "pinning) in Android's security settings, and turn on \"Ask for PIN before unpinning\"."
        )
        rows.button("Open security settings") {
            settings.startParentMode()
            Device.openSecurity(this)
        }
        rows.switchRow("Pin the toddler screen", settings.pinScreen) { on ->
            settings.pinScreen = on
            on
        }
    }

    // ---------- Volume ----------

    private fun buildVolume(rows: Rows) {
        sectionTitle(rows, "Volume")
        rows.header("Volume now: ${Volume.percent(this)}%")
        rows.note("Music, videos and games. You can change this from the Toddler Parent app or the web page too.")
        rows.button("Louder (up 10%)") { Volume.set(this, settings, Volume.percent(this) + 10); build() }
        rows.button("Quieter (down 10%)") { Volume.set(this, settings, Volume.percent(this) - 10); build() }
        rows.button("Mute") { Volume.set(this, settings, 0); build() }
        rows.choiceRow("Set the volume to", Volume.choices(settings), Volume.nearestChoice(this, settings)) {
            Volume.set(this, settings, it.toInt())
            col.post { build() }
        }

        rows.header("Highest volume")
        rows.choiceRow("Highest media volume", Settings.VOLUME_CAPS, settings.volumeCap.toString()) {
            settings.volumeCap = it.toInt()
            // Bring the volume down straight away if it's now over the cap
            if (settings.volumeCap > 0 && Volume.percent(this) > settings.volumeCap) Volume.set(this, settings, settings.volumeCap)
            col.post { build() }
        }
        rows.note("If the volume is turned up past this, it's turned straight back down. Needs Toddler Guard.")
    }

    // ---------- Connections ----------

    private fun buildConnect(rows: Rows) {
        sectionTitle(rows, "Wi-Fi, mobile data and Bluetooth")
        rows.note(
            "Android doesn't let apps switch these on or off themselves (since Android 10), so these buttons " +
                "open Android's own switches. Your child can't change them: Settings and quick settings are " +
                "blocked by Toddler Guard."
        )
        rows.header("Wi-Fi: " + onOff(Device.isWifiOn(this)))
        rows.button("Wi-Fi switch") {
            settings.startParentMode()
            Device.openWifi(this)
        }
        rows.header("Mobile data: " + onOff(Device.isMobileDataInUse(this), "in use", "not in use"))
        rows.button("Internet switches (Wi-Fi and mobile data)") {
            settings.startParentMode()
            Device.openInternet(this)
        }
        rows.header("Bluetooth: " + onOff(Device.isBluetoothOn(this)))
        rows.button("Bluetooth settings") {
            settings.startParentMode()
            Device.openBluetooth(this)
        }
        rows.header("Aeroplane mode: " + onOff(Device.isAirplaneOn(this)))
        rows.button("Aeroplane mode settings") {
            settings.startParentMode()
            Device.openAirplane(this)
        }
        rows.note("Aeroplane mode turns everything off at once, which is a quick way to keep the device offline.")
    }

    private fun onOff(on: Boolean?, yes: String = "on", no: String = "off") = when (on) {
        true -> yes
        false -> no
        null -> "unknown"
    }

    // ---------- Updates and backup ----------

    private fun buildUpdates(rows: Rows) {
        sectionTitle(rows, "Updates and backup")
        rows.header("App updates")
        rows.note("You have version ${Updater.installedVersion(this)}.")
        if (Store.PLAY) {
            rows.note("Updates come from Google Play.")
            rows.button("What's new and check for updates") { Updater.showDialog(this, settings) }
        } else {
            rows.button("Check for updates or choose a version") { Updater.showDialog(this, settings) }
        }
        rows.header("Automatic backup")
        rows.note(AutoBackup.status(this)).apply { if (AutoBackup.hasError(this@ParentActivity)) setTextColor(Ui.RED) }
        if (AutoBackup.isOn(this)) {
            rows.button("Back up now") { backUpNow() }
            rows.button("Choose a different backup file") { chooseAutoFile() }
            rows.button("Turn off automatic backup") {
                AutoBackup.turnOff(this)
                build()
            }
        } else {
            rows.button("Choose where to back up") { chooseAutoFile() }
            rows.note(
                "Pick a place once, for example Google Drive (tap the menu in the file picker and choose Drive), " +
                    "and this device keeps that one file up to date by itself a few seconds after each change. " +
                    "After a reset, use \"Restore settings from a file\" below and pick the same file."
            )
        }
        rows.header("Backup to a file")
        rows.button("Save settings to a file") { saveBackup() }
        rows.button("Restore settings from a file") { openBackup() }
        rows.note(
            "Includes allowed apps, limits, look and layout, the wallpaper photo and your PIN or pattern (stored scrambled). " +
                "The usage history and paired parent phones aren't included. The Toddler Parent app also keeps " +
                "copies of these settings each time it connects, and can restore them here or copy them to another device."
        )
    }

    // ---------- Remote access ----------

    private fun buildRemote(rows: Rows) {
        sectionTitle(rows, "Remote access")
        rows.note(
            "Change every setting, allowed apps and limits, give extra time, start break time, see the usage report " +
                "and add Wi-Fi networks from your own phone, with the Toddler Parent app (or its browser). " +
                "On the same Wi-Fi the app finds this device by itself; pair it once with your parent PIN."
        )
        rows.switchRow("Allow remote access", settings.remoteOn) { on ->
            settings.remoteOn = on
            RemoteService.sync(this)
            col.postDelayed({ build() }, 300)
            on
        }
        if (settings.remoteOn) {
            val addresses = RemoteServer.addresses()
            rows.header("On your phone, open")
            if (addresses.isEmpty()) {
                rows.note("This device isn't on a network right now. Connect it to Wi-Fi or to your phone's hotspot.")
                    .setTextColor(Ui.RED)
            }
            for (a in addresses) {
                val url = "http://$a:${RemoteServer.PORT}"
                rows.col.addView(TextView(this).apply {
                    text = url
                    textSize = 22f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextIsSelectable(true)
                    setPadding(0, dp(4), 0, dp(4))
                })
                rows.button("Show the QR code") { showQr(a) }
                rows.button("Open the web page here") {
                    settings.startParentMode()
                    if (!Device.open(this, Intent(Intent.ACTION_VIEW, Uri.parse(url)))) Ui.toast(this, "No web browser found")
                }
                rows.button("Share the address") { shareAddress(url) }
            }
            rows.note("Scan the QR code with the Toddler Parent app or your phone's camera, or type the address into your browser exactly as shown (http, not https). It only works on the same Wi-Fi (or hotspot). While it is on, a quiet notification keeps it running even when your child is in another app.")
            if (settings.isDefaultPin()) rows.note("You're still using the default PIN ${Settings.DEFAULT_PIN}. Change it first, as anyone on the same Wi-Fi could try it.").setTextColor(Ui.RED)
            rows.note("While you're connected, a small phone icon shows at the top of the screen, over your child's apps too.")
            rows.header("No Wi-Fi?")
            rows.note(
                "This device can make its own private Wi-Fi for the Toddler Parent app to join (no internet on it; " +
                    "your phone keeps its mobile data). Or turn on your phone's hotspot and connect this device to it."
            )
            rows.button(if (DirectHotspot.on) "Show the direct connection QR code" else "Connect directly") { Connect.direct(this) }
            if (DirectHotspot.on) rows.button("Stop the private Wi-Fi") { DirectHotspot.stop(); build() }

            rows.header("Paired phones")
            val phones = Pairs.list(this)
            if (phones.isEmpty()) rows.note("None yet. Add this device in the Toddler Parent app on your phone.")
            val fmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.UK)
            for (ph in phones) {
                rows.menuItem(ph.name, "Paired ${fmt.format(java.util.Date(ph.pairedAt))}, last connected ${fmt.format(java.util.Date(ph.lastSeen))}. Tap to remove.",
                    icon = Icon.DEVICE, colour = Ui.PURPLE) {
                    AlertDialog.Builder(this).setTitle("Remove ${ph.name}?")
                        .setMessage("That phone won't be able to connect until it's paired again with the PIN.")
                        .setPositiveButton("Remove") { _, _ -> Pairs.remove(this, ph.id); build() }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            rows.button("Refresh the address") { build() }
        }
    }

    /** A big QR code of the web page address: the Toddler Parent app and a phone's camera can both scan it. */
    private fun showQr(address: String) {
        val size = minOf(resources.displayMetrics.widthPixels - dp(48), dp(420))
        val bmp = Qr.bitmap(Connect.addressUrl(settings, address), size) ?: return Ui.toast(this, "Couldn't make the QR code")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            addView(android.widget.ImageView(this@ParentActivity).apply {
                setImageBitmap(bmp)
                contentDescription = "QR code for http://$address:${RemoteServer.PORT}"
            }, LinearLayout.LayoutParams(size, size))
            addView(TextView(this@ParentActivity).apply {
                text = "http://$address:${RemoteServer.PORT}"
                textSize = 18f
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            })
        }
        AlertDialog.Builder(this).setTitle("Scan to connect").setView(box)
            .setPositiveButton("Close", null).show()
    }

    /** Sends the address with Android's share menu (messages, email and so on). */
    private fun shareAddress(url: String) {
        settings.startParentMode()
        val text = "Toddler Launcher remote page for ${settings.childName.ifBlank { "the toddler device" }}: $url " +
            "(open it on the same Wi-Fi, then enter the parent PIN)"
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        if (!Device.open(this, Intent.createChooser(send, "Share the address"))) Ui.toast(this, "Nothing to share with")
    }

    // ---------- Recommended apps (GitHub version only, see RecommendedSection.kt) ----------

    private val recommended by lazy { RecommendedSection(this, settings) { if (!isFinishing) build() } }

    private fun buildRecommended(rows: Rows) {
        sectionTitle(rows, "Recommended apps")
        recommended.build(rows)
    }

    // ---------- This device ----------

    private fun buildDevice(rows: Rows) {
        sectionTitle(rows, "This device")
        rows.button("Use my normal home screen for a while") { askOtherHome() }
        rows.note(
            "For system updates or using the device yourself. Protection is paused and Home goes to the home " +
                "screen you pick. To come back early, open Toddler Launcher from its app icon."
        )
        rows.button("Change the home app (back to your normal home screen)") {
            settings.startParentMode()
            Device.openHomeSettings(this)
        }
        rows.note("Pick your normal home app here when you want the device back for good. Pick Toddler Launcher to return.")
        rows.note("After a restart Toddler Launcher opens by itself, as it's the home app, and Toddler Guard comes back on.")
        rows.button("Uninstall Toddler Launcher") {
            settings.startParentMode()
            Device.open(this, Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")))
        }
    }

    private fun askOtherHome() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        val found = packageManager.queryIntentActivities(home, 0)
            .filter { it.activityInfo.packageName != packageName }
        if (found.isEmpty()) {
            Ui.toast(this, "No other home screen app found")
            return
        }
        val names = found.map { it.loadLabel(packageManager).toString() }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Which home screen?")
            .setItems(names) { _, which ->
                val ai = found[which].activityInfo
                val cn = ComponentName(ai.packageName, ai.name)
                val times = arrayOf("15 minutes", "1 hour", "Until I open Toddler Launcher again")
                AlertDialog.Builder(this)
                    .setTitle("For how long?")
                    .setItems(times) { _, t ->
                        val now = System.currentTimeMillis()
                        val until = when (t) {
                            0 -> now + 15 * 60_000L
                            1 -> now + 60 * 60_000L
                            else -> Long.MAX_VALUE
                        }
                        settings.otherHome = cn.flattenToString()
                        settings.otherHomeUntil = until
                        settings.otherHomeSince = now
                        settings.pausedUntil = until
                        Device.unpin(this)
                        try {
                            startActivity(
                                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(cn)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (e: Exception) {
                            settings.stopOtherHome()
                            Ui.toast(this, "Couldn't open that home screen")
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askPause() {
        val options = arrayOf("15 minutes", "1 hour", "Until I switch it back on")
        AlertDialog.Builder(this)
            .setTitle("Pause protection for")
            .setItems(options) { _, which ->
                val now = System.currentTimeMillis()
                settings.pausedUntil = when (which) {
                    0 -> now + 15 * 60_000L
                    1 -> now + 60 * 60_000L
                    else -> Long.MAX_VALUE
                }
                build()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Files: wallpaper photo and backups ----------

    private fun pickPhoto() {
        settings.startParentMode()
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        try {
            startActivityForResult(i, REQ_PHOTO)
        } catch (e: Exception) {
            Ui.toast(this, "No app found to pick a photo")
        }
    }

    private fun saveBackup() {
        settings.startParentMode()
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, "toddler-launcher-settings.json")
        try {
            startActivityForResult(i, REQ_SAVE)
        } catch (e: Exception) {
            Ui.toast(this, "No app found to save files")
        }
    }

    private fun chooseAutoFile() {
        settings.startParentMode()
        val name = "toddler-launcher-" + settings.childName.ifBlank { android.os.Build.MODEL }
            .replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').lowercase() + ".json"
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, name)
        try {
            startActivityForResult(i, REQ_AUTO)
        } catch (e: Exception) {
            Ui.toast(this, "No app found to save files")
        }
    }

    private fun backUpNow() {
        Thread {
            val problem = AutoBackup.write(this)
            runOnUiThread {
                Ui.toast(this, problem ?: "Backed up")
                if (!isFinishing) build()
            }
        }.start()
    }

    private fun openBackup() {
        settings.startParentMode()
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        try {
            startActivityForResult(i, REQ_OPEN)
        } catch (e: Exception) {
            Ui.toast(this, "No app found to open files")
        }
    }

    @Deprecated("Framework callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Connect.onPermissionResult(this, requestCode, grantResults)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && !Device.isDefaultHome(this)) settings.returnTo = "" // home app not chosen
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            when (requestCode) {
                REQ_PHOTO -> {
                    contentResolver.openInputStream(uri)!!.use { input ->
                        File(filesDir, MainActivity.WALLPAPER_FILE).outputStream().use { input.copyTo(it) }
                    }
                    settings.wallpaperAt = System.currentTimeMillis()
                    settings.wallpaper = "photo"
                    Ui.toast(this, "Wallpaper set")
                }
                REQ_SAVE -> {
                    val bytes = Backup.text(this).toByteArray()
                    contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                    Ui.toast(this, "Settings saved")
                }
                REQ_AUTO -> {
                    AutoBackup.chosen(this, uri)
                    backUpNow()
                }
                REQ_OPEN -> {
                    val text = contentResolver.openInputStream(uri)!!.use { it.bufferedReader().readText() }
                    Ui.toast(this, Backup.restore(this, text) ?: "Settings restored")
                }
            }
        } catch (e: Exception) {
            Ui.toast(this, "Something went wrong: ${e.message}")
        }
        build()
    }

    companion object {
        private const val REQ_PHOTO = 31
        private const val REQ_SAVE = 32
        private const val REQ_OPEN = 33
        private const val REQ_AUTO = 34
        const val SECTION = "section"
    }
}
