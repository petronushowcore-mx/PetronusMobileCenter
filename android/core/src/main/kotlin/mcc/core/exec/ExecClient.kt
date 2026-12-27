package mcc.core.exec

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mcc.core.mcc.MccPaths
import mcc.core.mcc.MccResult
import mcc.core.termux.RunOutcome
import mcc.core.termux.TermuxResult
import mcc.core.termux.TermuxRunner
import mcc.core.termux.TermuxSetup

/**
 * v0.6: the execution calls on top of a [TermuxRunner]. One tap = one call, no retries. Every failure is a
 * English sentence that starts with the action name ([ExecCommand.label]).
 */
class ExecClient(private val runner: TermuxRunner, private val paths: MccPaths = MccPaths()) {
    private val SPLIT_LABEL = "Load server analysis"


    suspend fun raw(cmd: ExecCommand): MccResult<TermuxResult> = when (val o = runner.run(cmd.toTermux(paths))) {
        is RunOutcome.NotDelivered -> TermuxSetup.classify(o, "x").let {
            MccResult.Fail("${cmd.label} - Termux rejected the command. ${it.title}", it.fix + "\n(" + o.reason + ")") }
        RunOutcome.TimedOut -> MccResult.Fail("${cmd.label} - no reply from Termux (${cmd.timeoutMs / 1000} s)",
            "Open Termux, keep it running and try again")
        is RunOutcome.Completed -> if (!o.result.ran) TermuxSetup.classify(o, "x").let {
            MccResult.Fail("${cmd.label} - Termux could not run the command. ${it.title}", it.fix + "\n(" + (o.result.errmsg ?: "code ${o.result.err}") + ")") }
        else MccResult.Ok(o.result)
    }

    /** run + parse the JSON envelope; MCC's refusal (ok false) becomes Fail with MCC's own text */
    suspend fun <T> call(cmd: ExecCommand, pick: (JsonObject) -> T?): MccResult<ExecReply<T>> {
        val r = when (val x = raw(cmd)) { is MccResult.Fail -> return x; is MccResult.Ok -> x.value }
        if (cmd is ExecCommand.Retemplate && unsupported(r)) return MccResult.Fail("${cmd.label}: ${ExecLabels.RETEMPLATE_GAP}")
        if (ExecParser.envelope(r.stdout) == null) return MccResult.Fail(missing(cmd, r), r.stderr.take(400).ifBlank { null })
        val rep = ExecParser.reply(r.exitCode, r.stdout, pick)
        if (!rep.ok) return MccResult.Fail(ExecLabels.fail(cmd.label, rep.error, rep.rc), rep.error)
        return MccResult.Ok(rep)
    }

    private fun unsupported(r: TermuxResult) = (r.stderr + r.stdout).let { "invalid choice" in it || "unrecognized arguments" in it }

    private fun missing(cmd: ExecCommand, r: TermuxResult): String {
        val e = r.stderr + "\n" + r.stdout
        // 3.1.19: the answers from the plan question notification came with that release (MccMin.EXEC_QUESTION)
        val need = if (cmd is ExecCommand.Postpone || cmd is ExecCommand.Rephrase) mcc.core.mcc.MccMin.EXEC_QUESTION else if (cmd is ExecCommand.B3111 || cmd is ExecCommand.CardQueue || cmd is ExecCommand.CardRetry) mcc.core.mcc.MccMin.EXEC_3111 else if (cmd is ExecCommand.History || cmd is ExecCommand.Tz || cmd is ExecCommand.TzSet) mcc.core.mcc.MccMin.EXEC_3182 else mcc.core.mcc.MccMin.EXEC_3181  // Read mcc-exec command version requirements from MccMin.
        return when {
            "no such file" in e.lowercase() -> "${cmd.label} - ~/mcc/mcc-exec.sh is missing. Install MCC $need in ~/mcc"
            "invalid choice" in e -> "${cmd.label} - command unavailable in this version. Install MCC $need"
            "python not found" in e -> "${cmd.label} - install Python in Termux (pkg install python)"
            else -> "${cmd.label} - MCC returned invalid JSON (code ${r.exitCode})"
        }
    }

