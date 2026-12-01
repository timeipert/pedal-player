package app.pedalplayer

import android.app.Application
import android.content.Intent
import android.os.Process
import android.util.Log
import java.util.Date
import kotlin.system.exitProcess

/**
 * Holds the player engine, the pedal input and the shared state for the whole process.
 * They live here and not in the activity, so playback is not affected when the screen
 * is recreated or the activity goes to the background.
 *
 * Crash handling: an unexpected error stores a short report and starts the player again
 * at once (at most 3 times within 60 seconds, so a permanent fault cannot loop forever).
 * The restarted player comes back to the same track and, if it was on, in show mode.
 * It does not resume the music by itself.
 */
class PedalPlayerApp : Application() {
    lateinit var state: AppState
        private set
    lateinit var engine: PlayerEngine
        private set
    lateinit var input: PedalInput
        private set
    lateinit var link: PedalLink
        private set

    override fun onCreate() {
        super.onCreate()
        // The ":restart" process (see RestartActivity) only needs to start the activity.
        if (getProcessName() != packageName) return
        state = AppState(this)
        engine = PlayerEngine(this, state)
        input = PedalInput(state) { action, source -> engine.run(action, source) }
        engine.loadSetlist()
        engine.remote.restoreIfPending() // a fade that a crash cut short must not leave the phone quiet
        link = PedalLink(this, state)
        link.update()
        installCrashHandler()

        val prefs = getSharedPreferences("pedal_player", MODE_PRIVATE)
        prefs.getString("lastCrash", null)?.let { report ->
            state.showError(tr("The player restarted after an unexpected error. The music was stopped; press Play to continue.", "Der Player wurde nach einem unerwarteten Fehler neu gestartet. Die Musik wurde gestoppt; Play drücken, um fortzufahren."))
            state.log("crash report: ${report.take(400)}")
            prefs.edit().remove("lastCrash").apply()
        }
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            var restarted = false
            try {
                Log.e("PedalPlayer", "Uncaught exception in ${thread.name}", error)
                val prefs = getSharedPreferences("pedal_player", MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val recent = (prefs.getString("crashTimes", "") ?: "")
                    .split(',').mapNotNull { it.toLongOrNull() }.filter { now - it < 60_000 } + now
                prefs.edit()
                    .putString("crashTimes", recent.joinToString(","))
                    .putString("lastCrash", "${Date(now)} ${thread.name}: ${error.stackTraceToString().take(1500)}")
                    .commit()
                if (recent.size < 3) {
                    // A helper activity in its own process starts the player again after this process
                    // has died. No CLEAR_TASK: while the app is pinned (show mode) Android refuses to
                    // clear the pinned task ("Lock Task Mode violation").
                    startActivity(Intent(this, RestartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    restarted = true
                }
            } catch (_: Throwable) {
                // Nothing more can be done here; fall through to the default handler.
            }
            if (restarted) {
                // End this process ourselves; the default handler would show Android's "keeps stopping"
                // dialog and wait for a tap, which would hold the restart back.
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
