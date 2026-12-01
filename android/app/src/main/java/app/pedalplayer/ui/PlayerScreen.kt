package app.pedalplayer.ui

import android.os.SystemClock
import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pedalplayer.Action
import app.pedalplayer.AppState
import app.pedalplayer.Check
import app.pedalplayer.Lang
import app.pedalplayer.Level
import app.pedalplayer.PedalInput
import app.pedalplayer.PlayerEngine
import app.pedalplayer.batteryInfo
import app.pedalplayer.outputDevicesText
import app.pedalplayer.runPreflight
import app.pedalplayer.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/** Everything the screen can ask the activity to do. */
class ScreenActions(
    val toggleShowMode: () -> Unit,
    val importFiles: () -> Unit,
    val importFolder: () -> Unit,
    val backup: () -> Unit,
    val restore: () -> Unit,
    val batterySettings: () -> Unit,
    val bluetoothPermission: () -> Unit,
    val bluetoothSettings: () -> Unit,
    val openMusicApp: () -> Unit,
    val quit: () -> Unit,
)

private val Panel = Color(0xFF141414)
private val Line = Color(0xFF2A2A2A)
private val Dim = Color(0xFF9A9A9A)
private val PlayGreen = Color(0xFF2ECC71)
private val FadeOrange = Color(0xFFF5A623)
private val PauseBlue = Color(0xFF4AA3FF)
private val StopRed = Color(0xFFE74C3C)
private val LayerPurple = Color(0xFFB784FF)

/** Two columns; the first row holds the most used buttons. */
private val PAD_ORDER = listOf(
    Action.PLAY_PAUSE, Action.STOP,
    Action.PREV, Action.NEXT,
    Action.FADE_IN, Action.FADE_OUT,
    Action.RESTART, Action.LAYER_TOGGLE,
)

/** Display text of the internal playback state ("PLAYING", "FADING OUT", "PAUSED", "STOPPED"). */
private fun stateText(state: String): String = when (state) {
    "PLAYING" -> tr("PLAYING", "SPIELT")
    "FADING OUT" -> tr("FADING OUT", "BLENDET AUS")
    "PAUSED" -> tr("PAUSED", "PAUSE")
    else -> tr("STOPPED", "GESTOPPT")
}

private fun fmt(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun PlayerScreen(
    engine: PlayerEngine,
    state: AppState,
    input: PedalInput,
    actions: ScreenActions,
) {
    MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Panel, primary = PlayGreen)) {
        // Redraw the clock five times per second; engine.version redraws on every state change.
        var tick by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(200)
                tick++
            }
        }
        @Suppress("UNUSED_EXPRESSION") engine.version
        val context = LocalContext.current
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

        var confirmDelete by remember { mutableStateOf<Int?>(null) }
        var confirmQuit by remember { mutableStateOf(false) }
        var confirmRestore by remember { mutableStateOf(false) }
        var startProblems by remember { mutableStateOf<List<Check>?>(null) }

        // Starting show mode first runs the pre-show check; problems need a confirmation.
        val requestToggleShow: () -> Unit = {
            if (state.showMode) {
                actions.toggleShowMode()
            } else {
                val bad = runPreflight(context, state, engine).filter { it.level == Level.BAD }
                if (bad.isEmpty()) actions.toggleShowMode() else startProblems = bad
            }
        }

        // Surface sets the default text colour to white; without it Text is black on black.
        Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            Box(Modifier.fillMaxSize()) {
                if (state.showMode) {
                    ShowLayout(engine, state, tick, landscape, requestToggleShow)
                } else {
                    SetupLayout(
                        engine, state, input, actions, tick, requestToggleShow,
                        onDelete = { confirmDelete = it },
                        onQuit = { confirmQuit = true },
                        onRestore = { confirmRestore = true },
                    )
                }

                state.learning?.let { action ->
                    LearnOverlay(action, state.editLayer, state.learningKeys, onCancel = { input.stopLearn(save = false) })
                }
                state.error?.let { msg ->
                    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.BottomCenter) {
                        Row(
                            Modifier.fillMaxWidth().background(Color(0xFF7A1212)).padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(msg, Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = { state.error = null }) { Text("OK", color = Color.White) }
                        }
                    }
                }
                confirmDelete?.let { i ->
                    ConfirmDialog(
                        title = tr("Remove track?", "Titel entfernen?"),
                        text = tr("\"${engine.tracks.getOrNull(i)?.name}\" is removed from the setlist and from the app's storage.", "„${engine.tracks.getOrNull(i)?.name}“ wird aus der Setlist und aus dem Speicher der App entfernt."),
                        confirm = tr("Remove", "Entfernen"),
                        onConfirm = { engine.removeTrack(i); confirmDelete = null },
                        onDismiss = { confirmDelete = null },
                    )
                }
                if (confirmQuit) {
                    ConfirmDialog(
                        title = tr("Quit the player?", "Player beenden?"),
                        text = tr("The music stops and the player closes.", "Die Musik stoppt und der Player schließt sich."),
                        confirm = tr("Quit", "Beenden"),
                        onConfirm = { confirmQuit = false; actions.quit() },
                        onDismiss = { confirmQuit = false },
                    )
                }
                if (confirmRestore) {
                    ConfirmDialog(
                        title = tr("Restore a backup?", "Sicherung wiederherstellen?"),
                        text = tr("The current setlist is replaced by the one in the backup file.", "Die aktuelle Setlist wird durch die Setlist aus der Sicherungsdatei ersetzt."),
                        confirm = tr("Choose file", "Datei wählen"),
                        onConfirm = { confirmRestore = false; actions.restore() },
                        onDismiss = { confirmRestore = false },
                    )
                }
                startProblems?.let { bad ->
                    ConfirmDialog(
                        title = tr("Problems found", "Probleme gefunden"),
                        text = bad.joinToString("\n\n") { "• ${it.text}" + if (it.detail.isNotEmpty()) "\n  ${it.detail}" else "" } +
                            tr("\n\nStart show mode anyway?", "\n\nShow-Modus trotzdem starten?"),
                        confirm = tr("Start anyway", "Trotzdem starten"),
                        onConfirm = { startProblems = null; actions.toggleShowMode() },
                        onDismiss = { startProblems = null },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel", "Abbrechen")) } },
    )
}

