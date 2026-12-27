package mcc.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import mcc.core.exec.Agenda
import mcc.core.exec.AutoReview
import mcc.core.exec.ExecClient
import mcc.core.exec.ExecCommand
import mcc.core.exec.ExecLabels
import mcc.core.exec.ExecReply
import mcc.core.exec.ExecTask
import mcc.core.exec.Execution
import mcc.core.exec.QState
import mcc.core.exec.QuestionRules
import mcc.core.exec.ItemHistory
import mcc.core.exec.TzInfo
import mcc.core.exec.LangPacks
import mcc.core.exec.Notice
import mcc.core.exec.NotifyDedupe
import mcc.core.exec.OutboxRow
import mcc.core.exec.PassportFile
import mcc.core.exec.PassportPreviewData
import mcc.core.exec.RuleMode
import mcc.core.exec.SplitReply
import mcc.core.exec.TemplateSet
import mcc.core.exec.TrashRow
import mcc.core.mcc.MccMin
import mcc.core.mcc.MccResult

/** the result line of the last tap on one place of the UI (shown under the button, also as a snackbar) */
data class ExecOp(val running: String? = null, val message: String? = null, val error: Boolean = false, val detail: String? = null)

/**
 * everything the app knows from `mcc-exec.sh --json` (MCC 3.1.8.1). Reads run on screen open / “Refresh”;
 * writes run only on the user's tap and always end in a visible English result. No timers, no service.
 * The flows are public so the UI tests can seed them.
 */
class ExecRepository(private val scope: CoroutineScope, private val exec: ExecClient, private val seen: SeenStore) {
    val agenda = MutableStateFlow(Loadable<Agenda>())
    /** capture_id -> status (with the execution); filled by status/start/approve/... */
    val tasks = MutableStateFlow<Map<String, ExecTask>>(emptyMap())
    val templates = MutableStateFlow(Loadable<TemplateSet>())
    val outbox = MutableStateFlow(Loadable<List<OutboxRow>>())
    val notices = MutableStateFlow(Loadable<List<Notice>>())
    val trash = MutableStateFlow(Loadable<List<TrashRow>>())
    val autoReview = MutableStateFlow(Loadable<AutoReview>())
    val rule = MutableStateFlow(Loadable<RuleMode>())
    val langPacks = MutableStateFlow(Loadable<LangPacks>())
    /** null = not checked yet */
    val tokenPresent = MutableStateFlow<Boolean?>(null)
    val passport = MutableStateFlow<PassportFile?>(null)
    val preview = MutableStateFlow<PassportPreviewData?>(null)
    val split = MutableStateFlow<SplitReply?>(null)
    /** capture_id -> `history <id>` (MCC 3.1.8.2), loaded when a card without execution is opened */
    val histories = MutableStateFlow<Map<String, ItemHistory>>(emptyMap())
    /** the zone MCC reported in the last envelope (null = MCC older than 3.1.8.2 or not asked yet) */
    val tz = MutableStateFlow<TzInfo?>(null)
    /** `list` was read (execution + timed history of every started task) */
    val listAt = MutableStateFlow<Long?>(null)
    /** key (e.g. "task:<id>", "handoffs", "close", "passport", "trash") -> last op */
    val ops = MutableStateFlow<Map<String, ExecOp>>(emptyMap())
    /** the snackbar line of every result */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /** Acknowledged when posted or already handled. Failures stay eligible on the next notices read. */
    var onFreshNotice: (Notice) -> Boolean = { false }
    private val deliveryLock = Any()
    /** push buttons: the user answered a plan in the app (YES approve, NO reject): its notification question is closed */
    var onPlanAnswered: (captureId: String, state: QState, answeredQuestionId: String?) -> Unit = { _, _, _ -> }
    /** push buttons: after every read of the notices (the question notifications reconcile with it) */
    var onNoticesRead: suspend () -> Unit = {}

    fun op(key: String): ExecOp = ops.value[key] ?: ExecOp()
    private fun set(key: String, o: ExecOp) { ops.value = ops.value + (key to o) }

    /** a second tap on the same button while its action runs starts nothing (OneAtATime) */
    private val once = OneAtATime()

