package mcc.app.data

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.io.FileNotFoundException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import mcc.app.AgendaInstallationId
import mcc.app.vault.AgendaMessageEnrollment
import mcc.app.vault.AgendaMessageScope
import mcc.core.board.PlanText
import mcc.app.vault.AgendaVerdictEnrollment
import mcc.app.vault.SignedVerdictEnrollment
import mcc.core.agenda.*
import mcc.core.termux.TermuxRunner

data class OurAgendaRequest(val eventId: String, val anchor: String, val action: String, val to: String,
                            val state: String, val detail: String?,
                            // the decision stays on the phone until holdUntil (epoch ms) and can be
                            // withdrawn; dismissed: the user hid its notice line, the history keeps it
                            val holdUntil: Long? = null, val dismissed: Boolean = false,
                            // Check the local due date rule before submission and compare the computer verdict after application.
                            val precheckFits: Boolean? = null, val precheck: String? = null,
                            // the moments of the request, and what the request itself carries: the
                            // changed fields of a correction (action "edit"), the marked items of a dispatch ("dispatch"), the
                            // set of the automation ("settings"), the set of auto-answer rules ("rules"). For "pause" [to] is
                            // the end of the pause or "none", for "seal" the action, for "delete" the word "deleted"
                            val times: OurAgendaTimes = OurAgendaTimes(), val edit: AgendaEdit? = null,
                            val anchors: List<String> = emptyList(), val settings: AutomationSettings? = null,
                            val rules: AutoAnswerRules? = null,
                            // the step of a plan a request is about (a request of a step, a message), and
                            // what a message asks of the executor (AgendaMessage.INTENTS). For "hands" [anchor] is the
                            // number of the request for the user's hands and [to] the answer: done or declined
                            val step: String? = null, val intent: String? = null,
                            val submission: AgendaSubmission? = null, val operatorMessageBinding: String? = null,
                            val signedClose: Boolean = false) {
    /** the request still stands in the phone's own queue and has not been sent: only such a one is withdrawn (cancel) */
    val withdrawable: Boolean get() = state == "local"
    /** the Agenda has answered and nothing more is expected: applied, not applied, refused; a dispatch is completed
     *  once the master has taken it */
    val completed: Boolean get() = state in setOf("applied", "conflict", "rejected") || (state == "accepted" && action == "dispatch")
}

/** Track request timestamps for freshness. Leave unavailable timestamps null. */
data class OurAgendaTimes(val snapshot: Instant? = null, val created: Instant? = null, val sent: Instant? = null,
                          val delivered: Instant? = null, val receipt: Instant? = null, val received: Instant? = null,
                          val applied: Instant? = null) {
    /** the time of the answer: the computer's own, and without it the moment the receipt reached the phone */
    val answered: Instant? get() = applied ?: received ?: receipt
}

private val answeredDecisionStates = setOf("local", "queued", "delivered", "accepted", "applied")

internal val OurAgendaRequest.hasDecisionAnswer get() = action == "decision" && state in answeredDecisionStates

private fun DecisionItem.confirmedWaitState(request: OurAgendaRequest?): Boolean? =
    when {
        answerState == "recorded" || request?.hasDecisionAnswer == true -> false
        operatorWait == "waiting" -> true
        operatorWait == "not_waiting" -> false
        else -> null
    }

internal fun DecisionItem.isConfirmedWait(request: OurAgendaRequest?) = confirmedWaitState(request) == true

internal data class AgendaWaitSnapshot(val waiting: Set<String>, val unconfirmed: Set<String> = emptySet())
internal data class ConfirmedAgendaWaitRead(val sha256: String, val snapshot: AgendaWaitSnapshot)

data class OurAgendaState(val snapshot: OurAgendaSnapshot? = null, val loading: Boolean = false,
                          val error: String? = null, val loadedAt: Instant? = null, val origin: String? = null,
                          val requests: List<OurAgendaRequest> = emptyList(),
                          // An unchanged generation time and source mean there are no new board changes.
                          val unchanged: Boolean = false,
                          // chat choice questions waiting for the user's answer; null: no list yet
                          val decisions: OurAgendaDecisions? = null,
                          val boardReadFailed: Boolean = false, val decisionsReadFailed: Boolean = false,
                          val boardRows: AgendaRowSync = AgendaRowSync(), val decisionRows: AgendaRowSync = AgendaRowSync(),
                          val bridgeFormats: Set<String>? = null,
                          val verdictEnrollment: SignedVerdictEnrollment? = null,
                          val allowUnsignedVerdicts: Boolean = false,
                          val messageEnrollment: AgendaMessageScope? = null,
                          val closeScope: AgendaCloseScope? = null, val checkedAt: Instant? = null) {
    /** whether the computer applies the request format (OurAgendaRequests.PAUSE and the others). A
     *  button of an action it does not apply is inactive and signed OurAgendaRequests.UNSUPPORTED; the request methods
     *  refuse such an action with the same words. The formats about questions are answered by the list of questions,
     *  all others by the board. When a computer omits the list of formats, use the legacy defaults. */
    fun supports(format: String): Boolean =
        if (format in OurAgendaRequests.OF_DECISIONS) decisions?.supports(format) ?: (format in OurAgendaRequests.DECISIONS_0823)
        else if (format == SignedAgendaMessage.FORMAT)
            !boardReadFailed && messageEnrollment != null && snapshot?.signedMessageAudience == messageEnrollment.audience &&
                snapshot?.supports(format) == true && bridgeFormats?.contains(format) == true
        else if (format == SignedPlannedClose.FORMAT)
            !boardReadFailed && closeScope != null && snapshot?.signedCloseAudience == closeScope.audience &&
                snapshot?.supports(format) == true && bridgeFormats?.contains(format) == true
        else if (format == SignedStepVerdict.FORMAT)
            verdictEnrollment != null && snapshot?.signedVerdictAudience == verdictEnrollment.audience &&
                snapshot?.supports(format) == true && bridgeFormats?.contains(format) == true
        else if (format == OurAgendaRequests.STEP_VERDICT_V2)
            allowUnsignedVerdicts && snapshot?.supports(format) == true && bridgeFormats?.contains(format) == true
        else snapshot?.supports(format) ?: (format in OurAgendaRequests.BOARD_0823)

    fun closeTarget(anchor: String): AgendaCloseTarget? = if (boardReadFailed) null else
        snapshot?.closeTarget(anchor, supports(OurAgendaRequests.CLOSE),
            closeScope?.takeIf { supports(SignedPlannedClose.FORMAT) })

    fun canReviewStepV2(step: AgendaStep): Boolean = reviewable(step) &&
        (canReviewSignedVerdict(step) || supports(OurAgendaRequests.STEP_VERDICT_V2))

    internal fun canReviewSignedVerdict(step: AgendaStep): Boolean = reviewable(step) &&
        supports(SignedStepVerdict.FORMAT) && verdictEnrollment?.let { it.keyId in step.reviewKeyIds } == true

    private fun reviewable(step: AgendaStep) = !step.withheld && step.status == AgendaStep.SUBMITTED && step.submission != null

    /** how long a request of this phone usually takes from sending to receipt: the average over
     *  the last five completed requests; DeliveryForecast.Unknown while there is none (never a zero) */
    val forecast: DeliveryForecast
        get() = DeliveryForecast.of(requests.filter { it.completed }.mapNotNull { r ->
            val sent = r.times.sent
            val receipt = r.times.receipt
            if (sent != null && receipt != null) receipt to java.time.Duration.between(sent, receipt) else null
        }.sortedBy { it.first }.map { it.second })
}

interface AgendaCloseAuthority {
    fun confirmed(): AgendaCloseScope?
    fun sign(request: JsonObject, expected: AgendaCloseScope): JsonObject
}

