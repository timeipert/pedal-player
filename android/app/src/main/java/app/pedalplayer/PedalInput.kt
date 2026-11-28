package app.pedalplayer

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent

/**
 * Turns key events from the pedal (a Bluetooth keyboard) into actions.
 *
 * Two pedals pressed together: when a key arrives that is part of a multi-key binding
 * (in either layer), the input waits up to [Settings.chordMs] for further keys. If the
 * collected keys form a bound combination, its action fires; otherwise the single key's
 * action fires. Keys that belong to no combination fire without any delay.
 *
 * Layers: the action is looked up in the layer that is active at the moment of firing
 * (see [AppState.resolve]).
 */
class PedalInput(
    private val state: AppState,
    private val runAction: (Action, String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var pending: MutableSet<String>? = null
    private val resolveRunnable = Runnable { resolvePending() }
    private val learnKeys = linkedSetOf<String>()
    private var learnLayer = 1
    private val finishLearnRunnable = Runnable { stopLearn(save = true) }
    private val lastFired = HashMap<String, Long>()

    /** Returns true when the event was used and must not reach the rest of the screen. */
    fun handle(e: KeyEvent): Boolean {
        // Volume keys keep their normal function, so the volume can always be changed.
        if (e.keyCode in VOLUME_KEYS) return false
        val key = KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_")
        val combos = state.allCombos()
        val known = combos.any { combo -> key in combo.split('+') }
        // In show mode every other key is swallowed too, so that no key (Escape, Tab, ...)
        // can navigate away from the player.
        val swallow = known || state.showMode || state.learning != null

        if (e.action != KeyEvent.ACTION_DOWN) return swallow

        state.lastSignalAt = SystemClock.elapsedRealtime()
        val repeat = if (e.repeatCount > 0) " (auto-repeat)" else ""
        state.log("key $key$repeat  [${e.device?.name ?: "unknown device"}]")

        state.learning?.let {
            if (key == "ESCAPE") {
                stopLearn(save = false)
            } else if (e.repeatCount == 0) {
                learnKeys.add(key)
                state.learningKeys = comboId(learnKeys)
                main.removeCallbacks(finishLearnRunnable)
                main.postDelayed(finishLearnRunnable, maxOf(300L, state.settings.chordMs * 3L))
            }
            return true
        }

        if (!known) return swallow
        if (e.repeatCount > 0) return true // holding a pedal does not repeat the action

        pending?.let { p ->
            p.add(key)
            if (state.hasCombo(comboId(p))) {
                main.removeCallbacks(resolveRunnable)
                resolvePending()
            }
            return true
        }
        val chordKeys = combos.filter { '+' in it }.flatMap { it.split('+') }.toSet()
        if (key !in chordKeys) {
            fire(key)
            return true
        }
        pending = mutableSetOf(key)
        main.postDelayed(resolveRunnable, state.settings.chordMs.toLong())
        return true
    }

    private fun resolvePending() {
        val p = pending ?: return
        pending = null
        val id = comboId(p)
        if (p.size == 1 || state.hasCombo(id)) fire(id)
        else state.log("(no action mapped to $id)")
    }

    private fun fire(combo: String) {
        val now = SystemClock.uptimeMillis()
        if (now - (lastFired[combo] ?: 0L) < state.settings.debounceMs) {
            state.log("(ignored repeated $combo)")
            return
        }
        lastFired[combo] = now
        val action = Action.fromId(state.resolve(combo))
        val usedLayer = state.effectiveLayer
        // "Layer 2 for the next press" ends with any press, mapped or not.
        if (state.layerOnce && action != Action.LAYER_ONCE) state.layerOnce = false
        if (action == null) {
            state.log("(no action mapped to $combo)")
            state.flash(tr("Unmapped: $combo", "Nicht belegt: $combo"))
            return
        }
        runAction(action, if (usedLayer == 2) "pedal, layer 2" else "pedal")
        state.armLayerTimer()
    }

    fun startLearn(action: Action) {
        learnKeys.clear()
        state.learningKeys = ""
        learnLayer = state.editLayer
        state.learning = action
    }

    fun stopLearn(save: Boolean) {
        main.removeCallbacks(finishLearnRunnable)
        val action = state.learning
        if (save && action != null && learnKeys.isNotEmpty()) {
            val id = comboId(learnKeys)
            state.setBinding(learnLayer, id, action)
            state.flash(tr("Learned $id → ${action.short} (layer $learnLayer)", "Gelernt: $id → ${action.shortDe} (Ebene $learnLayer)"))
        }
        learnKeys.clear()
        state.learning = null
    }

    companion object {
        private val VOLUME_KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        )

        fun comboId(keys: Collection<String>) = keys.sorted().joinToString("+")
    }
}