    /** run one tap: progress line, then the result line (Ok text or the English reason with the action name) */
    private fun <T> tap(key: String, running: String, block: suspend () -> MccResult<T>, ok: suspend (T) -> String): Job =
        once.launch(key, running) {
            set(key, ExecOp(running = running))
            messages.tryEmit(running)
            scope.launch {
                val r = try { block() } catch (e: mcc.core.mcc.InvalidCommandArgument) { MccResult.Fail("$running: ${e.message}") }
                val o = when (r) {
                    is MccResult.Ok -> ExecOp(message = ok(r.value))
                    is MccResult.Fail -> ExecOp(message = r.message, error = true, detail = r.detail)
                }
                set(key, o); messages.tryEmit(o.message ?: "")
            }
        }

    private fun <T> writeTap(key: String, running: String, block: suspend () -> MccResult<T>, ok: suspend (T) -> String): Job =
        tap(key, running, block) { reply -> ok(reply).also { checkNotifications() } }

    private suspend fun <T, R> load(flow: MutableStateFlow<Loadable<T>>, r: suspend () -> MccResult<mcc.core.exec.ExecReply<R>>, map: (R) -> T) {
        flow.value = flow.value.copy(loading = true)
        flow.value = when (val x = try { r() } catch (e: Exception) { MccResult.Fail(e.message ?: "error") }) {
            is MccResult.Ok -> x.value.value?.let { Loadable(map(it), at = System.currentTimeMillis()) }
                ?: flow.value.copy(loading = false, error = "MCC returned no data")
            is MccResult.Fail -> flow.value.copy(loading = false, error = x.message + (x.detail?.let { "\n$it" } ?: ""))
        }
    }

    // ---- reads ---------------------------------------------------------------------------------------------------
    fun refreshAgenda() = scope.launch { load(agenda, { exec.agenda("all") }) { it } }
    fun refreshAgendaByUser() = tap("agenda", "Refreshing execution…", { exec.agenda("all") }) { r ->
        r.value?.let { agenda.value = Loadable(it, at = System.currentTimeMillis()) }; "Execution updated · ${r.value?.count ?: 0} tasks" }
    fun refreshTemplates() = scope.launch { load(templates, { exec.templates() }) { it } }
    fun refreshOutbox() = scope.launch { load(outbox, { exec.outbox() }) { it } }
    fun refreshTrash() = scope.launch { load(trash, { exec.trash() }) { it } }
    fun refreshClose() = scope.launch { load(autoReview, { exec.autoReview() }) { it }; load(rule, { exec.rule() }) { it } }
    fun refreshLangPacks() = scope.launch { load(langPacks, { exec.langPacks() }) { it } }

    /** the same reads, tapped by the user: progress + result (or the English reason) in the snackbar and op line */
    private fun <T, R> loadByUser(key: String, running: String, flow: MutableStateFlow<Loadable<T>>,
                                   r: suspend () -> MccResult<mcc.core.exec.ExecReply<R>>, map: (R) -> T) =
        tap(key, running, { r().also { x -> if (x is MccResult.Fail) flow.value = flow.value.copy(loading = false, error = x.message) } }) { x ->
            x.value?.let { flow.value = Loadable(map(it), at = System.currentTimeMillis()) }; "Updated" }
    fun refreshOutboxByUser() = loadByUser("handoffs", "Reading outgoing handoffs…", outbox, { exec.outbox() }) { it }
    fun refreshTrashByUser() = loadByUser("trash", "Reading execution trash…", trash, { exec.trash() }) { it }
    fun refreshCloseByUser() = loadByUser("close", "Reading completion mode…", autoReview, { exec.autoReview() }) { it }.also {
        scope.launch { it.join(); load(rule, { exec.rule() }) { r -> r } } }
    fun refreshLangPacksByUser() = loadByUser("langpacks", "Loading language packs…", langPacks, { exec.langPacks() }) { it }
    /** “Update pack” - the ticked languages become the active packs; MCC answers with the new list */
    fun setLangPacksByUser(langs: List<String>) = loadByUser("langpacks", "Updating language packs…", langPacks, { exec.langPacksSet(langs) }) { it }
    /** Start all enables the available English pack unless the user already chose a configuration. */
    suspend fun raiseLangs(): mcc.core.mcc.RaiseAll.Line {
        val read = exec.langPacks()
        val packs = (read as? mcc.core.mcc.MccResult.Ok)?.value?.value
        packs?.let { langPacks.value = Loadable(it, at = System.currentTimeMillis()) }
        val step = mcc.core.mcc.RaiseAll.langsStep(packs)
        if (packs == null || step != mcc.core.mcc.RaiseAll.Step.INSTALL)
            return mcc.core.mcc.RaiseAll.langsLine(step, packs?.active.orEmpty(), why = (read as? mcc.core.mcc.MccResult.Fail)?.message
                ?: if (packs != null && packs.chosen == null) "The MCC version in Termux predates 0.8.22 and cannot report language selection" else null)
        val want = mcc.core.mcc.RaiseAll.langsToEnable(packs)
        val set = try { exec.langPacksSet(want) } catch (e: mcc.core.mcc.InvalidCommandArgument) {
            return mcc.core.mcc.RaiseAll.langsLine(step, error = "No valid English language pack")
        }
        return when (set) {
            is mcc.core.mcc.MccResult.Fail -> mcc.core.mcc.RaiseAll.langsLine(step, error = set.message)
            is mcc.core.mcc.MccResult.Ok -> {
                set.value.value?.let { langPacks.value = Loadable(it, at = System.currentTimeMillis()) }
                mcc.core.mcc.RaiseAll.langsLine(step, set.value.value?.active ?: want)
            }
        }
    }

