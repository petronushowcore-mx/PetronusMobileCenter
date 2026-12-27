package mcc.core.exec

/** v0.6: what MCC 3.1.7 / 3.1.8 / 3.1.8.1 `mcc-exec.sh --json` returns, as the app shows it. Unknown keys are ignored. */

data class PlanOp(val n: Int, val tool: String, val args: Map<String, String>, val dependsOn: List<Int>)
data class PlanPreview(val from: String?, val to: String?, val dryRun: Boolean)
data class ExecPlan(
    val action: String?, val ops: List<PlanOp>, val sha256: String, val previews: List<PlanPreview>,
    val problems: List<String>, val approvedUtc: String?, val approvedBy: String?, val executedUtc: String?,
    /** push buttons: the notification question of this plan (kept outside the plan sha); null on an older MCC */
    val question: PlanQuestion? = null,
) {
    /** what the app sends as --plan (16 hex, as MCC's own notification does) */
    val planArg: String get() = sha256.take(16)
}
/** push buttons `plan.question`: one question per plan instance; MCC keeps every wording and every postponement */
data class PlanQuestion(
    val questionId: String, val askedUtc: String?, val expiresUtc: String?, val wordings: List<PlanWording>,
    val postponements: List<PlanPostponement>, val answered: PlanAnswered?,
)
/** one wording of the same plan, n from 1 (style ops | plain | steps; by mcc for the first, mcc-rules on the user's request) */
data class PlanWording(val n: Int, val style: String?, val text: String, val ts: String?, val by: String?, val requestedBy: String?, val notification: String?)
data class PlanPostponement(val n: Int, val ts: String?, val until: String?, val by: String?, val wording: Int?)
data class PlanAnswered(val answer: String?, val ts: String?, val by: String?)
data class ExecStep(val n: Int, val kind: String?, val tool: String?, val ok: Boolean?, val error: String?)
data class Handoff(val id: String, val template: String?, val targetAgent: String?, val outboxFile: String?, val createdUtc: String?, val pushedUtc: String?)
data class AgentReply(
    val handoffId: String?, val kind: String?, val fromAgent: String?, val text: String?, val receivedUtc: String?,
    /** 3.1.8.1: how the reply came (relay name) and the bus message ref, if it came over the bus */
    val relay: String? = null, val busRef: String? = null,
)
data class AgentQuestion(
    val questionId: String, val handoffId: String?, val fromAgent: String?, val addressee: String?, val text: String,
    val askedUtc: String?, val answeredUtc: String?, val state: String?,
) { val open: Boolean get() = state == "open" && answeredUtc == null }
data class HistoryRow(val ts: String?, val status: String?, val authority: String?, val note: String?)
data class ModelVerdict(val modelId: String?, val modelVersion: String?, val verdict: String?, val reason: String?)
data class Confirmation(
    val confirmedBy: String?, val mode: String?, val modeRu: String?, val authority: String?, val ts: String?,
    val ledgerReceipt: String?, val witnessCheck: String?, val userDecision: Boolean?, val verdict: ModelVerdict?,
)
data class Execution(
    val taskId: String?, val route: String?, val routeVia: String?, val routeReason: String?,
    val template: String?, val templateVia: String?, val action: String?, val targetAgent: String?,
    val status: String?, val waitingFor: String?, val question: String?,
    val plan: ExecPlan?, val steps: List<ExecStep>, val handoffs: List<Handoff>, val replies: List<AgentReply>,
    val questions: List<AgentQuestion>, val confirmation: Confirmation?, val history: List<HistoryRow>, val updatedUtc: String?,
) {
    /** MCC writes template_via "model ..." when the model suggested the template, "rules (...)" otherwise */
    val templateByModel: Boolean get() = templateVia?.trim()?.startsWith("model") == true
    val openQuestion: AgentQuestion? get() = questions.lastOrNull { it.open }
    val waitsPlan: Boolean get() = status == "waiting_user" && waitingFor == "plan_approval" && plan != null
    val waitsAnswer: Boolean get() = status == "waiting_user" && waitingFor == "agent_question"
    /** The user may mark this task done. */
    val canConfirm: Boolean get() = status in CONFIRMABLE || (status == "waiting_user" && waitingFor == "user_action")
    val closedByModel: Boolean get() = confirmation?.mode == "auto_review"

    companion object { val CONFIRMABLE = setOf("done_pending_confirm", "reply_received") }
}
data class ExecTask(
    val captureId: String, val taskId: String?, val summary: String?, val quadrant: String?, val deadline: String?,
    val taskStatus: String?, val execution: Execution?,
    /** 3.1.8.2: ISO UTC (`*_at`) + the backend's own display in its zone; null = the time is not known */
    val createdAt: String? = null, val createdDisplay: String? = null, val updatedAt: String? = null, val updatedDisplay: String? = null,
    /** 3.1.8.2: the whole timed history (status + list); empty on older MCC */
    val timeline: List<TimedEvent> = emptyList(),
    /** MCC release of the status or list reply which provided this task. */
    val release: String? = null,
)

