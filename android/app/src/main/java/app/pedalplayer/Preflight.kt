package app.pedalplayer

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

enum class Level { OK, WARN, BAD }

/** One line of the pre-show check. [BAD] entries can stop the show; [WARN] entries are worth a look. */
data class Check(val level: Level, val text: String, val detail: String = "")

/** Battery level in percent and whether the phone is charging. */
fun batteryInfo(context: Context): Pair<Int, Boolean> {
    val bm = context.getSystemService(BatteryManager::class.java)
    val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    return level to charging
}

/**
 * The checks that matter before a show, each with a plain-language remedy. Everything
 * here is read-only and needs no special permission.
 */
fun runPreflight(context: Context, state: AppState, engine: PlayerEngine): List<Check> {
    val out = mutableListOf<Check>()
    fun add(level: Level, text: String, detail: String = "") {
        out += Check(level, text, detail)
    }

    if (state.keyboards.isEmpty()) {
        add(Level.BAD, "Pedal connected", "No keyboard is connected. Pair the pedal in the Android Bluetooth settings, with the pedal in mode Keyboard A or B.")
    } else {
        add(Level.OK, "Pedal connected: ${state.keyboards.joinToString()}")
    }
    add(
        if (state.lastSignalAt > 0) Level.OK else Level.WARN,
        "Pedal signal received",
        if (state.lastSignalAt > 0) "" else "Press a pedal once and watch the status at the top.",
    )

    val problems = engine.problems.size
    when {
        engine.tracks.isEmpty() -> add(Level.BAD, "Tracks loaded", "No tracks yet. Use \"Add audio files\".")
        problems > 0 -> add(Level.BAD, "Tracks: $problems of ${engine.tracks.size} missing or not playable", "Restore the backup copy or add the files again.")
        else -> add(Level.OK, "Tracks loaded: ${engine.tracks.size}")
    }

    val vol = state.volumePercent
    when {
        vol == 0 -> add(Level.BAD, "Media volume is 0", "Raise the volume with the phone's volume keys.")
        vol < 30 -> add(Level.WARN, "Media volume is low ($vol%)", "Raise the volume with the phone's volume keys.")
        else -> add(Level.OK, "Media volume: $vol%")
    }

    val (battery, charging) = batteryInfo(context)
    when {
        charging || battery >= 50 -> add(Level.OK, "Battery $battery%${if (charging) " (charging)" else ""}")
        battery < 20 -> add(Level.BAD, "Battery $battery%", "Connect a charger.")
        else -> add(Level.WARN, "Battery $battery%", "Connect a charger for a long show.")
    }

    val pm = context.getSystemService(PowerManager::class.java)
    if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
        add(Level.OK, "Battery saving does not limit the player")
    } else {
        add(Level.WARN, "Battery saving may stop the player", "Open the battery settings and set Pedal Player to \"Not optimized\" or \"Unrestricted\".")
    }

    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        add(Level.WARN, "Notifications are off", "Allow notifications for Pedal Player; the player shows a quiet notification while it runs.")
    }

    val nm = context.getSystemService(NotificationManager::class.java)
    if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
        add(Level.WARN, "Do Not Disturb is off", "Switch on Do Not Disturb, so that no message sound plays over the music.")
    } else {
        add(Level.OK, "Do Not Disturb is on")
    }

    val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    if (airplane) add(Level.OK, "Airplane mode is on")
    else add(Level.WARN, "Airplane mode is off", "Calls and messages can interrupt. Switch airplane mode on, then switch Bluetooth on again.")

    val freeMb = context.filesDir.usableSpace / (1024 * 1024)
    if (freeMb < 200) add(Level.WARN, "Little free storage ($freeMb MB)", "Free some space on the phone.")

    return out
}