    suspend fun agenda(filter: String = "all") = call(ExecCommand.Agenda(filter), ExecParser::agenda)
    suspend fun status(id: String) = call(ExecCommand.Status(id), ExecParser::status)
    suspend fun templates() = call(ExecCommand.Templates, ExecParser::templates)
    suspend fun list() = call(ExecCommand.ListTasks, ExecParser::tasks)
    suspend fun history(id: String) = call(ExecCommand.History(id), ExecParser::history)
    suspend fun tz() = call(ExecCommand.Tz, ExecParser::tz)
    suspend fun tzSet(zone: String) = call(ExecCommand.TzSet(zone), ExecParser::tz)
    suspend fun statuses() = call(ExecCommand.Statuses, ExecParser::statuses)
    suspend fun outbox() = call(ExecCommand.Outbox, ExecParser::outbox)
    suspend fun notifications() = call(ExecCommand.Notifications, ExecParser::notifications)
    suspend fun autoReview() = call(ExecCommand.AutoReviewShow, ExecParser::autoReview)
    suspend fun rule() = call(ExecCommand.RuleShow, ExecParser::rule)
    suspend fun trash() = call(ExecCommand.TrashList, ExecParser::trash)
    suspend fun langPacks() = call(ExecCommand.LangPacks, ExecParser::langPacks)
    /** 0.8.22: the ticked languages become the active packs; the answer is the new list (as [langPacks]) */
    suspend fun langPacksSet(langs: List<String>) = call(ExecCommand.LangPacksSet(langs), ExecParser::langPacks)
    suspend fun start(id: String) = call(ExecCommand.Start(id)) { ExecParser.tasks(it).firstOrNull()?.execution }
    suspend fun approve(id: String, plan: String, expectedTaskId: String? = null) = answered(ExecCommand.Approve(id, plan), expectedTaskId)
    suspend fun reject(id: String, plan: String? = null, expectedTaskId: String? = null) = answered(ExecCommand.Reject(id, plan = plan), expectedTaskId)

    /** Ordinary taps report a validated MCC refusal as Fail. Notification answers also need its reason and partial execution. */
    private suspend fun answered(cmd: ExecCommand.PlanAnswer, expectedTaskId: String?): MccResult<ExecReply<Execution>> =
        when (val r = question(cmd, expectedTaskId)) {
            is MccResult.Fail -> r
            is MccResult.Ok -> if (r.value.ok) r else MccResult.Fail(ExecLabels.fail(cmd.label, r.value.error, r.value.rc), r.value.error)
        }

    suspend fun question(cmd: ExecCommand.PlanAnswer, expectedTaskId: String? = null): MccResult<ExecReply<Execution>> {
        val r = when (val x = raw(cmd)) { is MccResult.Fail -> return x; is MccResult.Ok -> x.value }
        val o = ExecParser.finalEnvelope(r.stdout)
        val needsLookup = expectedTaskId == null && o != null && "requested_id" !in o &&
            o["cmd"] == JsonPrimitive(cmd.verb) && o["execution"] is JsonObject && ExecParser.executionOf(o)?.taskId != cmd.id
        val taskId = if (needsLookup) checkedStatus(cmd.id, questionHistory = false)?.taskId else expectedTaskId
        val reply = ExecParser.planAnswer(cmd, r.exitCode, r.stdout, taskId)
            ?: return MccResult.Fail("${cmd.label} - MCC did not confirm the command result", r.stderr.take(400).ifBlank { null })
        return MccResult.Ok(reply)
    }
    /** A fresh status after a command. The requested key is resolved by MCC, without repeating the write. */
    suspend fun checkedStatus(key: String, questionHistory: Boolean): ExecTask? {
        val r = (raw(ExecCommand.Status(key)) as? MccResult.Ok)?.value ?: return null
        return ExecParser.checkedStatus(key, r.exitCode, r.stdout, questionHistory)
    }

