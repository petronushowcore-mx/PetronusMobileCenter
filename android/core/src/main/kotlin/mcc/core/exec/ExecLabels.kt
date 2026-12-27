package mcc.core.exec

/** v0.6: English words for the execution layer. No personal names; ASCII hyphen only. */
object ExecLabels {
    fun route(r: String?): String = when (r) {
        "local" -> "locally (on phone)"
        "agent" -> "to agent"
        "user" -> "to user (you)"
        null, "" -> "route not yet selected"
        else -> r
    }

    fun execStatus(s: String?): String = when (s) {
        null, "" -> "not started"
        "routed" -> "route selected"
        "working" -> "running"
        "waiting_user" -> "waiting for user"
        "handoff_queued" -> "handoff queued"
        "handoff_sent" -> "handoff sent"
        "handoff_delivered" -> "handoff delivered"
        "reply_received" -> "agent replied"
        "blocked" -> "blocked"
        "done_pending_confirm" -> "done, awaiting confirmation"
        "confirmed" -> "confirmed"
        "cancelled" -> "cancelled"
        "rejected" -> "plan rejected"
        "failed" -> "execution error"
        else -> s
    }

    fun waitingFor(w: String?): String? = when (w) {
        null, "" -> null
        "plan_approval" -> "awaiting plan approval"
        "agent_question" -> "agent has a question"
        "agent_failed" -> "agent could not complete task"
        "user_action" -> "assigned to you"
        "confirm" -> "awaiting confirmation of result"
        else -> w
    }

    /** the ten task statuses of MCC 3.1.8 (`mcc-exec.sh statuses`) */
    val TASK_STATUS_RU = linkedMapOf(
        "planned" to "planned", "working" to "in progress", "paused" to "paused", "blocked" to "blocked",
        "waiting_user" to "waiting for user", "review" to "submitted for review", "rework" to "needs revision",
        "done_claimed" to "assignee reports complete", "confirmed" to "confirmed", "cancelled" to "cancelled",
    )
    /** Missing task status denotes a local proposal. */
    const val NO_STATUS = "proposal"
    fun taskStatus(code: String?): String = if (code.isNullOrBlank()) NO_STATUS else TASK_STATUS_RU[code] ?: code

    val CLOSE_MODE_RU = linkedMapOf(
        "user" to "confirmed by user",
        "user_rule" to "closed by user rule",
        "auto_review" to "closed by model (automatic check, user is responsible)",
    )

    /** Do not hardcode a template list that names agents. Until MCC answers `templates` the app shows
     *  [TEMPLATES_WAIT] instead of a guessed list. */
    val TEMPLATES_FALLBACK: List<HandoffTemplate> = emptyList()
    const val TEMPLATES_WAIT = "Refresh to get the handoff templates from MCC."
    const val AGENTS_EMPTY = "No agents loaded. Agents come from ~/mcc/agents.json (Settings - Agents)."

    /** Keep unknown priority distinct from zero. */
    fun priority(p: PriorityScore?): String = when {
        p == null || p.none -> "unset"
        p.complete && p.score != null -> "score ${p.score} out of 15"
        p.min != null && p.max != null -> "${p.min}-${p.max} out of 15 (incomplete assessment)"
        else -> "unset"
    }

    /** honest reasons for exec failures: [label] is the action name */
    fun fail(label: String, error: String?, rc: Int?): String = "$label: " + (error?.takeIf { it.isNotBlank() } ?: when (rc) {
        null -> "no response"
        2 -> "MCC declined (code 2)"
        else -> "error (code $rc)"
    })

    /** Approve and reject return code 2 for stale or rebuilt plans. Reload the notice and check [newPlan]. */
    fun planChanged(error: String?): Boolean = error != null && ("wrong plan" in error || "plan changed" in error)

    /**
     * Match the exact refusal prefix. Paths in the remaining message may contain the same words. A stale or
     * changed plan can have a successor, but an infeasible one has none.
     */
    fun newPlan(error: String?): Boolean = error != null && (error.startsWith("wrong plan") || error.startsWith("plan changed (files differ)"))

    /** 0.8.4: retemplate is a server command since MCC 3.1.15; an older MCC answers "unknown command" */
    const val RETEMPLATE_GAP = "Update MCC to change the template. The handoff is unchanged."
    const val RETEMPLATE_NOTE = "Templates can only be changed before sending a handoff."
    const val TOKEN_MISSING = "Missing ~/mcc/gh_token. Handoffs stay queued on the phone and replies cannot be fetched. " +
        "Save the private MCC repository token in ~/mcc/gh_token in Termux and try again."
    const val SERVER_PENDING = "waiting for server analysis"
    const val AFTER_UNDECLARED = "no links declared"
    const val AFTER_NONE = "no dependencies"
}
