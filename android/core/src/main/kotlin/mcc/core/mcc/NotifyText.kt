package mcc.core.mcc

/**
 * Keep idea text in the app vault. Use generic notifications for ideas and unknown types. Notifications use
 * VISIBILITY_SECRET.
 */
object NotifyText {
    const val IDEA_TITLE = "Saved to vault"
    const val NEUTRAL = "Open the app to view"
    const val ANSWER_NEUTRAL = "Open the app to answer the question about this recording"

    data class Msg(val title: String, val text: String, val big: String)

    private fun secret(item: CaptureItem?) = item == null || item.kind.isIdeaLike

    fun saved(item: CaptureItem?, said: String?): Msg {
        if (secret(item)) return Msg(IDEA_TITLE, NEUTRAL, NEUTRAL)
        val t = item!!.summary ?: item.text
        return Msg("Saved · ${item.kind.ru}", t, t)
    }

    fun answer(item: CaptureItem, said: String?): Msg {
        if (secret(item)) return Msg("Your reply is needed", ANSWER_NEUTRAL, ANSWER_NEUTRAL)
        val q = if (item.unclearWords.isNotEmpty()) "Uncertain words · ${item.unclearWords.joinToString(", ")}"
        else "Task awaiting approval · ${item.summary ?: item.text}"
        return Msg("Your reply is needed", q, said ?: q)
    }
}