// ---------- Show mode: only what is needed on stage ----------

@Composable
private fun ShowLayout(engine: PlayerEngine, state: AppState, tick: Int, landscape: Boolean, onToggleShow: () -> Unit) {
    if (landscape) {
        Row(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1.2f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusRow(state, tick, onToggleShow)
                PedalBanner(state, tick)
            RemoteBanner(state)
                NowPanel(engine, state, tick, compact = true)
                if (!state.settings.remoteMode) Queue(engine)
            }
            Pads(engine, state, Modifier.weight(1f).fillMaxHeight(), rowHeight = null)
        }
    } else {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusRow(state, tick, onToggleShow)
            PedalBanner(state, tick)
            RemoteBanner(state)
            NowPanel(engine, state, tick, compact = false)
            Pads(engine, state, Modifier.weight(1f).fillMaxWidth(), rowHeight = null)
            if (!state.settings.remoteMode) Queue(engine)
        }
    }
}

@Composable
private fun Queue(engine: PlayerEngine) {
    @Suppress("UNUSED_EXPRESSION") engine.version
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        engine.tracks.drop(engine.current).take(3).forEachIndexed { i, t ->
            val bad = t.id in engine.problems
            Text(
                "${engine.current + i + 1}. ${t.name}${if (bad) " ⚠" else ""}",
                color = if (bad) StopRed else if (i == 0) Color.White else Dim,
                fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal,
                fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------- Setup: everything the helper needs, folded into sections ----------

@Composable
private fun SetupLayout(
    engine: PlayerEngine,
    state: AppState,
    input: PedalInput,
    actions: ScreenActions,
    tick: Int,
    onToggleShow: () -> Unit,
    onDelete: (Int) -> Unit,
    onQuit: () -> Unit,
    onRestore: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        StatusRow(state, tick, onToggleShow)
        RemoteBanner(state)
        NowPanel(engine, state, tick, compact = false)
        Pads(engine, state, Modifier.fillMaxWidth(), rowHeight = 76.dp)

        // The buttons and the track list come first: they matter during the performance. What is
        // needed once per show (check) or only once ever (settings, mapping) follows, rarest last.
        val checks = remember(tick / 10) { runPreflight(context, state, engine) }
        val problemCount = checks.count { it.level == Level.BAD }
        if (problemCount > 0) Banner(tr("Pre-show check: $problemCount problem(s), see below", "Vorab-Check: $problemCount Problem(e), siehe unten"), StopRed)

        if (state.settings.remoteMode) {
            Button(onClick = actions.openMusicApp, Modifier.fillMaxWidth()) { Text(tr("Open Spotify", "Spotify öffnen")) }
        } else Section(tr("Tracks", "Titel"), startOpen = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.importFiles) { Text(tr("Add files", "Dateien hinzufügen")) }
                OutlinedButton(onClick = actions.importFolder) { Text(tr("Add folder", "Ordner hinzufügen")) }
            }
            TrackList(engine, onDelete)
            Text(
                tr(
                    "Files are copied into the player, so the originals can be deleted afterwards. " +
                        "A batch is sorted by file name: name the files 01, 02, 03 … in setlist order.",
                    "Die Dateien werden in den Player kopiert, die Originale können danach gelöscht werden. " +
                        "Eine Auswahl wird nach Dateinamen sortiert: die Dateien 01, 02, 03 … in Setlist-Reihenfolge benennen.",
                ),
                color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
            )
        }

        Section(tr("Pre-show check", "Vorab-Check"), startOpen = problemCount > 0) {
            for (c in checks) CheckRow(c)
            if (checks.any { it.kind == "battery-saving" }) {
                OutlinedButton(onClick = actions.batterySettings) { Text(tr("Open battery settings", "Akku-Einstellungen öffnen")) }
            }
            if (checks.any { it.kind == "bluetooth-permission" }) {
                OutlinedButton(onClick = actions.bluetoothPermission) { Text(tr("Allow \"Nearby devices\"", "„Geräte in der Nähe“ erlauben")) }
            }
            if (checks.any { it.kind == "bluetooth" }) {
                OutlinedButton(onClick = actions.bluetoothSettings) { Text(tr("Open Bluetooth settings", "Bluetooth-Einstellungen öffnen")) }
            }
            Text(
                tr("Red entries can stop the show; yellow ones are worth a look. The check runs again when show mode starts.", "Rote Einträge können die Show stoppen, gelbe sind einen Blick wert. Der Check läuft beim Start des Show-Modus noch einmal."),
                color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
            )
        }

        Section(tr("Music source", "Musik-Quelle"), startOpen = state.settings.remoteMode) { MusicSourceSection(state, engine, actions) }
        Section(tr("Settings", "Einstellungen")) { SettingsSection(state) }

        Section(tr("Pedal mapping and layers", "Pedal-Belegung und Ebenen")) { MappingSection(state, input) }
        if (!state.settings.remoteMode) Section(tr("Safety copy of the tracks", "Sicherungskopie der Titel")) {
            Text(
                tr(
                    "The tracks are stored inside the player and stay there until the app is uninstalled or its " +
                        "storage is cleared in the Android settings. A backup is one file with all tracks and the order. " +
                        "Save it to Downloads or a cloud drive, and keep the original audio files on a computer as well.",
                    "Die Titel sind im Player gespeichert und bleiben dort, bis die App deinstalliert oder ihr " +
                        "Speicher in den Android-Einstellungen geleert wird. Eine Sicherung ist eine Datei mit allen Titeln und der Reihenfolge. " +
                        "Sie in Downloads oder in einer Cloud speichern, und die Original-Audiodateien zusätzlich auf einem Computer aufbewahren.",
                ),
                color = Dim, fontSize = 14.sp,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.backup) { Text(tr("Save backup", "Sicherung speichern")) }
                OutlinedButton(onClick = onRestore) { Text(tr("Restore backup", "Sicherung wiederherstellen")) }
            }
        }

        if (!state.settings.remoteMode) Section(tr("Audio diagnostics (choppy sound)", "Audio-Diagnose (Ruckeln im Ton)")) { DiagnosticsSection(state, engine, tick) }
        Section(tr("Pedal signal log (technical, English)", "Pedal-Signal-Protokoll (technisch, englisch)")) {
            Text(
                tr(
                    "Every key the pedal sends appears here, with the device name. This shows which keys a pedal " +
                        "mode sends and whether two pressed pedals arrive as two keys or as one combined key.",
                    "Jede Taste, die das Pedal sendet, erscheint hier, mit dem Gerätenamen. So sieht man, welche Tasten ein Pedal-Modus " +
                        "sendet und ob zwei gedrückte Pedale als zwei Tasten oder als eine kombinierte Taste ankommen.",
                ),
                color = Dim, fontSize = 14.sp,
            )
            Column(Modifier.padding(top = 6.dp)) {
                for (line in state.logLines) Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Dim)
            }
        }

        Section(tr("App", "App")) {
            OutlinedButton(onClick = onQuit) { Text(tr("Quit player (stops the music)", "Player beenden (stoppt die Musik)")) }
        }
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun Section(title: String, startOpen: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(startOpen) }
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(if (open) "▴" else "▾", color = Dim, fontSize = 18.sp)
        }
        if (open) {
            content()
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CheckRow(c: Check) {
    val (sym, color) = when (c.level) {
        Level.OK -> "✓" to PlayGreen
        Level.WARN -> "!" to FadeOrange
        Level.BAD -> "✕" to StopRed
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(sym, Modifier.width(26.dp), color = color, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
        Column {
            Text(c.text, fontSize = 16.sp)
            if (c.detail.isNotEmpty()) Text(c.detail, color = Dim, fontSize = 13.sp)
        }
    }
}

// ---------- Shared parts ----------

@Composable
private fun Chip(text: String, color: Color, filled: Boolean = false) {
    Text(
        text,
        Modifier.background(if (filled) color else color.copy(alpha = 0.18f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
        color = if (filled) Color.Black else color, fontSize = 13.sp, fontWeight = if (filled) FontWeight.ExtraBold else FontWeight.Normal,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusRow(state: AppState, tick: Int, onToggleShow: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") tick
    val context = LocalContext.current
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (state.keyboards.isEmpty()) Chip(tr("No pedal connected", "Kein Pedal verbunden"), StopRed)
        else Chip(tr("Pedal: ${state.keyboards.joinToString()}", "Pedal: ${state.keyboards.joinToString()}"), PlayGreen)
        val ago = state.secondsSinceSignal()
        Chip(if (ago < 0) tr("no signal yet", "noch kein Signal") else if (ago < 2) tr("signal just now", "Signal gerade eben") else tr("last signal ${ago}s ago", "letztes Signal vor $ago s"), if (ago < 0) FadeOrange else Dim)
        if (state.effectiveLayer == 2) Chip(if (state.layerOnce) tr("LAYER 2 · next press", "EBENE 2 · nächster Tritt") else tr("LAYER 2", "EBENE 2"), LayerPurple, filled = true)
        else Chip(tr("Layer 1", "Ebene 1"), Dim)
        Chip(if (state.volumePercent == 0) tr("VOLUME 0", "LAUTSTÄRKE 0") else tr("Vol ${state.volumePercent}%", "Lautst. ${state.volumePercent} %"), if (state.volumePercent == 0) StopRed else if (state.volumePercent < 30) FadeOrange else Dim)
        if (state.underruns > 0) Chip(tr("Underruns: ${state.underruns}", "Aussetzer: ${state.underruns}"), FadeOrange)
        val (battery, charging) = remember(tick / 25) { batteryInfo(context) }
        if (!charging && battery < 30) Chip(tr("Battery $battery%", "Akku $battery %"), if (battery < 15) StopRed else FadeOrange)

        if (state.showMode) {
            // Leaving show mode needs a long press, so a brushing touch cannot end the show setup.
            Box(
                Modifier.background(Color(0xFF5A1A1A), RoundedCornerShape(50))
                    .pointerInput(Unit) { detectTapGestures(onLongPress = { onToggleShow() }) }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) { Text(tr("Hold to leave show mode", "Gedrückt halten zum Beenden"), fontSize = 14.sp) }
        } else {
            Button(
                onClick = onToggleShow,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF262626), contentColor = Color.White),
            ) { Text(tr("Start show mode", "Show-Modus starten")) }
        }
    }
}

/**
 * Red banner in show mode while the pedal is missing or Bluetooth is off. It says how long the
 * pedal has been gone and whether the player waits for it (see PedalLink).
 */
@Composable
private fun PedalBanner(state: AppState, tick: Int) {
    @Suppress("UNUSED_EXPRESSION") tick
    if (!state.bluetoothOn) {
        Banner(tr("BLUETOOTH IS OFF – the pedal cannot work. Use the buttons; switch Bluetooth on after the show mode.", "BLUETOOTH IST AUS – das Pedal kann nicht funktionieren. Die Buttons benutzen; Bluetooth nach dem Show-Modus einschalten."), StopRed)
        return
    }
    if (!state.pedalLost) return
    val gone = if (state.pedalLostAt > 0) (SystemClock.elapsedRealtime() - state.pedalLostAt) / 1000 else 0
    val how = if (state.reconnectWatching.isNotEmpty()) {
        tr("The player reconnects it as soon as it is back. If nothing happens: switch the pedal off and on.", "Der Player verbindet es, sobald es wieder erreichbar ist. Wenn nichts passiert: Pedal aus- und wieder einschalten.")
    } else {
        tr("Switch the pedal off and on.", "Pedal aus- und wieder einschalten.")
    }
    Banner(tr("PEDAL DISCONNECTED (${gone}s) – use the buttons. $how", "PEDAL GETRENNT ($gone s) – die Buttons benutzen. $how"), StopRed)
}

/** Orange banner in remote mode: the music did not start or pause, or the phone refused a volume change. */
@Composable
private fun RemoteBanner(state: AppState) {
    val w = state.remoteWarning
    if (state.settings.remoteMode && w != null) Banner(w, Color(0xFF9A5200))
}

/** Choice between the music of another app (default) and the player's own audio files. */
@Composable
private fun MusicSourceSection(state: AppState, engine: PlayerEngine, actions: ScreenActions) {
    val s = state.settings
    var testResult by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((remote, label) in listOf(true to tr("Spotify / other app", "Spotify / andere App"), false to tr("Own audio files", "Eigene Audiodateien"))) {
            val on = s.remoteMode == remote
            Button(
                onClick = { state.updateSettings(s.copy(remoteMode = remote)) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (on) PlayGreen else Color(0xFF262626),
                    contentColor = if (on) Color.Black else Color.White,
                ),
            ) { Text(label, fontWeight = if (on) FontWeight.ExtraBold else FontWeight.Normal, textAlign = TextAlign.Center) }
        }
    }
    if (s.remoteMode) {
        Text(
            tr(
                "The music is played by Spotify (or another music app). Choose the playlist there and start it once; the pedal and the buttons then control it. " +
                    "For a show without network, switch on \"Download\" for the playlist in Spotify. Fade out and fade in change the phone volume in steps; there is no crossfade.",
                "Die Musik spielt Spotify (oder eine andere Musik-App). Dort die Playlist auswählen und einmal starten; das Pedal und die Buttons steuern sie dann. " +
                    "Für einen Auftritt ohne Netz in Spotify für die Playlist „Herunterladen“ einschalten. Ausblenden und Einblenden ändern die Handy-Lautstärke in Stufen; ein Überblenden gibt es nicht.",
            ),
            Modifier.padding(top = 8.dp), color = Dim, fontSize = 14.sp,
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.openMusicApp) { Text(tr("Open Spotify", "Spotify öffnen")) }
            OutlinedButton(onClick = { testResult = engine.remote.testVolume() }) { Text(tr("Test volume control", "Lautstärkeregelung testen")) }
        }
        if (testResult.isNotEmpty()) Text(testResult, Modifier.padding(top = 6.dp), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    } else {
        Text(
            tr(
                "The player plays audio files that are stored inside the app (tracks, backup, crossfade, automatic next track).",
                "Der Player spielt Audiodateien, die in der App gespeichert sind (Titelliste, Sicherung, Überblenden, automatisch nächster Titel).",
            ),
            Modifier.padding(top = 8.dp), color = Dim, fontSize = 14.sp,
        )
    }
}

@Composable
private fun Banner(text: String, color: Color) {
    Text(
        text,
        Modifier.fillMaxWidth().background(color, RoundedCornerShape(10.dp)).padding(12.dp),
        color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp,
    )
}

@Composable
private fun NowPanel(engine: PlayerEngine, state: AppState, tick: Int, compact: Boolean) {
    @Suppress("UNUSED_EXPRESSION") tick
    val now = engine.now()
    val color = when (now.state) {
        "PLAYING" -> PlayGreen
        "FADING OUT" -> FadeOrange
        "PAUSED" -> PauseBlue
        else -> Color(0xFF444444)
    }
    // The flash shows the last action for a moment, as feedback that the pedal worked.
    var flashVisible by remember { mutableStateOf(false) }
    LaunchedEffect(state.flashId) {
        if (state.flashId == 0) return@LaunchedEffect
        flashVisible = true
        delay(1000)
        flashVisible = false
    }
    val flashAlpha by animateFloatAsState(if (flashVisible) 1f else 0f, tween(if (flashVisible) 0 else 500), label = "flash")
    val layer2 = state.effectiveLayer == 2

    Column(
        Modifier.fillMaxWidth()
            .border(3.dp, if (layer2) LayerPurple else Color.Transparent, RoundedCornerShape(16.dp))
            .background(Panel, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = if (compact) 10.dp else 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stateText(now.state),
                Modifier.background(color, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
                color = if (now.state == "STOPPED") Color.White else Color.Black,
                fontWeight = FontWeight.ExtraBold, fontSize = 17.sp,
            )
            if (layer2) Chip(tr("LAYER 2", "EBENE 2"), LayerPurple, filled = true)
            Spacer(Modifier.weight(1f))
            Text(state.flashText, Modifier.alpha(flashAlpha), fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1)
        }
        Text(
            now.title, Modifier.padding(top = 8.dp),
            fontSize = if (compact) 28.sp else 34.sp, fontWeight = FontWeight.Bold, lineHeight = if (compact) 31.sp else 38.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (!now.remote) Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(fmt(now.positionMs), fontSize = 30.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.weight(1f))
            Text("-" + fmt(now.durationMs - now.positionMs), fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        if (!now.remote) LinearProgressIndicator(
            progress = { if (now.durationMs > 0) (now.positionMs.toFloat() / now.durationMs).coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth().height(10.dp).padding(vertical = 2.dp),
            color = if (now.state == "STOPPED") PlayGreen else color,
            trackColor = Line,
        )
        if (!now.remote) Text(now.nextLabel, Modifier.padding(top = 4.dp), color = Dim, fontSize = 17.sp, maxLines = 1)
        if (!now.remote && engine.tracks.isNotEmpty()) Text(tr("Track ${engine.current + 1} of ${engine.tracks.size}", "Titel ${engine.current + 1} von ${engine.tracks.size}"), color = Dim, fontSize = 13.sp)
    }
}

/** The on-screen buttons. With [rowHeight] null they share the height they are given. */
@Composable
private fun Pads(engine: PlayerEngine, state: AppState, modifier: Modifier, rowHeight: Dp?) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in PAD_ORDER.chunked(2)) {
            Row(
                Modifier.fillMaxWidth().then(if (rowHeight != null) Modifier.height(rowHeight) else Modifier.weight(1f)),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (a in row) PadButton(a, state, Modifier.weight(1f).fillMaxHeight()) { engine.run(a, "screen") }
            }
        }
    }
}

@Composable
private fun PadButton(a: Action, state: AppState, modifier: Modifier, onClick: () -> Unit) {
    val layerOn = state.effectiveLayer == 2
    val (container, border) = when (a) {
        Action.PLAY_PAUSE, Action.PLAY, Action.FADE_IN -> Color(0xFF16301F) to Color(0xFF1D6B3D)
        Action.FADE_OUT -> Color(0xFF30230A) to Color(0xFF7A5410)
        Action.STOP -> Color(0xFF2E110E) to Color(0xFF7A2218)
        Action.LAYER_TOGGLE, Action.LAYER_ONCE ->
            if (layerOn) LayerPurple to LayerPurple else Color(0xFF1E1530) to Color(0xFF5B3D8A)
        else -> Color(0xFF222222) to Color(0xFF3A3A3A)
    }
    Button(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(2.dp, border),
        contentPadding = PaddingValues(4.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = if (layerOn && a == Action.LAYER_TOGGLE) Color.Black else Color.White,
        ),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(a.sym, fontSize = 28.sp)
            Text(a.shortT, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun TrackList(engine: PlayerEngine, onDelete: (Int) -> Unit) {
    // Reading the version makes this list redraw when a track starts or stops playing.
    @Suppress("UNUSED_EXPRESSION") engine.version
    if (engine.tracks.isEmpty()) {
        Text(tr("No tracks yet. Use \"Add files\" or \"Add folder\".", "Noch keine Titel. „Dateien hinzufügen“ oder „Ordner hinzufügen“ benutzen."), color = Dim)
        return
    }
    engine.tracks.forEachIndexed { i, t ->
        val selected = i == engine.current
        val playing = engine.isTrackPlaying(t.id)
        val bad = t.id in engine.problems
        // Two lines: the title gets the whole width (the edit buttons used to squeeze it into a
        // column of single letters on a narrow phone); the edit buttons show only for the selected track.
        Column(
            Modifier.fillMaxWidth()
                .background(if (selected) Color(0xFF1B2A1F) else Color.Transparent, RoundedCornerShape(10.dp))
                .clickable { engine.select(i) }
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (selected) "▶ ${i + 1}" else "${i + 1}", Modifier.widthIn(min = 44.dp), color = if (selected) PlayGreen else Dim, fontSize = 17.sp, maxLines = 1)
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        t.name, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (bad) StopRed else if (playing) PlayGreen else Color.White,
                        fontWeight = if (playing) FontWeight.Bold else FontWeight.Normal,
                    )
                    if (bad) Text(tr("⚠ file missing or not playable", "⚠ Datei fehlt oder nicht abspielbar"), color = StopRed, fontSize = 12.sp)
                }
                Text(if (t.durationMs > 0) fmt(t.durationMs) else "", color = Dim, fontFamily = FontFamily.Monospace, maxLines = 1)
            }
            if (selected) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { engine.moveTrack(i, -1) }) { Text(tr("↑ up", "↑ hoch")) }
                    TextButton(onClick = { engine.moveTrack(i, +1) }) { Text(tr("↓ down", "↓ runter")) }
                    TextButton(onClick = { onDelete(i) }) { Text(tr("✕ remove", "✕ entfernen"), color = StopRed) }
                }
            }
        }
    }
}