    suspend fun postpone(id: String, plan: String, until: String) = question(ExecCommand.Postpone(id, plan, until))
    suspend fun rephrase(id: String, plan: String, wording: Int) = question(ExecCommand.Rephrase(id, plan, wording))
    suspend fun confirm(id: String) = call(ExecCommand.Confirm(id), ExecParser::executionOf)
    suspend fun answer(id: String, text: String) = call(ExecCommand.Answer(id, text), ExecParser::executionOf)
    suspend fun retemplate(id: String, template: String) = call(ExecCommand.Retemplate(id, template), ExecParser::executionOf)
    suspend fun autoReviewEnable(modeId: String, version: String, scope: String) =
        call(ExecCommand.AutoReviewEnable(modeId, version, scope), ExecParser::autoReview)
    suspend fun autoReviewDisable() = call(ExecCommand.AutoReviewDisable, ExecParser::autoReview)
    suspend fun ruleEnable(id: String, version: String, scope: String) = call(ExecCommand.RuleEnable(id, version, scope), ExecParser::rule)
    suspend fun ruleDisable() = call(ExecCommand.RuleDisable, ExecParser::rule)
    suspend fun trashRestore(id: String) = call(ExecCommand.TrashRestore(id)) { it["result"]?.toString() }
    suspend fun passportExport() = call(ExecCommand.PassportExport, ExecParser::passport)
    suspend fun passportPreview(file: String) = call(ExecCommand.PassportPreview(file), ExecParser::preview)
    suspend fun passportApply(file: String, delta: String, accept: List<String>, clean: Boolean) =
        call(ExecCommand.PassportApply(file, delta, accept, clean)) { o ->
            val result = o["result"] as? JsonObject ?: return@call null
            val applied = result["applied"] as? kotlinx.serialization.json.JsonArray ?: return@call null
            val rejected = result["rejected"] as? kotlinx.serialization.json.JsonArray ?: return@call null
            applied.size to rejected.size
        }
    /** 0.8.0: any MCC 3.1.11 bridge command; the whole JSON envelope comes back */
    suspend fun b3111(c: Exec3111) = call(ExecCommand.B3111(c)) { it }
    suspend fun cardQueue() = call(ExecCommand.CardQueue) { it }
    suspend fun cardRetry(id: String) = call(ExecCommand.CardRetry(id)) { it }
    suspend fun card(id: String) = call(ExecCommand.Card(id), ExecParser::cardReply)
    suspend fun cardAnswer(id: String, clar: String, option: Int?, text: String?) =
        call(ExecCommand.CardAnswer(id, clar, option, text), ExecParser::cardReply)
    suspend fun cardCompose(id: String) = call(ExecCommand.CardCompose(id), ExecParser::cardReply)
    suspend fun taskTrash() = call(ExecCommand.TaskTrash, ExecParser::taskTrash)
    suspend fun taskDelete(id: String, note: String? = null) = call(ExecCommand.TaskDelete(id, note), ExecParser::taskTrashResult)
    suspend fun taskRestore(id: String) = call(ExecCommand.TaskRestore(id), ExecParser::taskTrashResult)
    suspend fun rankSet(block: String, order: List<String>) = call(ExecCommand.RankSet(block, order), ExecParser::agenda)
    suspend fun pull() = call(ExecCommand.Pull) { it["summary"]?.toString() }
    // 0.7.1 (MCC 3.1.10)
    suspend fun agents() = call(ExecCommand.Agents, Parse071::agents)
    suspend fun agentSet(a: AgentRow) = call(ExecCommand.AgentSet(a.toJson()), Parse071::agentResult)
    suspend fun agentRemove(id: String) = call(ExecCommand.AgentRemove(id), Parse071::agentResult)
    suspend fun agentRestore(key: String) = call(ExecCommand.AgentRestore(key), Parse071::agentResult)
    suspend fun wiki() = call(ExecCommand.Wiki(), Parse071::wiki)
    suspend fun wikiSection(id: String) = call(ExecCommand.Wiki(id), Parse071::section)
    suspend fun ask(text: String) = call(ExecCommand.Ask(text), Parse071::answer)
    suspend fun context() = call(ExecCommand.Context, Parse071::context)
    suspend fun contextDecide(id: String, confirm: Boolean) = call(ExecCommand.ContextDecide(id, confirm), Parse071::contextResult)
    suspend fun suggest() = call(ExecCommand.Suggest, Parse071::suggest)
    suspend fun suggestSet(on: Boolean) = call(ExecCommand.SuggestSet(on), Parse071::suggest)
    suspend fun suggestionAccept(captureId: String, sid: String) = call(ExecCommand.SuggestionAccept(captureId, sid), Parse071::accepted)
    suspend fun suggestionReject(captureId: String, sid: String) = call(ExecCommand.SuggestionReject(captureId, sid), Parse071::rejected)

