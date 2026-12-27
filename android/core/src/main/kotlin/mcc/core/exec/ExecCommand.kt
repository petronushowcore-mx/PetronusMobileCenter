package mcc.core.exec

import mcc.core.mcc.InvalidCommandArgument
import mcc.core.mcc.MccPaths
import mcc.core.mcc.Validate
import mcc.core.termux.TermuxCommand
import mcc.core.termux.TermuxPaths

/**
 * v0.6: the whitelist of MCC 3.1.7 / 3.1.8 / 3.1.8.1 execution calls (`~/mcc/mcc-exec.sh <cmd> [id] --opt=value --json`).
 * Every value is ONE argv element in the `--opt=value` form; a positional id passes [Validate.id] (starts with a letter
 * or digit), a file path must live in the shared folder Download/MCC. Only the user's tap sends `--by=user`.
 * Nothing here runs by itself: no service, no timer.
 */
sealed class ExecCommand {
    abstract val label: String
    abstract val mutating: Boolean
    open val timeoutMs: Long = 90_000

    // ---- read-only --------------------------------------------------------------------------------------------
    data class Agenda(val filter: String = "all") : ExecCommand() {
        init { if (filter !in AGENDA_FILTERS) throw InvalidCommandArgument("Invalid filter $filter") }
        override val label = "Execution agenda"; override val mutating = false
    }
    data object ListTasks : ExecCommand() { override val label = "Execution list"; override val mutating = false }
    data class Status(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Task execution status"; override val mutating = false
    }
    /** 3.1.8.2: the whole timed history of one record, oldest first */
    data class History(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Recording history"; override val mutating = false
    }
    /** 3.1.8.2: the user's time zone (display only; storage stays UTC) */
    data object Tz : ExecCommand() { override val label = "Show time zone"; override val mutating = false }
    data object Templates : ExecCommand() { override val label = "Execution templates"; override val mutating = false }
    data object Statuses : ExecCommand() { override val label = "Execution statuses"; override val mutating = false }
    data object Outbox : ExecCommand() { override val label = "Outgoing handoffs"; override val mutating = false }
    data object Notifications : ExecCommand() { override val label = "Execution notifications"; override val mutating = false }
    data object AutoReviewShow : ExecCommand() { override val label = "Current closure mode"; override val mutating = false }
    data object RuleShow : ExecCommand() { override val label = "Closure rule"; override val mutating = false }
    data object TrashList : ExecCommand() { override val label = "Execution trash"; override val mutating = false }
    /** 0.7.1 (MCC 3.1.10): the task trash - local deletes and delete requests to the reconciliation agent */
    data object TaskTrash : ExecCommand() { override val label = "Task trash"; override val mutating = false }
    data object LangPacks : ExecCommand() { override val label = "Language packs"; override val mutating = false }
    /** Check that English is selected before asking Termux to update the vocabulary pack. */
    data class LangPacksSet(val langs: List<String>) : ExecCommand() {
        init {
            if (langs.isEmpty() || !langs.all { it in mcc.core.vocab.LangCanon.CODES })
                throw mcc.core.mcc.InvalidCommandArgument("Select English. Received $langs")
        }
        override val label = "Update language packs"; override val mutating = true
    }
    /** 3.1.9: the meaning card of one record */
    data class Card(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Meaning card"; override val mutating = false
    }
    /** 3.1.11: the card queue (auto-compose): jobs with state, stage, elapsed seconds, error and next try */
    data object CardQueue : ExecCommand() { override val label = "Card queue"; override val mutating = false }
    /** Retry one queued card per tap. */
    data class CardRetry(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Retry card queue"; override val mutating = true
    }
    data object Version : ExecCommand() { override val label = "Execution version"; override val mutating = false }
    /** a fixed script: tells only whether ~/mcc/gh_token exists and is not empty; never reads it */
    data object TokenCheck : ExecCommand() { override val label = "Check token"; override val mutating = false; override val timeoutMs = 20_000L }

    // ---- the user's taps ----------------------------------------------------------------------------------------
    data class Start(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Start execution"; override val mutating = true; override val timeoutMs = 180_000L
    }
    sealed class PlanAnswer(val verb: String) : ExecCommand() {
        abstract val id: String
        abstract val plan: String?
        abstract val questionId: String?

