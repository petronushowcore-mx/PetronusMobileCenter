package mcc.core.agenda

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.*

data class OurAgendaItem(
    val anchor: String?, val title: String, val kind: String, val clarify: Boolean, val executor: String?,
    val waits: String?, val quadrant: String?, val sha256: String, val changedAt: String?, val date: String?,
    val anchorAmbiguous: Boolean, val suggestedQuadrant: String?, val product: String?, val chat: String?,
    val waitsForMe: Boolean?, val issue: String?, val line: Int, val withheld: Boolean = false,
    val products: List<String> = emptyList(),
    // The board provides the deadline and the service’s assessment of whether the task can meet it.
    val deadlineAt: String? = null, val deadlineBy: String? = null, val deadlineMayChange: Boolean = false,
    val feasibility: String? = null, val feasibilityVerdict: String? = null, val estimateTo: String? = null,
    // Effort bounds in minutes. The local deadline check uses the lower bound. A null value means no estimate.
    val effortMinutes: List<Int>? = null,
    // 0.8.24: the details of the task, the pause (a time with its zone), the seal of the conditions an
    // executor took the task under and the last records of the work on it, old first. A board of 0.8.23 carries none
    val details: String? = null, val pausedUntil: String? = null, val seal: AgendaSeal? = null,
    val journal: List<AgendaJournalEntry> = emptyList(),
    // Current claim state. A null value means the board did not report it. Only active claims count as work in progress.
    val claimActive: Boolean? = null,
    // 0.8.25: the pulse of the work, the plan with its steps and the thread with the executor, as they
    // were read ([AgendaParts]: a part that was refused is absent and its refusal code stands in parts.errors), and
    // whether the computer cut these parts to keep the board small
    val parts: AgendaParts = AgendaParts(), val trimmed: Boolean = false,
    val management: AgendaManagement = AgendaManagement(),
    val createdAt: String? = null, val claimedAt: String? = null,
    val messageBindings: Map<String, String> = emptyMap(),
    val finalization: AgendaFinalization? = null,
    val closeBinding: String? = null,
    val closeKeyIds: List<String> = emptyList(),
    val closeProjectionUnavailable: Boolean = false,
) {
    val deadlineInstant: Instant? get() = deadlineAt?.let(OurAgendaRequests::moment)?.toInstant()
    fun overdueAt(now: Instant): Boolean = deadlineInstant?.let { !it.isAfter(now) } == true
    val pulse: AgendaPulse? get() = parts.pulse
    val plan: AgendaPlan? get() = parts.plan
    val thread: List<AgendaMessage> get() = parts.thread.orEmpty()
    val movable: Boolean get() = !withheld && anchor != null && !anchorAmbiguous && issue == null

    /** Missing and unreadable plans differ. Only a fully readable item without a plan uses legacy CLOSE. */
    val canLegacyClose: Boolean get() = movable && !trimmed && !closeProjectionUnavailable &&
        plan == null && parts.error(AgendaParts.PLAN) == null && finalization == null && closeBinding == null

    /** A current finalization report or a fully visible plan whose work is reported finished. */
    val showsFinalization: Boolean get() {
        val current = plan ?: return false
        if (withheld || anchor == null || anchorAmbiguous || current.state != AgendaPlan.ACTIVE ||
            parts.error(AgendaParts.PLAN) != null) return false
        if ((finalization as? AgendaFinalization.Report)?.planRevision == current.revision) return true
        if (trimmed || current.steps.any { it.withheld }) return false
        val work = current.steps.filter { it.status != AgendaStep.CANCELLED }
        return work.isNotEmpty() && work.all { it.status == AgendaStep.DONE_CLAIMED || it.status == AgendaStep.CONFIRMED }
    }

    /** Lower bound of the effort estimate, when available. */
    val effortMin: Int? get() = effortMinutes?.firstOrNull()

    /**
     * The phone clock determines when a pause expires and the item returns to Unsorted, even without an updated
     * board.
     */
    fun pausedAt(now: Instant): Boolean = pausedUntil?.let { OurAgendaRequests.moment(it) }?.toInstant()?.isAfter(now) ?: false

    /**
     * Show the deadline and its source. Add the estimate if completion may be late. Return null without a
     * deadline.
     */
    fun deadlineLine(zone: ZoneId = ZoneId.systemDefault()): String? {
        val at = deadlineAt?.let { shortTime(it, zone) } ?: return null
        val estimate = estimateTo?.takeIf { feasibilityVerdict in setOf("infeasible", "at_risk", "overdue") }
            ?.let { "around ${shortTime(it, zone)}, subject to change" }
        return listOfNotNull("Deadline · $at", if (deadlineBy == "model") "model estimate" else "set by user",
            "subject to change".takeIf { deadlineMayChange }, feasibility, estimate).joinToString(" · ")
    }
}