    /** null = the check itself failed (reason in Fail) */
    suspend fun tokenPresent(): MccResult<Boolean> = when (val r = raw(ExecCommand.TokenCheck)) {
        is MccResult.Fail -> r
        is MccResult.Ok -> ExecParser.tokenPresent(r.value.stdout)?.let { MccResult.Ok(it) }
            ?: MccResult.Fail("${ExecCommand.TokenCheck.label} - unexpected reply from Termux")
    }

    /** push is MCC's text script; code 0 without a token does nothing, so the app checks the token first */
    suspend fun push(): MccResult<String> {
        when (val t = tokenPresent()) {
            is MccResult.Fail -> return t
            is MccResult.Ok -> if (!t.value) return MccResult.Fail("${ExecCommand.Push.label}: ${ExecLabels.TOKEN_MISSING}")
        }
        return when (val r = raw(ExecCommand.Push)) {
            is MccResult.Fail -> r
            is MccResult.Ok -> if (r.value.exitCode == 0) MccResult.Ok(r.value.stdout.lines().lastOrNull { it.isNotBlank() }?.trim() ?: "sent")
            else MccResult.Fail(ExecLabels.fail(ExecCommand.Push.label, (r.value.stderr.ifBlank { r.value.stdout }).lines().lastOrNull { it.isNotBlank() }, r.value.exitCode))
        }
    }

    suspend fun pullChecked(): MccResult<String> {
        when (val t = tokenPresent()) {
            is MccResult.Fail -> return t
            is MccResult.Ok -> if (!t.value) return MccResult.Fail("${ExecCommand.Pull.label}: ${ExecLabels.TOKEN_MISSING}")
        }
        return when (val r = pull()) {
            is MccResult.Fail -> r
            is MccResult.Ok -> MccResult.Ok(r.value.value?.takeIf { it != "null" }?.let { "replies fetched · $it" } ?: "no new replies")
        }
    }

    suspend fun split(file: String): MccResult<SplitReply> = when (val r = raw(ExecCommand.Split(file))) {
        is MccResult.Fail -> r
        is MccResult.Ok -> ExecParser.split(r.value.exitCode, r.value.stdout + "\n" + r.value.stderr).let {
            if (it.accepted) MccResult.Ok(it) else MccResult.Fail(ExecLabels.fail(SPLIT_LABEL,
                it.headline ?: it.warnings.firstOrNull(), it.rc)) }
    }

    /** the text of a file in Download/MCC (passport share); Termux caps stdout, so a cut file is refused */
    suspend fun readShared(file: String): MccResult<String> = when (val r = raw(ExecCommand.ReadShared(file))) {
        is MccResult.Fail -> r
        is MccResult.Ok -> {
            val t = r.value.stdout
            val ok = r.value.exitCode == 0 && t.isNotBlank() && runCatching { kotlinx.serialization.json.Json.parseToJsonElement(t) }.isSuccess
            if (ok) MccResult.Ok(t) else MccResult.Fail("${ExecCommand.ReadShared("$SHARED/x.json").label} - incomplete file read (code ${r.value.exitCode})",
                r.value.stderr.take(300).ifBlank { null })
        }
    }
    private val SHARED = ExecCommand.SHARED_DIR
}
