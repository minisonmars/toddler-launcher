package com.toddlerlauncher

/**
 * The groups of settings that can be kept the same on several toddler devices. Shared so the
 * launcher and the Toddler Parent app agree on what is in each group. Within a group the most
 * recently changed device wins, and the whole group is copied together.
 */
object SyncParts {
    class Part(val key: String, val label: String, val defaultOn: Boolean, val keys: List<String>)

    val ALL = listOf(
        Part("apps", "Allowed apps and app time limits", true, listOf("allowed", "exempt", "appLimits")),
        Part("time", "Screen time and allowed hours", true,
            listOf("dailyLimitMin", "hoursOn", "weekdayStart", "weekdayEnd", "weekendStart", "weekendEnd", "warnings")),
        Part("volume", "Volume cap", true, listOf("volumeCap")),
        Part("code", "Parent code (PIN or pattern) and parent button", true,
            listOf("pinSalt", "pinHash", "patSalt", "patHash", "recSalt", "recHash", "lockType", "gearCorner", "holdSeconds")),
        Part("protect", "Protection options", true,
            listOf("guardOn", "blockPullDown", "pinScreen", "showQrOnHome", "showUpdateOnHome")),
        Part("look", "Look and layout, name and wallpaper", false,
            listOf("columns", "rows", "swapWhenSideways", "showNames", "iconSize", "orientation", "hideBars", "keepScreenOn",
                "childName", "nameSpacing", "nameColours", "nameAction", "wallpaper", "wallpaperAt", "dimPhoto")),
    )

    fun get(key: String) = ALL.firstOrNull { it.key == key }

    /** The group a setting belongs to, if any. */
    fun partOf(settingKey: String) = ALL.firstOrNull { settingKey in it.keys }
}