    // ---- “Agenda” -----------------------------------------------------------------------------------------
    /** Publish each task together with the release of its reply. Concurrent list/status updates merge atomically. */
    private fun putAll(ts: List<ExecTask>?, mcc: String?) {
        if (ts.isNullOrEmpty()) return
        val updates = ts.associate { it.captureId to it.copy(release = mcc) }
        tasks.update { it + updates }
    }

    /** on screen open: agenda + list (the pipeline needs both); no timer */
    fun refreshPipeline() = scope.launch {
        load(agenda, { exec.agenda("all") }) { it }
        (exec.list() as? MccResult.Ok)?.value?.let { r -> putAll(r.value, r.mcc); r.tz?.let { tz.value = it }; listAt.value = System.currentTimeMillis() }
    }
    fun refreshPipelineByUser() = tap("agenda_screen", "Loading Agenda tasks and history…", {
        when (val a = exec.agenda("all")) {
            is MccResult.Fail -> { agenda.value = agenda.value.copy(loading = false, error = a.message); a }
            is MccResult.Ok -> { a.value.value?.let { agenda.value = Loadable(it, at = System.currentTimeMillis()) }; exec.list() }
        }
    }) { r -> putAll(r.value, r.mcc); r.tz?.let { tz.value = it }; listAt.value = System.currentTimeMillis()
        "Agenda updated · ${agenda.value.value?.count ?: 0} tasks" }

    /** the whole timed history of one record; [byUser] = the tap shows a result line */
    fun loadHistory(id: String, byUser: Boolean = false) = if (byUser)
        tap("history:$id", "Reading history…", { exec.history(id) }) { r -> r.value?.let { histories.value = histories.value + (id to it) }
            r.tz?.let { tz.value = it }; "History · ${r.value?.events?.size ?: 0} events" }
    else scope.launch { (exec.history(id) as? MccResult.Ok)?.value?.let { r -> r.value?.let { histories.value = histories.value + (id to it) }; r.tz?.let { tz.value = it } } }

    // ---- meaning card and the user's order ----------------------------------------------------------------
    /** A null card indicates that no analysis is available for this capture. */
    val cards = MutableStateFlow<Map<String, mcc.core.exec.CardReply>>(emptyMap())
    private fun putCard(id: String, r: mcc.core.exec.CardReply?) { if (r != null) cards.value = cards.value + (id to r) }

    fun loadCard(id: String, byUser: Boolean = false) = if (byUser)
        tap("card:$id", "Loading meaning card…", { exec.card(id) }) { r -> putCard(id, r.value)
            r.value?.card?.let { "Open questions on card · ${it.openCount}" } ?: "No card yet" }
    else scope.launch { (exec.card(id) as? MccResult.Ok)?.value?.value?.let { putCard(id, it) } }

    /** one tap = one answer: an option number OR the typed words; MCC keeps the earlier answer in the history */
    fun answerClarification(id: String, clar: String, option: Int?, text: String?) =
        writeTap("card:$id", "Saving clarification…", { exec.cardAnswer(id, clar, option, text) }) { r -> putCard(id, r.value)
            refreshAgenda(); "Answer saved" + (r.value?.answeredDisplay?.let { ", $it" } ?: "") }

