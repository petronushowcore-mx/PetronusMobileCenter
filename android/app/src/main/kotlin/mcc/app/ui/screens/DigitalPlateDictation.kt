package mcc.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** One local utterance for the plate. The host calls cancel when its view leaves the foreground. */
internal class DigitalPlateDictation(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var active: Utterance? = null

    /** Engine availability only. Runtime permission and language-pack errors are reported by start. */
    fun isAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && try {
        SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
    } catch (_: RuntimeException) {
        false
    }

    fun start(locale: String, complete: (Result<String?>) -> Unit) = onMain {
        val language = when (locale) {
            "en" -> "en-US"
            else -> {
                complete(Result.failure(IllegalArgumentException("Dictation is available in English only.")))
                return@onMain
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !isAvailable()) {
            complete(Result.failure(IllegalStateException("On-device speech recognition unavailable.")))
            return@onMain
        }
        val problem = when {
            active != null -> IllegalStateException("Dictation is already running.")
            app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                SecurityException("Dictation needs microphone access.")
            else -> null
        }
        if (problem != null) {
            complete(Result.failure(problem))
            return@onMain
        }
        val engine = try {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
        } catch (e: RuntimeException) {
            complete(Result.failure(e))
            return@onMain
        }
        val utterance = Utterance(engine, complete)
        active = utterance
        try {
            engine.setRecognitionListener(utterance)
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (e: RuntimeException) {
            utterance.finish(Result.failure(e))
        }
    }

    fun cancel() = onMain { active?.finish(Result.success(null), cancelEngine = true) }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == main.looper) block() else main.post { block() }
    }

    private inner class Utterance(
        private val engine: SpeechRecognizer,
        private val complete: (Result<String?>) -> Unit,
    ) : RecognitionListener {
        fun finish(result: Result<String?>, cancelEngine: Boolean = false) {
            if (active !== this) return
            active = null
            if (cancelEngine) try { engine.cancel() } catch (_: RuntimeException) { }
            try { engine.destroy() } catch (_: RuntimeException) { }
            complete(result)
        }

        override fun onResults(results: Bundle?) {
            if (active !== this) return
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { it.isNotBlank() }?.trim()
            finish(Result.success(text))
        }

        override fun onError(error: Int) {
            val result = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> Result.success(null)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    Result.failure(IllegalStateException("On-device recognition is unavailable for this language."))
                else -> Result.failure(IllegalStateException("On-device dictation error (code $error)."))
            }
            finish(result)
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
