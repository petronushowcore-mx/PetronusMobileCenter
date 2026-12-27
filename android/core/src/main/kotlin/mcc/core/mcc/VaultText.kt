package mcc.core.mcc

/** Use idea text from the app vault exclusively. Ignore heard and stt_raw in older bridge responses for ideas. */
object VaultText {
    fun idea(o: CaptureOutcome) = o.vaultRedacted || o.item?.kind?.isIdeaLike == true

    /** Store the vault's own text alongside idea audio. */
    fun ideaRaw(o: CaptureOutcome, vaultText: String?): String =
        if (idea(o)) vaultText.orEmpty() else (o.sttRaw ?: o.heard).orEmpty()

    /** Hide the transcript in the idea result view. */
    fun heardShown(o: CaptureOutcome): String? = o.heard?.takeIf { it.isNotBlank() && !idea(o) }
}

/** Keep new ideas locked on the home and result screens. Reveal details and actions only after opening the vault. */
object CaptureGate {
    const val LOCKED_TEXT = "Idea saved to the vault. Open it with your vault password."
    fun locked(o: CaptureOutcome?): Boolean = o != null && VaultText.idea(o)
}