    fun composeCard(id: String) = writeTap("card:$id", "Generating a meaning card with the server model…", { exec.cardCompose(id) }) { r ->
        putCard(id, r.value); refreshAgenda()
        r.value?.composeError?.let { "Card generated without a model · $it" } ?: "Card created" }

    /** drag and drop in one block: the whole block top to bottom; the reply carries the new agenda */
    fun rankSet(block: String, order: List<String>) = writeTap("rank", "Saving Agenda order…", { exec.rankSet(block, order) }) { r ->
        r.value?.let { agenda.value = Loadable(it, at = System.currentTimeMillis()) }; "Order saved in MCC" }

    /** “Time zone”: the app already shows [zone]; this tells MCC (tz-set). A refusal or an old MCC is said plainly. */
    fun tzSet(zone: String) = writeTap("tz", "Saving time zone in Termux…", { exec.tzSet(zone) }) { r ->
        r.value?.let { tz.value = it }; "Time zone saved in Termux · ${r.value?.tz ?: zone}" }
    fun tzRead() = tap("tz", "Reading time zone from Termux…", { exec.tz() }) { r ->
        r.value?.let { tz.value = it }; "Termux time zone · ${r.value?.tz ?: "unspecified"}" + (r.value?.problem?.let { " ($it)" } ?: "") }

    // Agents, help, context and task suggestions.
    val agents = MutableStateFlow(Loadable<mcc.core.exec.AgentRegistry>())
    fun refreshAgents() = scope.launch { load(agents, { exec.agents() }) { it } }
    fun refreshAgentsByUser() = loadByUser("agents", "Loading agents…", agents, { exec.agents() }) { it }
    fun saveAgent(a: mcc.core.exec.AgentRow, isNew: Boolean) = writeTap("agents", "Saving agent…", { exec.agentSet(a) }) { _ ->
        load(agents, { exec.agents() }) { it }; (if (isNew) "Agent added · " else "Agent saved · ") + a.name }
    fun removeAgent(id: String, name: String) = writeTap("agents", "Moving agent to Trash…", { exec.agentRemove(id) }) { _ ->
        load(agents, { exec.agents() }) { it }
        undo.tryEmit(mcc.app.capture.UndoMessage("Agent “$name” moved to Agent trash", "Restore") { restoreAgent(id, name) })
        "Agent “$name” moved to Agent trash (${mcc.core.v080.TrashPeriod.label()})" }
    fun restoreAgent(key: String, name: String) = writeTap("agents", "Restoring agent…", { exec.agentRestore(key) }) { _ ->
        load(agents, { exec.agents() }) { it }; "Agent “$name” restored" }

    val wiki = MutableStateFlow(Loadable<mcc.core.exec.WikiIndex>())
    val wikiSection = MutableStateFlow<mcc.core.exec.WikiSection?>(null)
    val wikiAnswer = MutableStateFlow<mcc.core.exec.WikiAnswer?>(null)
    /** Read MCC-WIKI-EN.md from APK assets, initialized by MccApp.onCreate. */
    @Volatile var localWiki: mcc.core.exec.WikiLocal? = null
    fun refreshWiki() { localWiki?.let { wiki.value = Loadable(it.index, at = System.currentTimeMillis()); return }
        scope.launch { load(wiki, { exec.wiki() }) { it } } }
    fun refreshWikiByUser() { if (localWiki != null) { refreshWiki(); messages.tryEmit("Help sections · ${localWiki?.index?.sectionCount}") }
        else loadByUser("wiki", "Loading help contents…", wiki, { exec.wiki() }) { it } }
    fun openWikiSection(id: String) { localWiki?.section(id)?.let { wikiSection.value = it; messages.tryEmit("Section · " + it.title); return }
        tap("wiki", "Opening help section…", { exec.wikiSection(id) }) { r ->
            wikiSection.value = r.value; "Section · " + (r.value?.title ?: id) } }
    fun closeWikiSection() { wikiSection.value = null; messages.tryEmit("Section closed") }
    fun askWiki(q: String) = writeTap("wiki_ask", "Searching Help for an answer…", { exec.ask(q) }) { r ->
        wikiAnswer.value = r.value; "Answer · " + (r.value?.routeRu ?: "no") }

