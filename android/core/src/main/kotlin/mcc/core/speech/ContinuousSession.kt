package mcc.core.speech

/**
 * Recording starts and stops only on user taps. Android recognition may end earlier. Continue the manual session
 * and let the caller handle SpeechPlan fallback.
 */
class ContinuousSession(
    /** a recognizer that dies this many times in a row, each time within [fastMs] of its start, is given up */
    private val maxFastRestarts: Int = 8,
    private val fastMs: Long = 1500,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed class Action {
        data object None : Action()
        data object Restart : Action()
        data object StopEngine : Action()
        data class Finish(val text: String) : Action()
        data class Fail(val code: Int, val speechBegan: Boolean) : Action()
    }

    private val segments = mutableListOf<String>()
    private var partial = ""
    private var stopRequested = false
    private var finished = false
    /** the recognizer is running right now (between start and its own end) */
    var engineActive = false; private set
    private var restartsInARow = 0
    private var startedAt = 0L
    var everHeard = false; private set
    /** true if [Action.Finish] came because the recognizer kept failing, not from the user's stop */
    var gaveUp = false; private set

    val isFinished get() = finished
    val isStopping get() = stopRequested && !finished
    /** everything said so far, in order, plus the live partial of the current segment */
    val display: String get() = join(segments + listOfNotNull(partial.takeIf { it.isNotBlank() }))
    val transcript: String get() = join(segments)
    val segmentCount get() = segments.size

    fun onStarted() { if (!finished) { engineActive = true; startedAt = clock() } }
    fun onSpeechBegan() { everHeard = true }

    fun onPartial(text: String) {
        if (finished) return
        if (text.isNotBlank()) { partial = text.trim(); everHeard = true; restartsInARow = 0 }
    }

    /** one finished piece: onResults of a normal session, or onSegmentResults of a segmented one */
    fun onSegment(text: String, sessionEnded: Boolean = true): Action {
        if (finished) return Action.None
        val t = text.trim().ifBlank { partial }
        if (t.isNotBlank()) { segments += t; everHeard = true; restartsInARow = 0 }
        partial = ""
        if (!sessionEnded) return Action.None              // segmented session goes on by itself
        return ended()
    }

    /** API 33 onEndOfSegmentedSession */
    fun onSessionEnd(): Action {
        if (finished) return Action.None
        if (partial.isNotBlank()) { segments += partial; partial = "" }
        return ended()
    }

    /** the recognizer reported an error; [silence] = SPEECH_TIMEOUT / NO_MATCH (a pause, not a failure) */
    fun onError(code: Int, silence: Boolean): Action {
        if (finished) return Action.None
        if (partial.isNotBlank()) { segments += partial; partial = "" }
        engineActive = false
        if (stopRequested) return finish()
        if (silence) return restartOrFinish()
        // a real engine failure: before any words -> the caller may fall back to whisper; after -> keep the words
        return if (!everHeard && segments.isEmpty()) { finished = true; Action.Fail(code, false) }
        else restartOrFinish()
    }

    /** the user's stop tap */
    fun stop(): Action {
        if (finished) return Action.None
        stopRequested = true
        return if (engineActive) Action.StopEngine else finish()
    }

    /** user cancel: nothing is sent */
    fun cancel() { finished = true; engineActive = false }

    private fun ended(): Action {
        engineActive = false
        return if (stopRequested) finish() else restartOrFinish()
    }

    private fun restartOrFinish(): Action {
        // a pause after a normal-length session never counts; only instant deaths in a row do
        restartsInARow = if (clock() - startedAt < fastMs) restartsInARow + 1 else 0
        if (restartsInARow >= maxFastRestarts) { gaveUp = true; return finish() }
        return Action.Restart
    }

    private fun finish(): Action {
        finished = true; engineActive = false
        if (partial.isNotBlank()) { segments += partial; partial = "" }
        return Action.Finish(transcript)
    }

    companion object {
        fun join(parts: List<String>): String = parts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        /** android.speech.SpeechRecognizer: a pause, not a failure */
        fun isSilence(code: Int) = code == SpeechPlan.ERROR_SPEECH_TIMEOUT || code == SpeechPlan.ERROR_NO_MATCH
    }
}
