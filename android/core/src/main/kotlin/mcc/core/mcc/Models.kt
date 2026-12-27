package mcc.core.mcc

/**
 * Display the task status recorded by MCC, Ledger or the bus.
 * Reading a status never changes it. Only the user can confirm a task.
 */
enum class TaskStatus(val raw: String, val ru: String) {
    PLANNED("planned", "planned"),
    WORKING("working", "in progress"),
    PAUSED("paused", "paused"),
    BLOCKED("blocked", "blocked"),
    WAITING_USER("waiting_user", "waiting for user"),
    REVIEW("review", "submitted for review"),
    REWORK("rework", "needs revision"),
    DONE_CLAIMED("done_claimed", "assignee reports complete"),
    /** Only ever shown when read from a record (Ledger/MCC); set only by the user, never by this app. */
    CONFIRMED("confirmed", "confirmed"),
    CANCELLED("cancelled", "cancelled"),
    UNKNOWN("?", "unknown");

    companion object {
        /** Map bus and older service labels to the current task status codes. */
        val ALIASES = mapOf(
            "in_progress" to WORKING, "claimed" to WORKING, "question" to WAITING_USER, "done" to DONE_CLAIMED,
            "canceled" to CANCELLED,
        )
        /** display order on the Tasks screen */
        val ORDER = listOf(WAITING_USER, BLOCKED, REWORK, WORKING, PAUSED, REVIEW, PLANNED, DONE_CLAIMED, CONFIRMED,
            CANCELLED, UNKNOWN)

        fun parse(s: String?): TaskStatus? {
            if (s == null) return null
            val k = s.trim().lowercase()
            return entries.firstOrNull { it.raw == k } ?: ALIASES[k] ?: UNKNOWN
        }
    }
}

enum class Kind(val raw: String?, val ru: String) {
    TASK("task", "task"), IDEA("idea", "idea"), PRODUCT_IDEA("product_idea", "product idea"),
    NOTE("note", "note"), UNSORTED(null, "unprocessed");

    val isIdeaLike: Boolean get() = this != TASK

    companion object {
        fun parse(s: String?): Kind = entries.firstOrNull { it.raw != null && it.raw == s } ?: UNSORTED

        /**
         * Require an exact kind match. Missing or inconsistent type and vault markers resolve to UNSORTED,
         * hiding private text.
         */
        fun ofRecord(kind: String?, vaultMark: Boolean, kindMarks: List<String?>): Kind =
            ofRecord(kind, vaultMark, kindMarks, Whitelist::exact)

        /** Tests can supply [exact]. The public overload always passes Whitelist::exact. */
        internal fun ofRecord(kind: String?, vaultMark: Boolean, kindMarks: List<String?>, exact: (Any?) -> String?): Kind {
            val k = parse(kind)
            if (vaultMark) return UNSORTED
            // Only exact matches in the generated Whitelist.kt are executable. Treat everything else as an idea.
            if (k == TASK && exact(kind) == null) return UNSORTED
            if (kindMarks.any { it != null && it != k.raw }) return UNSORTED
            return k
        }
    }
}

/**
 * One captured action. [after] lists one-based dependency numbers. Null means unspecified and an empty list
 * means no dependencies.
 */
data class SubTask(
    val title: String, val quadrant: String? = null, val targetAgent: String? = null, val after: List<Int>? = null,
    /** "<task_id>.<k>" once promoted (task.subtasks) */
    val subtaskId: String? = null,
)

/** MCC 3.1.8.1 tasks_source: who split the meaning (mcc-split-1 = the server model) */
data class TasksSource(val format: String?, val by: String?, val model: String?, val at: String?, val fileSha256: String?) {
    val byServer: Boolean get() = format == "mcc-split-1"
}

/** Agenda acceptance record (agenda-capture-acceptance-1) mirrored into task.proposal.acceptance */
data class Acceptance(val acceptanceId: String?, val decision: String?, val authority: String?, val ts: String?,
                      val canonicalRef: String?, val reason: String?)
data class WordFixSuggestion(val heard: String, val correct: String)