/** 3.1.8.2 history[] element: `at` ISO UTC or null (old record, the time is not known; never invented) */
data class TimedEvent(val at: String?, val event: String?, val text: String, val source: String?, val display: String?)

/** 3.1.8.2 reply of `history <id>` */
data class ItemHistory(
    val captureId: String, val kind: String?, val summary: String?, val createdAt: String?, val createdDisplay: String?,
    val updatedAt: String?, val updatedDisplay: String?, val events: List<TimedEvent>,
)

/** 3.1.8.2 envelope `tz` (+ now_* of `tz` / `tz-set`) */
data class TzInfo(
    val tz: String?, val source: String?, val fallbackUtc: Boolean, val default: String?, val label: String?, val problem: String?,
    val nowUtc: String? = null, val nowDisplay: String? = null,
)

data class PriorityScore(
    val min: Int?, val max: Int?, val score: Int?, val unknown: List<String>, val complete: Boolean, val none: Boolean,
    val confidence: String?, val parts: List<PriorityPart> = emptyList(),
)
data class PriorityPart(val part: String, val ru: String?, val value: Int?)

data class AgendaRow(
    val taskId: String?, val captureId: String, val quadrantWire: String?, val deadline: String?, val summary: String?,
    val taskStatus: String?, val taskStatusRu: String?, val proposalState: String?, val execStatus: String?,
    val route: String?, val confirmedBy: String?, val closedByModel: Boolean, val closeMarkRu: String?, val priority: PriorityScore?,
    /** 3.1.8.2 */
    val createdAt: String? = null, val createdDisplay: String? = null, val updatedAt: String? = null, val updatedDisplay: String? = null,
    /** 3.1.9: Eisenhower block, the user's place in it (null = not set for this block), priority words, the card in short */
    val block: String? = null, val rank: Int? = null, val rankSetAt: String? = null, val rankSetDisplay: String? = null,
    val priorityWords: List<String> = emptyList(), val hasCard: Boolean = false, val openClarifications: Int? = null, val gist: String? = null,
)
data class Agenda(val filter: String, val count: Int, val tasks: List<AgendaRow>)

data class HandoffTemplate(val id: String, val agent: String?, val title: String, val ask: String?)
data class TemplateSet(val templates: List<HandoffTemplate>, val localRead: List<String>, val localWrite: List<String>)
data class StatusDef(val code: String, val labelRu: String, val who: String?, val action: String?)
data class OutboxRow(val id: String, val file: String?, val template: String?, val targetAgent: String?, val createdUtc: String?)

data class Notice(
    val format: String?, val taskId: String?, val captureId: String?, val title: String, val text: String,
    val actions: List<String>, val createdUtc: String?, val questionId: String?, val kind: String?, val file: String?,
    /** push buttons plan question: the machine action ids (yes, no, postpone, rephrase; a question action has no shell line), the
     *  plan it is bound to (16 hex), the wording shown and the texts the notification shows before the answer */
    val actionIds: List<String> = emptyList(), val questionType: String? = null, val planSha: String? = null,
    val wording: Int? = null, val wordingsMax: Int? = null, val question: String? = null, val brief: String? = null,
    val summary: String? = null, val askedUtc: String? = null, val expiresUtc: String? = null,
    /** MCC's plan generation of the task (1 + the plans before it): two questions of one task, even of one second, are
     *  ordered by it; null on a server without it */
    val planGeneration: Int? = null,
    /** 3.1.19: the server release (`mcc`) in the envelope of the notices reply that carried this notice (set by
     *  ExecRepository.checkNotifications; null = not from such a reply). The question keeps it, so the release gate of
     *  the answers from the notification needs no read of its own */
    val release: String? = null,
    val bindsQuestionId: Boolean = false,
) {
    /** one Android notification per item: the question id when there is one, else the file name; push buttons: a new wording of a
     *  plan question is a new item ("#w<n>"), its first wording keeps the old key */
    val dedupeKey: String get() = (questionId?.takeIf { it.isNotBlank() }?.let { "q:$it" } ?: ("f:" + (file ?: (taskId + "|" + createdUtc)))) + (if (answerable && (wording ?: 1) > 1) "#w$wording" else "")
    val isQuestion: Boolean get() = kind == "question"
    /** A translated label cannot override an explicit action identifier. */
    val offersConfirmation: Boolean get() = !isQuestion && if (actionIds.isNotEmpty())
        "confirm" in actionIds else actions.any { it == "Confirm" || it == "Done" }
    /** push buttons: a plan approval question bound to one plan - the only notice answered from the notification. kind "question"
     *  alone is not enough: the agent question (q-...) needs the user's own words, the sufficiency block has no id */
    val answerable: Boolean get() = isQuestion && questionType == "plan_approval" && PQ_RX.matches(questionId ?: "") && SHA16_RX.matches(planSha ?: "") && actionIds.containsAll(ANSWER_IDS)
    /** the task the question belongs to, as the app names it to MCC (capture id first, as every other notice) */
    val target: String? get() = captureId ?: taskId

    /** [answerable], with a valid task id, a wording in 1..wordings_max (at most [MAX_WORDINGS]) and not expired at [now] */
    fun answerableAt(now: java.time.Instant): Boolean {
        if (!answerable) return false
        val id = target ?: return false
        if (runCatching { mcc.core.mcc.Validate.id(id) }.isFailure) return false
        val max = wordingsMax ?: return false
        val w = wording ?: return false
        if (max !in 1..MAX_WORDINGS || w !in 1..max) return false
        return mcc.core.time.MccTime.parse(expiresUtc)?.isAfter(now) == true
    }

    companion object {
        val PQ_RX = Regex("^pq-[0-9a-f]{16}$")
        val SHA16_RX = Regex("^[0-9a-f]{16}$")
        val ANSWER_IDS = listOf("yes", "no")
        /** the most wordings a notice may declare (MCC writes 3) */
        const val MAX_WORDINGS = 9
    }
}

