package mcc.core.tasks

/**
 * Ask for confirmation unless the user disabled prompts for 24 hours. Persist the deadline in epoch milliseconds
 * and pass the current time explicitly.
 */
object DeleteAsk {
    const val WINDOW_MS = 24L * 60 * 60 * 1000
    const val TITLE = "Delete this task?"
    const val CHECKBOX = "Skip confirmation for 24 hours"

    /** true = show the question; [skipUntil] 0 = never ticked */
    fun needsConfirm(now: Long, skipUntil: Long): Boolean = skipUntil <= now || skipUntil - now > WINDOW_MS

    /** the expiry to store when the box is ticked */
    fun skipUntil(now: Long): Long = now + WINDOW_MS

    /** Show remaining prompt-free time or null when the window closes. */
    fun hint(now: Long, skipUntil: Long): String? {
        if (needsConfirm(now, skipUntil)) return null
        val min = ((skipUntil - now) + 59_999) / 60_000
        val h = min / 60
        val m = min % 60
        return "Time left without confirmation " + (if (h > 0) "$h h " else "") + "$m min"
    }

    /** the body of the question for one task; [requested] = an Agenda task (the phone only asks the reconciliation agent) */
    fun body(summary: String, requested: Boolean): String = "“" + summary.take(80) + "”\n\n" + if (requested)
        "This task comes from Agenda. Your phone will send a deletion request to the reconciliation agent. " +
            "The task will move to Task trash as “Deletion requested”. You can restore it."
    else "Moves to Task trash for ${mcc.core.v080.TrashPeriod.label()} (customisable, default ${mcc.core.v080.TrashPeriod.DEFAULT}). To remove expired items, use Clear expired in Settings → Trash cleanup. You can restore the task before cleanup."
}
