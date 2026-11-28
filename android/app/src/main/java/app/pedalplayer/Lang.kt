package app.pedalplayer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Language of the screen texts. "auto" follows the phone's language (German if it is German,
 * otherwise English); "de" and "en" force a language. [mode] is Compose state, so the screen
 * redraws when it changes. Every visible text is written as tr(english, german). The pedal
 * signal log stays English on purpose: it is a technical log.
 */
object Lang {
    var mode by mutableStateOf("auto")

    val isDe: Boolean
        get() = mode == "de" || (mode == "auto" && Locale.getDefault().language == "de")
}

fun tr(en: String, de: String): String = if (Lang.isDe) de else en
