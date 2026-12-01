package app.pedalplayer

import android.content.Context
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
 * works as its pedal remote.
 *
 * How: the actions become media key events (play, pause, next, previous), sent with
 * [AudioManager.dispatchMediaKeyEvent]. Android hands them to the media app that played last, as
 * it does for the button on a headset. No account, registration or permission is needed, and the
 * other app stays in charge of its playlist, its offline copy and its own crossfade setting.
 *
 * Fades: the other app's audio cannot be reached, so a fade changes the phone's music volume in
 * steps. That is coarser than the fade of the own player (a phone has about 15 to 30 volume steps),
 * and it also changes the volume of everything else on the music stream. The original volume is
 * saved in storage before a fade and restored after it, also after a crash or restart
 * ([restoreIfPending]).
 *
 * Not possible in this mode: crossfade between tracks, and "play again" as such (the key
 * "previous" restarts the track once it has played for a few seconds; within the first seconds
 * the other app jumps to the previous track).
 */
class RemoteMedia(context: Context, private val state: AppState) {
    private val main = Handler(Looper.getMainLooper())
    private val am = context.getSystemService(AudioManager::class.java)
    private val stream = AudioManager.STREAM_MUSIC
    private var token = 0
    private var ticker: Runnable? = null

    /** Whether a volume fade is running (shown as "fading out"). */
    val fading: Boolean get() = ticker != null

    /** Whether any app plays music right now. */
    fun playing(): Boolean = am.isMusicActive

    /** Puts back the volume that a fade changed, if the app was stopped during a fade. */
    fun restoreIfPending() {
        val v = state.pendingVolume()
        if (v >= 0) {
            setVolume(v)
            state.savePendingVolume(-1)
        }
    }

    fun run(action: Action): String? = when (action) {
        Action.PLAY -> {
            cancelFade()
            if (playing()) tr("already playing", "spielt schon") else key(KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        Action.PLAY_PAUSE -> {
            cancelFade()
            key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
        Action.FADE_IN -> fadeIn()
        Action.FADE_OUT -> fadeOut()
        Action.STOP -> {
            cancelFade()
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            tr("paused", "pausiert")
        }
        Action.NEXT -> {
            cancelFade()
            key(KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        Action.PREV -> {
            cancelFade()
            key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
        Action.RESTART -> {
            cancelFade()
            key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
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
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return null
    }

    private fun setVolume(index: Int) {
        try {
            am.setStreamVolume(stream, index.coerceIn(0, am.getStreamMaxVolume(stream)), 0)
        } catch (e: SecurityException) {
            state.log("remote: volume could not be changed: ${e.message}")
        }
    }

    /** Stops a running fade at once and puts the saved volume back. */
    private fun cancelFade() {
        ticker?.let(main::removeCallbacks)
        ticker = null
        token++ // also stops a fade-in that has not started its ramp yet
        restoreIfPending()
    }

    /** Fades the volume down over the fade-out time, pauses the other app, then restores the volume. */
    private fun fadeOut(): String? {
        if (fading) { // second press during a fade: stop at once
            cancelFade()
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            return tr("stopped", "gestoppt")
        }
        if (!playing()) return tr("nothing playing", "nichts spielt")
        val start = am.getStreamVolume(stream)
        if (start <= 1) {
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            return null
        }
        state.savePendingVolume(start)
        val my = ++token
        ramp(start, 0, state.settings.fadeSeconds, my) {
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            // The volume returns a moment after the pause, so the end of the audio buffer is not heard at full level.
            main.postDelayed({
                if (token == my) restoreIfPending()
            }, 600)
        }
        return null
    }

    /** Sets the volume to 0, starts playing and raises the volume again over the fade-in time. */
    private fun fadeIn(): String? {
        cancelFade()
        if (playing()) return tr("already playing", "spielt schon")
        val target = am.getStreamVolume(stream).takeIf { it > 0 } ?: return tr("volume is 0", "Lautstärke ist 0")
        state.savePendingVolume(target)
        val my = ++token
        setVolume(0)
        key(KeyEvent.KEYCODE_MEDIA_PLAY)
        val s = state.settings
        val seconds = if (s.fadeInSeconds > 0f) s.fadeInSeconds else s.fadeSeconds
        // The other app needs a short moment to start; the ramp begins after it.
        main.postDelayed({
            if (token == my) ramp(0, target, seconds, my) { state.savePendingVolume(-1) }
        }, 300)
        return null
    }

    /** Moves the volume index from [from] to [to] along a quarter cosine / sine, in whole steps. */
    private fun ramp(from: Int, to: Int, seconds: Float, my: Int, onEnd: () -> Unit) {
        val t0 = SystemClock.uptimeMillis()
        val durMs = (seconds * 1000f).coerceAtLeast(100f)
        var last = from
        val step = object : Runnable {
            override fun run() {
                if (token != my) return
                val t = ((SystemClock.uptimeMillis() - t0) / durMs).coerceIn(0f, 1f)
                val idx = if (to < from) (to + (from - to) * cos(t * PI / 2)).roundToInt()
                else (from + (to - from) * sin(t * PI / 2)).roundToInt()
                if (idx != last) {
                    setVolume(idx)
                    last = idx
                }
                if (t >= 1f) {
                    ticker = null
                    setVolume(to)
                    onEnd()
                } else {
                    main.postDelayed(this, 40)
                }
            }
        }
        ticker = step
        main.post(step)
    }
}
