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
data class Check(val level: Level, val text: String, val detail: String = "", val kind: String = "")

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
 * here is read-only and needs no special permission. [Check.kind] is a stable identifier
 * ("battery-saving") that the screen uses to attach a button, independent of the language.
 */
fun runPreflight(context: Context, state: AppState, engine: PlayerEngine): List<Check> {
    val out = mutableListOf<Check>()
    fun add(level: Level, text: String, detail: String = "", kind: String = "") {
        out += Check(level, text, detail, kind)
    }

    if (state.keyboards.isEmpty()) {
        add(
            Level.BAD, tr("Pedal connected", "Pedal verbunden"),
            tr(
                "No keyboard is connected. Pair the pedal in the Android Bluetooth settings, with the pedal in mode Keyboard A or B.",
                "Es ist keine Tastatur verbunden. Das Pedal in den Android-Bluetooth-Einstellungen koppeln, mit dem Pedal im Modus Keyboard A oder B.",
            ),
        )
    } else {
        add(Level.OK, tr("Pedal connected: ${state.keyboards.joinToString()}", "Pedal verbunden: ${state.keyboards.joinToString()}"))
    }
    if (!state.bluetoothOn) {
        add(
            Level.BAD, tr("Bluetooth is off", "Bluetooth ist aus"),
            tr("Switch Bluetooth on, then wait until the pedal is connected.", "Bluetooth einschalten und warten, bis das Pedal verbunden ist."),
            kind = "bluetooth",
        )
    }
    when {
        !state.settings.autoReconnect -> add(
            Level.WARN, tr("Automatic pedal reconnect is off", "Automatisches Wiederverbinden des Pedals ist aus"),
            tr("Switch it on in the settings.", "In den Einstellungen einschalten."),
        )
        !linkPermitted(context) -> add(
            Level.WARN, tr("Automatic pedal reconnect needs \"Nearby devices\"", "Automatisches Wiederverbinden braucht „Geräte in der Nähe“"),
            tr("Allow it, so the player can reconnect the pedal after a Bluetooth dropout.", "Erlauben, damit der Player das Pedal nach einem Bluetooth-Abbruch wieder verbinden kann."),
            kind = "bluetooth-permission",
        )
        state.reconnectWatching.isNotEmpty() -> add(Level.OK, tr("Automatic pedal reconnect: ${state.reconnectWatching.joinToString()}", "Automatisches Wiederverbinden: ${state.reconnectWatching.joinToString()}"))
        state.keyboards.isNotEmpty() -> add(
            Level.WARN, tr("Automatic pedal reconnect not active", "Automatisches Wiederverbinden nicht aktiv"),
            tr("The pedal was not found among the paired Bluetooth LE devices; after a dropout, switch it off and on.", "Das Pedal ist nicht unter den gekoppelten Bluetooth-LE-Geräten; nach einem Abbruch das Pedal aus- und wieder einschalten."),
        )
    }
    add(
        if (state.lastSignalAt > 0) Level.OK else Level.WARN,
        tr("Pedal signal received", "Pedal-Signal empfangen"),
        if (state.lastSignalAt > 0) "" else tr("Press a pedal once and watch the status at the top.", "Ein Pedal einmal drücken und die Anzeige oben beobachten."),
    )

    val problems = engine.problems.size
    when {
        state.settings.remoteMode -> add(
            Level.OK, tr("Remote mode: the pedal controls the other music app", "Fernbedienungs-Modus: das Pedal steuert die andere Musik-App"),
            tr(
                "Start the playlist in that app once before the show. For a show without network, switch on the download of the playlist there.",
                "Die Playlist vor dem Auftritt in dieser App einmal starten. Für einen Auftritt ohne Netz dort das Herunterladen der Playlist einschalten.",
            ),
        )
        engine.tracks.isEmpty() -> add(
            Level.BAD, tr("Tracks loaded", "Titel geladen"),
            tr("No tracks yet. Use \"Add files\".", "Noch keine Titel. „Dateien hinzufügen“ benutzen."),
        )
        problems > 0 -> add(
            Level.BAD,
            tr("Tracks: $problems of ${engine.tracks.size} missing or not playable", "Titel: $problems von ${engine.tracks.size} fehlen oder sind nicht abspielbar"),
            tr("Restore the backup copy or add the files again.", "Die Sicherung wiederherstellen oder die Dateien neu hinzufügen."),
        )
        else -> add(Level.OK, tr("Tracks loaded: ${engine.tracks.size}", "Titel geladen: ${engine.tracks.size}"))
    }

    if (state.settings.remoteMode) {
        if (engine.remote.musicAppInstalled()) {
            add(Level.OK, tr("Spotify is installed", "Spotify ist installiert"))
        } else {
            add(
                Level.WARN, tr("Spotify is not installed", "Spotify ist nicht installiert"),
                tr("Install Spotify, or start another music app that reacts to media keys.", "Spotify installieren, oder eine andere Musik-App starten, die auf Medientasten reagiert."),
            )
        }
        if (engine.remote.volumeFixed()) {
            add(
                Level.WARN, tr("Phone volume is fixed", "Handy-Lautstärke ist fest"),
                tr("Fade out will only pause, because the volume cannot be changed.", "Ausblenden pausiert nur, weil die Lautstärke nicht geändert werden kann."),
            )
        }
    }

    val vol = state.volumePercent
    val raise = tr("Raise the volume with the phone's volume keys.", "Die Lautstärke mit den Lautstärketasten des Handys erhöhen.")
    when {
        vol == 0 -> add(Level.BAD, tr("Media volume is 0", "Medien-Lautstärke ist 0"), raise)
        vol < 30 -> add(Level.WARN, tr("Media volume is low ($vol%)", "Medien-Lautstärke ist niedrig ($vol %)"), raise)
        else -> add(Level.OK, tr("Media volume: $vol%", "Medien-Lautstärke: $vol %"))
    }

    val (battery, charging) = batteryInfo(context)
    when {
        charging || battery >= 50 -> add(Level.OK, tr("Battery $battery%${if (charging) " (charging)" else ""}", "Akku $battery %${if (charging) " (lädt)" else ""}"))
        battery < 20 -> add(Level.BAD, tr("Battery $battery%", "Akku $battery %"), tr("Connect a charger.", "Ein Ladegerät anschließen."))
        else -> add(Level.WARN, tr("Battery $battery%", "Akku $battery %"), tr("Connect a charger for a long show.", "Für eine lange Show ein Ladegerät anschließen."))
    }

    val pm = context.getSystemService(PowerManager::class.java)
    if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
        add(Level.OK, tr("Battery saving does not limit the player", "Der Energiesparmodus bremst den Player nicht"))
    } else {
        add(
            Level.WARN, tr("Battery saving may stop the player", "Der Energiesparmodus kann den Player stoppen"),
            tr(
                "Open the battery settings and set Pedal Player to \"Not optimized\" or \"Unrestricted\".",
                "Die Akku-Einstellungen öffnen und Pedal Player auf „Nicht optimiert“ oder „Unbeschränkt“ stellen.",
            ),
            kind = "battery-saving",
        )
    }

    if (Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        add(
            Level.WARN, tr("Notifications are off", "Benachrichtigungen sind aus"),
            tr(
                "Allow notifications for Pedal Player; the player shows a quiet notification while it runs.",
                "Benachrichtigungen für Pedal Player erlauben; der Player zeigt beim Laufen eine stille Benachrichtigung.",
            ),
        )
    }

    val nm = context.getSystemService(NotificationManager::class.java)
    if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
        add(
            Level.WARN, tr("Do Not Disturb is off", "„Nicht stören“ ist aus"),
            tr("Switch on Do Not Disturb, so that no message sound plays over the music.", "„Nicht stören“ einschalten, damit kein Nachrichtenton über die Musik läuft."),
        )
    } else {
        add(Level.OK, tr("Do Not Disturb is on", "„Nicht stören“ ist an"))
    }

    val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    if (airplane) {
        add(Level.OK, tr("Airplane mode is on", "Flugmodus ist an"))
    } else {
        add(
            Level.WARN, tr("Airplane mode is off", "Flugmodus ist aus"),
            tr(
                "Calls and messages can interrupt. Switch airplane mode on, then switch Bluetooth on again.",
                "Anrufe und Nachrichten können stören. Den Flugmodus einschalten, danach Bluetooth wieder einschalten.",
            ),
        )
    }

    val freeMb = context.filesDir.usableSpace / (1024 * 1024)
    if (freeMb < 200) {
        add(Level.WARN, tr("Little free storage ($freeMb MB)", "Wenig freier Speicher ($freeMb MB)"), tr("Free some space on the phone.", "Etwas Platz auf dem Handy schaffen."))
    }

    return out
}

private fun linkPermitted(context: Context) =
    Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

/** The audio outputs that are available right now, in words ("Phone speaker, Bluetooth (A2DP)"), or "–". */
fun outputDevicesText(context: Context): String {
    val am = context.getSystemService(android.media.AudioManager::class.java)
    val names = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { d ->
        when (d.type) {
            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> tr("Phone speaker", "Handy-Lautsprecher")
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth (A2DP)"
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE Audio"
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> tr("Wired headphones", "Kopfhörer am Kabel")
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
            else -> null
        }
    }.distinct()
    return if (names.isEmpty()) "–" else names.joinToString(", ")
}