        protected fun validateQuestionId() {
            if (questionId != null && (plan == null || !Notice.PQ_RX.matches(questionId.orEmpty()))) {
                throw InvalidCommandArgument("Question references the wrong plan")
            }
        }
    }

    /** Approve a local write plan by hash prefix. Exit code 2 indicates a changed plan. */
    data class Approve(override val id: String, override val plan: String, override val questionId: String? = null) : PlanAnswer("approve") {
        init { validateQuestionId(); Validate.id(id); if (!PLAN_RX.matches(plan)) throw InvalidCommandArgument("Invalid plan $plan") }
        override val label = "Approve plan"; override val mutating = true; override val timeoutMs = 180_000L
    }
    /** Reject a plan as the user. Passing [plan] prevents rejection of a stale version. */
    data class Reject(override val id: String, val note: String? = null, override val plan: String? = null, override val questionId: String? = null) : PlanAnswer("reject") {
        init {
            validateQuestionId(); Validate.id(id); note?.let { ExecValidate.text(it, 500) }
            plan?.let { if (!PLAN_RX.matches(it)) throw InvalidCommandArgument("Invalid plan $it") }
        }
        override val label = "Reject plan"; override val mutating = true
    }
    /** Repeat the plan question at [until] in UTC seconds without changing task status. */
    data class Postpone(override val id: String, override val plan: String, val until: String, override val questionId: String? = null) : PlanAnswer("postpone") {
        init {
            validateQuestionId(); Validate.id(id); if (!PLAN_RX.matches(plan)) throw InvalidCommandArgument("Invalid plan $plan")
            if (!UNTIL_RX.matches(until)) throw InvalidCommandArgument("Invalid time $until")
        }
        override val label = "Postpone question"; override val mutating = true
    }
    /** Request new wording for the same plan. A stale [wording] is treated as a repeat. */
    data class Rephrase(override val id: String, override val plan: String, val wording: Int, override val questionId: String? = null) : PlanAnswer("rephrase") {
        init {
            validateQuestionId(); Validate.id(id); if (!PLAN_RX.matches(plan)) throw InvalidCommandArgument("Invalid plan $plan")
            if (wording !in 1..Notice.MAX_WORDINGS) throw InvalidCommandArgument("Invalid wording $wording")
        }
        override val label = "Rephrase question"; override val mutating = true
    }
    /** Only the user may close the task with confirm --by=user. */
    data class Confirm(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Mark task done"; override val mutating = true
    }
    data class Answer(val id: String, val text: String) : ExecCommand() {
        init { Validate.id(id); ExecValidate.text(text, 2000) }
        override val label = "Reply to agent"; override val mutating = true
    }
    /** 3.1.9: the user's answer to one clarification: a tapped option (its number from 1) OR typed words, never both */
    data class CardAnswer(val id: String, val clar: String, val option: Int? = null, val text: String? = null) : ExecCommand() {
        init {
            Validate.id(id)
            if (!CLAR_RX.matches(clar)) throw InvalidCommandArgument("Invalid clarification $clar")
            if ((option == null) == (text == null)) throw InvalidCommandArgument("Provide one answer, either an option or text")
            if (option != null && option !in 1..MAX_OPTION) throw InvalidCommandArgument("Invalid option $option")
            text?.let { ExecValidate.text(it, 500) }
        }
        override val label = "Answer clarification"; override val mutating = true
    }
    /** 3.1.9: compose (again) the card with the baseline composer; one model call, can take a while */
    data class CardCompose(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Create meaning card"; override val mutating = true; override val timeoutMs = 240_000L
    }
    /** 3.1.9: the user's order of one Agenda block (drag and drop), ids top to bottom */
    data class RankSet(val block: String, val order: List<String>) : ExecCommand() {
        init {
            if (block !in BLOCKS) throw InvalidCommandArgument("Invalid block $block")
            if (order.isEmpty() || order.size > 100) throw InvalidCommandArgument("Order between 1 and 100 tasks")
            if (order.toSet().size != order.size) throw InvalidCommandArgument("Duplicate entry in order")
            order.forEach { Validate.id(it) }
        }
        override val label = "Agenda order"; override val mutating = true
    }
    /**
     * Move local tasks to trash. For Agenda tasks send a deletion request and leave the actual Agenda to the
     * computer.
     */
    data class TaskDelete(val id: String, val note: String? = null) : ExecCommand() {
        init { Validate.id(id); note?.let { ExecValidate.text(it, 300) } }
        override val label = "Delete task"; override val mutating = true
    }
    /** Restore a task from trash or withdraw its deletion request. */
    data class TaskRestore(val id: String) : ExecCommand() {
        init { Validate.id(id) }
        override val label = "Restore task"; override val mutating = true
    }
    /** Older services may reject retemplate as an invalid choice. Show their response to the user. */
    data class Retemplate(val id: String, val template: String) : ExecCommand() {
        init { Validate.id(id); if (!TEMPLATE_RX.matches(template)) throw InvalidCommandArgument("Invalid template $template") }
        override val label = "Change handoff template"; override val mutating = true
    }
    data class AutoReviewEnable(val modeId: String, val modeVersion: String, val scopeJson: String) : ExecCommand() {
        init { ExecValidate.token(modeId); ExecValidate.token(modeVersion); ExecValidate.scope(scopeJson) }
        override val label = "Enable automatic closure checks"; override val mutating = true
    }
    data object AutoReviewDisable : ExecCommand() { override val label = "Disable automatic closure checks"; override val mutating = true }
    data class RuleEnable(val ruleId: String, val ruleVersion: String, val scopeJson: String) : ExecCommand() {
        init { ExecValidate.token(ruleId); ExecValidate.token(ruleVersion); ExecValidate.scope(scopeJson) }
        override val label = "Enable closure rule"; override val mutating = true
    }
    data object RuleDisable : ExecCommand() { override val label = "Disable closure rule"; override val mutating = true }
    data class TrashRestore(val trashId: String) : ExecCommand() {
        init { Validate.id(trashId) }
        override val label = "Restore from execution trash"; override val mutating = true
    }
    data object PassportExport : ExecCommand() { override val label = "Create vocabulary profile"; override val mutating = true }
    data class PassportPreview(val file: String) : ExecCommand() {
        init { ExecValidate.sharedFile(file) }
        override val label = "Preview vocabulary profile"; override val mutating = false
    }
    /** apply only the rows the user saw: [accept] ids, or MCC's default-checked rows when [acceptClean] */
    data class PassportApply(val file: String, val delta: String, val accept: List<String>, val acceptClean: Boolean) : ExecCommand() {
        init {
            ExecValidate.sharedFile(file)
            if (!PLAN_RX.matches(delta)) throw InvalidCommandArgument("Invalid delta")
            accept.forEach { ExecValidate.token(it) }
            if (accept.isEmpty() && !acceptClean) throw InvalidCommandArgument("Select at least one line")
        }
        override val label = "Apply vocabulary profile"; override val mutating = true
    }
    /** MCC's own push (queue + handoff outbox) to the user's private repo; without the token it does nothing, code 0 */
    data object Push : ExecCommand() { override val label = "Send handoffs"; override val mutating = true; override val timeoutMs = 240_000L }
    data object Pull : ExecCommand() { override val label = "Fetch handoff replies"; override val mutating = true; override val timeoutMs = 240_000L }
    /** MCC 3.1.8.1 `mcc-capture.sh --split=FILE` (mcc-split-1 of the big server model) */
    data class Split(val file: String) : ExecCommand() {
        init { ExecValidate.sharedFile(file) }
        override val label = "Load server analysis"; override val mutating = true
    }

