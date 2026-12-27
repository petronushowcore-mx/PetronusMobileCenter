package mcc.core.speech

/** Recognition settings. Auto prefers on-device English and falls back to local Whisper in Termux. */
enum class SpeechMode(val code: String, val ru: String) {
    AUTO("auto", "Auto"), ANDROID("android", "Android"), WHISPER("whisper", "Whisper");

    companion object { fun parse(s: String?) = entries.firstOrNull { it.code == s } ?: AUTO }
}

/** what one recording will use. No mode ever records audio and runs the recognizer at the same time. */
enum class Engine { ANDROID_ON_DEVICE, ANDROID_CLOUD, WHISPER_AUDIO, NONE }

/** the English on-device model as Android reports it (API 33+ checkRecognitionSupport) */
enum class RuPack(val ru: String) {
    INSTALLED("installed"), DOWNLOADING("downloading"), AVAILABLE("available to download"),
    UNSUPPORTED("English unavailable on this device"), UNKNOWN("unknown (Android versions before 13)");
}

data class RecognizerInfo(
    /** SpeechRecognizer.isRecognitionAvailable: some recognition service exists */
    val available: Boolean,
    /** API 31+ isOnDeviceRecognitionAvailable */
    val onDevice: Boolean,
    val ruPack: RuPack,
)

object SpeechPlan {
    const val LANG = "en-US"

    /** Match the requested language tag or the provider's generic English pack. */
    fun supportsRequestedTag(tag: String): Boolean =
        tag.equals("en", ignoreCase = true) || tag.replace('_', '-').equals(LANG, ignoreCase = true)

    /** the MCC capture source of a recognizer result */
    const val SOURCE = "voice-android"

    fun choose(mode: SpeechMode, info: RecognizerInfo?, cloudAllowed: Boolean): Engine {
        if (mode == SpeechMode.WHISPER) return Engine.WHISPER_AUDIO
        val i = info ?: return if (mode == SpeechMode.AUTO) Engine.WHISPER_AUDIO else Engine.NONE
        val onDeviceEnglish = i.onDevice && (i.ruPack == RuPack.INSTALLED || i.ruPack == RuPack.UNKNOWN)
        return when (mode) {
            SpeechMode.AUTO -> when {
                onDeviceEnglish -> Engine.ANDROID_ON_DEVICE
                cloudAllowed && i.available -> Engine.ANDROID_CLOUD
                else -> Engine.WHISPER_AUDIO
            }
            else -> when {
                i.onDevice && i.ruPack != RuPack.UNSUPPORTED -> Engine.ANDROID_ON_DEVICE
                cloudAllowed && i.available -> Engine.ANDROID_CLOUD
                else -> Engine.NONE
            }
        }
    }

    // android.speech.SpeechRecognizer.ERROR_* (kept here so the core can be tested on the JVM)
    const val ERROR_NETWORK_TIMEOUT = 1; const val ERROR_NETWORK = 2; const val ERROR_AUDIO = 3
    const val ERROR_SERVER = 4; const val ERROR_CLIENT = 5; const val ERROR_SPEECH_TIMEOUT = 6
    const val ERROR_NO_MATCH = 7; const val ERROR_RECOGNIZER_BUSY = 8; const val ERROR_INSUFFICIENT_PERMISSIONS = 9
    const val ERROR_TOO_MANY_REQUESTS = 10; const val ERROR_SERVER_DISCONNECTED = 11
    const val ERROR_LANGUAGE_NOT_SUPPORTED = 12; const val ERROR_LANGUAGE_UNAVAILABLE = 13

    /** errors that mean "this recognizer can not do it now", not "nothing was said" */
    private val ENGINE_ERRORS = setOf(ERROR_NETWORK_TIMEOUT, ERROR_NETWORK, ERROR_SERVER, ERROR_CLIENT,
        ERROR_RECOGNIZER_BUSY, ERROR_TOO_MANY_REQUESTS, ERROR_SERVER_DISCONNECTED, ERROR_LANGUAGE_NOT_SUPPORTED,
        ERROR_LANGUAGE_UNAVAILABLE)

    /**
     * Auto mode only. Before any speech was heard the app switches to an Opus recording at once (nothing is lost);
     * after speech began the words are gone (no recording ran in parallel), so the next tap uses whisper.
     */
    fun fallback(mode: SpeechMode, error: Int, speechBegan: Boolean): Fallback = when {
        mode != SpeechMode.AUTO || error !in ENGINE_ERRORS -> Fallback.NONE
        speechBegan -> Fallback.NEXT_TAP_WHISPER
        else -> Fallback.WHISPER_NOW
    }

    enum class Fallback { NONE, WHISPER_NOW, NEXT_TAP_WHISPER }

    fun errorRu(code: Int): String = when (code) {
        ERROR_NETWORK_TIMEOUT, ERROR_NETWORK, ERROR_SERVER_DISCONNECTED -> "no network for cloud recognition"
        ERROR_AUDIO -> "microphone error"
        ERROR_SERVER -> "recognition service error"
        ERROR_CLIENT -> "recognition interrupted"
        ERROR_SPEECH_TIMEOUT -> "no speech detected"
        ERROR_NO_MATCH -> "speech not recognised"
        ERROR_RECOGNIZER_BUSY -> "recogniser busy"
        ERROR_INSUFFICIENT_PERMISSIONS -> "microphone access denied"
        ERROR_TOO_MANY_REQUESTS -> "too many requests"
        ERROR_LANGUAGE_NOT_SUPPORTED -> "English is unsupported"
        ERROR_LANGUAGE_UNAVAILABLE -> "English language pack missing"
        else -> "recognition error (code $code)"
    }

    /** onRmsChanged gives roughly -2..10 dB; the rings want 0..1 */
    fun level(rmsDb: Float): Float = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)

    /** Bias recognition toward these fixed terms. Users add individual agent names to their vocabulary. */
    val BASE_BIAS = listOf("PetronusOperationalCentre", "Coura", "idea", "task", "Tax Code")
    const val BIAS_MAX = 50

    /** API 33+ EXTRA_BIASING_STRINGS: fixed words first, then the user's vocabulary (terms and aliases) */
    fun biasing(vocab: List<String>): ArrayList<String> {
        val out = LinkedHashSet<String>()
        (BASE_BIAS + vocab).map { it.trim().removePrefix("~").trim() }
            .filter { it.length in 2..40 && it.none { c -> c == '\n' || c == '\u0000' } }
            .forEach { if (out.size < BIAS_MAX) out += it }
        return ArrayList(out)
    }
}
