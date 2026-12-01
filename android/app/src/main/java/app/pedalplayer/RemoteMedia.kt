package app.pedalplayer

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * "Remote mode": the music is played by another app (for example Spotify) and this player only
 * works as its pedal remote. This is the default mode.
 *
 * How: the actions become media key events (play, pause, next, previous), sent with
 * [AudioManager.dispatchMediaKeyEvent]. Android hands them to the media app that played last, as
 * it does for the button on a headset. No account, registration or permission is needed, and the
 * other app stays in charge of its playlist, its offline copy and its own crossfade setting.
 *
 * Fades: the other app's audio cannot be reached, so a fade changes the phone's music volume in
 * steps (a phone has about 15 to 30 steps; coarser than the fade of the own player). It also changes
 * the volume of everything else on the music stream. Safety measures around the volume:
 * - The volume to restore is stored before a fade and put back after it, after a pressed key during
 *   a fade, and at app start and screen return ([restoreIfPending]), so a crash cannot leave the phone quiet.
 * - Every volume step is read back. If the phone refuses the change (fixed volume, a policy), the fade
 *   becomes a plain pause and a warning appears.
 * - After the pause key the player checks that the music really stopped (retries up to three times). If it
 *   did not, the volume stays at 0 instead of jumping back to full while the music still plays.
 * - After a play key it checks after 2.5 s that music plays, and warns if not (other app closed or never started).
 *
 * Not possible in this mode: crossfade between tracks, and "play again" as such (the key "previous"
 * restarts a track only after its first seconds; within them the other app jumps to the previous track).
 */
class RemoteMedia(private val context: Context, private val state: AppState) {
    private val main = Handler(Looper.getMainLooper())
    private val am = context.getSystemService(AudioManager::class.java)
    private val stream = AudioManager.STREAM_MUSIC
    private var token = 0
    private var ticker: Runnable? = null
    private var direction = 0 // 0 none, 1 fade-in running, 2 fade-out running

    /** Kind of the warning currently shown, so that it can clear itself when the cause is gone. */
    private var warningKind = ""

    /** True while a fade-out runs (shown as "fading out"). */
    val fadingOut: Boolean get() = ticker != null && direction == 2

    /** Whether any app plays music right now (as Android reports it; it lags behind a key press by up to a second). */
    fun playing(): Boolean = am.isMusicActive

    private var lastCmdAt = 0L
    private var lastCmdPlay = false

    /**
     * Like [playing], but within 1.5 s of our own play or pause key it assumes that key worked. Without this a
     * quick second press (before Android reports the change) would repeat the first command instead of reversing it.
     */
    private fun assumedPlaying(): Boolean =
        if (SystemClock.uptimeMillis() - lastCmdAt < 1500) lastCmdPlay else am.isMusicActive

    /** Whether the phone has a fixed volume (the volume cannot be changed by apps). */
    fun volumeFixed(): Boolean = am.isVolumeFixed

    /** Once per second from the engine watchdog: clears a "did not start" warning when music plays. */
    fun tick() {
        if (warningKind == "start" && playing()) clearWarning()
    }

    private fun warn(kind: String, text: String) {
        warningKind = kind
        state.remoteWarning = text
        state.log("remote: $text")
    }

    private fun clearWarning() {
        warningKind = ""
        state.remoteWarning = null
    }

    /** Puts back the volume that a fade changed (also after a crash). Does nothing while a fade runs. */
    fun restoreIfPending() {
        if (ticker != null) return
        val v = state.pendingVolume()
        if (v >= 0) {
            setVolume(v)
            state.savePendingVolume(-1)
        }
    }

    fun run(action: Action): String? = when (action) {
        Action.PLAY -> {
            cancelFade()
            if (assumedPlaying()) tr("already playing", "spielt schon") else startKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        Action.PLAY_PAUSE -> {
            val wasPlaying = assumedPlaying()
            cancelFade()
            if (wasPlaying) key(KeyEvent.KEYCODE_MEDIA_PAUSE) else startKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        Action.FADE_IN -> fadeIn()
        Action.FADE_OUT -> fadeOut()
        Action.STOP -> {
            cancelFade()
            pauseChecked { }
            tr("paused", "pausiert")
        }
        Action.NEXT -> {
            cancelFade()
            startKey(KeyEvent.KEYCODE_MEDIA_NEXT, onlyIfPlaying = true)
        }
        Action.PREV -> {
            cancelFade()
            startKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, onlyIfPlaying = true)
        }
        Action.RESTART -> {
            cancelFade()
            startKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, onlyIfPlaying = true)
            tr("previous key: restarts after a few seconds", "Zurück-Taste: startet nach einigen Sekunden neu")
        }
        Action.LAYER_TOGGLE -> {
            state.toggleLayer()
            tr("layer ${state.layer}", "Ebene ${state.layer}")
        }
        Action.LAYER_ONCE -> {
            state.armLayerOnce()
            tr("next press: layer 2", "nächster Tritt: Ebene 2")
        }
    }