/** A private last-good snapshot and an outbox of the user's exact decisions. Only the masters acknowledge changes. */
class OurAgendaRepository(private val ctx: Context, private val scope: CoroutineScope, runner: TermuxRunner,
                          // holdMs before bundle: MccApp passes bundle as the trailing lambda, which binds to the last one
                          private val holdMs: Long = HOLD_MS, private val decisionClock: () -> Instant = Instant::now,
                          private val verdictEnrollment: AgendaVerdictEnrollment? = null,
                          allowUnsignedVerdicts: Boolean = false,
                          private val messageEnrollment: AgendaMessageEnrollment? = null,
                          private val closeAuthority: AgendaCloseAuthority? = null,
                          bundle: (() -> OurAgendaTransport.Bundle)? = null) {
    private val bridge = OurAgendaTransport(runner, bundle = bundle)
    private val dir = File(ctx.noBackupFilesDir, "our-agenda")
    private val cache = AtomicFile(File(dir, "agenda.json"))
    private val boardNotices = AtomicFile(File(dir, "board-notices.json"))
    private val decisionNotices = AtomicFile(File(dir, "decision-notices.json"))
    private val decisionOrder = AtomicFile(File(dir, "decision-order"))
    private var noticesRestored = false
    private val queue = AtomicFile(File(dir, "outbox.json"))
    private val data = MutableStateFlow(OurAgendaState(allowUnsignedVerdicts = allowUnsignedVerdicts))
    val state = data.asStateFlow()
    private val reading = Mutex()
    private val readSignal = Any()
    private var nextRead = false
    private var fullWanted = false
    private var lastFullRead: Long? = null
    private val sending = Mutex()
    private val disk = Any()
    private data class Entry(val event: JsonObject, val status: String, val reason: String?, val holdUntil: Long? = null,
                             val dismissed: Boolean = false, val precheckFits: Boolean? = null, val precheck: String? = null,
                             // the moments of the request (OurAgendaTimes), kept on the phone and never sent: the time
                             // of the board the user decided on; when the bridge took the request, confirmed it in the
                             // repository, brought the receipt (phone clock, ms); the computer's own times from the receipt
                             val seenAt: String? = null, val sentAt: Long? = null, val deliveredAt: Long? = null,
                             val receiptAt: Long? = null, val receivedAt: String? = null, val appliedAt: String? = null,
                             val closePlanRevision: Int? = null) {
        val format: String get() = event.getValue("format").jsonPrimitive.content
        val signedVerdict: Boolean get() = format == SignedStepVerdict.FORMAT
        private val signed = if (signedVerdict) SignedStepVerdict.restore(OurAgendaRequests.bytes(event)) else null
        val signedMessage = if (format == SignedAgendaMessage.FORMAT) SignedAgendaMessage.restore(OurAgendaRequests.bytes(event)) else null
        private val signedClose =
            if (format == SignedPlannedClose.FORMAT) SignedPlannedClose.restore(OurAgendaRequests.bytes(event)) else null
        val request = signedMessage?.request ?: signed?.request ?: signedClose?.request ?: event
        val closeHashes = signedClose?.let {
            OurAgendaTransport.digest(OurAgendaRequests.bytes(it.wrapper)) to
                OurAgendaTransport.digest(OurAgendaRequests.bytes(it.request))
        }
        fun matchesClose(target: AgendaCloseTarget.Signed): Boolean {
            val proof = signedClose?.wrapper?.getValue("proof")?.jsonObject ?: return false
            return closePlanRevision == target.planRevision &&
                request["anchor"] == JsonPrimitive(target.anchor) &&
                request["seen_source_commit"] == JsonPrimitive(target.sourceCommit) &&
                request["seen_item_sha256"] == JsonPrimitive(target.itemSha256) &&
                request["close_binding"] == JsonPrimitive(target.closeBinding) &&
                proof["audience"] == JsonPrimitive(target.scope.audience) &&
                proof["key_id"] == JsonPrimitive(target.scope.keyId)
        }
        val messageHashes = signedMessage?.let {
            OurAgendaTransport.digest(OurAgendaRequests.bytes(it.wrapper)) to OurAgendaTransport.digest(OurAgendaRequests.bytes(it.request))
        }
        fun messageStillMatches(board: OurAgendaSnapshot?, granted: AgendaMessageScope?): Boolean {
            val message = signedMessage ?: return false
            val proof = message.wrapper.getValue("proof").jsonObject
            if (granted == null || proof["audience"] != JsonPrimitive(granted.audience) ||
                proof["key_id"] != JsonPrimitive(granted.keyId)) return false
            fun field(name: String) = request.getValue(name).jsonPrimitive.content
            val target = board?.operatorMessageTarget(field("anchor"), granted.audience, granted.keyId) ?: return false
            return request == SignedAgendaMessage.request(field("event_id"), field("at"), field("device"), target, field("intent"))
        }
        fun matchesEnrollment(enrollment: SignedVerdictEnrollment): Boolean {
            val proof = signed?.wrapper?.get("proof") as? JsonObject ?: return false
            return proof["audience"] == JsonPrimitive(enrollment.audience) && proof["key_id"] == JsonPrimitive(enrollment.keyId)
        }
        // a dispatch is settled once the master has taken it (accepted), with marked items or without
        val awaiting get() = status in unsettled || (status == "accepted" && format != DISPATCH && format != DISPATCH_MARKED)
        /** still inside the window in which the user may withdraw it; nothing has left the phone */
        fun held(now: Long) = status == "local" && (holdUntil ?: 0L) > now
        /** what the request occupies while it waits: its task or its question, and "" for a dispatch and a new
         *  task, as before; the two sets (automation, auto-answer rules) each wait in a place of their own, so that
         *  they do not hold a dispatch */
        val slot: String get() = when (format) {
            SETTINGS -> "+settings"; RULES -> "+rules"
            // an answer to a request for the hands waits in the place of that request, and a message to an
            // executor in a place of its own - a second message does not wait for the first
            HANDS -> "+hands:" + view.anchor; MESSAGE, SignedAgendaMessage.FORMAT -> "+message:" + view.eventId
            else -> view.anchor
        }
        val view get() = OurAgendaRequest(request.getValue("event_id").jsonPrimitive.content,
            // an answer to a chat's question is named by its question number (qid) and carries its choices
            (request["anchor"] ?: request["qid"] ?: request["hid"])?.jsonPrimitive?.content.orEmpty(), when (format) {
                MOVE -> "move"; CLASSIFY -> "classify"; DISPATCH, DISPATCH_MARKED -> "dispatch"
                DEADLINE -> "deadline"; CLOSE, SignedPlannedClose.FORMAT -> "close"; CREATE -> "create"; DECISION -> "decision"
                PAUSE -> "pause"; DELETE -> "delete"; EDIT -> "edit"; SEAL -> "seal"; SETTINGS -> "settings"; RULES -> "rules"
                HANDS -> "hands"; MESSAGE, SignedAgendaMessage.FORMAT -> "message"; STEP_CREATE -> "step-create"; STEP_EDIT -> "step-edit"
                STEP_CANCEL -> "step-cancel"; STEP_VERDICT, STEP_VERDICT_V2, SignedStepVerdict.FORMAT -> "step-verdict"; PLAN_ORDER -> "plan-order"
                PLAN_PROPOSE -> "plan-propose"; PLAN_ACCEPT -> "plan-accept"
                else -> error("Unknown request")
            }, if (signedMessage != null) PlanText.intentText(request.getValue("intent").jsonPrimitive.content)
               else if (format == DECISION) request["choices"].toString()
               else (request["to"] ?: request["title"] ?: request["action"] ?: request["mode"] ?: request["text"] ?: request["hint"])
                   ?.jsonPrimitive?.content.orEmpty(), status, reason, holdUntil, dismissed,
            precheckFits, precheck,
            OurAgendaTimes(seenAt?.let(::instant), request["at"]?.jsonPrimitive?.content?.let(::instant), sentAt?.let(Instant::ofEpochMilli),
                deliveredAt?.let(Instant::ofEpochMilli), receiptAt?.let(Instant::ofEpochMilli), receivedAt?.let(::instant),
                appliedAt?.let(::instant)),
            edit = if (format == EDIT) AgendaEdit.parse(request.getValue("set").jsonObject) else null,
            anchors = if (format == DISPATCH_MARKED) request.getValue("anchors").jsonArray.map { it.jsonPrimitive.content } else emptyList(),
            settings = if (format == SETTINGS) AutomationSettings.parse(request.getValue("settings").jsonObject) else null,
            rules = if (format == RULES) AutoAnswerRules(request.getValue("enabled").jsonPrimitive.boolean,
                AutoAnswerRule.parseSet(request["rules"])) else null,
            step = request["step"]?.jsonPrimitive?.content?.takeIf { it != OurAgendaRequests.NONE },
            intent = request["intent"]?.jsonPrimitive?.content,
            operatorMessageBinding = signedMessage?.request?.getValue("message_binding")?.jsonPrimitive?.content,
            signedClose = closeHashes != null,
            submission = if (format == STEP_VERDICT_V2 || signedVerdict) {
                val submissionId = request["seen_submission_id"]?.jsonPrimitive?.contentOrNull
                val criteriaRevision = request["seen_criteria_revision"]?.jsonPrimitive?.longOrNull
                if (submissionId != null && criteriaRevision != null) AgendaSubmission(submissionId, criteriaRevision) else null
            } else null)
    }
    private var entries: List<Entry>? = null

    private fun restoreNotices(file: AtomicFile): AgendaRowSync {
        val bytes = readStored(file) ?: return AgendaRowSync()
        val obj = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        return AgendaRowSync.restore(obj, System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime())
    }

    private fun attemptNotice(file: AtomicFile, problems: MutableList<String>,
                              apply: (AgendaRowSync, Long) -> AgendaRowSync) {
        val board = file === boardNotices
        val prev = if (board) data.value.boardRows else data.value.decisionRows
        val elapsed = android.os.SystemClock.elapsedRealtime()
        val next = apply(prev, elapsed)
        if (next == prev || next.pending.isEmpty()) return
        try {
            write(file, next.checkpoint(System.currentTimeMillis(), elapsed).toString().encodeToByteArray())
        } catch (e: java.io.IOException) {
            problems += "Could not save the change marker"
        }
        data.update { if (board) it.copy(boardRows = next) else it.copy(decisionRows = next) }
    }

    private fun installed(file: AtomicFile, prev: AgendaRowSync, sha: String,
                          board: OurAgendaSnapshot? = null): AgendaRowSync {
        val unapplied = if (board == null) emptySet() else prev.pending.keys.filterTo(mutableSetOf()) { address ->
            val matches = board.items.filter { it.anchor == address.anchor }
            matches.size > 1 || matches.singleOrNull()?.let { item ->
                item.anchorAmbiguous || item.trimmed || if (address.stepId == null)
                    item.parts.errors.isNotEmpty() || item.management.errors.isNotEmpty()
                else "plan" in item.parts.errors
            } == true
        }
        val next = prev.installed(sha, unapplied)
        if (prev.pending.isNotEmpty() && next != prev) {
            if (next.pending.isEmpty()) file.delete()
            else try {
                val saved = next.checkpoint(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime())
                write(file, saved.toString().encodeToByteArray())
            } catch (e: java.io.IOException) {
                data.update { it.copy(error = "Could not save change marker state") }
            }
        }
        return next
    }

    fun refresh() = scheduleRead(true)
    fun refreshVisible() = scheduleRead(false)

    private fun scheduleRead(full: Boolean) = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
        // At most one delayed read. A manual request always upgrades a queued tick.
        synchronized(readSignal) {
            if (full) fullWanted = true
            if (nextRead) return@launch
            nextRead = true
        }
        try {
            reading.lock()
        } catch (cancel: CancellationException) {
            synchronized(readSignal) { nextRead = false }
            throw cancel
        }
        try {
            val fullNow = synchronized(readSignal) {
                val wanted = fullWanted
                fullWanted = false
                nextRead = false
                wanted
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val includeOther = fullNow || lastFullRead?.let { now - it >= 25_000L } != false
            if (includeOther) lastFullRead = now
            withContext(Dispatchers.IO) { readBoard(includeOther) }
        } finally {
            reading.unlock()
        }
    }

    private suspend fun readBoard(includeOther: Boolean) {
        val problems = mutableListOf<String>()
        val enrolled = runCatching { verdictEnrollment?.confirmed() }.getOrNull()
        val messageScope = messageEnrollment?.confirmed()
        val closeScope = runCatching { closeAuthority?.confirmed() }.getOrNull()
        data.update { it.copy(loading = true, error = if (includeOther) null else it.error?.lineSequence()
            ?.filterNot { line -> line.startsWith("Termux: ") }?.joinToString("\n")?.takeIf(String::isNotEmpty),
            bridgeFormats = null, verdictEnrollment = enrolled,
            messageEnrollment = messageScope, closeScope = closeScope) }
        suspend fun <T> attempt(source: String, op: suspend () -> T): T? = try {
            op()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: AccessDeniedException) {
            problems += "$source · access denied"
            null
        } catch (e: Exception) {
            problems += "$source: ${e.message ?: e.javaClass.simpleName}"
            null
        }
        try {
            if (!noticesRestored) {
                val board = attempt("Task markers") { restoreNotices(boardNotices) } ?: AgendaRowSync()
                val decisions = attempt("Waiting markers") { restoreNotices(decisionNotices) } ?: AgendaRowSync()
                data.update { it.copy(boardRows = board, decisionRows = decisions) }
                noticesRestored = true
            }
            attempt("Queue") { synchronized(disk) { loadQueue() } }
            attempt<Unit>("Local copy") {
                if (data.value.snapshot == null) {
                    val bytes = readStored(cache) ?: return@attempt
                    val parsed = decode(bytes)
                    val sha = OurAgendaTransport.digest(bytes)
                    val rows = installed(boardNotices, data.value.boardRows, sha, parsed)
                    data.update { it.copy(snapshot = parsed, boardRows = rows, loadedAt = Instant.ofEpochMilli(cache.baseFile.lastModified()), origin = "Saved copy") }
                }
            }
            val external = attempt("Phone files") {
                checkNotNull(ctx.getExternalFilesDir(null)) { "App external storage unavailable" }.canonicalFile.toPath()
            }
            var awaitingUsb = false
            if (external != null) {
                val primary = attempt("USB mcc-agenda.json") { installUsb(external.resolve("mcc-agenda.json"), prepare = true) }
                if (primary != true) {
                    awaitingUsb = primary == false
                    attempt("USB board/agenda.json") {
                        val dir = external.resolve("board")
                        Files.createDirectories(dir)
                        require(dir.toRealPath() == dir) { "Invalid board directory path" }
                        installUsb(dir.resolve("agenda.json"))
                    }
                }
            }
            val boardRead = attempt("Termux") {
                var early: AgendaEarlyNotice? = null
                var bridgeFormats: Set<String>? = null
                val previous = try { readStored(cache) } catch (_: java.io.IOException) { null }
                    catch (_: IllegalArgumentException) { null }
                    catch (_: IllegalStateException) { null }
                val page = bridge.boardSnapshot(previous, { changed ->
                    attemptNotice(boardNotices, problems) { prev, at -> prev.heard(changed, at) }
                }, { notice ->
                    early = notice
                    attemptNotice(boardNotices, problems) { prev, at -> prev.heard(notice, at) }
                }, { bridgeFormats = it })
                if (page.cached) {
                    if (data.value.snapshot == null) install(page.bytes, "Termux copy", remote = false)
                    error("No server confirmation. Showing saved data.")
                }
                install(page.bytes, "Termux", remote = true, bridgeFormats = bridgeFormats,
                    confirmed = page.remote, fromDisk = page.bytes === previous)
                // A cache older than the notice's base can first recognize that base in these verified bytes.
                early?.let { notice -> attemptNotice(boardNotices, problems) { prev, at -> prev.heard(notice, at) } }
                Unit
            }
            data.update { it.copy(boardReadFailed = boardRead == null) }
            if (!includeOther) return
            val decisionsRead = attempt("Decisions") {
                loadDecisions(problems)
                Unit
            }
            data.update { it.copy(decisionsReadFailed = decisionsRead == null) }
            if (awaitingUsb && data.value.snapshot == null) {
                problems.add(0, "USB · waiting for a snapshot in mcc-agenda.json in app files")
            }
            val pending = synchronized(disk) { entries.orEmpty().filter { it.awaiting }.map { it.view.eventId } }
            for (id in pending) attempt("Receipt") { syncOne(id, boardRefreshed = boardRead != null) }
        } finally {
            data.update { it.copy(loading = false, error = problems.distinct().joinToString("\n").ifBlank { it.error }) }
        }
    }

    /** Absence permits fallback. A denied or invalid source is reported alongside any still-usable cached board. */
    private fun installUsb(path: Path, prepare: Boolean = false): Boolean {
        fun read(): ByteArray? = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val length = channel.size()
            if (prepare && length == 0L) null else Channels.newInputStream(channel).bounded(length)
        }
        val bytes = try { read() } catch (_: NoSuchFileException) {
            if (!prepare) return false
            // Create an app-owned target for a later in-place USB write. Never reopen an existing inode for writing.
            try { Files.createFile(path); return false } catch (_: FileAlreadyExistsException) { read() }
        } ?: return false
        install(bytes, "Phone file", remote = false)
        return true
    }

    private fun install(bytes: ByteArray, origin: String, remote: Boolean, bridgeFormats: Set<String>? = null,
                        confirmed: Boolean = false, fromDisk: Boolean = false) {
        val parsed = decode(bytes)
        synchronized(disk) {
            val old = data.value.snapshot
            if (old != null) {
                val timeOrder = Instant.parse(parsed.generatedAt).compareTo(Instant.parse(old.generatedAt))
                if (!remote && timeOrder <= 0) return
                require(timeOrder >= 0) { "Received an older snapshot. Kept the current version" }
            }
            val same = old != null && old.generatedAt == parsed.generatedAt && old.sourceSha256 == parsed.sourceSha256
            if (!fromDisk) write(cache, bytes)
            val sha = OurAgendaTransport.digest(bytes)
            val rows = installed(boardNotices, data.value.boardRows, sha, parsed)
            data.update { it.copy(snapshot = parsed, boardRows = rows, loadedAt = Instant.now(), origin = origin,
                checkedAt = if (confirmed) Instant.now() else it.checkedAt, unchanged = same, bridgeFormats = bridgeFormats) }
        }
    }

    /** A null result leaves the alert state alone. A successful empty set clears resolved waits. */
    internal suspend fun pollConfirmedWaits(): AgendaWaitSnapshot? = readConfirmedWaits()?.snapshot

    internal suspend fun readConfirmedWaits(): ConfirmedAgendaWaitRead? = withContext(Dispatchers.IO) {
        if (!reading.tryLock()) return@withContext null
        try {
            val decisions = loadDecisions(mutableListOf(), requireRemote = true) ?: return@withContext null
            val requests = synchronized(disk) { loadQueue().map { it.view } }
            val byQid = requests.filter { it.action == "decision" }.associateBy { it.anchor }
            val waiting = linkedSetOf<String>()
            val unconfirmed = linkedSetOf<String>()
            for (item in decisions.items) {
                when (item.confirmedWaitState(byQid[item.qid])) {
                    true -> waiting.add(item.qid)
                    null -> unconfirmed.add(item.qid)
                    false -> Unit
                }
            }
            ConfirmedAgendaWaitRead(decisions.sha256, AgendaWaitSnapshot(waiting, unconfirmed))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } finally {
            reading.unlock()
        }
    }

    /** Only the remote timestamp and digest survive process death. Never persist the questions. */
    private data class DecisionPosition(val at: Instant, val sha: String) {
        fun checkNext(next: DecisionPosition, changes: AgendaRowChanges?) {
            if (this == next) return
            require(next.at >= at) { "Received an older decisions list. Kept the current version" }
            require(next.at != at || (changes?.base == sha && changes.target == next.sha)) {
                "Cannot order decisions lists from the same second"
            }
        }
    }

    private fun confirmedPosition(): DecisionPosition? {
        val bytes = readStored(decisionOrder) ?: return null
        require(bytes.size <= 128) { "Invalid decisions list marker length" }
        val fields = bytes.decodeToString(throwOnInvalidSequence = true).split('\n')
        require(fields.size == 2 && fields[1].matches(Regex("[0-9a-f]{64}"))) { "Corrupt decisions list marker" }
        return DecisionPosition(Instant.parse(fields[0]), fields[1])
    }

    /** the list of chat questions. Its absence (no question published yet) is not a problem of the board. */
    private suspend fun loadDecisions(problems: MutableList<String>, requireRemote: Boolean = false): OurAgendaDecisions? {
        var incoming: AgendaRowChanges? = null
        val onChanges: (AgendaRowChanges) -> Unit = { changed ->
            incoming = changed
            attemptNotice(decisionNotices, problems) { prev, at -> prev.heard(changed, at) }
        }
        val read = try {
            bridge.decisionSnapshot(requireRemote, onChanges)
        } catch (e: IllegalArgumentException) {
            if (e.message == "snapshot_unavailable" && data.value.decisions == null && data.value.decisionRows.pending.isEmpty()) return null
            throw e
        }
        val sha = OurAgendaTransport.digest(read.bytes)
        val parsed = OurAgendaDecisions.parse(read.bytes.decodeToString(throwOnInvalidSequence = true), sha)
        val next = DecisionPosition(Instant.parse(parsed.generatedAt), sha)
        val confirmed = confirmedPosition()
        confirmed?.checkNext(next, incoming)
        if (read.remote) {
            // Under the reading mutex, commit and read back before changing the screen or any alert.
            if (confirmed != next) write(decisionOrder, "${next.at}\n$sha".encodeToByteArray())
        } else {
            // Cache can help the screen but cannot advance or overrule a confirmed remote position.
            data.value.decisions?.let { old ->
                DecisionPosition(Instant.parse(old.generatedAt), old.sha256).checkNext(next, incoming)
            }
        }
        val rows = installed(decisionNotices, data.value.decisionRows, sha)
        data.update { it.copy(decisions = parsed, decisionRows = rows) }
        return parsed
    }

    /** the user's answer to a chat's choice question: positions of the chosen options, one list per
     *  question. It waits on the phone for holdMs like every decision (“Withdraw”), then goes as mcc-decision-answer-1. */
    fun answer(item: DecisionItem, choices: List<List<Int>>) = scope.launch(Dispatchers.IO) {
        try {
            val id = synchronized(disk) {
                val queued = loadQueue()
                val list = data.value.decisions ?: error("No question list")
                val current = list.items.singleOrNull { it.qid == item.qid } ?: error("Question already removed from board")
                require(data.value.supports(DECISION)) { OurAgendaRequests.UNSUPPORTED }
                require(!current.withheld) { "Answer hidden questions in chat" }
                require(current.allowsPhoneAnswer(decisionClock())) { "Answer this question in the original chat" }
                require(current.questions == item.questions) { "The options changed. Choose again" }
                require(choices.size == current.questions.size) { "Answer all the questions" }
                current.questions.zip(choices).forEach { (q, chosen) ->
                    require(chosen.isNotEmpty() && chosen.distinct().size == chosen.size && chosen.all { it in q.options.indices }) { "Invalid response option" }
                    require(q.multiSelect || chosen.size == 1) { "Choose one option" }
                }
                require(queued.none { it.view.anchor == item.qid && it.awaiting }) { "Answer already sent" }
                val id = UUID.randomUUID().toString()
                val event = buildJsonObject {
                    put("format", DECISION); put("event_id", id); put("device", device())
                    put("by", "user"); put("at", Instant.now().toString()); put("qid", item.qid)
                    put("choices", buildJsonArray { choices.forEach { chosen -> addJsonArray { chosen.sorted().forEach { add(it) } } } })
                    put("seen_decisions_sha256", list.sha256)
                }
                saveQueue(queued + Entry(event, "local", null, System.currentTimeMillis() + holdMs, seenAt = list.generatedAt))
                id
            }
            if (holdMs > 0) delay(holdMs)
            syncOne(id)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            data.update { it.copy(error = e.message ?: "Could not answer question") }
        }
    }

    /** the user's answer to a request for his own hands: [done] says he did what was asked,
     *  otherwise that he will not. It waits holdMs on the phone like every decision and goes as mcc-hands-answer-1. */
    fun hands(hand: HandRequest, done: Boolean, note: String = "") = request(HANDS, null, { it.slot == "+hands:" + hand.hid }) { origin ->
        val list = data.value.decisions ?: error("No list from the computer")
        val current = list.hands.singleOrNull { it.hid == hand.hid } ?: error("Request already closed")
        require(!current.withheld) { "Respond to hidden requests in chat" }
        OurAgendaRequests.handsAnswer(origin, list.sha256, hand.hid, done, note) to list.generatedAt
    }

    fun move(item: OurAgendaItem, to: String) = enqueue(MOVE, item, to)
    fun classify(item: OurAgendaItem, to: String) = enqueue(CLASSIFY, item, to)
    fun dispatch() = enqueue(DISPATCH, null, "")
    /** the user's deadline (ISO time with its offset), or none to clear it; [rule] is the phone's rule
     *  “Due date” run before the question, kept with the request on the phone */
    fun setDeadline(item: OurAgendaItem, at: String?, rule: DeadlineRule.Verdict? = null) =
        enqueue(DEADLINE, item, at ?: "none", precheck = rule)
    fun close(item: OurAgendaItem) = enqueue(CLOSE, item, "done")

    fun close(target: AgendaCloseTarget): Job = when (target) {
        is AgendaCloseTarget.Signed -> closeSigned(target)
        is AgendaCloseTarget.Legacy -> request(CLOSE, null, { it.slot == target.anchor }) { origin ->
            val state = data.value
            val board = state.snapshot ?: error("No Agenda snapshot")
            require(state.closeTarget(target.anchor) == target) { "Card or completion method changed" }
            val event = OurAgendaRequests.check(buildJsonObject {
                put("format", CLOSE); put("event_id", origin.eventId); put("by", "user")
                put("at", origin.at); put("device", origin.device); put("seen_source_commit", target.sourceCommit)
                put("anchor", target.anchor); put("seen_item_sha256", target.itemSha256)
                put("from", "open"); put("to", "done")
            })
            event to board.generatedAt
        }
    }

    private fun closeSigned(target: AgendaCloseTarget.Signed) =
        request(SignedPlannedClose.FORMAT, null, { it.slot == target.anchor }, target.planRevision) { origin ->
            val state = data.value
            val board = state.snapshot ?: error("No Agenda snapshot")
            require(state.closeTarget(target.anchor) == target) { "Card or confirmed acceptance changed" }
            val authority = checkNotNull(closeAuthority) { "Completion key unavailable" }
            val body = OurAgendaRequests.plannedClose(origin, target.sourceCommit, target.anchor,
                target.itemSha256, target.closeBinding)
            val event = authority.sign(body, target.scope)
            val entry = Entry(event, "local", null, closePlanRevision = target.planRevision)
            check(entry.request == body && entry.matchesClose(target)) { "Signed a different completion request" }
            event to board.generatedAt
        }
    fun create(title: String, quadrant: String) = enqueue(CREATE, null, quadrant, title)

    /** a pause until [until] (an ISO time with its offset, later than now); null takes the pause
     *  off. While the end of the pause is ahead the item stands neither in a quadrant nor in “Unsorted”. */
    fun pause(item: OurAgendaItem, until: String?) = request(PAUSE, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        OurAgendaRequests.pause(origin, board.revision, item.anchor.orEmpty(), item.sha256, item.pausedUntil, until) to board.generatedAt
    }

    /** the task is deleted (the computer moves its line to the archive). Like every decision it
     *  waits holdMs on the phone, and cancel(eventId) withdraws it before it is sent. */
    fun delete(item: OurAgendaItem) = request(DELETE, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        OurAgendaRequests.delete(origin, board.revision, item.anchor.orEmpty(), item.sha256) to board.generatedAt
    }

    /** Submit all edited task fields together, including the due date. Keep the form bound to the task. */
    fun edit(item: OurAgendaItem, set: AgendaEdit) = request(EDIT, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        OurAgendaRequests.edit(origin, board.revision, item.anchor.orEmpty(), item.sha256, set) to board.generatedAt
    }

    /** the user's answer to a broken seal. [action]: "resume" (go on with the new conditions, the
     *  seal is set anew), "revert" (the conditions go back to the sealed ones), "stop" (the task is taken off the executor). */
    fun seal(item: OurAgendaItem, action: String) = request(SEAL, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        val seal = item.seal ?: error("Task has no seal")
        require(action == "stop" || seal.changed) { "The seal is intact. Nothing to resume or return" }
        OurAgendaRequests.seal(origin, board.revision, item.anchor.orEmpty(), item.sha256, action) to board.generatedAt
    }

    /** a dispatch of the marked items of the automation only ([anchors], from 1 to 50) */
    fun dispatch(anchors: List<String>) = request(DISPATCH_MARKED, null, { it.format == DISPATCH || it.format == DISPATCH_MARKED }) { origin ->
        val board = lastBoard()
        val count = board.automation.markerCount ?: error("Marker count unavailable")
        val auto = board.items.filter { it.kind == "auto" && it.movable }.mapNotNull { it.anchor }
        require(anchors.all { it in auto }) { "Selected task missing from board automation list" }
        OurAgendaRequests.dispatch(origin, board.revision, count, anchors) to board.generatedAt
    }

    /** the set of the automation goes to the computer whole; the board brings back what the
     *  computer holds (automation.settings) and which keys the dispatch really obeys (automation.enforced) */
    fun saveAutomation(settings: AutomationSettings) = request(SETTINGS, null, { it.format == SETTINGS }) { origin ->
        val board = lastBoard()
        OurAgendaRequests.settings(origin, board.revision, settings) to board.generatedAt
    }

    /** The computer replaces the entire set of auto-answer rules with this request. [enabled] turns the
     *  auto-answer on or off. The list of questions brings back what the computer holds (decisions.auto). */
    fun saveRules(enabled: Boolean, rules: List<AutoAnswerRule>) = request(RULES, null, { it.format == RULES }) { origin ->
        val list = data.value.decisions ?: error("No question list")
        OurAgendaRequests.rules(origin, list.sha256, enabled, rules) to list.generatedAt
    }

    // ---- the plan of a task, its steps and the thread with the executor ----------------------
    // Every one of them is a request to the Agenda like the others: it waits holdMs on the phone and can be withdrawn,
    // OurAgendaRequests checks it by the bridge's own rules, and the computer writes it into the plan. A request that
    // changes the plan names the revision of the plan the board showed; a message holds no place of the task.

    /** “Break into steps”: the chat that leads the task is asked for a plan; [hint] may be empty */
    fun planPropose(item: OurAgendaItem, hint: String = "") = request(PLAN_PROPOSE, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        OurAgendaRequests.planPropose(origin, board.revision, item.anchor.orEmpty(), item.sha256, hint) to board.generatedAt
    }

    /** the user's word on a plan that was proposed */
    fun planAccept(item: OurAgendaItem, accept: Boolean) = request(PLAN_ACCEPT, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        val plan = item.plan ?: error("Task has no plan")
        require(plan.proposed) { "Plan already accepted" }
        OurAgendaRequests.planAccept(origin, board.revision, item.anchor.orEmpty(), plan.revision, accept) to board.generatedAt
    }

    /** a new step under [parent] (null: the top level of the plan); [place]: one of OurAgendaRequests.STEP_PLACES.
     *  A task without a plan gets one with its first step: the request names the revision 0. */
    fun stepCreate(item: OurAgendaItem, parent: String?, place: String, title: String, passport: StepPassport,
                   ref: String? = null, executor: String? = null, deadline: String? = null) =
        request(STEP_CREATE, item, { it.slot == item.anchor }) { origin ->
            val board = lastBoard()
            OurAgendaRequests.stepCreate(origin, board.revision, item.anchor.orEmpty(), item.plan?.revision ?: 0, parent, place, ref,
                title, passport, executor, deadline) to board.generatedAt
        }

    /** a correction of a step's conditions: only the changed ones, against the fingerprint the board showed */
    fun stepEdit(item: OurAgendaItem, step: AgendaStep, set: StepEdit) = request(STEP_EDIT, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        require(!set.isEmpty) { "No changes" }
        OurAgendaRequests.stepEdit(origin, board.revision, item.anchor.orEmpty(), step.id,
            step.passportSha256 ?: error("No conditions fingerprint for this step"), set) to board.generatedAt
    }

    /** a step is taken back; [mode]: one of OurAgendaRequests.CANCEL_MODES */
    fun stepCancel(item: OurAgendaItem, step: AgendaStep, mode: String) = request(STEP_CANCEL, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        val plan = item.plan ?: error("Task has no plan")
        OurAgendaRequests.stepCancel(origin, board.revision, item.anchor.orEmpty(), step.id, plan.revision, mode) to board.generatedAt
    }

    /** the steps right under [parent] (null: the top level) in their new order */
    fun planOrder(item: OurAgendaItem, parent: String?, order: List<String>) = request(PLAN_ORDER, item, { it.slot == item.anchor }) { origin ->
        val board = lastBoard()
        val plan = item.plan ?: error("Task has no plan")
        require(order.toSet() == plan.children(parent).map { it.id }.toSet()) { "The order lists steps that differ from the plan" }
        OurAgendaRequests.planOrder(origin, board.revision, item.anchor.orEmpty(), plan.revision, parent, order) to board.generatedAt
    }

    /** the acceptance of a step that was handed in: accepted, or back for rework with [note] */
    fun stepVerdict(item: OurAgendaItem, step: AgendaStep, accept: Boolean, note: String): Job {
        val format = if (data.value.canReviewSignedVerdict(step)) SignedStepVerdict.FORMAT else STEP_VERDICT_V2
        return request(format, item, { it.slot == item.anchor }) { origin ->
            val board = lastBoard()
            require(!step.withheld && step.status == AgendaStep.SUBMITTED) { "This step cannot be accepted now" }
            val displayed = step.submission ?: error("Submission number missing")
            val current = board.items.singleOrNull { it.anchor == item.anchor }?.plan?.step(step.id)
            require(current != null && current.submission == displayed && data.value.canReviewStepV2(current)) { "Submission changed" }
            val body = OurAgendaRequests.stepVerdictV2(origin, board.revision, item.anchor.orEmpty(), step.id, displayed, accept, note)
            val wire = if (format == SignedStepVerdict.FORMAT) {
                val enrolled = data.value.verdictEnrollment ?: error("Reviewer key not registered")
                require(data.value.canReviewSignedVerdict(current)) { "Submission permissions changed" }
                requireNotNull(verdictEnrollment).sign(body, enrolled)
            } else body
            wire to board.generatedAt
        }
    }

    /** The two fixed actions latch the displayed target, enrolled phone key and PC audience. */
    fun sendOperatorMessage(target: SignedAgendaMessage.Target, expected: AgendaMessageScope, intent: String) =
        request(SignedAgendaMessage.FORMAT, null, { entry ->
            entry.signedMessage != null && entry.view.anchor == target.anchor && entry.view.step == target.step.takeUnless { it == "none" } &&
                entry.view.intent == intent
        }) { origin ->
            val board = lastBoard()
            require(data.value.messageEnrollment == expected &&
                board.operatorMessageTarget(target.anchor, expected.audience, expected.keyId) == target) {
                "Message address or permissions changed"
            }
            val body = SignedAgendaMessage.request(origin.eventId, origin.at, origin.device, target, intent)
            requireNotNull(messageEnrollment).sign(body, expected) to board.generatedAt
        }

    /** a message to the executor of a task; [step]: the step it is about (null: the task); [intent]: one of
     *  AgendaMessage.INTENTS. It waits for nothing and holds nothing: two messages may be on their way at once. */
    fun message(item: OurAgendaItem, step: String?, intent: String, text: String) = request(MESSAGE, item, { false }) { origin ->
        val board = lastBoard()
        OurAgendaRequests.message(origin, board.revision, item.anchor.orEmpty(), step, intent, text) to board.generatedAt
    }

    private fun lastBoard(): OurAgendaSnapshot = data.value.snapshot ?: error("No Agenda snapshot")

    /** the card the user decided on is the card of the last board: the same line in the same place under a name of its own */
    private fun requireCurrent(board: OurAgendaSnapshot, item: OurAgendaItem): OurAgendaItem {
        val current = board.items.singleOrNull { it.anchor == item.anchor }
        require(item.movable && current?.movable == true && current.sha256 == item.sha256 &&
            current.quadrant == item.quadrant && current.kind == item.kind && current.clarify == item.clarify) { "The card changed or has no unique name" }
        return requireNotNull(current)
    }

    /** the requests of the protocol's addition go one way. The computer must apply the
     *  format (else the refusal is OurAgendaRequests.UNSUPPORTED and nothing is queued); [build] makes the request with
     *  OurAgendaRequests, which checks it by the bridge's own rules and refuses in words, and names the time of the board
     *  or the list it was made on; then the request waits holdMs on the phone like every decision and is sent. [busy]:
     *  a waiting request that takes the same place. */
    private fun request(format: String, item: OurAgendaItem?, busy: (Entry) -> Boolean, closePlanRevision: Int? = null,
                        build: (OurAgendaRequests.Origin) -> Pair<JsonObject, String>) = scope.launch(Dispatchers.IO) {
        try {
            val id = synchronized(disk) {
                val queued = loadQueue()
                require(data.value.supports(format)) { OurAgendaRequests.UNSUPPORTED }
                if (item != null) requireCurrent(lastBoard(), item)
                require(queued.none { it.awaiting && busy(it) }) { "Previous decision still awaiting a response" }
                val id = UUID.randomUUID().toString()
                val (event, seenAt) = build(OurAgendaRequests.Origin(id, device(), Instant.now().toString()))
                saveQueue(queued + Entry(event, "local", null, System.currentTimeMillis() + holdMs,
                    seenAt = seenAt, closePlanRevision = closePlanRevision))
                id
            }
            if (holdMs > 0) delay(holdMs)
            syncOne(id)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            data.update { it.copy(error = e.message ?: "Agenda request failed") }
        }
    }

    /** a decision still held on the phone is withdrawn; nothing reached the Agenda, so the item
     *  stays exactly as it was. A decision already sent is not withdrawn here: the Agenda's answer decides it. */
    fun cancel(eventId: String) = scope.launch(Dispatchers.IO) {
        sending.withLock {
            val gone = synchronized(disk) {
                val queued = loadQueue()
                val held = queued.firstOrNull { it.view.eventId == eventId && it.status == "local" }
                if (held != null) saveQueue(queued.filter { it !== held })
                held != null
            }
            if (!gone) data.update { it.copy(error = "Decision already sent to Agenda. Cannot cancel") }
        }
    }

    /** the user has read an answer (not applied, or applied with a warning) and hides its line */
    fun dismiss(eventId: String) = scope.launch(Dispatchers.IO) {
        synchronized(disk) {
            val queued = loadQueue()
            if (queued.any { it.view.eventId == eventId && !it.awaiting })
                saveQueue(queued.map { if (it.view.eventId == eventId) it.copy(dismissed = true) else it })
        }
    }

    private fun enqueue(format: String, item: OurAgendaItem?, to: String, title: String? = null,
                        precheck: DeadlineRule.Verdict? = null) = scope.launch(Dispatchers.IO) {
        try {
            val id = synchronized(disk) {
                val queued = loadQueue()
                val snap = data.value.snapshot ?: error("No Agenda snapshot")
                // Default to the six legacy actions if the computer does not advertise any formats.
                require(data.value.supports(format)) { OurAgendaRequests.UNSUPPORTED }
                val anchor = item?.anchor
                val current = item?.let { requireCurrent(snap, it) }
                if (format == CLOSE) {
                    require(item?.canLegacyClose == true && current?.canLegacyClose == true && !data.value.boardReadFailed) {
                        "Legacy completion is only available for cards without a plan"
                    }
                }
                val duplicate = if (format == CREATE) null else queued.firstOrNull { it.slot == anchor.orEmpty() && it.awaiting }
                require(duplicate == null) { "Previous decision still awaiting a response" }
                val id = UUID.randomUUID().toString()
                val event = buildJsonObject {
                    put("format", format); put("event_id", id); put("device", device())
                    put("by", "user"); put("at", Instant.now().toString()); put("seen_source_commit", snap.revision)
                    when (format) {
                        MOVE, CLASSIFY -> {
                            val row = requireNotNull(item)
                            put("anchor", requireNotNull(anchor)); put("seen_item_sha256", row.sha256); put("to", to)
                            if (format == MOVE) {
                                require(row.kind == "user" && !row.clarify && to in lanes && to != (row.quadrant ?: "none")) { "This move is unavailable" }
                                put("from", row.quadrant ?: "none")
                            } else {
                                require(row.clarify && row.kind in kinds && to in kinds) { "This task type cannot be refined" }
                                put("from", row.kind)
                            }
                        }
                        DISPATCH -> {
                            val count = snap.automation.markerCount ?: error("Marker count unavailable")
                            require(count > 0 || (snap.automation.autoOpen ?: 0) > 0) { "No tasks to assign" }
                            put("scope", "auto"); put("seen_count", count)
                        }
                        DEADLINE -> {
                            val row = requireNotNull(item)
                            require(to == "none" || runCatching { java.time.OffsetDateTime.parse(to) }.isSuccess) { "Deadline not recognized" }
                            require(to != (row.deadlineAt ?: "none")) { "Deadline unchanged" }
                            put("anchor", requireNotNull(anchor)); put("seen_item_sha256", row.sha256)
                            put("from", row.deadlineAt ?: "none"); put("to", to)
                        }
                        CLOSE -> {
                            val row = requireNotNull(item)
                            put("anchor", requireNotNull(anchor)); put("seen_item_sha256", row.sha256)
                            put("from", "open"); put("to", "done")
                        }
                        CREATE -> {
                            val head = requireNotNull(title).trim()
                            // every sign that ends a row for a reader of the Agenda's file, not CR and LF only
                            require(head.isNotEmpty() && head.length <= 300 && head.none { OurAgendaRequests.breaksRow(it) } &&
                                "<!--" !in head && "-->" !in head) { "Title must fit on one line of up to 300 characters" }
                            require(to in setOf("none", "Q1", "Q2", "Q3", "Q4")) { "Quadrant must be Q1 to Q4" }
                            put("title", head); put("quadrant", to)
                        }
                        else -> error("Unknown Agenda decision type")
                    }
                }
                saveQueue(queued + Entry(event, "local", null, System.currentTimeMillis() + holdMs,
                    precheckFits = precheck?.fits, precheck = precheck?.words, seenAt = snap.generatedAt))
                id
            }
            // the decision waits on the phone for holdMs; “Withdraw” withdraws it without a trace
            if (holdMs > 0) delay(holdMs)
            syncOne(id)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            data.update { it.copy(error = e.message ?: "Agenda decision failed") }
        }
    }

    private suspend fun syncOne(id: String, boardRefreshed: Boolean = false) = sending.withLock {
        // a withdrawn decision is gone (nothing to send); a held one waits for the end of its window
        var entry = synchronized(disk) { loadQueue().firstOrNull { it.view.eventId == id } } ?: return@withLock
        if (!entry.awaiting || entry.held(System.currentTimeMillis())) return@withLock
        try {
            if (entry.format == DECISION && entry.status == "local") {
                val decisions = data.value.decisions ?: error("No list of questions for the pre-send check")
                val current = decisions.items.singleOrNull { it.qid == entry.view.anchor }
                if (current == null || !current.allowsPhoneAnswer(decisionClock())) {
                    val reason = if (current == null) "Question removed from board" else "Answer this question in the original chat"
                    updateEntry(entry.copy(status = "conflict", reason = reason))
                    return@withLock
                }
            }
            var send = entry.status == "local" ||
                (entry.status == "queued" && entry.signedMessage == null && entry.closeHashes == null)
            val state = data.value
            val closeReadOnly = if (entry.format == CLOSE) {
                val row = state.snapshot?.items?.singleOrNull { it.anchor == entry.view.anchor }
                state.boardReadFailed || !state.supports(CLOSE) || row?.canLegacyClose != true ||
                    entry.event["seen_item_sha256"] != JsonPrimitive(row.sha256)
            } else false
            if (closeReadOnly) {
                if (entry.status == "local" &&
                    ((state.loading && !boardRefreshed) || state.boardReadFailed || state.snapshot == null))
                    return@withLock
                // A local entry may have reached the bridge before its submit reply was lost.
                send = false
            }
            if (send && entry.signedMessage != null) {
                synchronized(disk) {
                    val current = loadQueue().singleOrNull { it.view.eventId == id }
                    if (current != entry) return@withLock
                    val state = data.value
                    if (state.boardReadFailed || state.bridgeFormats == null) return@withLock
                    if (!state.supports(entry.format) || !entry.messageStillMatches(state.snapshot, messageEnrollment?.confirmed())) {
                        updateEntry(entry.copy(status = "conflict", reason = "Address or permissions changed before sending"))
                        return@withLock
                    }
                    // A crash after this write leaves an unconfirmed attempt. Only its exact receipt may settle it.
                    entry = entry.copy(status = "queued", reason = "Delivery not yet confirmed")
                    updateEntry(entry)
                }
            }
            if (send && entry.closeHashes != null) {
                synchronized(disk) {
                    val current = loadQueue().singleOrNull { it.view.eventId == id }
                    if (current != entry) return@withLock
                    val state = data.value
                    if (state.boardReadFailed || state.snapshot == null || state.bridgeFormats == null) return@withLock
                    val target = state.closeTarget(entry.view.anchor) as? AgendaCloseTarget.Signed
                    if (target == null || !entry.matchesClose(target) || closeAuthority?.confirmed() != target.scope) {
                        updateEntry(entry.copy(status = "conflict", reason = "Card or permissions changed before sending"))
                        return@withLock
                    }
                    // Record the attempt first. Receipt polling retains the original UUID even after a new plan or key.
                    entry = entry.copy(status = "queued", reason = "Delivery not yet confirmed")
                    updateEntry(entry)
                }
            }
            if (send && (entry.format == STEP_VERDICT_V2 || entry.signedVerdict)) {
                val state = data.value
                val view = entry.view
                val current = state.snapshot?.items?.singleOrNull { it.anchor == view.anchor && it.movable }
                    ?.plan?.steps?.singleOrNull { it.id == view.step }
                send = state.supports(entry.format) && current != null && current.submission == view.submission &&
                    if (entry.signedVerdict) {
                        val enrolled = verdictEnrollment?.confirmed()
                        enrolled != null && entry.matchesEnrollment(enrolled) && state.canReviewSignedVerdict(current)
                    } else state.canReviewStepV2(current)
                if (!send && entry.status == "local") {
                    if (state.supports(entry.format)) {
                        val reason = if (entry.signedVerdict) "Submission or permissions changed before sending"
                            else "Submission changed before sending"
                        updateEntry(entry.copy(status = "conflict", reason = reason))
                    }
                    return@withLock
                }
            }
            if (send) {
                if ((entry.format == STEP_VERDICT_V2 || entry.signedVerdict) && entry.status == "local") {
                    // If submit loses its reply, the bridge might already have delivered the original bytes.
                    // Preserve the attempt so a refresh can read its receipt without authorizing a resend.
                    entry = entry.copy(status = "queued")
                    updateEntry(entry)
                }
                val response = try {
                    bridge.submit(entry.event)
                } catch (e: OurAgendaTransport.MessageNotStarted) {
                    // The platform refused to start Termux. The next refresh can retry these exact local bytes.
                    entry = entry.copy(status = "local", reason = e.message)
                    throw e
                }
                // the moments are kept beside the request: the first time the bridge took it and the first
                // time it confirmed the request in the repository
                val now = System.currentTimeMillis()
                entry = entry.copy(status = response.status, reason = response.reason, sentAt = entry.sentAt ?: now,
                    deliveredAt = entry.deliveredAt ?: now.takeIf { response.status == "delivered" })
                updateEntry(entry)
            }
            val hashes = entry.messageHashes
            val receipt = if (hashes != null) {
                bridge.receiptSignedMessage(id, hashes.first, hashes.second)
            } else if (entry.closeHashes != null) {
                val (outer, inner) = checkNotNull(entry.closeHashes)
                bridge.receiptSignedClose(id, outer, inner)
            } else if (entry.signedVerdict) {
                bridge.receiptSignedVerdict(id, OurAgendaTransport.digest(OurAgendaRequests.bytes(entry.event)),
                    OurAgendaTransport.digest(OurAgendaRequests.bytes(entry.request)))
            } else if (closeReadOnly) {
                bridge.receiptLegacyCloseReadOnly(id)
            } else bridge.receipt(id, readOnlyV2 = entry.format == STEP_VERDICT_V2)
            val now = System.currentTimeMillis()
            if (closeReadOnly && entry.status == "local" && receipt.delivery == "not_stored") {
                updateEntry(entry.copy(status = "conflict", reason = "Card or completion method changed"))
                return@withLock
            }
            if (receipt.status != "pending") updateEntry(entry.copy(status = receipt.status, reason = receipt.reason,
                deliveredAt = entry.deliveredAt ?: now, receiptAt = entry.receiptAt?.takeIf { receipt.status == entry.status } ?: now,
                receivedAt = receipt.receivedAt ?: entry.receivedAt, appliedAt = receipt.appliedAt ?: entry.appliedAt))
            else if (receipt.delivery == "delivered" || entry.reason != null) {
                val delivery = if (receipt.delivery == "delivered") "delivered" else entry.status
                if (entry.status != "accepted") updateEntry(entry.copy(status = delivery, reason = null,
                    deliveredAt = entry.deliveredAt ?: now.takeIf { delivery == "delivered" }))
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            updateEntry(entry.copy(reason = e.message ?: "No receipt"))
            throw e
        }
    }

    private fun updateEntry(entry: Entry) = synchronized(disk) {
        saveQueue(loadQueue().map { if (it.view.eventId == entry.view.eventId) entry else it })
    }

    private fun loadQueue(): List<Entry> {
        entries?.let { return it }
        val raw = readStored(queue)
        val restored = raw?.let { Json.parseToJsonElement(it.decodeToString(throwOnInvalidSequence = true)).jsonArray.map { row ->
            val r = row.jsonObject
            val status = r.getValue("status").jsonPrimitive.content
            require(status in allStates) { "Corrupt decision queue" }
            Entry(r.getValue("event").jsonObject, status, r["reason"]?.jsonPrimitive?.contentOrNull,
                r["hold_until"]?.jsonPrimitive?.longOrNull, r["dismissed"]?.jsonPrimitive?.booleanOrNull ?: false,
                r["precheck_fits"]?.jsonPrimitive?.booleanOrNull, r["precheck"]?.jsonPrimitive?.contentOrNull,
                r["seen_at"]?.jsonPrimitive?.contentOrNull, r["sent_at"]?.jsonPrimitive?.longOrNull,
                r["delivered_at"]?.jsonPrimitive?.longOrNull, r["receipt_at"]?.jsonPrimitive?.longOrNull,
                r["received_at"]?.jsonPrimitive?.contentOrNull, r["applied_at"]?.jsonPrimitive?.contentOrNull,
                r["close_plan_revision"]?.jsonPrimitive?.intOrNull).also { entry ->
                entry.messageHashes?.let { (outer, inner) ->
                    require(r["event_sha256"] == JsonPrimitive(outer) && r["request_sha256"] == JsonPrimitive(inner)) {
                        "Queued signed message bytes changed"
                    }
                }
                entry.closeHashes?.let { (outer, inner) ->
                    val hasPins = "event_sha256" in r || "request_sha256" in r
                    if (hasPins || entry.closePlanRevision != null) {
                        require(r["event_sha256"] == JsonPrimitive(outer) && r["request_sha256"] == JsonPrimitive(inner)) {
                            "Queued signed completion bytes changed"
                        }
                    }
                }
            }
        } }.orEmpty()
        val views = restored.map { it.view }
        require(views.map { it.eventId }.distinct().size == views.size) { "Duplicate queue number" }
        entries = restored
        data.update { it.copy(requests = views) }
        return restored
    }

    private fun saveQueue(next: List<Entry>) {
        val keep = next.filter { it.awaiting }.toSet() + next.filter { !it.awaiting }.takeLast(100)
        val ordered = next.filter { it in keep }
        val json = buildJsonArray { for (entry in ordered) addJsonObject {
            put("event", entry.event); put("status", entry.status); entry.reason?.let { put("reason", it) }
            (entry.messageHashes ?: entry.closeHashes)?.let { (outer, inner) ->
                put("event_sha256", outer); put("request_sha256", inner)
            }
            entry.closePlanRevision?.let { put("close_plan_revision", it) }
            entry.holdUntil?.let { put("hold_until", it) }; if (entry.dismissed) put("dismissed", true)
            entry.precheckFits?.let { put("precheck_fits", it) }; entry.precheck?.let { put("precheck", it) }
            entry.seenAt?.let { put("seen_at", it) }; entry.sentAt?.let { put("sent_at", it) }
            entry.deliveredAt?.let { put("delivered_at", it) }; entry.receiptAt?.let { put("receipt_at", it) }
            entry.receivedAt?.let { put("received_at", it) }; entry.appliedAt?.let { put("applied_at", it) }
        } }
        write(queue, json.toString().toByteArray(Charsets.UTF_8))
        entries = ordered
        data.update { it.copy(requests = ordered.map { entry -> entry.view }) }
    }

    internal fun operatorMessageDeviceId(): String = synchronized(disk) { device() }

    private fun device(): String = AgendaInstallationId.existingOrCreate(ctx)

    private fun decode(bytes: ByteArray) = OurAgendaSnapshot.parse(bytes.decodeToString(throwOnInvalidSequence = true))
    private fun readStored(file: AtomicFile): ByteArray? =
        try { file.openRead().use { it.bounded(it.channel.size()) } } catch (e: FileNotFoundException) {
            try {
                Files.readAttributes(file.baseFile.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                throw e
            } catch (_: NoSuchFileException) { null }
        }
    private fun InputStream.bounded(n: Long): ByteArray {
        require(n in 1..OurAgendaSnapshot.LIMIT.toLong()) { "Invalid Agenda file size" }
        val bytes = ByteArray(n.toInt())
        java.io.DataInputStream(this).readFully(bytes)
        require(read() == -1) { "File changed while being read" }
        return bytes
    }
    private fun write(file: AtomicFile, bytes: ByteArray) {
        require(bytes.size in 1..OurAgendaSnapshot.LIMIT) { "Data exceeds storage limit" }
        check(dir.isDirectory || dir.mkdirs()) { "Agenda storage unavailable" }
        val out = file.startWrite()
        try { out.write(bytes); file.finishWrite(out) } catch (e: Throwable) { file.failWrite(out); throw e }
        check(readStored(file)?.contentEquals(bytes) == true) { "Agenda file failed write verification" }
    }
    companion object {
        /** how long a decision waits on the phone before it is sent */
        const val HOLD_MS = 10_000L
        // the formats have one home, OurAgendaRequests; the names here are the short ones of this file
        private const val MOVE = OurAgendaRequests.MOVE
        private const val CLASSIFY = OurAgendaRequests.KIND
        private const val DISPATCH = OurAgendaRequests.DISPATCH
        private const val DEADLINE = OurAgendaRequests.DEADLINE
        private const val CLOSE = OurAgendaRequests.CLOSE
        private const val CREATE = OurAgendaRequests.CREATE
        private const val DECISION = OurAgendaRequests.DECISION
        private const val PAUSE = OurAgendaRequests.PAUSE
        private const val DELETE = OurAgendaRequests.DELETE
        private const val EDIT = OurAgendaRequests.EDIT
        private const val SEAL = OurAgendaRequests.SEAL
        private const val DISPATCH_MARKED = OurAgendaRequests.DISPATCH_MARKED
        private const val SETTINGS = OurAgendaRequests.SETTINGS
        private const val RULES = OurAgendaRequests.RULES
        private const val HANDS = OurAgendaRequests.HANDS
        private const val MESSAGE = OurAgendaRequests.MESSAGE
        private const val STEP_CREATE = OurAgendaRequests.STEP_CREATE
        private const val STEP_EDIT = OurAgendaRequests.STEP_EDIT
        private const val STEP_CANCEL = OurAgendaRequests.STEP_CANCEL
        private const val STEP_VERDICT = OurAgendaRequests.STEP_VERDICT
        private const val STEP_VERDICT_V2 = OurAgendaRequests.STEP_VERDICT_V2
        private const val PLAN_ORDER = OurAgendaRequests.PLAN_ORDER
        private const val PLAN_PROPOSE = OurAgendaRequests.PLAN_PROPOSE
        private const val PLAN_ACCEPT = OurAgendaRequests.PLAN_ACCEPT
        private val lanes = setOf("Q1","Q2","Q3","Q4","none")
        private val kinds = setOf("user","auto")
        private val unsettled = setOf("local","queued","delivered")
        private val active = unsettled + "accepted"
        private val allStates = active + setOf("applied","rejected","conflict")
    }
}

/** an ISO time with its offset as a moment; null when it is not one */
private fun instant(iso: String): Instant? = runCatching { java.time.OffsetDateTime.parse(iso).toInstant() }.getOrNull()