    val context = MutableStateFlow(Loadable<mcc.core.exec.ContextView>())
    fun refreshContext() = scope.launch { load(context, { exec.context() }) { it } }
    fun refreshContextByUser() = loadByUser("context", "Reading context…", context, { exec.context() }) { it }
    fun decideContext(id: String, confirm: Boolean) = writeTap("context", if (confirm) "Confirming context…" else "Declining context…",
        { exec.contextDecide(id, confirm) }) { _ -> load(context, { exec.context() }) { it }
        if (confirm) "Confirmed. Item unpinned" else "Declined. Item stays pinned" }

    /** “Suggest tasks” as MCC has it (on | off); null = not read yet */
    val suggest = MutableStateFlow<String?>(null)
    fun refreshSuggest() = scope.launch { (exec.suggest() as? MccResult.Ok)?.value?.value?.let { suggest.value = it } }
    fun setSuggest(on: Boolean) = writeTap("suggest", "Saving task suggestion settings…", { exec.suggestSet(on) }) { r ->
        suggest.value = r.value ?: if (on) "on" else "off"
        if (suggest.value == "on") "Task suggestions on" else "Task suggestions off (strict execution)" }
    fun acceptSuggestion(captureId: String, sid: String) = writeTap("card:$captureId", "Saving task…",
        { exec.suggestionAccept(captureId, sid) }) { r ->
        (exec.card(captureId) as? MccResult.Ok)?.value?.value?.let { putCard(captureId, it) }
        refreshAgenda(); onTaskTrashChanged()
        "Task created" + (r.value?.taskId?.let { ": $it" } ?: "") }
    fun rejectSuggestion(captureId: String, sid: String) = writeTap("card:$captureId", "Saving rejection…",
        { exec.suggestionReject(captureId, sid) }) { _ ->
        (exec.card(captureId) as? MccResult.Ok)?.value?.value?.let { putCard(captureId, it) }
        "Suggestion declined. No task created" }

    // Delete and restore tasks.
    val taskTrash = MutableStateFlow(Loadable<mcc.core.exec.TaskTrash>())
    /** capture ids deleted in this session (hidden at once, before the next read) */
    val deleted = MutableStateFlow<Set<String>>(emptySet())
    /** Each deletion provides one undo snackbar. */
    val undo = MutableSharedFlow<mcc.app.capture.UndoMessage>(extraBufferCapacity = 4)
    /** after a delete or restore the lists are read again (the item list lives in MccRepository) */
    var onTaskTrashChanged: () -> Unit = {}

    fun refreshTaskTrash() = scope.launch { load(taskTrash, { exec.taskTrash() }) { it } }
    fun refreshTaskTrashByUser() = loadByUser("task_trash", "Loading task trash…", taskTrash, { exec.taskTrash() }) { it }

    fun deleteTask(id: String, summary: String) = writeTap("task_trash", "Deleting task…", { exec.taskDelete(id) }) { r ->
        deleted.value = deleted.value + id
        r.value?.trash?.let { taskTrash.value = Loadable(it, at = System.currentTimeMillis()) }
        refreshAgenda(); onTaskTrashChanged()
        val requested = r.value?.state == "delete_requested"
        val text = if (requested) "Deletion requested for “${summary.take(40)}”. The sync agent will remove it from Agenda."
        else "Moved “${summary.take(40)}” to Task trash"
        undo.tryEmit(mcc.app.capture.UndoMessage(text, "Restore") { restoreTask(id) })
        text
    }

    fun restoreTask(id: String) = writeTap("task_trash", "Restoring task…", { exec.taskRestore(id) }) { r ->
        deleted.value = deleted.value - id
        r.value?.trash?.let { taskTrash.value = Loadable(it, at = System.currentTimeMillis()) }
        refreshAgenda(); onTaskTrashChanged()
        if (r.value?.restoredFrom == "delete_requested") "Deletion request withdrawn. Task back in list" else "Task restored from Trash"
    }

    fun statusOf(captureId: String): ExecTask? = tasks.value[captureId]
    private fun put(t: ExecTask?, mcc: String?) { if (t != null) putAll(listOf(t), mcc) }

    /** A new transport read for reconciliation of a possibly delivered answer. Never substitutes the cached task. */
    suspend fun readQuestionStatus(id: String): ExecTask? =
        exec.checkedStatus(id, questionHistory = true)