    private fun key(code: Int): String? {
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            lastCmdAt = SystemClock.uptimeMillis()
            lastCmdPlay = code == KeyEvent.KEYCODE_MEDIA_PLAY
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return null
    }

    /** Sends a key that should lead to music playing, and warns if no music plays 2.5 s later. */
    private fun startKey(code: Int, onlyIfPlaying: Boolean = false): String? {
        val wasPlaying = playing()
        key(code)
        // Next/Previous on a paused player starts nothing by itself in every app; only check after a play key
        // or when music was playing before.
        if (!onlyIfPlaying || wasPlaying) expectPlaying()
        return null
    }

    private fun expectPlaying() {
        val my = token
        main.postDelayed({
            if (token != my || ticker != null) return@postDelayed
            if (playing()) {
                if (warningKind == "start") clearWarning()
            } else {
                warn("start", tr("No music is playing. Open the music app and start the playlist there.", "Es spielt keine Musik. Die Musik-App öffnen und dort die Playlist starten."))
            }
        }, 2500)
    }

    /** Sends the pause key and checks that the music stopped; up to three tries. [done] gets the result. */
    private fun pauseChecked(done: (Boolean) -> Unit) {
        var tries = 0
        val my = token
        fun attempt() {
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            tries++
            main.postDelayed({
                if (!playing()) {
                    if (warningKind == "pause") clearWarning()
                    done(true)
                } else if (tries < 3 && token == my) {
                    attempt()
                } else {
                    done(false)
                }
            }, 400)
        }
        attempt()
    }

    /** Sets the music volume and reads it back; false when the phone did not accept it. */
    private fun setVolume(index: Int): Boolean {
        val target = index.coerceIn(0, am.getStreamMaxVolume(stream))
        return try {
            am.setStreamVolume(stream, target, 0)
            am.getStreamVolume(stream) == target
        } catch (e: SecurityException) {
            state.log("remote: volume could not be changed: ${e.message}")
            false
        }
    }

    /** Stops a running fade at once and puts the saved volume back. */
    private fun cancelFade() {
        ticker?.let(main::removeCallbacks)
        ticker = null
        direction = 0
        token++ // also stops a fade-in that has not started its ramp yet, and pending checks
        restoreIfPending()
    }

    /**
     * Fades the volume down over the fade-out time, pauses the other app, then restores the volume.
     * During a fade-in it turns around from the current level. A second press during a fade-out stops at once.
     */
    private fun fadeOut(): String? {
        var saved = -1
        if (ticker != null) {
            if (direction == 2) { // second press: stop at once (the volume returns only after the pause)
                ticker?.let(main::removeCallbacks)
                ticker = null
                direction = 0
                val stopToken = ++token
                pauseThenRestore(stopToken)
                return tr("stopped", "gestoppt")
            }
            // Turn around a running fade-in: restore the volume the fade-in was heading to afterwards.
            saved = state.pendingVolume()
            ticker?.let(main::removeCallbacks)
            ticker = null
            direction = 0
            token++
        }
        if (!assumedPlaying()) {
            cancelFade()
            return tr("nothing playing", "nichts spielt")
        }
        val start = am.getStreamVolume(stream)
        if (saved < 0) saved = start
        if (am.isVolumeFixed || start <= 1) {
            cancelFade()
            if (am.isVolumeFixed) warn("volume", tr("The phone volume cannot be changed, so Fade out only pauses.", "Die Handy-Lautstärke lässt sich nicht ändern, deshalb pausiert Ausblenden nur."))
            pauseChecked { }
            return null
        }
        state.savePendingVolume(saved)
        val my = ++token
        direction = 2
        ramp(start, 0, state.settings.fadeSeconds, my, onFail = {
            // The phone refused volume changes: fall back to a plain pause.
            warn("volume", tr("The phone did not accept the volume change, so Fade out only paused.", "Das Handy hat die Lautstärkeänderung nicht angenommen, deshalb hat Ausblenden nur pausiert."))
            pauseThenRestore(my)
        }) {
            // While the pause is checked, "fading out" stays true (a marker), so a second press stops cleanly.
            ticker = Runnable { }
            pauseThenRestore(my)
        }
        return null
    }