data class TrashRow(
    val trashId: String, val originalPath: String?, val trashedUtc: String?, val trashUntil: String?,
    val restoredUtc: String?, val taskId: String?, val expired: Boolean,
) { val restorable: Boolean get() = restoredUtc == null && !expired }

data class AutoReview(
    val enabled: Boolean, val modeId: String?, val version: String?, val scope: String?, val responsibility: String?,
    val note: String?, val enabledBy: String?,
)
data class RuleMode(val enabled: Boolean, val ruleId: String?, val version: String?, val scope: String?, val note: String?)

data class PassportFile(val path: String, val passportId: String?, val sha256: String?, val knownCount: Int?, val report: List<String>)
data class PassportRow(
    val id: String, val kind: String?, val section: String?, val summary: String, val status: String,
    val conflict: String?, val reason: String?, val defaultChecked: Boolean,
)
data class PassportPreviewData(
    val ok: Boolean, val file: String?, val sha256: String?, val passportId: String?, val errors: List<String>,
    val items: List<PassportRow>, val report: List<String>, val alreadyApplied: Boolean, val deltaSha256: String?,
    val counts: Map<String, Int>,
)
data class LangPack(val lang: String, val name: String?, val version: String?, val ok: Boolean, val problems: List<String>)
/** 0.8.22: [chosen] - the active languages were chosen (the user's ~/mcc/packs/active, MCC_LANG or this run's --lang),
 *  not MCC's default; null - the server is older than 0.8.22 and does not say. [source]: lang / env / file / default. */
data class LangPacks(val active: List<String>, val packs: List<LangPack>, val chosen: Boolean? = null,
                     val source: String? = null, val otherPacksActive: Boolean = false)

/** one reply of `mcc-exec.sh ... --json`; [error] is MCC's own English text; push buttons: [reason] is MCC's machine reason of a
 *  refusal (stale_plan, not_waiting, repeat, ...), null on an older MCC */
data class ExecReply<T>(val rc: Int?, val ok: Boolean, val mcc: String?, val bridge: String?, val error: String?, val value: T?, val tz: TzInfo? = null,
                        val reason: String? = null)

/** result of `mcc-capture.sh --split=FILE` (plain text) */
data class SplitReply(val rc: Int?, val accepted: Boolean, val headline: String?, val tasks: List<String>, val warnings: List<String>, val raw: String)

/** 0.7.1 (MCC 3.1.10 `task-trash`): one task in the task trash. state: trashed (local) | delete_requested (Agenda) */
data class TaskTrashRow(
    val captureId: String, val taskId: String?, val summary: String, val quadrant: String?, val state: String, val stateRu: String,
    val at: String?, val atDisplay: String?, val until: String?, val expired: Boolean, val handoffId: String?, val to: String?,
) {
    val requested: Boolean get() = state == "delete_requested"
}

data class TaskTrash(val days: Int, val rows: List<TaskTrashRow>, val note: String?)

/** 0.7.1: the reply of `task-delete` / `task-restore` */
data class TaskTrashResult(val captureId: String?, val state: String?, val stateRu: String?, val handoffId: String?,
                           val restoredFrom: String?, val trash: TaskTrash?)