private val shortFormat = DateTimeFormatter.ofPattern("dd.MM HH:mm")

internal fun shortTime(iso: String, zone: ZoneId): String =
    runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(zone).format(shortFormat) }.getOrDefault(iso)

/** [lower, upper] minutes, both whole and not negative; anything else (null, one number, text) is no estimate */
internal fun effortRange(e: JsonElement?): List<Int>? = (e as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull }
    ?.takeIf { p -> p.size == 2 && p.all { it != null && it >= 0 } }?.map { it!! }

/** 0.8.24: the seal of a task's conditions. The computer sets it when an executor takes the task and keeps
 *  comparing: [state] [CHANGED] means the conditions were changed during the work, [was] and [now] hold the values of
 *  the changed condition fields (null: the field was or is empty). [covered]: the events this seal already accounts
 *  for (a late letter about one of them does not break it); [frontier]: the commit of the Agenda's file the seal was
 *  set on. */
data class AgendaSeal(val fingerprint: String, val sealedAt: String, val by: String, val state: String,
                      val was: Map<String, String?> = emptyMap(), val now: Map<String, String?> = emptyMap(),
                      val covered: List<String> = emptyList(), val frontier: String? = null) {
    val changed: Boolean get() = state == CHANGED
    /** the short form of the fingerprint for a line of the screen */
    val short: String get() = fingerprint.take(8)
    /** the condition fields that differ, in the order of [CONDITIONS] */
    val fields: List<String> get() = CONDITIONS.filter { it in was || it in now }

    companion object {
        const val OK = "ok"
        const val CHANGED = "changed"
        /** the fields the fingerprint is taken of; the quadrant is not one: a move does not break the seal */
        val CONDITIONS = listOf("title", "details", "product", "deadline", "chat", "anchor")
        /** a seal names at most this many events it accounts for */
        const val COVERED_LIMIT = 20
        private val COMMIT = Regex("[0-9a-f]{40}|[0-9a-f]{64}")

        fun parse(field: JsonElement?): AgendaSeal? {
            if (field == null || field == JsonNull) return null
            val o = field as? JsonObject ?: throw IllegalArgumentException("Invalid task seal")
            val fingerprint = o.text("fingerprint")
            require(fingerprint != null && OurAgendaSnapshot.sha.matches(fingerprint)) { "Invalid seal fingerprint" }
            val sealedAt = o.time("sealed_at") ?: throw IllegalArgumentException("Missing seal timestamp")
            val by = o.text("by")
            require(by != null && by.isNotBlank()) { "Missing assignee on seal" }
            val state = o.text("state")
            require(state == OK || state == CHANGED) { "Unknown seal state" }
            fun values(key: String): Map<String, String?> {
                val side = o[key] as? JsonObject ?: throw IllegalArgumentException("Broken seal missing $key values")
                require(CONDITIONS.containsAll(side.keys)) { "Unknown sealed condition" }
                return side.mapValues { (name, value) ->
                    if (value == JsonNull) null else (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                        ?: throw IllegalArgumentException("Invalid $name value in seal")
                }
            }
            val covered = o.names("covered", COVERED_LIMIT).orEmpty()
            require(covered.all { AgendaJournalEntry.EVENT.matches(it) }) { "Invalid event ID in seal" }
            val frontier = o.text("frontier")
            require(frontier == null || COMMIT.matches(frontier)) { "Invalid seal commit" }
            return if (state == CHANGED) AgendaSeal(fingerprint, sealedAt, by, CHANGED, values("was"), values("now"), covered, frontier)
                else AgendaSeal(fingerprint, sealedAt, by, OK, covered = covered, frontier = frontier)
        }
    }
}

/** 0.8.24: one record of the work on a task: when, what ([KINDS]), who and a note. [event] is
 *  the number of the event behind the record, [affected] the condition fields it touched, and a canary record names the
 *  [strength] of its signal: a change (no violation follows from it), a suspicion, a checked violation. */
data class AgendaJournalEntry(val at: String, val kind: String, val by: String?, val note: String?,
                              val event: String? = null, val affected: List<String> = emptyList(), val strength: String? = null) {
    companion object {
        const val CANARY = "canary"
        val KINDS = setOf("taken", "edited", CANARY, "paused", "reading", "resumed", "reverted", "stopped", "released")
        val STRENGTHS = listOf("change", "suspicion", "violation")
        /** the board carries at most this many records of one task */
        const val LIMIT = 12
        const val NOTE_SIGNS = 200
        const val AFFECTED_LIMIT = 5
        /** the number of an event: the UUID of a phone's request or a number the computer gave, in the form of an
         *  anchor and at most 64 signs (a UUID in small letters is of this form too) */
        val EVENT = Regex("[a-z0-9][a-z0-9-]{0,63}")

        fun parseList(field: JsonElement?): List<AgendaJournalEntry> {
            if (field == null || field == JsonNull) return emptyList()
            val rows = field as? JsonArray ?: throw IllegalArgumentException("Invalid task history")
            require(rows.size <= LIMIT) { "Task history exceeds $LIMIT entries" }
            return rows.map { row ->
                val o = row as? JsonObject ?: throw IllegalArgumentException("Invalid task history entry")
                val at = o.time("at") ?: throw IllegalArgumentException("Task history entry missing timestamp")
                val kind = o.text("kind")
                require(kind != null && kind in KINDS) { "Unknown task history entry type" }
                val note = o.text("note")
                require(note == null || OurAgendaRequests.signs(note) <= NOTE_SIGNS) { "Task history entry is too long" }
                val event = o.text("event")
                require(event == null || EVENT.matches(event)) { "Invalid event ID in task history" }
                val affected = o.names("affected", AFFECTED_LIMIT).orEmpty()
                require(affected.all { it in AgendaEdit.KEYS } && affected.distinct().size == affected.size) { "Invalid list of affected conditions" }
                val strength = o.text("strength")
                require(strength == null || kind == CANARY) { "Signal strength only applies to canary entries" }
                require(strength == null || strength in STRENGTHS) { "Unknown canary signal strength" }
                AgendaJournalEntry(at, kind, o.text("by"), note, event, affected, strength)
            }
        }
    }
}

data class OurAgendaAutomation(
    val markerCount: Int?, val markerError: String?, val autoOpen: Int?, val mode: String?,
    val execChat: String?, val lastDispatch: String?,
    // 0.8.24: the saved set as the computer holds it (null: never saved, or a computer of 0.8.23) and the
    // keys of the set the dispatch really obeys (null: the computer does not say)
    val settings: AutomationSettings? = null, val enforced: List<String>? = null,
) {
    /** Label unsupported dispatch settings as inactive. */
    fun enforces(key: String): Boolean = enforced?.contains(key) ?: false
}

data class OurAgendaSnapshot(
    val revision: String, val sourceSha256: String, val dirty: Boolean, val generatedAt: String,
    val items: List<OurAgendaItem>, val automation: OurAgendaAutomation, val policyError: String?,
    // 0.8.24: the chats a task can be given to, the products, and the request formats the computer
    // applies; null: the computer sends no such list
    val chats: List<String>? = null, val products: List<String>? = null, val formats: List<String>? = null,
    // 0.8.25: the registry of chat names - the key of every chat, the name the user gave it and its
    // former names. A mistake in it does not refuse the board: the registry is then empty and its refusal code stands here
    val chatRegistry: List<ChatName> = emptyList(), val registryError: String? = null,
    val signedVerdictAudience: String? = null,
    val signedMessageAudience: String? = null,
    val signedCloseAudience: String? = null,
) {
    /** 0.8.24: whether the computer applies this request of the board. A computer that names no formats
     *  is one of 0.8.23 and applies only the six of that release; one that names them applies exactly those */
    fun supports(format: String): Boolean = formats?.contains(format) ?: (format in OurAgendaRequests.BOARD_0823)

    /** Resolve the exact shown card for the device's confirmed signed-message scope. */
    fun operatorMessageTarget(anchor: String, audience: String, keyId: String): SignedAgendaMessage.Target? {
        if (signedMessageAudience != audience || !supports(SignedAgendaMessage.FORMAT)
            || !operatorCommit.matches(revision) || !SignedAgendaMessage.validKeyId(keyId)
            || anchor.length > 200 || !anchorForm.matches(anchor)) return null
        val item = items.singleOrNull { it.anchor == anchor } ?: return null
        if (!item.movable || item.claimActive != true || item.trimmed || !sha.matches(item.sha256)
            || "current_step" in item.management.errors || item.parts.error(AgendaParts.PLAN) != null) return null
        val binding = item.messageBindings[keyId]?.takeIf(sha::matches) ?: return null
        val plan = item.plan
        val step = item.management.currentStep
        if (step == null) {
            if (plan?.steps?.isNotEmpty() == true) return null
        } else {
            val current = plan?.takeUnless { it.proposed }?.step(step) ?: return null
            if (current.withheld || current.status != AgendaStep.WORKING) return null
        }
        return SignedAgendaMessage.Target(anchor, step ?: OurAgendaRequests.NONE, item.sha256, revision, binding)
    }

    /** the chats to offer for a task: the computer's list, and without one the chats of the items */
    val chatChoices: List<String> get() = chats ?: items.mapNotNull { it.chat?.takeIf { name -> name.isNotBlank() } }.distinct().sorted()

    /** the products to offer for a task: the computer's list, and without one the products of the items */
    val productChoices: List<String>
        get() = products ?: items.flatMap { listOfNotNull(it.product) + it.products }.filter { it.isNotBlank() }.distinct().sorted()

    companion object {
        internal val anchorForm = Regex("[a-z0-9][a-z0-9-]*")
        internal val sha = Regex("[0-9a-f]{64}")
        private val operatorCommit = Regex("[0-9a-f]{40}")
        internal val quadrants = setOf("Q1", "Q2", "Q3", "Q4")
        const val LIMIT = 4 * 1024 * 1024
        /** 0.8.24, the protocol's limits of the board: signs of a task's details, names of chats, names of products */
        const val DETAILS_SIGNS = 1000
        const val CHATS_LIMIT = 40
        const val PRODUCTS_LIMIT = 60

        fun parse(text: String): OurAgendaSnapshot {
            val doc = Json.parseToJsonElement(text).jsonObject
            require(doc.text("format") == "agenda-export-1" && doc.text("projection_format") == "mcc-phone-board-1" && doc.text("scope") == "open") { "Invalid Agenda snapshot format" }
            require(doc.number("unreadable_rows") == 0) { "Some Agenda rows could not be read" }
            val commit = doc.text("source_commit") ?: error("Missing Agenda revision")
            require(Regex("[0-9a-f]{40}|[0-9a-f]{64}").matches(commit)) { "Invalid Agenda revision" }
            val generated = doc.text("generated_at") ?: error("Missing snapshot timestamp")
            Instant.parse(generated)
            val rows = doc.getValue("items").jsonArray
            require(doc.number("count") == rows.size) { "Incomplete Agenda snapshot" }
            val items = rows.mapIndexed { index, row ->
                val r = row.jsonObject
                if (r["withheld"] == JsonPrimitive(true)) {
                    val kind = r.text("kind")?.takeIf { it == "user" || it == "auto" } ?: "unknown"
                    val q = r.text("quadrant")?.takeIf { it in quadrants }
                    return@mapIndexed OurAgendaItem(null, "Hidden on phone", kind,
                        (r["clarify"] as? JsonPrimitive)?.booleanOrNull ?: (kind == "unknown"), null, null, q, "",
                        null, null, false, null, null, null, null, "Hidden on phone", r.number("line") ?: -(index + 1), withheld = true)
                }
                require(r.text("status") == "open") { "Unexpected task status" }
                val kind = r.text("kind")
                require(kind == null || kind in setOf("auto", "user")) { "Unknown task type" }
                val q = r.text("quadrant")
                require(q == null || q in quadrants) { "Unknown quadrant" }
                val anchor = r.text("anchor")
                require(anchor == null || anchorForm.matches(anchor)) { "Invalid task anchor" }
                val title = r.text("title") ?: error("Missing task title")
                require(title.isNotBlank()) { "Empty title" }
                val executor = r.text("executor")
                val deadline = r["deadline"] as? JsonObject
                val feasibility = r["feasibility"] as? JsonObject
                val parts = AgendaParts.read(r)
                val addressed = anchor != null && !r.flag("anchor_ambiguous")
                val plan = parts.plan
                val finalization = if (addressed) AgendaFinalization.read(r["finalization"], plan) else null
                val visible = listOf("withheld", "trimmed").all { it !in r || r[it] == JsonPrimitive(false) }
                val closeBinding = r.str("close_binding")?.takeIf {
                    visible && finalization is AgendaFinalization.Report && finalization.acceptanceCompleted &&
                        plan != null && plan.steps.isNotEmpty() && plan.steps.none { step -> step.withheld } && sha.matches(it)
                }
                val closeProjectionUnavailable = !visible || ("close_binding" in r && closeBinding == null) ||
                    (plan == null && ("plan" in r || "close_key_ids" in r ||
                        r["current_step"]?.let { it != JsonNull } == true ||
                        r["acceptance_queue"]?.let { it != JsonNull && it != JsonArray(emptyList()) } == true))
                OurAgendaItem(anchor, title, kind ?: "unknown", r.flag("clarify") || kind == null,
                    executor, r.text("waits"), q, r.digest("item_sha256"), r.text("changed_at"), r.text("created"),
                    r.flag("anchor_ambiguous"), (r["suggested_quadrant"] as? JsonObject)?.text("quadrant"),
                    r.text("product"), r.text("chat") ?: executor, (r["waits_for_me"] as? JsonPrimitive)?.booleanOrNull,
                    r.text("kind_error") ?: r.text("quadrant_error"), r.number("line") ?: error("Missing line number"),
                    products = (r["products"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
                    deadlineAt = deadline?.text("at"), deadlineBy = deadline?.text("by"),
                    deadlineMayChange = (deadline?.get("may_change") as? JsonPrimitive)?.booleanOrNull ?: false,
                    feasibility = feasibility?.text("label"), feasibilityVerdict = feasibility?.text("verdict"),
                    estimateTo = (feasibility?.get("estimate") as? JsonObject)?.text("to"),
                    // Use top-level effort_minutes for every estimated item. Older boards may provide feasibility.effort_minutes instead.
                    effortMinutes = effortRange(r["effort_minutes"]) ?: effortRange(feasibility?.get("effort_minutes")),
                    // 0.8.24: all four are optional; what is there is read strictly (types, the protocol's limits)
                    details = r.text("details")?.also { require(OurAgendaRequests.signs(it) <= DETAILS_SIGNS) { "Task details are too long" } },
                    createdAt = r.time("created_at"), claimedAt = r.time("claimed_at"),
                    pausedUntil = r.time("paused_until"), seal = AgendaSeal.parse(r["seal"]),
                    journal = AgendaJournalEntry.parseList(r["journal"]),
                    claimActive = (r["claim_active"] as? JsonPrimitive)?.booleanOrNull,
                    parts = parts, trimmed = r["trimmed"] == JsonPrimitive(true),
                    management = if (anchor != null && !r.flag("anchor_ambiguous")) AgendaManagement.read(r) else AgendaManagement(),
                    messageBindings = r.messageBindings(),
                    finalization = finalization, closeBinding = closeBinding,
                    closeKeyIds = if (closeBinding != null) readCloseKeyIds(r["close_key_ids"]) else emptyList(),
                    closeProjectionUnavailable = closeProjectionUnavailable)
            }
            require(doc.number("withheld_count") == items.count { it.withheld }) { "Protected view has an inconsistent count" }
            val duplicate = items.mapNotNull { it.anchor }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            val a = doc.getValue("automation").jsonObject
            val last = (a["last_dispatch"] as? JsonObject)?.let { listOfNotNull(it.text("at"), it.text("to"), it.text("status")).joinToString(" · ") }
            val settings = a["settings"]?.takeUnless { it == JsonNull }?.let {
                AutomationSettings.parse(it as? JsonObject ?: throw IllegalArgumentException("Invalid automation settings"))
            }
            val registry = AgendaParts.chatRegistry(doc["chat_registry"])
            val signedVerdict = (doc["capabilities"] as? JsonObject)?.get(SignedStepVerdict.FORMAT) as? JsonObject
            val audience = signedVerdict?.takeIf {
                it.keys == setOf("audience", "actions") && it["actions"] == JsonArray(listOf(JsonPrimitive("rework")))
            }?.text("audience")?.takeIf(SignedStepVerdict::validAudience)
            val signedMessage = (doc["capabilities"] as? JsonObject)?.get(SignedAgendaMessage.FORMAT) as? JsonObject
            val messageAudience = signedMessage?.takeIf { it.keys == setOf("audience") }?.get("audience")
                ?.messageString()?.takeIf(SignedAgendaMessage::validAudience)
            val signedClose = (doc["capabilities"] as? JsonObject)?.get(SignedPlannedClose.FORMAT) as? JsonObject
            val closeAudience = signedClose?.takeIf { it.keys == setOf("audience") }
                ?.str("audience")?.takeIf(SignedPlannedClose::validAudience)
            return OurAgendaSnapshot(commit, doc.digest("source_sha256"), doc.flag("source_dirty"), generated,
                items.map {
                    if (it.anchor in duplicate) it.copy(anchorAmbiguous = true, management = AgendaManagement(),
                        messageBindings = emptyMap(), finalization = null, closeBinding = null, closeKeyIds = emptyList())
                    else it
                },
                OurAgendaAutomation(a.number("markers_pending"), a.text("markers_reason"), a.number("auto_open"),
                    a.text("mode"), a.text("exec_chat"), last, settings, a.names("enforced")), doc.text("policy_error"),
                chats = doc.names("chats", CHATS_LIMIT), products = doc.names("products", PRODUCTS_LIMIT), formats = doc.formats(),
                chatRegistry = registry.first, registryError = registry.second, signedVerdictAudience = audience,
                signedMessageAudience = messageAudience, signedCloseAudience = closeAudience)
        }

        private fun JsonElement.messageString() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.messageBindings(): Map<String, String> {
            val bindings = this["message_bindings"] as? JsonObject ?: return emptyMap()
            return bindings.mapNotNull { (key, value) ->
                if (!SignedAgendaMessage.validKeyId(key)) return@mapNotNull null
                value.messageString()?.takeIf(sha::matches)?.let { key to it }
            }.toMap()
        }

        private fun JsonObject.digest(key: String) = text(key)?.takeIf { sha.matches(it) } ?: error("Invalid $key")
    }
}

internal fun JsonObject.text(key: String): String? {
    val field = this[key] ?: return null
    if (field == JsonNull) return null
    require(field is JsonPrimitive && field.isString) { "Invalid field $key" }
    return field.content
}

internal fun JsonObject.number(key: String): Int? {
    val v = this[key] ?: return null
    if (v == JsonNull) return null
    return (v as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: error("Invalid number $key")
}

internal fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    ?: error("Invalid flag $key")

/** 0.8.24: a time with its zone, as the computer writes it, or null; a time without a zone is refused */
internal fun JsonObject.time(key: String): String? =
    text(key)?.also { require(OurAgendaRequests.moment(it) != null) { "Invalid time $key" } }

/** 0.8.24: a list of names from the computer (chats, products, keys): texts, none blank, at most [limit] of them when
 *  the protocol names a limit; null: the computer sends no such list */
internal fun JsonObject.names(key: String, limit: Int? = null): List<String>? {
    val field = this[key] ?: return null
    if (field == JsonNull) return null
    val rows = field as? JsonArray ?: throw IllegalArgumentException("Invalid list $key")
    require(limit == null || rows.size <= limit) { "List $key contains more than $limit names" }
    return rows.map { row ->
        (row as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Invalid name in list $key")
    }
}

/** 0.8.24: the request formats the computer applies (the top level of the board and of the list of
 *  questions); null: it names none */
internal fun JsonObject.formats(): List<String>? = names("formats", OurAgendaRequests.FORMATS_LIMIT)?.onEach {
    require(OurAgendaRequests.FORMAT.matches(it)) { "Invalid request format name" }
}