    /** read back one passport file from Download/MCC (to share it); fixed script, the path is $1, never code */
    data class ReadShared(val file: String) : ExecCommand() {
        init { ExecValidate.sharedFile(file) }
        override val label = "Read vocabulary profile file"; override val mutating = false; override val timeoutMs = 30_000L
    }

    // ---- 0.7.1 (MCC 3.1.10) agents, wiki, context, suggestions --------------------------------------------------
    data object Agents : ExecCommand() { override val label = "Agents"; override val mutating = false }
    /** add or edit (same id): `agent-set --agent-json={...} --by=user` - argv, never a shell string */
    data class AgentSet(val json: String) : ExecCommand() {
        init { ExecValidate.text(json, 2000) }
        override val label = "Save agent"; override val mutating = true
    }
    /** to the agents trash (the user period, default from trash_period.json) */
    data class AgentRemove(val id: String) : ExecCommand() {
        init { ExecValidate.token(id) }
        override val label = "Delete agent"; override val mutating = true
    }
    /** from the agents trash: the trash file name (or the id) */
    data class AgentRestore(val key: String) : ExecCommand() {
        init { ExecValidate.token(key) }
        override val label = "Restore agent"; override val mutating = true
    }
    /** Read the wiki index or a single section. The section ID is a positional argument to mcc-exec.sh,
     *  so require a leading letter or digit to prevent an ID such as --by=user from becoming an option. */
    data class Wiki(val section: String? = null) : ExecCommand() {
        init { section?.let { ExecValidate.text(it, 200); if (!it.first().isLetterOrDigit()) throw InvalidCommandArgument("Help section must start with a letter or digit") } }
        override val label = "Help"; override val mutating = false
    }
    /** a question to the wiki (BM25 + the light model, fallbacks in MCC); MCC journals it */
    data class Ask(val text: String) : ExecCommand() {
        init { ExecValidate.text(text, 500) }
        override val label = "Help question"; override val mutating = true; override val timeoutMs = 240_000L
    }
    data object Context : ExecCommand() { override val label = "Context"; override val mutating = false }
    /** the user's decision on a waiting unpin: confirm = the item moves to SLIDING */
    data class ContextDecide(val pendingId: String, val confirm: Boolean) : ExecCommand() {
        init { ExecValidate.token(pendingId) }
        override val label = if (confirm) "Approve context" else "Reject context"; override val mutating = true
        override val timeoutMs = 240_000L
    }
    data object Suggest : ExecCommand() { override val label = "Suggest tasks"; override val mutating = false }
    data class SuggestSet(val on: Boolean) : ExecCommand() { override val label = "Save task suggestion settings"; override val mutating = true }
    /** Create a task from a suggestion only after the user taps. */
    data class SuggestionAccept(val captureId: String, val suggestionId: String) : ExecCommand() {
        init { Validate.id(captureId); ExecValidate.token(suggestionId) }
        override val label = "Turn into task"; override val mutating = true
    }
    /** Record a declined suggestion without creating a task. */
    data class SuggestionReject(val captureId: String, val suggestionId: String) : ExecCommand() {
        init { Validate.id(captureId); ExecValidate.token(suggestionId) }
        override val label = "Reject suggestion"; override val mutating = true
    }

