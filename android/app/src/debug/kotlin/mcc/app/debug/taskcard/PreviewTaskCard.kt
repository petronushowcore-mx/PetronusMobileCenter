package mcc.app.debug.taskcard

import mcc.core.exec.AgentReply
import mcc.core.exec.ExecTask
import mcc.core.mcc.CouraReceipt
import mcc.core.mcc.CouraStatus
import mcc.core.mcc.TaskStatus
import java.time.Instant
import java.time.OffsetDateTime

// Synthetic task card view. Reject invalid identities, dates and references.

/** Expected values for `waiting_on` are user, agent:<id>, witness and none. */
data class WaitingOn(val raw: String) {
    val ru: String get() = when {
        raw == "user" -> "waiting for user"
        raw == "witness" -> "waiting for independent review"
        raw == "none" -> "no pending dependencies"
        raw.startsWith("agent:") -> "waiting for worker ${raw.removePrefix("agent:")}"
        else -> "unknown"
    }
    companion object {
        private val RX = Regex("^(user|witness|none|agent:${Ids.BARE})$")
        fun valid(s: String) = RX.matches(s)
        val USER = WaitingOn("user"); val WITNESS = WaitingOn("witness"); val NONE = WaitingOn("none")
        fun agent(id: String) = WaitingOn("agent:$id")
    }
}

/** Only exact canonical identities are valid. Reject changed case, spaces and missing prefixes. */
object Ids {
    const val BARE = "[a-z0-9][a-z0-9_.-]{0,40}"
    private val BARE_RX = Regex("^$BARE$")
    private val PARTY = Regex("^(user|agent:$BARE|witness:$BARE)$")
    /** Reviewers must be a user, an agent or a witness with a canonical ID. */
    fun party(s: String?): String? = s?.takeIf { PARTY.matches(it) }
    /** A missing target denotes the user. Normalize bare agent IDs and reject invalid executors. */
    fun executor(bare: String?, nullIsUser: Boolean = true): String? = when {
        bare == null -> if (nullIsUser) "user" else null
        bare == "user" -> "user"
        BARE_RX.matches(bare) -> "agent:$bare"
        else -> null
    }
}

/** Accept Instant values with offsets. Invalid or missing timestamps become null. */
object Times {
    fun parse(s: String?): Instant? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
}

/** An assignee’s completion claim and independent acceptance are distinct events. */
enum class AttemptOutcome(val raw: String, val ru: String, val final: Boolean) {
    RUNNING("running", "in progress", false),
    WAITING_USER("waiting_user", "awaiting your response", false),
    /** Read back the same attempt after an unknown outcome before considering a retry. */
    OUTCOME_UNKNOWN("outcome_unknown", "unknown outcome · read the state before any retry", false),
    FAILED("failed", "failed", true),
    DONE_CLAIMED("done_claimed", "worker reports completion", true),
    ACCEPTED("accepted", "independently accepted", true),
}

/** An approval requires an attempt ID. Confirmation alone lacks this field. Do not change the wire format. */
data class AcceptanceRecord(val attemptId: String?, val reviewer: String?, val fromAgent: String?, val mode: String?, val ts: String?)

/** One handoff represents one attempt. A null executor is invalid. */
data class Attempt(
    val attemptId: String, val executor: String?, val startedAt: String?, val observedAt: String?,
    val outcome: AttemptOutcome, val note: String?, val resultRef: String?, val acceptedBy: String? = null,
    /** Superseded attempts cannot close a later one. */
    val superseded: Boolean = false,
)

enum class AskKind(val ru: String) { QUESTION("question for you"), BLOCKER("blocker") }

/** Use the actual addressee from the current attempt’s question or blocker. */
data class Ask(val kind: AskKind, val text: String, val options: List<String>, val fromAttempt: String?,
               val askedAt: String?, val addressee: String, val holder: String? = null, val need: String? = null)

/** Take result links only from a valid reply busRef. Release only on a final outcome. */
data class ResultLink(val ref: String?, val fromAttempt: String, val storedAt: String?, val executorReleased: Boolean) {
    val valid: Boolean get() = ref != null
}