    fun loadStatus(id: String, byUser: Boolean = false) = if (byUser)
        tap("task:$id", "Loading execution status…", { exec.status(id) }) { put(it.value, it.mcc); "Execution status updated" }
    else scope.launch { (exec.status(id) as? MccResult.Ok)?.value?.let { put(it.value, it.mcc) } }

    /** reload the full status after a write (the reply of approve/answer/confirm carries the execution only) */
    private suspend fun reload(id: String) { (exec.status(id) as? MccResult.Ok)?.value?.let { put(it.value, it.mcc) } }

    // ---- the user's taps -----------------------------------------------------------------------------------------
    fun start(id: String) = writeTap("task:$id", "Starting execution…", { exec.start(id) }) { reload(id)
        "Execution started · " + ExecLabels.execStatus(it.value?.status) }

    /** “Approve”; rc 2 with a plan refusal (ExecLabels.planChanged): reload and read the notices. The line says a new
     *  plan is below only when MCC's reply says another plan waits (ExecLabels.newPlan); a plan MCC can no longer make
     *  leaves none, and the line is MCC's own text.
     *  the same one-at-a-time guard as every tap: a second “Approve” while the first runs starts nothing.
     *  MCC's whole reply is kept (exec.question): code 1 with the plan run (some operations failed) is still an
     *  answered plan, so its notification question closes as after a success and the line says what happened */
    fun approve(id: String, plan: String, expectedTaskId: String? = null): Job = once.launch("task:$id", APPROVING) {
        set("task:$id", ExecOp(running = APPROVING))
        messages.tryEmit(APPROVING)
        scope.launch {
            val r = try { exec.question(ExecCommand.Approve(id, plan), expectedTaskId) } catch (e: mcc.core.mcc.InvalidCommandArgument) { MccResult.Fail("Unable to approve plan · ${e.message}") }
            val o = when (r) {
                is MccResult.Fail -> { reload(id); checkNotifications(); ExecOp(message = r.message, error = true, detail = r.detail) }
                is MccResult.Ok -> r.value.let { rep -> when {
                    rep.ok -> { reload(id); onPlanAnswered(id, QState.YES, rep.value?.plan?.question?.questionId); checkNotifications()
                        ExecOp(message = "Plan approved and executed · " + ExecLabels.execStatus(rep.value?.status)) }
                    rep.value?.plan?.executedUtc != null -> { reload(id); onPlanAnswered(id, QState.YES, rep.value?.plan?.question?.questionId); checkNotifications()
                        ExecOp(message = PLAN_PARTIAL + (rep.value?.question?.let { " ($it)" } ?: ""), error = true, detail = rep.error) }
                    ExecLabels.planChanged(rep.error) -> { reload(id); checkNotifications()
                        ExecOp(message = if (ExecLabels.newPlan(rep.error)) PLAN_CHANGED else ExecLabels.fail("Approve plan", rep.error, rep.rc),
                            error = true, detail = rep.error) }
                    else -> ExecOp(message = ExecLabels.fail("Approve plan", rep.error, rep.rc), error = true, detail = rep.error)
                } }
            }
            set("task:$id", o); messages.tryEmit(o.message ?: "")
        }
    }
    /** The release and SHA belong to the same visible task, even after another status/list reply. */
    fun reject(id: String, plan: String, release: String?, expectedTaskId: String? = null): Job = once.launch("task:$id", REJECTING) {
        set("task:$id", ExecOp(running = REJECTING))
        messages.tryEmit(REJECTING)
        scope.launch {
            val bound = plan.takeIf { MccMin.atLeast(release, MccMin.EXEC_QUESTION) }
            val o = when (val r = try { exec.reject(id, bound, expectedTaskId) } catch (e: mcc.core.mcc.InvalidCommandArgument) { MccResult.Fail("Unable to decline plan · ${e.message}") }) {
                is MccResult.Ok -> { reload(id); onPlanAnswered(id, QState.NO, r.value.value?.plan?.question?.questionId); checkNotifications(); ExecOp(message = "Plan declined. Nothing was saved") }
                is MccResult.Fail -> if (ExecLabels.planChanged(r.detail) || ExecLabels.planChanged(r.message)) {
                    reload(id); checkNotifications(); ExecOp(message = PLAN_CHANGED_REJECT, error = true, detail = r.detail)
                } else { reload(id); checkNotifications(); ExecOp(message = r.message, error = true, detail = r.detail) }
            }
            set("task:$id", o); messages.tryEmit(o.message ?: "")
        }
    }
    fun confirm(id: String) = writeTap("task:$id", "Marking task as done…", { exec.confirm(id) }) { reload(id); refreshAgenda()
        "Done · closed by you (" + ExecLabels.execStatus(it.value?.status) + ")" }
    fun answer(id: String, text: String) = writeTap("task:$id", "Queuing your reply to the agent…", { exec.answer(id, text) }) { reload(id)
        "Reply queued for the next handoff" }