    /** One MCC 3.1.11 bridge call with options validated by [Exec3111]. */
    data class B3111(val call: Exec3111) : ExecCommand() {
        override val label = call.label; override val mutating = call.mutating
        override val timeoutMs = if (call.cmd in setOf("files-plan", "models-search", "models", "card-prompt", "append-preview")) 240_000L else 90_000L
    }

    fun toTermux(paths: MccPaths = MccPaths()): TermuxCommand {
        val exec = paths.mccHome + "/mcc-exec.sh"
        // Every command carries the app allowlist hash. Without it, the service treats a change as a manual request.
        val sha = Exec3111.WHITELIST_SHA_ARG
        fun ex(vararg a: String) = listOf(exec) + a + "--json" + sha
        fun PlanAnswer.answerArgs(vararg options: String?, note: String? = null): List<String> {
            val args = listOf(verb, id) + options.filterNotNull() + listOfNotNull(questionId?.let { "--question-id=$it" }) +
                "--by=user" + listOfNotNull(note?.let { "--note=" + Validate.oneLine(it) })
            return ex(*args.toTypedArray())
        }
        val (exe, argv) = when (this) {
            is Agenda -> TermuxPaths.BASH to ex("agenda", "--filter=$filter")
            ListTasks -> TermuxPaths.BASH to ex("list")
            is Status -> TermuxPaths.BASH to ex("status", id)
            is History -> TermuxPaths.BASH to ex("history", id)
            Tz -> TermuxPaths.BASH to ex("tz")
            is TzSet -> TermuxPaths.BASH to ex("tz-set", zone)
            Templates -> TermuxPaths.BASH to ex("templates")
            Statuses -> TermuxPaths.BASH to ex("statuses")
            Outbox -> TermuxPaths.BASH to ex("outbox")
            Notifications -> TermuxPaths.BASH to ex("notifications")
            AutoReviewShow -> TermuxPaths.BASH to ex("auto-review-show")
            RuleShow -> TermuxPaths.BASH to ex("rule-show")
            TrashList -> TermuxPaths.BASH to ex("trash-list")
            LangPacks -> TermuxPaths.BASH to ex("lang-packs")
            is LangPacksSet -> TermuxPaths.BASH to ex("lang-packs-set", "--lang=" + mcc.core.vocab.LangCanon.ordered(langs).joinToString(","), "--by=user")
            TaskTrash -> TermuxPaths.BASH to ex("task-trash")
            is TaskDelete -> TermuxPaths.BASH to ex(*(listOf("task-delete", id, "--by=user") + listOfNotNull(note?.let { "--note=" + Validate.oneLine(it) })).toTypedArray())
            is TaskRestore -> TermuxPaths.BASH to ex("task-restore", id, "--by=user")
            Version -> TermuxPaths.BASH to ex("version")
            Agents -> TermuxPaths.BASH to ex("agents")
            is AgentSet -> TermuxPaths.BASH to ex("agent-set", "--agent-json=$json", "--by=user")
            is AgentRemove -> TermuxPaths.BASH to ex("agent-remove", id, "--by=user")
            is AgentRestore -> TermuxPaths.BASH to ex("agent-restore", key, "--by=user")
            is Wiki -> TermuxPaths.BASH to (if (section == null) ex("wiki") else ex("wiki", section))
            is Ask -> TermuxPaths.BASH to ex("ask", "--text=" + Validate.oneLine(text))
            Context -> TermuxPaths.BASH to ex("context")
            is ContextDecide -> TermuxPaths.BASH to ex(if (confirm) "context-confirm" else "context-deny", pendingId, "--by=user")
            Suggest -> TermuxPaths.BASH to ex("suggest")
            is SuggestSet -> TermuxPaths.BASH to ex("suggest-set", if (on) "on" else "off", "--by=user")
            is SuggestionAccept -> TermuxPaths.BASH to ex("suggestion-accept", captureId, "--suggestion=$suggestionId", "--by=user")
            is SuggestionReject -> TermuxPaths.BASH to ex("suggestion-reject", captureId, "--suggestion=$suggestionId", "--by=user")
            is B3111 -> TermuxPaths.BASH to call.argv(exec)
            is Card -> TermuxPaths.BASH to ex("card", id)
            is CardAnswer -> TermuxPaths.BASH to ex("card-answer", id, "--clar=$clar",
                if (option != null) "--option=$option" else "--text=" + text!!.trim(), "--by=user")
            is CardCompose -> TermuxPaths.BASH to ex("card-compose", id)
            CardQueue -> TermuxPaths.BASH to ex("card-queue")
            is CardRetry -> TermuxPaths.BASH to ex("card-retry", id)
            is RankSet -> TermuxPaths.BASH to ex("rank-set", "--block=$block", "--order=" + order.joinToString(","), "--by=user")
            TokenCheck -> TermuxPaths.BASH to listOf("-c", TOKEN_CHECK, sha)
            is Start -> TermuxPaths.BASH to ex("start", id)
            is Approve -> TermuxPaths.BASH to answerArgs("--plan=$plan")
            is Reject -> TermuxPaths.BASH to answerArgs(plan?.let { "--plan=$it" }, note = note)
            is Postpone -> TermuxPaths.BASH to answerArgs("--plan=$plan", "--until=$until")
            is Rephrase -> TermuxPaths.BASH to answerArgs("--plan=$plan", "--wording=$wording")
            is Confirm -> TermuxPaths.BASH to ex("confirm", id, "--by=user")
            is Answer -> TermuxPaths.BASH to ex("answer", id, "--text=" + text.trim(), "--by=user")
            is Retemplate -> TermuxPaths.BASH to ex("retemplate", id, "--template=$template", "--by=user")
            is AutoReviewEnable -> TermuxPaths.BASH to ex("auto-review-set", "--enable", "--mode-id=$modeId", "--mode-version=$modeVersion",
                "--scope=$scopeJson", "--accept-responsibility", "--by=user")
            AutoReviewDisable -> TermuxPaths.BASH to ex("auto-review-set", "--disable", "--by=user")
            is RuleEnable -> TermuxPaths.BASH to ex("rule-set", "--enable", "--rule-id=$ruleId", "--rule-version=$ruleVersion", "--scope=$scopeJson", "--by=user")
            RuleDisable -> TermuxPaths.BASH to ex("rule-set", "--disable", "--by=user")
            is TrashRestore -> TermuxPaths.BASH to ex("trash-restore", trashId)
            PassportExport -> TermuxPaths.BASH to ex("passport-export", "--out=$SHARED_DIR")
            is PassportPreview -> TermuxPaths.BASH to ex("passport-preview", file)
            is PassportApply -> TermuxPaths.BASH to ex(*(listOf("passport-apply", file, "--delta=$delta", "--by=user") +
                (if (accept.isNotEmpty()) listOf("--accept=" + accept.joinToString(",")) else emptyList()) +
                (if (acceptClean) listOf("--accept-clean") else emptyList())).toTypedArray())
            Push -> TermuxPaths.BASH to listOf(paths.mccHome + "/mcc-capture-push.sh", Exec3111.WHITELIST_SHA_ARG)   // The push command requires the app allowlist hash.
            Pull -> TermuxPaths.BASH to listOf(paths.mccHome + "/mcc-capture-pull.sh", "--json", sha)
            is Split -> TermuxPaths.BASH to listOf(paths.captureSh, "--split=$file", sha)
            is ReadShared -> TermuxPaths.BASH to listOf("-c", READ_SHARED, "mcc-read", file, sha)
        }
        return TermuxCommand(path = exe, args = argv, label = label, kind = "exec", mutating = mutating, timeoutMs = timeoutMs)
    }

