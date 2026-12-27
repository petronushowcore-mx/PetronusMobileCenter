package mcc.core.audio

/** Distinguish save errors from recordings that are too short. */
object StopResult {
    const val TOO_SHORT = "Recording too short. Nothing was saved."
    enum class Next { SUBMIT, FAILED_SAVE, TOO_SHORT, CANCELLED }

    fun next(save: Boolean, saveError: String?, haveRecording: Boolean): Next = when {
        saveError != null -> Next.FAILED_SAVE
        haveRecording -> Next.SUBMIT
        save -> Next.TOO_SHORT
        else -> Next.CANCELLED
    }

    fun failMessage(err: String?) = "Could not save recording. ${err ?: "error"}"

    /** Remove the private temporary file only after moving it or deciding to discard it. */
    fun deleteTemp(saved: Boolean, wanted: Boolean): Boolean = saved || !wanted
}