/** Helps to find out whether choppy sound comes from the player or from the Bluetooth link. */
@Composable
private fun DiagnosticsSection(state: AppState, engine: PlayerEngine, tick: Int) {
    val context = LocalContext.current
    val outputs = remember(tick / 10) { outputDevicesText(context) }
    val format = remember(tick / 5, engine.version) { engine.audioFormatText() }
    Text(
        tr("Underruns of the player: ${state.underruns}", "Aussetzer des Players: ${state.underruns}"),
        fontSize = 20.sp, fontWeight = FontWeight.Bold, color = if (state.underruns > 0) FadeOrange else Color.White,
    )
    if (state.lastUnderrunAt > 0) {
        val at = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(state.lastUnderrunAt))
        Text(tr("last one at $at", "zuletzt um $at"), color = Dim, fontSize = 14.sp)
    }
    OutlinedButton(onClick = { state.underruns = 0; state.lastUnderrunAt = 0L }) { Text(tr("Reset counter", "Zähler zurücksetzen")) }
    Text(tr("Audio outputs available: $outputs", "Verfügbare Audio-Ausgänge: $outputs"), Modifier.padding(top = 8.dp), fontSize = 15.sp)
    Text(tr("Format of the selected track: $format", "Format des gewählten Titels: $format"), fontSize = 15.sp)
    if (outputs.contains("Bluetooth") && state.keyboards.isNotEmpty()) {
        Text(
            tr(
                "Bluetooth headphones and the Bluetooth pedal are both active. They share the same radio band (2.4 GHz) and can disturb each other.",
                "Bluetooth-Kopfhörer und das Bluetooth-Pedal sind beide aktiv. Sie teilen sich dasselbe Funkband (2,4 GHz) und können sich gegenseitig stören.",
            ),
            Modifier.padding(top = 6.dp), color = FadeOrange, fontSize = 14.sp,
        )
    }
    Text(
        tr(
            "How to read this: play a track for a few minutes. If you hear dropouts but the counter stays at 0, the player delivered " +
                "the audio in time and the cause is the Bluetooth link or the headphones. Compare: phone speaker only; headphones with " +
                "the pedal switched off; wired headphones. If the counter rises together with the dropouts, the phone could not keep " +
                "up: close other apps and try the file in a lower bitrate.",
            "So liest man das: einen Titel einige Minuten spielen. Hört man Aussetzer, aber der Zähler bleibt bei 0, hat der Player " +
                "den Ton rechtzeitig geliefert, und die Ursache liegt in der Bluetooth-Verbindung oder im Kopfhörer. Vergleichen: nur " +
                "Handy-Lautsprecher; Kopfhörer mit ausgeschaltetem Pedal; Kopfhörer am Kabel. Steigt der Zähler zusammen mit den " +
                "Aussetzern, kommt das Handy nicht hinterher: andere Apps schließen und die Datei mit niedrigerer Bitrate probieren.",
        ),
        Modifier.padding(top = 8.dp), color = Dim, fontSize = 13.sp,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MappingSection(state: AppState, input: PedalInput) {
    Text(
        tr(
            "Tap Learn, then press one pedal or two pedals at the same time. Layer 2 only overrides layer 1: " +
                "an input without an entry in layer 2 does what it does in layer 1. The defaults follow the " +
                "M-VAVE Chocolate modes \"Keyboard A\" (arrow keys) and \"Keyboard B\" (Page Up, Page Down, Space, Enter), " +
                "and the letters A, B, C, D (same order as Keyboard B).",
            "Auf „Lernen“ tippen, dann ein Pedal oder zwei Pedale gleichzeitig drücken. Ebene 2 überschreibt nur Ebene 1: " +
                "Eine Eingabe ohne Eintrag in Ebene 2 macht dasselbe wie in Ebene 1. Die Standardwerte folgen den " +
                "M-VAVE-Chocolate-Modi „Keyboard A“ (Pfeiltasten) und „Keyboard B“ (Bild↑, Bild↓, Leertaste, Enter) " +
                "sowie den Buchstaben A, B, C, D (gleiche Reihenfolge wie Keyboard B).",
        ),
        color = Dim, fontSize = 14.sp,
    )
    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (n in 1..2) {
            val on = state.editLayer == n
            Button(
                onClick = { state.editLayer = n },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (on) LayerPurple else Color(0xFF262626),
                    contentColor = if (on) Color.Black else Color.White,
                ),
            ) { Text(tr("Layer $n", "Ebene $n"), fontWeight = if (on) FontWeight.ExtraBold else FontWeight.Normal) }
        }
    }
    val map = state.bindingsOf(state.editLayer)
    for (a in Action.entries) {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${a.sym}  ${a.labelT}", Modifier.weight(1f), fontSize = 16.sp)
                OutlinedButton(onClick = { input.startLearn(a) }) { Text(tr("Learn", "Lernen")) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val keys = map.filterValues { it == a.id }.keys.sorted()
                if (keys.isEmpty()) Text(tr("none", "keine"), color = Dim, fontSize = 13.sp)
                for (k in keys) {
                    Row(
                        Modifier.background(Color(0xFF222222), RoundedCornerShape(6.dp)).padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(k, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                        Text("  ✕  ", Modifier.clickable { state.removeBinding(state.editLayer, k) }.padding(vertical = 8.dp), color = Dim)
                    }
                }
            }
        }
    }
    TextButton(onClick = { state.resetBindings() }) { Text(tr("Reset both layers to defaults", "Beide Ebenen auf Standard zurücksetzen")) }
}

