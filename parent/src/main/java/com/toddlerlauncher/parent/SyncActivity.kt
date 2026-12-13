package com.toddlerlauncher.parent

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import com.toddlerlauncher.SyncParts

/** Choose which devices to keep the same, and which settings. */
class SyncActivity : Activity() {

    private lateinit var rows: Rows
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rows = Rows(this, Ui.page(this))
        build()
    }

    private fun build() {
        rows.clear()
        rows.title("Keep devices the same")
        rows.note(
            "Settings you choose below are kept the same on the devices you tick. Where a setting was changed " +
                "on two devices, the most recent change wins. Syncing goes through this phone: it happens when " +
                "you open a device in this app, after you change something here, or when you tap Sync now. " +
                "Changes made on a device itself are copied the next time this app syncs."
        )
        val children = Store.list(this)
        rows.header("Devices")
        if (children.size < 2) rows.note("Pair at least two devices with this app first.", Ui.ORANGE)
        val chosen = Sync.devices(this)
        for (c in children) {
            rows.switchRow(c.name, c.id in chosen) { on ->
                Sync.setDevice(this, c.id, on)
                build()
            }
        }
        rows.header("What to keep the same")
        val parts = Sync.parts(this)
        for (p in SyncParts.ALL) {
            rows.switchRow(p.label, p.key in parts) { on -> Sync.setPart(this, p.key, on) }
        }
        rows.note("Look and layout is off to start with, because a phone and a tablet usually need different layouts.")

        val synced = children.filter { it.id in Sync.devices(this) }
        if (synced.size >= 2) {
            rows.header("Sync")
            rows.note(Sync.lastResult(this))
            rows.button(if (busy) "Syncing..." else "Sync now") { if (!busy) go(null) }
            rows.header("Start with one device's settings")
            rows.note("When you first turn this on, choose which device has the settings you want. They are copied to the others.")
            for (c in synced) {
                rows.button("Copy from ${c.name} to the others") {
                    AlertDialog.Builder(this).setTitle("Copy from ${c.name}?")
                        .setMessage("The ticked settings on the other devices will be replaced with ${c.name}'s.")
                        .setPositiveButton("Copy") { _, _ -> go(c.id) }
                        .setNegativeButton("Cancel", null).show()
                }
            }
        }
    }

    private fun go(copyFrom: String?) {
        busy = true
        build()
        Thread {
            val msg = try {
                Sync.run(applicationContext, copyFrom)
            } catch (e: Exception) {
                "Something went wrong: ${e.message}"
            }
            runOnUiThread {
                busy = false
                if (!isFinishing) {
                    Ui.toast(this, msg)
                    build()
                }
            }
        }.start()
    }
}
