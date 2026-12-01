package app.pedalplayer

import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** One audio file of the setlist, copied into the app's private storage. */
data class Track(val id: String, val name: String, val file: File, val durationMs: Long)

/** What the "now playing" panel shows. */
data class NowInfo(
    val state: String, // PLAYING, FADING OUT, PAUSED, STOPPED
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val nextLabel: String,
    val remote: Boolean = false, // remote mode: the music plays in another app, so no times
)

/**
 * Plays the setlist. All methods must be called on the main thread.
 *
 * Three "decks" (ExoPlayer instances) exist, so a track that fades out can keep fading
 * while the next one already starts. Fades change the player volume in small steps
 * along an equal-power curve.
 *
 * Deliberate choices for stage use:
 * - Audio focus is not requested: another app or a notification never pauses or ducks the music.
 * - "Becoming noisy" (headphones or cable unplugged) does not pause playback.
 * - Imported files are copied into the app, so moving or deleting the originals does no harm.
 */
@OptIn(UnstableApi::class)
class PlayerEngine(private val context: Context, private val state: AppState) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val tracksDir = File(context.filesDir, "tracks").apply { mkdirs() }
    private val setlistFile = File(context.filesDir, "setlist.json")

    /** Remote mode (music from another app such as Spotify): see [RemoteMedia]. */
    val remote = RemoteMedia(context, state)

    val tracks = mutableStateListOf<Track>()
    var current by mutableIntStateOf(0)
        private set

    /** Increased on every change of playback state, so the screen redraws. */
    var version by mutableIntStateOf(0)
        private set

    private fun bump() {
        version++
    }

    inner class Deck(val player: ExoPlayer) {
        var trackId: String? = null
        var fading = false
        var token = 0
        var stepper: Runnable? = null
        var retried = false
        var lastPos = 0L
        var stalledSince = 0L
        var stallReported = false

        /** Playing or about to play (buffering counts, so the state does not flicker). */
        val active: Boolean
            get() = player.playWhenReady &&
                player.playbackState != Player.STATE_ENDED &&
                player.playbackState != Player.STATE_IDLE

        init {
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) onEnded(this@Deck)
                    bump()
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) = bump()

                override fun onPlayerError(error: PlaybackException) {
                    val track = tracks.firstOrNull { it.id == trackId }
                    val name = track?.name ?: "track"
                    cancelRamp(this@Deck)
                    // One silent retry (decoder or output hiccup); a missing file is not retried.
                    if (!retried && track != null && track.file.exists()) {
                        retried = true
                        val pos = player.currentPosition
                        val wasPlaying = player.playWhenReady
                        state.log("retrying \"$name\" after ${error.errorCodeName}")
                        // A fade that was running is cancelled: without this the retry could resume at volume 0.
                        token++
                        fading = false
                        player.volume = 1f
                        player.prepare()
                        player.seekTo(pos)
                        player.playWhenReady = wasPlaying
                        bump()
                        return
                    }
                    fading = false
                    track?.let { if (it.id !in problems) problems.add(it.id) }
                    state.showError(tr("Cannot play \"$name\" (${error.errorCodeName})", "„$name“ lässt sich nicht abspielen (${error.errorCodeName})"), error)
                    bump()
                }
            })
        }
    }

    /**
     * Audio output with a larger buffer than the default (8 times the minimum instead of 4). A bigger
     * buffer lets the player ride out short delays; it cannot fix a disturbed Bluetooth link. The
     * price is a slightly longer start (a few milliseconds more) and a little more memory.
     */
    private val renderersFactory = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioTrackBufferSizeProvider(DefaultAudioTrackBufferSizeProvider.Builder().setPcmBufferMultiplicationFactor(8).build())
                .build()
    }

    /** Counts audio underruns: the audio output ran dry because the player did not deliver data in time. */
    private val underrunListener = object : AnalyticsListener {
        override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            state.underruns++
            state.lastUnderrunAt = System.currentTimeMillis()
            state.log("audio underrun #${state.underruns} (buffer $bufferSizeMs ms, $elapsedSinceLastFeedMs ms since last data)")
        }
    }

    /**
     * Three decks: the playing track, one that fades out, and one more, so that pressing Next twice
     * during a crossfade never has to cut a track that is still audible (an audible click).
     */
    private val decks: List<Deck> = List(3) { Deck(buildPlayer()) }

    private fun buildPlayer(): ExoPlayer =
        ExoPlayer.Builder(context, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ false,
            )
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .also { it.addAnalyticsListener(underrunListener) }

    // ---------- Helpers ----------

    /** Ids of tracks that are missing on disk or cannot be played; the list shows them in red. */
    val problems = mutableStateListOf<String>()

    /** Selects a track and remembers the choice, so a restart or a crash returns to it. */
    private fun chooseTrack(i: Int) {
        current = i
        state.saveCurrentId(tracks.getOrNull(i)?.id)
    }

    fun currentTrack(): Track? = tracks.getOrNull(current)

    /** Format of the audio that plays or is selected, for example "mpeg · 44.1 kHz · 2 ch", or "–". */
    fun audioFormatText(): String {
        val deck = activeDeck() ?: fadingDeck() ?: currentTrack()?.let { deckWith(it.id) } ?: return "–"
        val f = deck.player.audioFormat ?: return "–"
        val parts = mutableListOf<String>()
        f.sampleMimeType?.removePrefix("audio/")?.let { parts += it }
        if (f.sampleRate > 0) parts += "%.1f kHz".format(f.sampleRate / 1000.0)
        if (f.channelCount > 0) parts += "${f.channelCount} ch"
        if (f.bitrate > 0) parts += "${f.bitrate / 1000} kbit/s"
        return if (parts.isEmpty()) "–" else parts.joinToString(" · ")
    }
    private fun deckWith(id: String) = decks.firstOrNull { it.trackId == id }
    private fun activeDeck() = decks.firstOrNull { it.active && !it.fading }
    private fun fadingDeck() = decks.firstOrNull { it.active && it.fading }
    fun anyPlaying() = decks.any { it.active }
    fun isTrackPlaying(id: String) = deckWith(id)?.active == true

    private fun load(deck: Deck, track: Track) {
        cancelRamp(deck)
        deck.token++
        deck.fading = false
        deck.retried = false
        deck.player.setMediaItem(MediaItem.fromUri(Uri.fromFile(track.file)))
        deck.player.prepare()
        deck.player.volume = 1f
        deck.trackId = track.id
    }

    /** Load the selected track into an idle deck, so Play starts without delay. */
    private fun preload() {
        val t = currentTrack() ?: return
        if (deckWith(t.id) != null) return
        val idle = decks.firstOrNull { !it.active } ?: return
        load(idle, t)
    }

    private fun cancelRamp(d: Deck) {
        d.stepper?.let(main::removeCallbacks)
        d.stepper = null
    }

    /** Change the volume from [from] to [to] over [seconds] along an equal-power curve. */
    private fun ramp(d: Deck, from: Float, to: Float, seconds: Float, onEnd: (() -> Unit)? = null) {
        cancelRamp(d)
        val start = SystemClock.uptimeMillis()
        val durMs = max(seconds * 1000f, 30f)
        val step = object : Runnable {
            override fun run() {
                val t = ((SystemClock.uptimeMillis() - start) / durMs).coerceIn(0f, 1f)
                d.player.volume = if (to < from) {
                    to + (from - to) * cos(t * PI / 2).toFloat()
                } else {
                    from + (to - from) * sin(t * PI / 2).toFloat()
                }
                if (t >= 1f) {
                    d.stepper = null
                    onEnd?.invoke()
                } else {
                    main.postDelayed(this, 16)
                }
            }
        }
        d.stepper = step
        main.post(step)
    }

    /** Start or resume [track]; every other deck that plays and does not fade stops. */
    /**
     * Start or resume [track]; every other deck that plays and does not fade stops. With
     * [crossfadeSeconds] the other deck fades out over that time instead of stopping at once
     * (the caller passes the same value as [fadeInOverride], so the new track fades in meanwhile).
     */
    private fun startTrack(track: Track, fromStart: Boolean, fadeInOverride: Float? = null, crossfadeSeconds: Float? = null) {
        var d = deckWith(track.id)
        if (d == null) {
            // Prefer an idle deck that holds no other selected track; if all decks are busy (several
            // crossfades at once), reuse the quietest one that is fading out.
            d = decks.firstOrNull { !it.active && it.trackId != currentTrack()?.id }
                ?: decks.firstOrNull { !it.active }
                ?: decks.filter { it.fading }.minByOrNull { it.player.volume }
                ?: decks.minBy { it.player.volume }
            load(d, track)
        }
        for (o in decks) if (o !== d && o.active && !o.fading) silence(o, crossfadeSeconds ?: 0.03f, reset = true)
        cancelRamp(d)
        d.token++
        d.fading = false
        if (d.player.playbackState == Player.STATE_IDLE) d.player.prepare()
        if (fromStart || d.player.playbackState == Player.STATE_ENDED) d.player.seekTo(0)
        // fadeInOverride forces a fade-in ("Fade in" action); otherwise the setting applies,
        // and only to a track that starts at 0:00.
        val fadeIn = fadeInOverride ?: state.settings.fadeInSeconds
        val fades = if (fadeInOverride != null) fadeIn > 0f else fadeIn > 0f && d.player.currentPosition < 50
        if (fades) {
            d.player.volume = 0f
            ramp(d, 0f, 1f, fadeIn)
        } else {
            // A very short fade-in avoids a click at the start or at a resume from pause.
            d.player.volume = 0f
            ramp(d, 0f, 1f, 0.03f)
        }
        d.player.play()
        bump()
    }

    /** Bring a deck to silence over [seconds], then pause it (and go back to the start if [reset]). */
    private fun silence(d: Deck, seconds: Float, reset: Boolean, onDone: (() -> Unit)? = null) {
        val token = ++d.token
        d.fading = seconds > 0.1f
        ramp(d, d.player.volume, 0f, seconds) {
            if (d.token != token) return@ramp
            d.player.pause()
            if (reset) d.player.seekTo(0)
            // The volume stays at 0 on purpose: setting it back to 1 right after pause() would let the tail of
            // audio that is still in the output buffer play at full volume (an audible plop). startTrack()
            // raises it again with a short ramp.
            d.fading = false
            onDone?.invoke()
            bump()
        }
        bump()
    }

    private fun onEnded(d: Deck) {
        cancelRamp(d)
        d.player.pause()
        d.player.seekTo(0)
        d.fading = false
        // Natural end of the selected track with "start the next track automatically" on (and no
        // crossfade that already did it): start the next track at once.
        if (state.settings.autoAdvance && d.trackId == currentTrack()?.id && !anyPlaying() && current < tracks.size - 1) {
            advance(null)
            return
        }
        afterStop(d)
    }

    /** Selects the next track and starts it; with [crossfadeSeconds] the playing track fades out meanwhile. */
    private fun advance(crossfadeSeconds: Float?) {
        chooseTrack(current + 1)
        val next = tracks[current]
        state.log("automatic next track: \"${next.name}\"" + (crossfadeSeconds?.let { " with a crossfade of $it s" } ?: ""))
        startTrack(next, fromStart = true, fadeInOverride = crossfadeSeconds, crossfadeSeconds = crossfadeSeconds)
        state.flash("⏭  " + tr("Next track (automatic)", "Nächster Titel (automatisch)"))
        bump()
    }

    /**
     * Every 100 ms: with automatic next track and crossfade both on, start the next track one
     * crossfade length before the end of the playing one (at most half of a short track).
     */
    private val advanceWatcher = object : Runnable {
        override fun run() {
            try {
                checkAutoAdvance()
            } catch (t: Throwable) {
                Log.e("PedalPlayer", "auto-advance", t)
            }
            main.postDelayed(this, 100)
        }
    }

    private fun checkAutoAdvance() {
        val s = state.settings
        if (!s.autoAdvance || !s.crossfadeEnabled) return
        val d = activeDeck() ?: return
        if (d.trackId != currentTrack()?.id || current >= tracks.size - 1) return
        val duration = d.player.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        val crossfadeMs = minOf((s.crossfadeSeconds * 1000).toLong(), duration / 2)
        val remaining = duration - d.player.currentPosition
        if (remaining in 1..crossfadeMs) advance(crossfadeMs / 1000f)
    }

    /** After a track ended or was faded out: select the next one (setting). */
    private fun afterStop(d: Deck) {
        if (!state.settings.cueNextAfterStop) return
        if (d.trackId != currentTrack()?.id) return
        if (anyPlaying()) return
        if (current < tracks.size - 1) {
            chooseTrack(current + 1)
            preload()
        }
        bump()
    }

    // ---------- Actions ----------

    /** Run an action and report it on screen and in the log. */
    fun run(action: Action, source: String) {
        val note = try {
            if (state.settings.remoteMode) remote.run(action) else when (action) {
                Action.PLAY -> play()
                Action.FADE_IN -> fadeIn()
                Action.PLAY_PAUSE -> playPause()
                Action.FADE_OUT -> fadeOut()
                Action.STOP -> stopAll()
                Action.PREV -> move(-1)
                Action.NEXT -> move(+1)
                Action.RESTART -> restart()
                Action.LAYER_TOGGLE -> {
                    state.toggleLayer()
                    tr("layer ${state.layer}", "Ebene ${state.layer}")
                }
                Action.LAYER_ONCE -> {
                    state.armLayerOnce()
                    tr("next press: layer 2", "nächster Tritt: Ebene 2")
                }
            }
        } catch (t: Throwable) {
            state.showError(tr("${action.short} failed: ${t.message}", "${action.shortDe} fehlgeschlagen: ${t.message}"), t)
            null
        }
        val suffix = note?.let { " ($it)" } ?: ""
        state.flash("${action.sym}  ${action.shortT}$suffix")
        state.log("→ ${action.label}$suffix${if (source != "pedal") " [$source]" else ""}")
        bump()
    }

    private fun play(): String? {
        val t = currentTrack() ?: return tr("no tracks", "keine Titel")
        val d = deckWith(t.id)
        if (d != null && d.active && !d.fading) return tr("already playing", "spielt schon")
        startTrack(t, fromStart = false) // during a fade: cancels the fade
        return null
    }

    private fun fadeIn(): String? {
        val t = currentTrack() ?: return tr("no tracks", "keine Titel")
        val d = deckWith(t.id)
        if (d != null && d.active && !d.fading) return tr("already playing", "spielt schon")
        // Duration: the fade-in setting, or the fade-out duration when the fade-in setting is 0.
        val s = state.settings
        startTrack(t, fromStart = false, fadeInOverride = if (s.fadeInSeconds > 0f) s.fadeInSeconds else s.fadeSeconds)
        return null
    }

    private fun playPause(): String? {
        val t = currentTrack() ?: return tr("no tracks", "keine Titel")
        val d = deckWith(t.id)
        if (d != null && d.active && !d.fading) {
            silence(d, 0.03f, reset = false)
            return tr("paused", "pausiert")
        }
        startTrack(t, fromStart = false)
        return null
    }

    private fun fadeOut(): String? {
        activeDeck()?.let { d ->
            silence(d, state.settings.fadeSeconds, reset = true) { afterStop(d) }
            return null
        }
        fadingDeck()?.let { d -> // second press during a fade: stop at once
            silence(d, 0.03f, reset = true) { afterStop(d) }
            return tr("stopped", "gestoppt")
        }
        return tr("nothing playing", "nichts spielt")
    }

    fun stopAll(): String? {
        for (d in decks) if (d.active) silence(d, 0.03f, reset = true)
        return null
    }

    private fun move(delta: Int): String? {
        if (tracks.isEmpty()) return tr("no tracks", "keine Titel")
        val target = (current + delta).coerceIn(0, tracks.size - 1)
        if (target == current) return if (delta > 0) tr("last track", "letzter Titel") else tr("first track", "erster Titel")
        val oldDeck = currentTrack()?.let { deckWith(it.id) }
        val wasPlaying = oldDeck != null && oldDeck.active && !oldDeck.fading
        if (oldDeck != null && !oldDeck.active) oldDeck.player.seekTo(0) // a paused track starts fresh
        chooseTrack(target)
        if (state.settings.switchWhilePlaying && wasPlaying) {
            val cf = if (state.settings.crossfadeEnabled) state.settings.crossfadeSeconds else null
            if (cf != null) state.log("crossfade to \"${tracks[current].name}\" over $cf s")
            startTrack(tracks[current], fromStart = true, fadeInOverride = cf, crossfadeSeconds = cf)
        }
        else preload()
        return null
    }

    private fun restart(): String? {
        val t = currentTrack() ?: return tr("no tracks", "keine Titel")
        startTrack(t, fromStart = true)
        return null
    }

    /** Select a track by tapping it (refused in show mode while music plays). */
    fun select(index: Int) {
        if (index !in tracks.indices) return
        if (state.showMode && activeDeck() != null) return
        chooseTrack(index)
        preload()
        bump()
    }

    fun now(): NowInfo {
        if (state.settings.remoteMode) {
            val st = when {
                remote.fadingOut -> "FADING OUT"
                remote.playing() -> "PLAYING"
                else -> "PAUSED"
            }
            return NowInfo(st, tr("Spotify / music app", "Spotify / Musik-App"), 0, 0, "", remote = true)
        }
        val d = activeDeck() ?: fadingDeck() ?: currentTrack()?.let { deckWith(it.id) }
        val track = tracks.firstOrNull { it.id == d?.trackId } ?: currentTrack()
        val pos = d?.player?.currentPosition ?: 0L
        val dur = d?.player?.duration?.takeIf { it != C.TIME_UNSET } ?: track?.durationMs ?: 0L
        val st = when {
            d != null && d.active && d.fading -> "FADING OUT"
            d != null && d.active -> "PLAYING"
            d != null && pos > 50 -> "PAUSED"
            else -> "STOPPED"
        }
        val selectedDiffers = track != null && track.id != currentTrack()?.id
        val next = if (selectedDiffers) currentTrack() else tracks.getOrNull(current + 1)
        val nextLabel = "${if (selectedDiffers) tr("Selected", "Gewählt") else tr("Next", "Weiter")}: ${next?.name ?: "–"}"
        return NowInfo(st, track?.name ?: tr("No tracks loaded", "Keine Titel geladen"), pos, dur, nextLabel)
    }

    // ---------- Setlist storage ----------

    fun loadSetlist() {
        tracks.clear()
        problems.clear()
        val fromMain = readSetlist(setlistFile)
        val loaded = fromMain ?: readSetlist(File(setlistFile.path + ".bak")) ?: rebuildFromFiles()
        tracks.addAll(loaded)
        checkFiles()
        val saved = state.savedCurrentId()
        current = tracks.indexOfFirst { it.id == saved }.coerceAtLeast(0)
        preload()
        bump()
    }

    /** Tracks of one setlist file, or null when the file is missing or damaged. Missing audio files are kept and flagged. */
    private fun readSetlist(f: File): List<Track>? = try {
        if (!f.exists()) {
            null
        } else {
            val arr = JSONObject(f.readText()).getJSONArray("tracks")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Track(o.getString("id"), o.getString("name"), File(tracksDir, o.getString("file")), o.optLong("durationMs"))
            }
        }
    } catch (e: Exception) {
        state.log("setlist file ${f.name} is damaged: ${e.message}")
        null
    }

    /** Last resort when both setlist files are unusable: list the audio files that are still on disk. */
    private fun rebuildFromFiles(): List<Track> {
        val files = tracksDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.sortedBy { it.name } ?: return emptyList()
        if (files.isNotEmpty()) state.showError(tr("The setlist was damaged. ${files.size} tracks were found again, but their names are lost", "Die Setlist war beschädigt. ${files.size} Titel wurden wiedergefunden, ihre Namen sind aber verloren"))
        return files.map { Track(it.nameWithoutExtension, it.nameWithoutExtension, it, readDuration(it)) }
    }

    /** Flags tracks whose audio file is gone (for example after "Clear storage"). */
    fun checkFiles() {
        for (t in tracks) if (!t.file.exists() && t.id !in problems) problems.add(t.id)
    }

    private fun setlistJson(): String {
        val arr = JSONArray()
        for (t in tracks) {
            arr.put(JSONObject().put("id", t.id).put("name", t.name).put("file", t.file.name).put("durationMs", t.durationMs))
        }
        return JSONObject().put("tracks", arr).toString(2)
    }

    private fun writeSetlistText(text: String) {
        // Write to a temporary file first, so a crash never leaves a half-written setlist,
        // and keep the previous version as ".bak".
        val tmp = File(setlistFile.path + ".tmp")
        tmp.writeText(text)
        if (setlistFile.exists()) setlistFile.copyTo(File(setlistFile.path + ".bak"), overwrite = true)
        if (!tmp.renameTo(setlistFile)) state.showError(tr("The setlist could not be saved", "Die Setlist konnte nicht gespeichert werden"))
    }

    private fun saveSetlist() = writeSetlistText(setlistJson())

    /**
     * Copy the chosen files into the app (on a background thread) and append them, sorted by
     * file name, so files named "01 …", "02 …" arrive in setlist order.
     */
    fun importTracks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        state.flash(tr("Importing ${uris.size} file(s) …", "${uris.size} Datei(en) werden importiert …"))
        io.execute {
            val added = mutableListOf<Track>()
            for (uri in uris) {
                var file: File? = null
                try {
                    val display = displayName(uri) ?: "track"
                    val ext = display.substringAfterLast('.', "").take(5).lowercase()
                    val id = UUID.randomUUID().toString()
                    file = File(tracksDir, if (ext.isNotEmpty()) "$id.$ext" else id)
                    context.contentResolver.openInputStream(uri).use { input ->
                        requireNotNull(input) { "cannot open" }
                        file.outputStream().use { input.copyTo(it) }
                    }
                    val duration = readDuration(file)
                    require(duration > 0) { tr("this does not look like a playable audio file", "das ist offenbar keine abspielbare Audiodatei") }
                    added += Track(id, display.substringBeforeLast('.'), file, duration)
                } catch (e: Exception) {
                    file?.delete()
                    main.post { state.showError(tr("\"${displayName(uri) ?: uri}\" was not added: ${e.message}", "„${displayName(uri) ?: uri}“ wurde nicht hinzugefügt: ${e.message}"), e) }
                }
            }
            added.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            main.post {
                tracks.addAll(added)
                saveSetlist()
                preload()
                state.flash(tr("Imported ${added.size} file(s)", "${added.size} Datei(en) importiert"))
                bump()
            }
        }
    }

    /** Import every audio file of a folder (chosen with the system folder picker). */
    fun importFolder(tree: Uri) {
        io.execute {
            val found = mutableListOf<Uri>()
            try {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                context.contentResolver.query(
                    children,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null, null, null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: ""
                        val mime = c.getString(2) ?: ""
                        if (mime.startsWith("audio/") || Regex("(?i).*\\.(mp3|m4a|aac|wav|ogg|opus|flac)$").matches(name)) {
                            found += DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                        }
                    }
                }
            } catch (e: Exception) {
                main.post { state.showError(tr("The folder could not be read: ${e.message}", "Der Ordner konnte nicht gelesen werden: ${e.message}"), e) }
            }
            main.post {
                if (found.isEmpty()) state.showError(tr("No audio files found in that folder", "In diesem Ordner wurden keine Audiodateien gefunden")) else importTracks(found)
            }
        }
    }

    /** Writes the setlist and all audio files into one zip file chosen by the user (a safety copy). */
    fun exportBackup(uri: Uri) {
        state.flash(tr("Saving backup …", "Sicherung wird gespeichert …"))
        val snapshot = tracks.toList()
        val json = setlistJson()
        io.execute {
            try {
                context.contentResolver.openOutputStream(uri)!!.use { out ->
                    ZipOutputStream(BufferedOutputStream(out)).use { zip ->
                        zip.setLevel(0) // audio is compressed already
                        zip.putNextEntry(ZipEntry("setlist.json"))
                        zip.write(json.toByteArray())
                        zip.closeEntry()
                        for (t in snapshot) {
                            if (!t.file.exists()) continue
                            zip.putNextEntry(ZipEntry("tracks/${t.file.name}"))
                            t.file.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                }
                main.post { state.flash(tr("Backup saved (${snapshot.size} tracks)", "Sicherung gespeichert (${snapshot.size} Titel)")) }
            } catch (e: Exception) {
                main.post { state.showError(tr("The backup failed: ${e.message}", "Die Sicherung ist fehlgeschlagen: ${e.message}"), e) }
            }
        }
    }

    /** Restores a backup written by [exportBackup]; the current setlist is replaced. */
    fun importBackup(uri: Uri) {
        state.flash(tr("Restoring backup …", "Sicherung wird wiederhergestellt …"))
        io.execute {
            try {
                var count = 0
                var setlist: String? = null
                ZipInputStream(BufferedInputStream(context.contentResolver.openInputStream(uri)!!)).use { zin ->
                    var e = zin.nextEntry
                    while (e != null) {
                        val name = e.name
                        if (name == "setlist.json") {
                            setlist = zin.readBytes().toString(Charsets.UTF_8)
                        } else if (name.startsWith("tracks/") && !e.isDirectory) {
                            val fileName = name.removePrefix("tracks/")
                            // Reject names that could write outside the tracks folder.
                            if (fileName.isNotEmpty() && '/' !in fileName && ".." !in fileName) {
                                val part = File(tracksDir, "$fileName.part")
                                part.outputStream().use { zin.copyTo(it) }
                                part.renameTo(File(tracksDir, fileName))
                                count++
                            }
                        }
                        zin.closeEntry()
                        e = zin.nextEntry
                    }
                }
                val text = requireNotNull(setlist) { tr("this file is not a Pedal Player backup", "das ist keine Pedal-Player-Sicherung") }
                JSONObject(text).getJSONArray("tracks") // must parse before it replaces the setlist
                main.post {
                    stopAll()
                    writeSetlistText(text)
                    loadSetlist()
                    state.flash(tr("Restored $count tracks", "$count Titel wiederhergestellt"))
                }
            } catch (e: Exception) {
                main.post { state.showError(tr("The backup could not be restored: ${e.message}", "Die Sicherung konnte nicht wiederhergestellt werden: ${e.message}"), e) }
            }
        }
    }

    fun moveTrack(index: Int, delta: Int) {
        val target = index + delta
        if (index !in tracks.indices || target !in tracks.indices) return
        val selectedId = currentTrack()?.id
        val t = tracks.removeAt(index)
        tracks.add(target, t)
        chooseTrack(tracks.indexOfFirst { it.id == selectedId }.coerceAtLeast(0))
        saveSetlist()
        bump()
    }

    fun removeTrack(index: Int) {
        val t = tracks.getOrNull(index) ?: return
        val selectedId = currentTrack()?.id
        deckWith(t.id)?.let { d ->
            cancelRamp(d)
            d.token++
            d.player.stop()
            d.player.clearMediaItems()
            d.trackId = null
            d.fading = false
        }
        tracks.removeAt(index)
        t.file.delete()
        chooseTrack(tracks.indexOfFirst { it.id == selectedId }.let { if (it < 0) index.coerceAtMost(tracks.size - 1).coerceAtLeast(0) else it })
        saveSetlist()
        preload()
        bump()
    }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun readDuration(file: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            try {
                r.release() // also after a failure, so no native decoder stays open
            } catch (_: Exception) {
            }
        }
    }

    // ---------- Watchdog ----------

    private var watchdogRuns = 0

    /**
     * Once per second: refresh the volume shown on screen, and poke a track that should
     * play but whose position does not move. After 5 s a visible warning appears, so a
     * silent failure never goes unnoticed on stage. Every 10 s the audio files are checked.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            try {
                tick()
            } catch (t: Throwable) {
                Log.e("PedalPlayer", "watchdog", t)
            }
            main.postDelayed(this, 1000)
        }
    }

    private fun tick() {
        val am = context.getSystemService(AudioManager::class.java)
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        state.volumePercent = am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / maxVol
        val now = SystemClock.elapsedRealtime()
        for (d in decks) {
            val pos = d.player.currentPosition
            if (!d.active || d.player.playbackState != Player.STATE_READY) {
                d.lastPos = pos
                d.stalledSince = 0
                continue
            }
            if (pos != d.lastPos) {
                d.lastPos = pos
                d.stalledSince = 0
                d.stallReported = false
                continue
            }
            if (d.stalledSince == 0L) d.stalledSince = now
            val stalled = now - d.stalledSince
            if (stalled > 2000) d.player.play()
            if (stalled > 5000 && !d.stallReported) {
                d.stallReported = true
                val name = tracks.firstOrNull { it.id == d.trackId }?.name ?: "track"
                state.showError(tr("Audio stalled: \"$name\"", "Ton hängt: „$name“"))
            }
        }
        remote.tick()
        if (++watchdogRuns % 10 == 0) checkFiles()
    }

    init {
        // Switching to remote mode silences the own player; switching back selects the track again.
        state.onRemoteModeChanged = { on -> if (on) stopAll() else preload() }
        main.postDelayed(watchdog, 1000)
        main.postDelayed(advanceWatcher, 100)
    }
}