    /**
     * an answer from the plan question notification (QuestionAnswerActivity, after the claim): one command, sent at once -
     * UNDISPATCHED, so RUN_COMMAND leaves while the activity is on screen; [done] gets MCC's reply with its machine reason,
     * or the failure. The op line is the task's ("task:<id>"), but OneAtATime keys a job by that key and its running text,
     * so this answer and “Approve” / “Decline” of the task do not exclude each other: MCC takes the first and refuses
     * the second (not_waiting). The job ends with the reply; then the status is read again, and the notices after it, so
     * their reconcile sees the status this answer left (a “Yes” without a reply that MCC ran).
     * Check available actions against the release recorded with the question (MccMin.EXEC_QUESTION).
     * Do not query the server before sending the answer.
     */
    fun answerQuestion(id: String, act: QuestionRules.Act, plan: String, until: String?, wording: Int, questionId: String? = null, expectedTaskId: String? = null,
                       done: (MccResult<ExecReply<Execution>>) -> Unit): Job {
        val running = QUESTION_RUNNING.getValue(act)
        return once.launch("task:$id", running) {
            set("task:$id", ExecOp(running = running))
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val r = try {
                    exec.question(when (act) {
                        QuestionRules.Act.YES -> ExecCommand.Approve(id, plan, questionId)
                        QuestionRules.Act.NO -> ExecCommand.Reject(id, plan = plan, questionId = questionId)
                        QuestionRules.Act.POSTPONE -> ExecCommand.Postpone(id, plan, until ?: "", questionId)
                        QuestionRules.Act.REPHRASE -> ExecCommand.Rephrase(id, plan, wording, questionId)
                    }, expectedTaskId)
                } catch (e: mcc.core.mcc.InvalidCommandArgument) { MccResult.Fail(running.removeSuffix("...") + ": " + e.message) }
                val o = when (r) {
                    is MccResult.Ok -> if (r.value.ok) ExecOp(message = QUESTION_DONE) else ExecOp(message = ExecLabels.fail(running.removeSuffix("..."), r.value.error, r.value.rc), error = true)
                    is MccResult.Fail -> ExecOp(message = r.message, error = true, detail = r.detail)
                }
                set("task:$id", o)
                runCatching { done(r) }
                scope.launch { reload(id); refreshAgenda(); checkNotifications() }
            }
        }
    }

    /** push buttons: notice keys already drawn from MCC's reply (a new wording), so the next read does not post them again */
    fun markSeen(keys: List<String>) = synchronized(seen) { seen.add(keys) }
    fun retemplate(id: String, template: String) = writeTap("task:$id", "Changing handoff template…", { exec.retemplate(id, template) }) { reload(id); "Template changed" }

    fun checkToken() = tap("handoffs", "Checking token…", { exec.tokenPresent() }) { p -> tokenPresent.value = p
        if (p) "Found ~/mcc/gh_token. Contents not read" else ExecLabels.TOKEN_MISSING }
    fun push() = writeTap("handoffs", "Sending handoffs…", { exec.push().also { if (it is MccResult.Fail && "gh_token" in it.message) tokenPresent.value = false } }) {
        tokenPresent.value = true; refreshOutbox(); "Handoffs sent · $it" }
    fun pull() = writeTap("handoffs", "Fetching handoff replies…", { exec.pullChecked().also { if (it is MccResult.Fail && "gh_token" in it.message) tokenPresent.value = false } }) {
        tokenPresent.value = true; refreshAgenda(); it }

    fun restore(trashId: String) = writeTap("trash", "Restoring from execution trash…", { exec.trashRestore(trashId) }) { refreshTrash(); "Restored from Trash" }

    fun autoReviewEnable(modeId: String, version: String, scope: String) =
        writeTap("close", "Enabling automatic checks…", { exec.autoReviewEnable(modeId, version, scope) }) { a -> a.value?.let { autoReview.value = Loadable(it, at = System.currentTimeMillis()) }
            "Automatic checks enabled. The model can close tasks (${a.value?.modeId ?: modeId})" }
    fun ruleEnable(id: String, version: String, scope: String) =
        writeTap("close", "Enabling rule-based completion…", { exec.ruleEnable(id, version, scope).also { exec.autoReviewDisable() } }) { r ->
            r.value?.let { rule.value = Loadable(it, at = System.currentTimeMillis()) }; refreshClose(); "Rule-based completion enabled (Ledger + witness)" }
    fun userOnly() = writeTap("close", "Limiting completion to you…", {
        val a = exec.autoReviewDisable(); if (a is MccResult.Fail) a else exec.ruleDisable() }) { refreshClose(); "Only you can close tasks" }

    fun passportExport() = writeTap("passport", "Preparing vocabulary manifest…", { exec.passportExport() }) { p -> passport.value = p.value
        "Manifest created · " + (p.value?.path ?: "Download/MCC") }
    suspend fun readShared(file: String): MccResult<String> =
        try { exec.readShared(file) } catch (e: mcc.core.mcc.InvalidCommandArgument) { MccResult.Fail("Cannot read vocabulary manifest · ${e.message}") }
    fun passportPreview(file: String) = tap("passport", "Comparing vocabulary manifest…", { exec.passportPreview(file) }) { p -> preview.value = p.value
        "Found ${p.value?.items?.size ?: 0} differences. Select items and tap Apply" }
    fun passportApply(file: String, delta: String, accept: List<String>) =
        writeTap("passport", "Applying vocabulary manifest…", { exec.passportApply(file, delta, accept, false) }) { reply ->
            preview.value = null
            reply.value?.let { (applied, rejected) -> "Manifest · $applied applied, $rejected rejected" }
                ?: "MCC did not report the outcome of applying the manifest"
        }
    fun splitLoad(file: String) = writeTap("split", "Loading server analysis…", { exec.split(file) }) { s -> split.value = s
        "Server analysis received · ${s.tasks.size} tasks" }

    /** Keep each notification once and attach the server release from its response envelope. */
    fun checkNotifications() = scope.launch {
        when (val r = try { exec.notifications() } catch (e: Exception) { MccResult.Fail(e.message ?: "") }) {
            is MccResult.Ok -> {
                val all = r.value.value.orEmpty().map { it.copy(release = r.value.mcc) }
                notices.value = Loadable(all, at = System.currentTimeMillis())
                synchronized(deliveryLock) {
                    for (n in NotifyDedupe.fresh(all, synchronized(seen) { seen.seen() })) {
                        val posted = try {
                            onFreshNotice(n)
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (e: Exception) {
                            android.util.Log.w("MCC", "Could not post an execution notification", e)
                            false
                        }
                        if (posted) markSeen(listOf(n.dedupeKey))
                    }
                }
                runCatching { onNoticesRead() }
            }
            is MccResult.Fail -> notices.value = notices.value.copy(loading = false, error = r.message)
        }
    }

    interface SeenStore { fun seen(): Set<String>; fun add(keys: List<String>) }

    companion object {
        /** the progress line of “Approve” on a plan */
        const val APPROVING = "Approving plan…"
        const val PLAN_CHANGED = "The plan changed while you were reading it. Review and approve the new plan below"
        const val REJECTING = "Declining plan…"
        const val PLAN_CHANGED_REJECT = "The plan changed while you were reading it. Nothing was declined. See the new plan below"
        /** push buttons: the progress lines of the four answers from the notification */
        val QUESTION_RUNNING: Map<QuestionRules.Act, String> = mapOf(QuestionRules.Act.YES to "Answering Yes…",
            QuestionRules.Act.NO to "Answering No…", QuestionRules.Act.POSTPONE to "Postponing question…",
            QuestionRules.Act.REPHRASE to "Requesting a new revision…")
        const val QUESTION_DONE = "MCC saved the notification reply"
        /** Approval ran the plan, but some operations failed. */
        const val PLAN_PARTIAL = "Plan partially completed. See errors below"
        /** The automatic review mode and product scope used when the user enables this setting. */
        const val AUTO_MODE_ID = "auto-1"
        const val AUTO_MODE_VERSION = "1"
        const val RULE_ID = "ledger-witness"
        const val RULE_VERSION = "1"
        const val SCOPE = "{\"product\":[\"mcc\"]}"
    }
}