data class CaptureItem(
    val id: String,
    val created: String?,
    val source: String?,
    val kind: Kind,
    val quadrant: String?,
    val product: String?,
    val deadline: String?,
    val deadlineRaw: String?,
    val summary: String?,
    val text: String,
    val textLen: Int,
    val tasks: List<SubTask>,
    val confidence: String?,
    val classified: Boolean,
    val classifyError: String?,
    val unclearWords: List<String>,
    val suggestedFixes: List<WordFixSuggestion>,
    /** queue status: pending / queued / cancelled / pushed */
    val status: String?,
    /** User approval of the read-back only. */
    val readbackOk: Boolean,
    val readbackBy: String?,
    val promotedAt: String?,
    val pushedAt: String?,
    val taskId: String?,
    val taskStatus: TaskStatus?,
    /** MCC 3.1.5: revision, Coura key and the stored receipt (read-only); null for ideas or an old bridge */
    val revision: TaskRevision? = null,
    /** The proposal revision and content digest shown to the user before approval. */
    val proposalRevisionId: String? = null,
    val proposalSha: String? = null,
    /** 0.3 bridge: revision links (MCC item fields written by the bridge with MCC's own functions) */
    val supersedes: String? = null,
    val supersededBy: String? = null,
    val trashedAt: String? = null,
    val trashUntil: String? = null,
    val readbackUndoAt: String? = null,
    /** full texts, only from `item --id=` (null in the compact list) */
    val rawText: String? = null,
    val normalizedText: String? = null,
    val sttRaw: String? = null,
    /** MCC 3.1.6: the agent the record is for (MCC's fixed agent table) and how MCC decided it */
    val targetAgent: String? = null,
    val agentBy: String? = null,
    val timing: CaptureTiming? = null,
    /** v0.6 (bridge 0.6, MCC 3.1.8.1): sha256 of the raw text, the server split and its warnings */
    val rawSha256: String? = null,
    val tasksSource: TasksSource? = null,
    val afterWarnings: List<String> = emptyList(),
    val tasksHistoryN: Int? = null,
    /** task.proposal.state (local / accepted / ...) and the acceptance record when present */
    val proposalState: String? = null,
    val acceptance: Acceptance? = null,
    /** task.status_origin.kind (mcc_exec / confirmation / agenda_acceptance) */
    val statusOrigin: String? = null,
    /** 0.7.1 (bridge 0.7.0, MCC 3.1.10): task_trash.state - trashed | delete_requested; null = not in the task trash */
    val taskTrashState: String? = null,
) {
    /** Hide an Agenda task pending deletion from ordinary lists and show it in Task trash. */
    val deleteRequested: Boolean get() = taskTrashState == "delete_requested"
    /** 0.7.1: in the task trash one way or the other */
    val inTaskTrash: Boolean get() = deleteRequested || (taskTrashState == "trashed" && status == "cancelled")
    /** A completed split exists only when the server model has written it. */
    val serverSplit: Boolean get() = tasksSource?.byServer == true
    /** moved to the trash by this app (MCC status cancelled, readback_by app_trash); the file is kept */
    val isTrashed: Boolean get() = status == "cancelled" && readbackBy == "app_trash"
    val isSuperseded: Boolean get() = supersededBy != null || readbackBy == "superseded"
    /** the product/topic chip: null when MCC wrote nothing meaningful ("none", "null", "", "-") */
    val productLabel: String? get() = Chips.product(product)
    /** still only on the phone and changeable (not pushed, not promoted, no Coura receipt) */
    val onPhoneOnly: Boolean
        get() = status == "queued" && pushedAt == null && promotedAt == null && revision?.receipt == null
    val isTask: Boolean get() = kind == Kind.TASK
    val isOnPhoneIdea: Boolean get() = kind.isIdeaLike && status == "queued"
    val isCancelled: Boolean get() = status == "cancelled"
    /** may leave the phone (MCC can_hand): the user said yes to the read-back, or took the idea in work */
    val approved: Boolean get() = readbackOk || promotedAt != null
    /** A task awaiting read-back approval or a recording with uncertain words. */
    val needsAnswer: Boolean
        get() = !isCancelled && status != "pushed" &&
            ((isTask && !approved && status == "queued") || unclearWords.isNotEmpty())
}

/** MCC 3.1.6 capture timing (ms); calls = model calls (1, 2 with the one retry) */
data class CaptureTiming(val sttMs: Int?, val classifyMs: Int?, val totalMs: Int?, val calls: Int?)

data class CaptureOutcome(
    val ok: Boolean,
    val heard: String?,
    val said: List<String>,
    val item: CaptureItem?,
    val error: String?,
    val exit: Int?,
    val audio: String?,
    val rms: Int?,
    val sttRaw: String?,
    val stdoutTail: String?,
    /** The bridge omits heard and stt_raw for ideas to keep idea text private. */
    val vaultRedacted: Boolean = false,
)

data class WhisperCheck(val bin: Boolean, val model: Boolean, val missing: List<String>)

/** chips on an item card: hide empty values instead of showing "none" */
object Chips {
    private val EMPTY = setOf("", "none", "null", "-", "n/a", "na", "none", "unknown")
    fun product(p: String?): String? = p?.trim()?.takeUnless { it.lowercase() in EMPTY }
}

data class DoctorReport(
    val python: String?,
    val mccHome: String?,
    val captureSh: Boolean,
    val queueDir: Boolean,
    val mccRelease: String?,
    val flags: Set<String>,
    val whisper: WhisperCheck?,
    val audioDir: String?,
    val audioDirReadable: Boolean,
    val llmUp: Boolean,
    val mcpPortOpen: Boolean,
    val bridgeVersion: String?,
    val bridgeProtocol: Int? = null,
    /** Version comparison reported by the bridge. Null means an older bridge with unknown support. */
    val releaseOk: Boolean? = null,
    val minRelease: String? = null,
    val coura: CouraCheck? = null,
    /** bridge 0.3+: the commands it knows (correct, readback-undo, trash, restore, item) */
    val bridgeCommands: Set<String> = emptySet(),
    /** bridge 0.4: model 8080 and tool server 8765 as measured (GET /health, POST /mcp ping) */
    val stack: StackStatus? = null,
) {
    fun has(flag: String) = flag in flags
    /** below 3.1.5 the app shows no revisions and warns */
    val supportsRevisions: Boolean get() = releaseOk == true && coura?.keyFormat != null
}

data class CouraCheck(
    val adapter: String?,
    val modulePresent: Boolean,
    val configPresent: Boolean,
    val enabled: Boolean,
    val keyFormat: String?,
    val payloadRole: String?,
    val unmeasuredFacts: List<String>,
)

data class ItemsPage(val items: List<CaptureItem>, val total: Int, val problems: List<String>)