    /** 3.1.8.2: set the user's time zone (IANA name, checked by MCC against zoneinfo; a bad name = ok false, code 2) */
    data class TzSet(val zone: String) : ExecCommand() {
        init { if (!TZ_RX.matches(zone)) throw InvalidCommandArgument("Invalid time zone $zone") }
        override val label = "Save time zone"; override val mutating = true
    }

    companion object {
        /** IANA names (Europe/Warsaw, America/Argentina/Buenos_Aires, Etc/GMT+3) or UTC; never starts with '-' */
        val TZ_RX = Regex("^(UTC|[A-Za-z][A-Za-z0-9_+-]{0,40}(/[A-Za-z0-9][A-Za-z0-9_+-]{0,40}){1,2})$")
        val CLAR_RX = Regex("^c[0-9]{1,3}$")
        const val MAX_OPTION = 9
        /** 3.1.9 Agenda blocks in display order: important+urgent, urgent, important, neither, unsorted */
        val BLOCKS = listOf("q1", "q3", "q2", "q4", "unsorted")
        val AGENDA_FILTERS = listOf("all", "q1", "q2", "q3", "q4", "today", "week", "waiting_user")
        val PLAN_RX = Regex("^[0-9a-f]{8,64}$")
        /** push buttons postpone --until: UTC, whole seconds, Z (what Instant.toString() prints for a time truncated to seconds) */
        val UNTIL_RX = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$")
        val TEMPLATE_RX = Regex("^[a-z][a-z0-9_]{1,40}$")
        /** the folder both the app (MediaStore Downloads) and Termux (after termux-setup-storage) see */
        const val SHARED_DIR = "/storage/emulated/0/Download/MCC"
        const val TOKEN_MARK = "MCC_TOKEN"
        const val READ_SHARED = "cat -- \"\$1\""
        /** fixed text, no user data; prints one line, never the token */
        val TOKEN_CHECK = "if [ -s \"\$HOME/mcc/gh_token\" ]; then echo \"$TOKEN_MARK present\"; else echo \"$TOKEN_MARK missing\"; fi"
    }
}

object ExecValidate {
    private val TOKEN = Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]{0,80}$")
    private val FILE = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,120}\\.json$")
    fun token(s: String) { if (!TOKEN.matches(s)) throw InvalidCommandArgument("Invalid value $s") }
    fun text(t: String, max: Int) {
        if (t.isBlank()) throw InvalidCommandArgument("Empty text")
        if (t.length > max) throw InvalidCommandArgument("Text exceeds $max characters")
        if (t.any { it == '\u0000' }) throw InvalidCommandArgument("Invalid character")
    }
    /** a JSON object of short lists (MCC scope), one line */
    fun scope(s: String) {
        val t = s.trim()
        if (!t.startsWith("{") || !t.endsWith("}") || t.length > 400 || t.any { it == '\n' || it == '\u0000' })
            throw InvalidCommandArgument("Invalid scope")
    }
    /** only a plain .json file in Download/MCC (no "..", no subfolders) */
    fun sharedFile(p: String) {
        val pre = ExecCommand.SHARED_DIR + "/"
        if (!p.startsWith(pre) || !FILE.matches(p.removePrefix(pre))) throw InvalidCommandArgument("File must be in Download/MCC · $p")
    }
}