@Composable
private fun SettingsSection(state: AppState) {
    val context = LocalContext.current
    val s = state.settings
    // Language: "auto" follows the phone's language.
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(tr("Language", "Sprache"), Modifier.weight(1f))
        for ((mode, label) in listOf("auto" to tr("Auto", "Auto"), "de" to "Deutsch", "en" to "English")) {
            val on = Lang.mode == mode
            Button(
                onClick = { state.setLanguage(mode) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (on) PlayGreen else Color(0xFF262626),
                    contentColor = if (on) Color.Black else Color.White,
                ),
            ) { Text(label, fontSize = 14.sp, fontWeight = if (on) FontWeight.ExtraBold else FontWeight.Normal) }
        }
    }
    Stepper(tr("Fade-out duration", "Ausblenden: Dauer"), "%.1f s".format(s.fadeSeconds),
        { state.updateSettings(s.copy(fadeSeconds = (s.fadeSeconds - 0.5f).coerceAtLeast(0.5f))) },
        { state.updateSettings(s.copy(fadeSeconds = (s.fadeSeconds + 0.5f).coerceAtMost(30f))) })
    Stepper(tr("Fade-in duration (0 = none on Play)", "Einblenden: Dauer (0 = keins bei Play)"), if (s.fadeInSeconds == 0f) tr("off", "aus") else "%.1f s".format(s.fadeInSeconds),
        { state.updateSettings(s.copy(fadeInSeconds = (s.fadeInSeconds - 0.5f).coerceAtLeast(0f))) },
        { state.updateSettings(s.copy(fadeInSeconds = (s.fadeInSeconds + 0.5f).coerceAtMost(10f))) })
    Stepper(tr("Window for two pedals together", "Zeitfenster für zwei Pedale zugleich"), "${s.chordMs} ms",
        { state.updateSettings(s.copy(chordMs = (s.chordMs - 10).coerceAtLeast(20))) },
        { state.updateSettings(s.copy(chordMs = (s.chordMs + 10).coerceAtMost(400))) })
    Stepper(tr("Ignore a repeated press within", "Wiederholten Tritt ignorieren innerhalb"), "${s.debounceMs} ms",
        { state.updateSettings(s.copy(debounceMs = (s.debounceMs - 10).coerceAtLeast(0))) },
        { state.updateSettings(s.copy(debounceMs = (s.debounceMs + 10).coerceAtMost(1000))) })
    Stepper(tr("Return to layer 1 after idle (0 = never)", "Zurück zu Ebene 1 nach Ruhe (0 = nie)"), if (s.layerTimeoutSec == 0) tr("never", "nie") else "${s.layerTimeoutSec} s",
        { state.updateSettings(s.copy(layerTimeoutSec = (s.layerTimeoutSec - 1).coerceAtLeast(0))) },
        { state.updateSettings(s.copy(layerTimeoutSec = (s.layerTimeoutSec + 1).coerceAtMost(120))) })
    if (!s.remoteMode) {
        Toggle(tr("Next/Previous while playing starts the new track at once", "Weiter/Zurück während der Wiedergabe startet den neuen Titel sofort"), s.switchWhilePlaying) {
            state.updateSettings(s.copy(switchWhilePlaying = it))
        }
        Toggle(tr("Crossfade on Next/Previous while playing", "Überblenden bei Weiter/Zurück während der Wiedergabe"), s.crossfadeEnabled) {
            state.updateSettings(s.copy(crossfadeEnabled = it))
        }
        if (s.crossfadeEnabled) {
            Stepper(tr("Crossfade length", "Überblendzeit"), "%.1f s".format(s.crossfadeSeconds),
                { state.updateSettings(s.copy(crossfadeSeconds = (s.crossfadeSeconds - 0.5f).coerceAtLeast(0.5f))) },
                { state.updateSettings(s.copy(crossfadeSeconds = (s.crossfadeSeconds + 0.5f).coerceAtMost(15f))) })
            Text(
                tr(
                    "The crossfade only applies while a track plays and the setting \"Next/Previous while playing starts the new track at once\" is on.",
                    "Das Überblenden gilt nur, solange ein Titel spielt und „Weiter/Zurück während der Wiedergabe startet den neuen Titel sofort“ eingeschaltet ist.",
                ),
                color = Dim, fontSize = 13.sp,
            )
        }
        Toggle(tr("Start the next track automatically at the end of a track", "Nächsten Titel am Ende eines Titels automatisch starten"), s.autoAdvance) {
            state.updateSettings(s.copy(autoAdvance = it))
        }
        if (s.autoAdvance) {
            Text(
                tr(
                    "With the crossfade switched on, the next track starts one crossfade length before the end (at most half of a short track). Without it, the next track starts when the current one ends.",
                    "Bei eingeschaltetem Überblenden beginnt der nächste Titel eine Überblendzeit vor dem Ende (bei kurzen Titeln höchstens die halbe Länge). Ohne Überblenden startet er, wenn der aktuelle endet.",
                ),
                color = Dim, fontSize = 13.sp,
            )
        }
        Toggle(tr("After a track ends or fades out, select the next track", "Nach Ende oder Ausblenden den nächsten Titel auswählen"), s.cueNextAfterStop) {
            state.updateSettings(s.copy(cueNextAfterStop = it))
        }
    }
    Toggle(tr("Reconnect the pedal automatically after a Bluetooth dropout", "Pedal nach einem Bluetooth-Abbruch automatisch wieder verbinden"), s.autoReconnect) {
        state.updateSettings(s.copy(autoReconnect = it))
        (context.applicationContext as app.pedalplayer.PedalPlayerApp).link.update()
    }
    Text(
        tr(
            "The player keeps a Bluetooth reconnect request open for the paired pedal. It does not touch the audio. " +
                "Watching: ${state.reconnectWatching.joinToString().ifEmpty { "–" }}",
            "Der Player hält für das gekoppelte Pedal eine Bluetooth-Wiederverbindungsanfrage offen. Den Ton berührt das nicht. " +
                "Beobachtet: ${state.reconnectWatching.joinToString().ifEmpty { "–" }}",
        ),
        color = Dim, fontSize = 13.sp,
    )
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        OutlinedButton(onClick = onMinus) { Text("−") }
        Text(value, Modifier.width(76.dp), textAlign = TextAlign.Center, fontFamily = FontFamily.Monospace)
        OutlinedButton(onClick = onPlus) { Text("+") }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LearnOverlay(action: Action, layerNo: Int, keys: String, onCancel: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color(0xE6000000)).clickable(enabled = false) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.background(Panel, RoundedCornerShape(16.dp)).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(tr("Layer $layerNo: press the pedal(s) for", "Ebene $layerNo: Pedal(e) drücken für"), fontSize = 18.sp)
            Text(action.labelT, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(keys.ifEmpty { tr("waiting …", "warte …") }, Modifier.padding(vertical = 16.dp), fontSize = 24.sp, fontFamily = FontFamily.Monospace)
            TextButton(onClick = onCancel) { Text(tr("Cancel", "Abbrechen")) }
        }
    }
}
