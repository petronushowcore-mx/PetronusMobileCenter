package mcc.core.mcc

/**
 * Coura is the local phone inbox at ~/mcc/state/coura. The service handles outgoing tasks. The app only reports
 * inbox state and never resends or claims delivery.
 */
enum class CouraStatus(val raw: String) {
    STORED("STORED"), QUEUED("QUEUED"), THREAD_ACCEPTED("THREAD_ACCEPTED"), OUTCOME_UNKNOWN("OUTCOME_UNKNOWN"),
    SKIPPED("SKIPPED"), REFUSED("REFUSED"), NOT_CONNECTED("NOT_CONNECTED"), DISABLED("DISABLED"),
    NOT_HANDED("NOT_HANDED"), ERROR("ERROR"), UNKNOWN("?");

    /** MCC HELD: the key is taken in Coura (OUTCOME_UNKNOWN included: it may have gone, never auto-repeated). */
    val held: Boolean get() = this in HELD

    companion object {
        val HELD = setOf(STORED, QUEUED, THREAD_ACCEPTED, OUTCOME_UNKNOWN)
        fun parse(s: String?): CouraStatus? = if (s == null) null else entries.firstOrNull { it.raw == s } ?: UNKNOWN
    }
}

object CouraKey {
    private val REV = Regex("^mcc/task/([^/]+)/rev/([0-9a-f]{12})$")
    fun of(taskId: String, revision: String): String = "mcc/task/$taskId/rev/${revision.take(12)}"
    fun isRevisionKey(key: String?) = key != null && REV.matches(key)
    fun rev12(key: String?): String? = key?.let { REV.find(it)?.groupValues?.get(2) }
    /** a 3.1.4 key (no /rev/): which text went is not known */
    fun isLegacy(key: String?) = !key.isNullOrEmpty() && "/rev/" !in key
}

val UNMEASURED_FACTS = listOf("delivered_to_reader", "execution", "verification", "acceptance", "deployment")

data class CouraReceipt(
    val status: CouraStatus,
    val heldStatus: CouraStatus?,
    /** what Coura's transport reported, only if MCC wrote it */
    val transportFact: String?,
    val unmeasuredFacts: List<String>,
    val key: String?,
    val revision: String?,
    val supersedes: String?,
    val heldByKey: Boolean,
    val bytesDelivered: String?,
    val attemptId: String?,
    val read: String?,
    val dispatch: String?,
    val detail: String?,
    val ts: String?,
    /** MCC's own words (mcc_coura.status_ru), passed by the bridge */
    val statusRu: String?,
) {
    val held: Boolean get() = status.held || heldStatus?.held == true
    val legacyKey: Boolean get() = CouraKey.isLegacy(key)
    /** only REFUSED / NOT_CONNECTED / ERROR may be retried, by MCC's own --coura; never OUTCOME_UNKNOWN */
    val retryable: Boolean get() = status in setOf(CouraStatus.REFUSED, CouraStatus.NOT_CONNECTED, CouraStatus.ERROR)
}

data class TaskRevision(
    val revision: String?,
    val rev12: String?,
    val couraKey: String?,
    val receipt: CouraReceipt?,
    val historyCount: Int,
    /** true: THIS revision is held in Coura; false: an older one is (task edited since); null: no receipt / unknown */
    val revisionHanded: Boolean?,
    val payloadRole: String?,
)

/** English words. Mirrors mcc_coura.status_ru; MCC's own text wins when present. */
object CouraWords {
    private val FORBIDDEN = listOf("delivery receipt", "already handed off", "delivered", "read", "completed")

    fun status(r: CouraReceipt): String {
        val own = r.statusRu?.takeIf { it.isNotBlank() && FORBIDDEN.none { f -> it.contains(f, ignoreCase = true) } }
        return own ?: mirror(r)
    }

    fun mirror(r: CouraReceipt): String = when {
        r.status == CouraStatus.OUTCOME_UNKNOWN ->
            "OUTCOME_UNKNOWN - delivery may have occurred. No automatic retry."
        r.status == CouraStatus.SKIPPED && r.heldStatus == CouraStatus.OUTCOME_UNKNOWN ->
            "SKIPPED - key busy, previous outcome unknown (OUTCOME_UNKNOWN). These bytes were not delivered."
        r.status == CouraStatus.SKIPPED ->
            "SKIPPED - Coura already holds this revision key (${r.heldStatus?.raw ?: "?"}). These bytes were not delivered."
        r.status in setOf(CouraStatus.STORED, CouraStatus.QUEUED, CouraStatus.THREAD_ACCEPTED) ->
            "${r.status.raw} - Coura accepted the transfer. Reading, execution and verification remain unconfirmed."
        r.status == CouraStatus.REFUSED -> "REFUSED - Coura declined the transfer" + (r.detail?.let { ": $it" } ?: "")
        r.status == CouraStatus.NOT_CONNECTED -> "NOT_CONNECTED - Coura is not connected on the phone"
        r.status == CouraStatus.DISABLED -> "DISABLED - Coura is off (MCC_COURA=0)"
        r.status == CouraStatus.NOT_HANDED -> "NOT_HANDED - task cannot be sent yet"
        r.status == CouraStatus.ERROR -> "ERROR - MCC handoff failure" + (r.detail?.let { ": $it" } ?: "")
        else -> r.status.raw
    }

    fun factRu(f: String): String = when (f) {
        "delivered_to_reader" -> "read by recipient"
        "execution" -> "execution"
        "verification" -> "verification"
        "acceptance" -> "acceptance"
        "deployment" -> "deployment"
        else -> f
    }

    fun unmeasuredLine(r: CouraReceipt): String =
        "Not measured · " + r.unmeasuredFacts.ifEmpty { UNMEASURED_FACTS }.joinToString(", ") { factRu(it) }

    fun revisionLine(t: TaskRevision): String? {
        val r = t.receipt ?: return t.rev12?.let { "Revision $it has not been sent to Coura" }
        return when {
            r.legacyKey -> "An older version sent this without a revision ID. The exact text is unknown. It will not be sent again."
            t.revisionHanded == false -> "Task changed after handoff. Coura holds the earlier revision ${CouraKey.rev12(r.key) ?: "?"}, " +
                "current revision ${t.rev12 ?: "?"} will use a new revision key"
            else -> "Revision ${t.rev12 ?: r.revision?.take(12) ?: "?"}" +
                (r.supersedes?.let { ", replaces ${it.take(12)}" } ?: "")
        }
    }
}

/** Payload MCC hands to Coura (schema mcc-coura-task-1). Only role capture_proposal is accepted. */
data class CouraPayload(
    val schema: String, val role: String, val revision: String?, val supersedes: String?, val taskId: String?,
    val summary: String?, val targetAgentIsSuggestion: Boolean, val agendaRef: String?,
)

sealed interface PayloadCheck {
    data class Ok(val payload: CouraPayload) : PayloadCheck
    data class Rejected(val why: String) : PayloadCheck
}
