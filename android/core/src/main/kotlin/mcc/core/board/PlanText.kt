package mcc.core.board

import mcc.core.agenda.AgendaMessage
import mcc.core.agenda.AgendaPlan
import mcc.core.agenda.AgendaPulse
import mcc.core.agenda.AgendaStep

/** Labels and counts for plans, steps and work activity. The app formats dates separately. */
object PlanText {
    /** the place a step takes in the picture of a plan: what is done, what is being worked on, what waits for the
     *  user (his answer or his acceptance), what stands, what is only planned, and what was taken back */
    enum class Tone { DONE, WORK, WAITS, STALLED, PLANNED, GONE }

    fun tone(status: String): Tone = when (status) {
        AgendaStep.CONFIRMED -> Tone.DONE
        AgendaStep.WORKING, "rework" -> Tone.WORK
        AgendaStep.WAITING_USER, AgendaStep.SUBMITTED, AgendaStep.DONE_CLAIMED -> Tone.WAITS
        "blocked", "paused" -> Tone.STALLED
        AgendaStep.CANCELLED -> Tone.GONE
        else -> Tone.PLANNED
    }

    /** the status of a step in words */
    fun status(status: String): String = when (status) {
        AgendaStep.PLANNED -> "Planned"
        AgendaStep.WORKING -> "In progress"
        "paused" -> "Paused"
        "blocked" -> "Stalled"
        AgendaStep.WAITING_USER -> "Waiting for you"
        AgendaStep.SUBMITTED -> "Submitted for review"
        "rework" -> "Needs revision"
        AgendaStep.DONE_CLAIMED -> "Assignee reports complete"
        AgendaStep.CONFIRMED -> "Done"
        AgendaStep.CANCELLED -> "Withdrawn"
        else -> status
    }

    /** the verdict of a finished step in words; null: the step carries none */
    fun verdict(verdict: String?): String? = when (verdict) {
        "works" -> "working"
        "fails" -> "not working"
        "partial" -> "partially working"
        "unknown" -> "untested"
        else -> null
    }

    data class Counts(
        val total: Int, val done: Int, val work: Int, val waitingUser: Int, val stalled: Int,
        val awaitingAcceptance: Int = 0,
    )

    /** how the steps right under [parent] stand (null: the top level of the plan); a step taken back is not counted */
    fun counts(plan: AgendaPlan, parent: String? = null): Counts {
        val statuses = plan.children(parent).map { it.status }.filter { it != AgendaStep.CANCELLED }
        val tones = statuses.map(::tone)
        return Counts(
            total = statuses.size,
            done = tones.count { it == Tone.DONE },
            work = tones.count { it == Tone.WORK },
            waitingUser = statuses.count { it == AgendaStep.WAITING_USER },
            stalled = tones.count { it == Tone.STALLED },
            awaitingAcceptance = statuses.count { it == AgendaStep.SUBMITTED || it == AgendaStep.DONE_CLAIMED },
        )
    }

    private fun steps(n: Int): String = if (n == 1) "step" else "steps"

    /** Progress lists results awaiting acceptance separately from steps waiting for a user response. */
    fun progress(c: Counts): String = if (c.total == 0) "This plan has no steps yet" else listOfNotNull(
        "${c.done} of ${c.total} ${steps(c.total)} complete",
        c.awaitingAcceptance.takeIf { it > 0 }?.let { "$it ${steps(it)} awaiting review" },
        c.waitingUser.takeIf { it > 0 }?.let { "$it ${steps(it)} waiting for you" },
        c.stalled.takeIf { it > 0 }?.let { "$it stalled" }).joinToString(" · ")

    /** The step the work stands on now, among the steps right under [parent]: the first that waits for the user, else
     *  the first that stands, else the first in work; null: nothing of the plan is in motion. */
    fun current(plan: AgendaPlan, parent: String? = null): AgendaStep? {
        val steps = plan.children(parent)
        return steps.firstOrNull { tone(it.status) == Tone.WAITS } ?: steps.firstOrNull { tone(it.status) == Tone.STALLED }
            ?: steps.firstOrNull { tone(it.status) == Tone.WORK }
    }

    /** Step position among siblings, including withdrawn steps. */
    fun place(plan: AgendaPlan, step: AgendaStep): String {
        val row = plan.children(step.parent)
        return "step " + (row.indexOfFirst { it.id == step.id } + 1) + " of " + row.size
    }

    /** the number a step is shown by: 2, or 2.1 for the first step of the second one - by its place in the plan */
    fun number(plan: AgendaPlan, step: AgendaStep): String {
        val own = (plan.children(step.parent).indexOfFirst { it.id == step.id } + 1).toString()
        return step.parent?.let { parent -> plan.step(parent)?.let { number(plan, it) + "." + own } } ?: own
    }

    /** the name of a step for a line: its title, or that the filter hid it */
    fun title(step: AgendaStep): String = step.title?.takeIf { !step.withheld } ?: "Step hidden by filter"

    // ---- the pulse ----------------------------------------------------------------------------------------------
    /** what the pulse says about the work on a task, in a word or two */
    fun pulse(state: String): String = when (state) {
        AgendaPulse.WORKING -> "In progress"
        "busy_elsewhere" -> "Assignee is busy elsewhere"
        AgendaPulse.SILENT -> "No response from assignee"
        AgendaPulse.LIMIT -> "Assignee reached the usage limit"
        AgendaPulse.WAITING_USER -> "Waiting for you"
        "waiting_peer" -> "Waiting for another chat"
        "run_failed" -> "Run failed"
        else -> state
    }

    /** the work is taken and does not move, and it is not the user it waits for */
    fun stalled(state: String): Boolean = state in setOf("busy_elsewhere", AgendaPulse.SILENT, AgendaPulse.LIMIT, "waiting_peer", "run_failed")

    /** Evidence source shown beside the activity indicator. */
    fun source(source: String): String = when (source) {
        "session" -> "chat history"
        "events" -> "Agenda events"
        "mail" -> "chat mail"
        "limits" -> "usage limits"
        "alarms" -> "run alerts"
        "decisions" -> "chat questions"
        else -> source
    }

    // ---- the thread ---------------------------------------------------------------------------------------------
    /** what a message asks of the executor with one tap; null: an ordinary message */
    fun intent(intent: String?): String? = when (intent) {
        "nudge" -> "Send reminder"
        "where" -> "Ask what's blocking progress"
        "show_result" -> "Show result"
        else -> null
    }

    /** the words a one-tap message carries (the protocol asks for a text: the user reads it in the thread as sent) */
    fun intentText(intent: String): String = when (intent) {
        "nudge" -> "Please continue working on this task."
        "where" -> "Where did work stop and what is it waiting for?"
        "show_result" -> "Show what you have completed so far."
        else -> ""
    }

    /** who wrote a message of the thread */
    fun from(message: AgendaMessage): String = when (message.from) {
        AgendaMessage.USER -> "You"
        "executor" -> message.by ?: "Assignee"
        else -> "Agenda"
    }
}