data class PreviewTaskCard(
    val taskId: String, val title: String, val status: TaskStatus, val waitingOn: WaitingOn,
    val attempts: List<Attempt>, val ask: Ask?, val result: ResultLink?, val problems: List<String> = emptyList(),
) {
    val current: Attempt? get() = attempts.lastOrNull { !it.superseded }
    /** Only independent approval of the current attempt closes the task. */
    val acceptedNow: Boolean get() = current?.outcome == AttemptOutcome.ACCEPTED
}

object PreviewTaskCardRules {
    /** Enforce the closed set of view fields during construction. */
    val ALLOWED_FIELDS = setOf("taskId", "title", "status", "waitingOn", "attempts", "ask", "result", "problems",
        "attemptId", "executor", "startedAt", "observedAt", "outcome", "note", "resultRef", "acceptedBy", "superseded",
        "kind", "text", "options", "fromAttempt", "askedAt", "addressee", "holder", "need",
        "ref", "storedAt", "executorReleased", "raw")
    private val VIEW_CLASSES = listOf(PreviewTaskCard::class.java, Attempt::class.java, Ask::class.java, ResultLink::class.java, WaitingOn::class.java)

    /** Reject any view field outside ALLOWED_FIELDS. */
    fun enforceAllowedFields() {
        val extra = VIEW_CLASSES.flatMap { c -> c.declaredFields.filter { !it.isSynthetic && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { "${c.simpleName}.${it.name}" to it.name } }.filter { it.second !in ALLOWED_FIELDS }.map { it.first }
        check(extra.isEmpty()) { "fields outside ALLOWED_FIELDS · $extra" }
    }

    /** Require independent verification for acceptance. */
    val INDEPENDENT_MODES = setOf("witness", "user", "auto_review")

    /** Allow only bounded bus paths with safe characters. Reject parent paths, schemes and controls. */
    private val BUS_REF = Regex("^bus:[A-Za-z0-9_][A-Za-z0-9_./-]{0,195}$")
    private const val INVALID_REF = "invalid"
    fun validBusRef(s: String?): String? = s?.takeIf { it.length <= 200 && BUS_REF.matches(it) && ".." !in it && "//" !in it }

    /** Require every acceptance check to pass. Report and reject mismatches. */
    internal fun acceptanceProblem(rec: AcceptanceRecord, att: Attempt, reply: AgentReply?, isCurrent: Boolean): String? {
        val reviewer = Ids.party(rec.reviewer)
        val author = Ids.party(rec.fromAgent)
        val worker = reply?.let { Ids.executor(it.fromAgent, nullIsUser = false) }
        val acc = Times.parse(rec.ts); val claim = Times.parse(reply?.receivedUtc); val start = Times.parse(att.startedAt)
        return when {
            !isCurrent -> "acceptance ${att.attemptId} · superseded attempt"
            att.outcome != AttemptOutcome.DONE_CLAIMED -> "acceptance ${att.attemptId} · no completion claim"
            reviewer == null -> "acceptance ${att.attemptId} · missing or invalid reviewer"
            author == null || author != reviewer -> "acceptance ${att.attemptId} · reviewer and author differ"
            att.executor == null -> "acceptance ${att.attemptId} · invalid worker ID"
            worker == null -> "acceptance ${att.attemptId} · invalid response author"
            reviewer == att.executor || reviewer == worker -> "self-approval rejected for ${att.attemptId}"
            rec.mode == null || rec.mode !in INDEPENDENT_MODES -> "acceptance ${att.attemptId} · mode ${rec.mode ?: "?"} lacks an independent review"
            acc == null || claim == null || start == null -> "acceptance ${att.attemptId} · missing or invalid time"
            claim.isBefore(start) -> "acceptance ${att.attemptId} · completion predates the attempt"
            !acc.isAfter(claim) -> "acceptance ${att.attemptId} · review must follow the completion claim"
            else -> null
        }
    }

    /** Build from existing contracts. A Coura receipt records transport only. Approval must name the attempt. */
    fun from(task: ExecTask, receipt: CouraReceipt? = null, acceptance: AcceptanceRecord? = null): PreviewTaskCard {
        enforceAllowedFields()
        val ex = task.execution
        val problems = mutableListOf<String>()
        val hs = ex?.handoffs.orEmpty().sortedWith(compareBy(nullsFirst()) { Times.parse(it.createdUtc) })
        val lastId = hs.lastOrNull()?.id
        val userQuestions = ex?.questions.orEmpty().filter { it.open && it.addressee == "user" }
        val attempts = hs.map { h ->
            val executor = Ids.executor(h.targetAgent)
            if (executor == null) problems += "worker ${h.id} must be user or agent:<id>"
            val reply = ex?.replies.orEmpty().lastOrNull { it.handoffId == h.id }
            val q = userQuestions.lastOrNull { it.handoffId == h.id }
            val outcome = when {
                receipt?.attemptId == h.id && receipt.status == CouraStatus.OUTCOME_UNKNOWN -> AttemptOutcome.OUTCOME_UNKNOWN
                q != null -> AttemptOutcome.WAITING_USER
                reply?.kind == "failed" -> AttemptOutcome.FAILED
                reply?.kind == "done" -> AttemptOutcome.DONE_CLAIMED
                else -> AttemptOutcome.RUNNING
            }
            Attempt(h.id, executor, h.createdUtc, reply?.receivedUtc ?: q?.askedUtc ?: h.pushedUtc, outcome,
                note = if (outcome == AttemptOutcome.OUTCOME_UNKNOWN) receipt?.statusRu else null,
                // Use only the completed reply’s busRef as a result. Mark invalid references explicitly.
                resultRef = reply?.takeIf { outcome == AttemptOutcome.DONE_CLAIMED }?.busRef?.let { validBusRef(it) ?: INVALID_REF },
                superseded = h.id != lastId)
        }.toMutableList()
        if (ex?.confirmation != null && acceptance == null) problems += "A confirmation without an attempt ID does not count as acceptance"
        if (acceptance != null) {
            val i = attempts.indexOfFirst { it.attemptId == acceptance.attemptId }
            if (i < 0) problems += "acceptance for ${acceptance.attemptId ?: "?"} · attempt not found"
            else {
                val a = attempts[i]
                val reply = ex?.replies.orEmpty().lastOrNull { it.handoffId == a.attemptId }
                val why = acceptanceProblem(acceptance, a, reply, isCurrent = a.attemptId == lastId)
                if (why != null) problems += why
                else attempts[i] = a.copy(outcome = AttemptOutcome.ACCEPTED, acceptedBy = Ids.party(acceptance.reviewer))
            }
        }
        val cur = attempts.lastOrNull()
        // Show only the current attempt’s question addressed to the user.
        val curQ = cur?.let { c -> userQuestions.lastOrNull { it.handoffId == c.attemptId } }
        val ask = when {
            curQ != null -> Ask(AskKind.QUESTION, curQ.text, emptyList(), curQ.handoffId, curQ.askedUtc, addressee = curQ.addressee!!)
            ex?.status == "blocked" -> Ask(AskKind.BLOCKER, ex.question ?: "no reason recorded", emptyList(), cur?.attemptId, ex.updatedUtc, addressee = "user")
            else -> null
        }
        val waiting = when {
            ask != null -> WaitingOn.USER
            cur == null -> WaitingOn.NONE
            cur.outcome == AttemptOutcome.ACCEPTED -> WaitingOn.NONE
            cur.outcome == AttemptOutcome.DONE_CLAIMED -> WaitingOn.WITNESS
            else -> cur.executor?.takeIf { it.startsWith("agent:") }?.let { WaitingOn(it) } ?: WaitingOn.USER
        }
        val withResult = attempts.lastOrNull { it.resultRef != null }
        val result = withResult?.let { ResultLink(validBusRef(it.resultRef), it.attemptId, it.observedAt, executorReleased = it.outcome.final) }
        return PreviewTaskCard(task.taskId ?: task.captureId, task.summary ?: "untitled",
            TaskStatus.parse(task.taskStatus) ?: TaskStatus.UNKNOWN, waiting, attempts, ask, result, problems)
    }
}
