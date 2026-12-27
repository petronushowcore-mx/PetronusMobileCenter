package mcc.core.mcc

/**
 * All user-visible read-back messages go through this object. Rephrase service approval output so read-back
 * approval cannot be mistaken for task completion.
 */
object Wording {
    const val YES_SENT = "You said yes. The recording will be sent on the next transfer."
    const val YES_ALREADY = "Already approved. The recording will be sent on the next transfer."
    const val YES_UNDONE = "Approval withdrawn. The recording stays on the phone and will not be sent."
    const val NO_SAID = "You said no. The recording stays on the phone and will not be sent."
    const val NO_HINT = "Edit the text, dictate it again or move it to the holding area"
    const val ASK_AGAIN = "Question reopened. Answer yes or no"
    const val TASKS_FOOTER = "Only you can confirm a task. The app cannot mark it confirmed on its own."
    const val BRIDGE_OLD = "Update the bridge in Settings → Install bridge"
    const val IDEA_STAYS = "The idea stays on your phone. Select Start work to proceed."
    /** Use the user setting from TrashPeriod with the default from trash_period.json. */
    val TRASHED: String get() = "Moved to holding area (retained for ${mcc.core.v080.TrashPeriod.label()})"
    /** v0.5: the real keep-until date from the bridge / the phone-side trash */
    fun trashed(until: String?): String = if (until.isNullOrBlank()) TRASHED else "Moved to holding area until ${until.take(10)}"
    const val RESTORED = "Restored from holding area"

    private val MCC_OK = Regex("^\\s*confirmed:\\s*\\S+.*$")
    private val MCC_ALREADY = Regex("^\\s*already confirmed.*$", RegexOption.IGNORE_CASE)
    private val WORD = Regex("confirm", RegexOption.IGNORE_CASE)

    /** Rephrase one MCC line for display. Anything else passes unchanged. */
    fun mcc(line: String): String = when {
        MCC_OK.matches(line) -> YES_SENT
        MCC_ALREADY.matches(line) -> YES_ALREADY
        else -> line
    }

    /** true if a user-visible phrase would claim a confirmation (used by tests and as a last guard). */
    fun claimsConfirmation(s: String): Boolean = WORD.containsMatchIn(s)
}
