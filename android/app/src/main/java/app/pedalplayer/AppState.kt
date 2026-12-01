package app.pedalplayer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The actions a pedal or an on-screen button can trigger. */
enum class Action(
    val id: String,
    val label: String,
    val labelDe: String,
    val short: String,
    val shortDe: String,
    val sym: String,
) {
    PLAY_PAUSE("playPause", "Play / Pause", "Play / Pause", "Play / Pause", "Play / Pause", "⏯"),
    PLAY("play", "Play (never pauses)", "Play (pausiert nie)", "Play", "Play", "▶"),
    FADE_IN("fadeIn", "Play with fade-in", "Play mit Einblenden", "Fade in", "Einblenden", "↗"),
    FADE_OUT("fadeOut", "Fade out (press again: stop at once)", "Ausblenden (nochmal drücken: sofort stoppen)", "Fade out", "Ausblenden", "↘"),
    STOP("stop", "Stop at once", "Sofort stoppen", "Stop", "Stopp", "■"),
    PREV("prev", "Previous track", "Vorheriger Titel", "Previous", "Zurück", "⏮"),
    NEXT("next", "Next track", "Nächster Titel", "Next", "Weiter", "⏭"),
    RESTART("restart", "Play current track again from the start", "Aktuellen Titel nochmal von vorn", "Again", "Nochmal", "↺"),
    LAYER_TOGGLE("layerToggle", "Switch pedal layer 1 / 2", "Pedal-Ebene 1 / 2 wechseln", "Layer", "Ebene", "⇅"),
    LAYER_ONCE("layerOnce", "Layer 2 for the next press only", "Ebene 2 nur für den nächsten Tritt", "Layer once", "Ebene einmal", "②");

    /** The texts in the current language. */
    val labelT: String get() = tr(label, labelDe)
    val shortT: String get() = tr(short, shortDe)

    companion object {
        fun fromId(id: String?): Action? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Default pedal mapping of layer 1. A binding key is one Android key name (KeyEvent code
 * without the "KEYCODE_" prefix) or several names, sorted and joined with "+" for pedals
 * that are pressed together.
 */
val DEFAULT_LAYER1: Map<String, String> = mapOf(
    // M-VAVE Chocolate "Keyboard A" mode: four arrow keys (Android reports them as DPAD keys).
    "DPAD_UP" to "playPause",
    "DPAD_DOWN" to "fadeOut",
    "DPAD_LEFT" to "prev",
    "DPAD_RIGHT" to "next",
    "DPAD_LEFT+DPAD_RIGHT" to "restart",
    "DPAD_DOWN+DPAD_UP" to "layerToggle",
    // M-VAVE Chocolate "Keyboard B" mode: Page Up, Page Down, Space, Enter.
    "PAGE_UP" to "prev",
    "PAGE_DOWN" to "next",
    "SPACE" to "playPause",
    "ENTER" to "fadeOut",
    "PAGE_DOWN+PAGE_UP" to "restart",
    "ENTER+SPACE" to "layerToggle",
    // Pedal modes that send the letters A, B, C, D (one per footswitch, A on the left): same
    // order as "Keyboard B".
    "A" to "prev",
    "B" to "next",
    "C" to "playPause",
    "D" to "fadeOut",
    "A+B" to "restart",
    "C+D" to "layerToggle",
    // Media keys, for pedals or headsets that send them.
    "MEDIA_PLAY_PAUSE" to "playPause",
    "MEDIA_NEXT" to "next",
    "MEDIA_PREVIOUS" to "prev",
)

/** Layer 2 lists only what differs; every other input keeps its layer 1 action. */
val DEFAULT_LAYER2: Map<String, String> = mapOf(
    "DPAD_UP" to "fadeIn",
    "DPAD_DOWN" to "stop",
    "SPACE" to "fadeIn",
    "ENTER" to "stop",
    "C" to "fadeIn",
    "D" to "stop",
)

/** Letter bindings added to the defaults in version 0.6.0; [AppState] adds them to a saved mapping once. */
private val LETTER_KEYS = setOf("A", "B", "C", "D", "A+B", "C+D")

data class Settings(
    val fadeSeconds: Float = 3f,
    val fadeInSeconds: Float = 0f,
    /** Two key presses closer than this count as "pressed together". */
    val chordMs: Int = 80,
    /** A second identical press within this time is ignored. */
    val debounceMs: Int = 150,
    /** Layer 2 returns to layer 1 after this idle time in seconds (0 = never). */
    val layerTimeoutSec: Int = 10,
    /** Next/Previous while a track plays: true = play the new track at once, false = only select it. */
    val switchWhilePlaying: Boolean = true,
    /** After a track ends or is faded out, select the next track. */
    val cueNextAfterStop: Boolean = true,
    /** Next/Previous while a track plays: the old track fades out while the new one fades in. */
    val crossfadeEnabled: Boolean = false,
    /** Length of that crossfade in seconds. */
    val crossfadeSeconds: Float = 3f,
    /** At the end of a track the next one starts by itself (with the crossfade if that is on). */
    val autoAdvance: Boolean = false,
    /** Keep an automatic Bluetooth reconnect request open for the pedal (see [PedalLink]). */
    val autoReconnect: Boolean = true,
    /** The music is played by another app (for example Spotify); the pedal only sends media keys (see [RemoteMedia]). */
    val remoteMode: Boolean = true,
)

/**
 * State shared by the screen, the pedal input and the player engine. Fields are Compose
 * state objects, so the screen updates by itself when they change. Settings and the
 * pedal mapping are stored in SharedPreferences.
 */
class AppState(context: Context) {
    private val prefs = context.getSharedPreferences("pedal_player", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())

    var settings by mutableStateOf(loadSettings())
        private set
    var layer1 by mutableStateOf(loadMap("bindings", DEFAULT_LAYER1))
        private set
    var layer2 by mutableStateOf(loadMap("bindings2", DEFAULT_LAYER2))
        private set

    init {
        Lang.mode = prefs.getString("lang", "auto") ?: "auto"
        addLetterDefaults()
    }

    /**
     * Version 0.6.0 added the letters A to D to the default mapping. A mapping saved by an older
     * version gets them once, but only where the letter is still free; nothing learned is replaced.
     */
    private fun addLetterDefaults() {
        if (prefs.getInt("defaultsRev", 1) >= 2) return
        if (prefs.contains("bindings")) {
            val added = LETTER_KEYS.filter { it !in layer1 }
            saveMap(1, layer1 + added.associateWith { DEFAULT_LAYER1.getValue(it) })
            val second = added.filter { it in DEFAULT_LAYER2 && it !in layer2 }
            if (second.isNotEmpty()) saveMap(2, layer2 + second.associateWith { DEFAULT_LAYER2.getValue(it) })
        }
        prefs.edit().putInt("defaultsRev", 2).apply()
    }

    /** "auto", "de" or "en". */
    fun setLanguage(mode: String) {
        Lang.mode = mode
        prefs.edit().putString("lang", mode).apply()
    }

    val logLines = mutableStateListOf<String>()
    var lastSignalAt by mutableLongStateOf(0L)

    /** Action being learned, or null. */
    var learning by mutableStateOf<Action?>(null)
    var learningKeys by mutableStateOf("")

    /** Layer shown and edited in the mapping table (1 or 2). */
    var editLayer by mutableIntStateOf(1)

    var showMode by mutableStateOf(false)

    /** Names of connected external keyboards (the pedal appears as one). */
    var keyboards by mutableStateOf<List<String>>(emptyList())

    /** True after a keyboard disconnected in show mode, until one connects again. */
    var pedalLost by mutableStateOf(false)

    /** Time (elapsedRealtime) at which the last keyboard disconnected, or 0 while one is connected. */
    var pedalLostAt by mutableLongStateOf(0L)

    /** Whether Bluetooth is switched on, kept current by [PedalLink]. */
    var bluetoothOn by mutableStateOf(true)

    /** Names of the pedals for which [PedalLink] holds an automatic reconnect request. */
    var reconnectWatching by mutableStateOf<List<String>>(emptyList())

    /** Names of every external keyboard the player has seen; [PedalLink] treats them as pedals. */
    var knownPedals: Set<String> = prefs.getStringSet("knownPedals", emptySet())!!.toSet()
        private set

    fun rememberPedals(names: Collection<String>) {
        if (knownPedals.containsAll(names)) return
        knownPedals = knownPedals + names
        prefs.edit().putStringSet("knownPedals", knownPedals).apply()
    }

    /** Music volume in percent, refreshed by the engine's watchdog. */
    var volumePercent by mutableIntStateOf(100)

    /** Warning of remote mode (music did not start or pause, volume refused), shown as a red banner; null when none. */
    var remoteWarning by mutableStateOf<String?>(null)

    /** Number of audio underruns (the player could not deliver audio fast enough) since the counter was last reset. */
    var underruns by mutableIntStateOf(0)

    /** Wall-clock time of the last underrun in milliseconds, or 0. */
    var lastUnderrunAt by mutableLongStateOf(0L)

    var flashText by mutableStateOf("")
        private set
    var flashId by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)

    fun flash(text: String) {
        flashText = text
        flashId++
    }

    fun showError(message: String, t: Throwable? = null) {
        Log.e("PedalPlayer", message, t)
        error = message
        log("ERROR: $message")
    }

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
    fun log(message: String) {
        logLines.add(0, "${timeFormat.format(Date())}  $message")
        while (logLines.size > 60) logLines.removeAt(logLines.lastIndex)
    }

    fun secondsSinceSignal(): Long =
        if (lastSignalAt == 0L) -1 else (SystemClock.elapsedRealtime() - lastSignalAt) / 1000

    // --- Pedal layers ---

    /** Layer 1 or 2, set by the "layer" action. */
    var layer by mutableIntStateOf(1)
        private set

    /** Set by "layer once"; ends with the next pedal press. */
    var layerOnce by mutableStateOf(false)

    val effectiveLayer: Int get() = if (layerOnce || layer == 2) 2 else 1

    private val layerReset = Runnable {
        layer = 1
        layerOnce = false
        flash(tr("Back to layer 1", "Zurück zu Ebene 1"))
    }

    fun armLayerTimer() {
        handler.removeCallbacks(layerReset)
        if ((layer == 2 || layerOnce) && settings.layerTimeoutSec > 0) {
            handler.postDelayed(layerReset, settings.layerTimeoutSec * 1000L)
        }
    }

    fun toggleLayer() {
        layerOnce = false
        layer = if (layer == 1) 2 else 1
        armLayerTimer()
    }

    fun armLayerOnce() {
        layerOnce = true
        armLayerTimer()
    }

    /** Layer 2 overrides layer 1; inputs it does not list keep their layer 1 action. */
    fun resolve(combo: String): String? =
        if (effectiveLayer == 2) layer2[combo] ?: layer1[combo] else layer1[combo]

    fun hasCombo(combo: String) = layer1.containsKey(combo) || layer2.containsKey(combo)
    fun allCombos(): Set<String> = layer1.keys + layer2.keys

    // --- Settings ---

    /** Called when the remote-mode switch changes: the own player must be silent in remote mode. */
    var onRemoteModeChanged: (Boolean) -> Unit = {}

    fun updateSettings(s: Settings) {
        if (s.remoteMode != settings.remoteMode) onRemoteModeChanged(s.remoteMode)
        settings = s
        prefs.edit()
            .putFloat("fadeSeconds", s.fadeSeconds)
            .putFloat("fadeInSeconds", s.fadeInSeconds)
            .putInt("chordMs", s.chordMs)
            .putInt("debounceMs", s.debounceMs)
            .putInt("layerTimeoutSec", s.layerTimeoutSec)
            .putBoolean("switchWhilePlaying", s.switchWhilePlaying)
            .putBoolean("cueNextAfterStop", s.cueNextAfterStop)
            .putBoolean("crossfadeEnabled", s.crossfadeEnabled)
            .putFloat("crossfadeSeconds", s.crossfadeSeconds)
            .putBoolean("autoAdvance", s.autoAdvance)
            .putBoolean("autoReconnect", s.autoReconnect)
            .putBoolean("remoteMode", s.remoteMode)
            .apply()
    }

    private fun loadSettings(): Settings {
        val d = Settings()
        return Settings(
            fadeSeconds = prefs.getFloat("fadeSeconds", d.fadeSeconds),
            fadeInSeconds = prefs.getFloat("fadeInSeconds", d.fadeInSeconds),
            chordMs = prefs.getInt("chordMs", d.chordMs),
            debounceMs = prefs.getInt("debounceMs", d.debounceMs),
            layerTimeoutSec = prefs.getInt("layerTimeoutSec", d.layerTimeoutSec),
            switchWhilePlaying = prefs.getBoolean("switchWhilePlaying", d.switchWhilePlaying),
            cueNextAfterStop = prefs.getBoolean("cueNextAfterStop", d.cueNextAfterStop),
            crossfadeEnabled = prefs.getBoolean("crossfadeEnabled", d.crossfadeEnabled),
            crossfadeSeconds = prefs.getFloat("crossfadeSeconds", d.crossfadeSeconds),
            autoAdvance = prefs.getBoolean("autoAdvance", d.autoAdvance),
            autoReconnect = prefs.getBoolean("autoReconnect", d.autoReconnect),
            remoteMode = prefs.getBoolean("remoteMode", d.remoteMode),
        )
    }

    // --- Pedal mapping ---

    fun bindingsOf(layerNo: Int): Map<String, String> = if (layerNo == 1) layer1 else layer2

    fun setBinding(layerNo: Int, combo: String, action: Action) = saveMap(layerNo, bindingsOf(layerNo) + (combo to action.id))
    fun removeBinding(layerNo: Int, combo: String) = saveMap(layerNo, bindingsOf(layerNo) - combo)

    fun resetBindings() {
        saveMap(1, DEFAULT_LAYER1)
        saveMap(2, DEFAULT_LAYER2)
    }

    private fun saveMap(layerNo: Int, map: Map<String, String>) {
        if (layerNo == 1) layer1 = map else layer2 = map
        prefs.edit().putString(if (layerNo == 1) "bindings" else "bindings2", JSONObject(map).toString()).apply()
    }

    private fun loadMap(key: String, default: Map<String, String>): Map<String, String> {
        val raw = prefs.getString(key, null) ?: return default
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { o.getString(it) }
        } catch (e: Exception) {
            default
        }
    }

    // --- Remembered between runs ---

    /** Volume index to put back after a remote-mode fade, or -1. Stored so that a crash during a fade cannot leave the phone quiet. */
    fun pendingVolume(): Int = prefs.getInt("pendingVolume", -1)
    fun savePendingVolume(v: Int) = prefs.edit().putInt("pendingVolume", v).commit()

    /** The selected track, so the player comes back to it after a restart or a crash. */
    fun savedCurrentId(): String? = prefs.getString("currentId", null)
    fun saveCurrentId(id: String?) = prefs.edit().putString("currentId", id).apply()

    /** Show mode is remembered so that it can be restored after a crash restart. */
    fun saveShowMode(on: Boolean) = prefs.edit().putBoolean("showMode", on).commit()
    fun wasShowMode(): Boolean = prefs.getBoolean("showMode", false)
}