    /** Pauses (checked), then restores the volume a moment later; if the music did not pause, the volume stays at 0. */
    private fun pauseThenRestore(my: Int) {
        pauseChecked { ok ->
            if (token != my) return@pauseChecked
            ticker = null
            direction = 0
            if (ok) {
                // The volume returns a moment after the pause, so the end of the audio buffer is not heard at full level.
                main.postDelayed({ if (token == my) restoreIfPending() }, 600)
            } else {
                // The music is still playing: keep the volume at 0 rather than jumping back to full.
                warn("pause", tr("The music did not pause. The volume stays at 0; press Play/Pause.", "Die Musik hat nicht pausiert. Die Lautstärke bleibt auf 0; Play/Pause drücken."))
            }
        }
    }

    /** Sets the volume to 0, starts playing and raises the volume again over the fade-in time. */
    private fun fadeIn(): String? {
        cancelFade()
        if (assumedPlaying()) return tr("already playing", "spielt schon")
        if (am.isVolumeFixed) {
            warn("volume", tr("The phone volume cannot be changed, so Fade in only plays.", "Die Handy-Lautstärke lässt sich nicht ändern, deshalb spielt Einblenden nur."))
            return startKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        val target = am.getStreamVolume(stream).takeIf { it > 0 } ?: return tr("volume is 0", "Lautstärke ist 0")
        state.savePendingVolume(target)
        val my = ++token
        direction = 1
        if (!setVolume(0)) {
            cancelFade()
            warn("volume", tr("The phone did not accept the volume change, so Fade in only plays.", "Das Handy hat die Lautstärkeänderung nicht angenommen, deshalb spielt Einblenden nur."))
            return startKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        key(KeyEvent.KEYCODE_MEDIA_PLAY)
        val s = state.settings
        val seconds = if (s.fadeInSeconds > 0f) s.fadeInSeconds else s.fadeSeconds
        // The other app needs a short moment to start; the ramp begins after it. The marker keeps "fading" true meanwhile.
        val marker = Runnable { }
        ticker = marker
        main.postDelayed({
            if (token != my) return@postDelayed
            ticker = null
            ramp(0, target, seconds, my, onFail = { restoreIfPending() }) {
                state.savePendingVolume(-1)
                direction = 0
                expectPlaying()
            }
        }, 300)
        return null
    }

    /** Moves the volume index from [from] to [to] along a quarter cosine / sine, in whole steps. */
    private fun ramp(from: Int, to: Int, seconds: Float, my: Int, onFail: () -> Unit, onEnd: () -> Unit) {
        val t0 = SystemClock.uptimeMillis()
        val durMs = (seconds * 1000f).coerceAtLeast(100f)
        var last = from
        var failures = 0
        val step = object : Runnable {
            override fun run() {
                if (token != my) return
                val t = ((SystemClock.uptimeMillis() - t0) / durMs).coerceIn(0f, 1f)
                val idx = if (to < from) (to + (from - to) * cos(t * PI / 2)).roundToInt()
                else (from + (to - from) * sin(t * PI / 2)).roundToInt()
                if (idx != last) {
                    if (setVolume(idx)) failures = 0 else failures++
                    last = idx
                }
                if (failures >= 3) {
                    ticker = null
                    direction = 0
                    onFail()
                    return
                }
                if (t >= 1f) {
                    ticker = null
                    setVolume(to)
                    if (to != 0) direction = 0
                    onEnd()
                } else {
                    main.postDelayed(this, 40)
                }
            }
        }
        ticker = step
        main.post(step)
    }

    /**
     * Test for the helper (setup screen): moves the music volume to 0 and back in a few steps and
     * reports whether the phone accepted every step. No music is needed. The volume is restored.
     */
    fun testVolume(): String {
        if (ticker != null) return tr("A fade is running.", "Es läuft gerade ein Fade.")
        if (am.isVolumeFixed) return tr("The phone has a fixed volume: Fade out cannot work.", "Das Handy hat eine feste Lautstärke: Ausblenden kann nicht funktionieren.")
        val original = am.getStreamVolume(stream)
        val max = am.getStreamMaxVolume(stream)
        val probe = if (original > 1) original else max
        var ok = true
        for (i in listOf(probe / 2, 0, probe)) ok = setVolume(i) && ok
        setVolume(original)
        return if (ok) tr("Volume control works ($max steps).", "Die Lautstärkeregelung funktioniert ($max Stufen).")
        else tr("The phone did not accept volume changes: Fade out will only pause.", "Das Handy hat Lautstärkeänderungen nicht angenommen: Ausblenden pausiert nur.")
    }

    /** Opens the Spotify app, or the launcher of [packageName]; false when it is not installed. */
    fun openMusicApp(packageName: String = SPOTIFY): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    fun musicAppInstalled(packageName: String = SPOTIFY): Boolean =
        context.packageManager.getLaunchIntentForPackage(packageName) != null

    companion object {
        const val SPOTIFY = "com.spotify.music"
    }
}
