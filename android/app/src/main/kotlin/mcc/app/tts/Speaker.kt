package mcc.app.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Android TextToSpeech, en-US. Initialised lazily on first use, released by [shutdown]. */
class Speaker(private val ctx: Context) {
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile var status: String = "not started"; private set
    private var pending: String? = null

    fun speak(text: String) {
        val t = tts
        if (t == null) {
            pending = text
            tts = TextToSpeech(ctx.applicationContext) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    val r = tts?.setLanguage(Locale.US) ?: TextToSpeech.LANG_NOT_SUPPORTED
                    ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                    status = if (ready) "ready (en-US)" else "No English voice available. Install one in text-to-speech settings"
                    pending?.let { p -> if (ready) tts?.speak(p, TextToSpeech.QUEUE_FLUSH, null, "mcc") }
                    pending = null
                } else status = "speech synthesis unavailable"
            }
            return
        }
        if (ready) t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "mcc") else pending = text
    }

    fun stop() { tts?.stop() }

    fun shutdown() { tts?.shutdown(); tts = null; ready = false }
}
