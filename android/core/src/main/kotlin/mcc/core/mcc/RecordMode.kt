package mcc.core.mcc

/** Capture the selected mode at recording start. Unknown and absent modes default to IDEA. */
enum class RecordMode(val raw: String) {
    IDEA("idea"), EXEC("exec");

    companion object {
        val DEFAULT = IDEA
        fun parse(s: String?): RecordMode = entries.firstOrNull { it.raw == s } ?: DEFAULT
    }
}

/** side effects of a finished recording; the app implements them, tests count them */
interface RecordPorts {
    /** copy to Download/MCC (MediaStore); returns the shared path */
    fun shareToDownloads(): String
    /** Termux / MCC bridge capture-audio */
    fun sendToMcc(sharedPath: String)
    /** Save the recording in the encrypted idea vault on this phone. */
    fun saveIdea(): Boolean
}

object RecordRouter {
    enum class Route { IDEA_VAULT, EXEC_MCC, IDEA_NOT_SAVED }

    /** Use one routing decision for keyboard and voice input. The same check applies
     *  to typed text, Android speech and Whisper audio. [shown] is the initial mode (the
     *  snapshot at the start of audio capture or the mode at text confirmation). [current] is the setting
     *  when the input is handed on. MCC only if BOTH are EXEC; any IDEA or null -> the app's idea vault. */
    fun decide(shown: RecordMode?, current: RecordMode?): Boolean = shown == RecordMode.EXEC && current == RecordMode.EXEC

    /** finished whisper recording; [current] defaults to the snapshot (old callers), the app passes the setting */
    fun finish(snapshot: RecordMode, ports: RecordPorts, current: RecordMode? = snapshot): Route =
        if (!decide(snapshot, current)) { if (ports.saveIdea()) Route.IDEA_VAULT else Route.IDEA_NOT_SAVED }   // Keep the recording out of Download/MCC and Termux.
        else { val p = ports.shareToDownloads(); ports.sendToMcc(p); Route.EXEC_MCC }

    /** Typed input uses the same decision as voice input. */
    enum class TextRoute { IDEA_VAULT, EXEC_MCC }
    fun text(shown: RecordMode?, current: RecordMode?): TextRoute =
        if (decide(shown, current)) TextRoute.EXEC_MCC else TextRoute.IDEA_VAULT

    /** last gate before building MccCommand.CaptureAudio / CaptureText from speech - same decide() */
    fun mayReachMcc(snapshot: RecordMode?, current: RecordMode? = snapshot): Boolean = decide(snapshot, current)

    /** One text prompt per mode. Avoid mentioning service processing in idea mode. */
    const val HINT_EXEC = "MCC processes text the same way as voice recordings."
    const val HINT_IDEA = "In Idea mode, text and voice recordings go only to the app's idea vault. They are never sent to MCC."
    fun textHint(shown: RecordMode?): String = if (shown == RecordMode.EXEC) HINT_EXEC else HINT_IDEA
}
