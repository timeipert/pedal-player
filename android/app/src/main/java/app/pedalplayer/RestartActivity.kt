package app.pedalplayer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * Restart helper after a crash. It runs in its own process (":restart"), so it is still alive
 * when the crashed main process has died. Starting [MainActivity] directly from the dying
 * process fails: Android treats it as "bring the existing task to front" and then removes the
 * activity together with the process. This activity waits briefly, starts a fresh
 * [MainActivity] and closes itself. It lives in the same task as the player, so it is also
 * allowed while the player is pinned (show mode).
 */
class RestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Handler(Looper.getMainLooper()).postDelayed({
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }, 700)
    }
}
