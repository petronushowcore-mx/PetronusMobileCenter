package mcc.core.mcc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

class BridgeParseException(msg: String) : Exception(msg)

/** Bridge reply = ONE JSON object line on stdout (protocol 1 or 2). Tolerant: unknown fields are ignored. */
object BridgeParser {
    private val json = Json { ignoreUnknownKeys = true }  // The bridge writes strict JSON.

    fun parseObject(stdout: String): JsonObject {
        val line = stdout.lineSequence().map { it.trim() }.filter { it.startsWith("{") && it.endsWith("}") }.lastOrNull()
            ?: throw BridgeParseException("Bridge reply has no JSON")
        val el = try { json.parseToJsonElement(line) } catch (e: Exception) {
            throw BridgeParseException("Could not read bridge JSON. ${e.message}")
        }
        if (!strictTree(el)) throw BridgeParseException("Invalid bridge JSON (unquoted literal)")
        return el as? JsonObject ?: throw BridgeParseException("Bridge reply is not an object")
    }

    /**
     * Reject unquoted primitives other than numbers, true, false and null. The parser alone also accepts
     * unquoted words.
     */
    private val JSON_NUM = Regex("^-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?$")
    fun strictTree(e: JsonElement): Boolean = when (e) {
        is JsonObject -> e.values.all { strictTree(it) }
        is JsonArray -> e.all { strictTree(it) }
        is JsonNull -> true
        is JsonPrimitive -> e.isString || e.content == "true" || e.content == "false" || JSON_NUM.matches(e.content)
    }

    fun ok(o: JsonObject) = o.bool("ok") ?: false
    fun error(o: JsonObject) = o.str("error")

    fun capture(stdout: String): CaptureOutcome {
        val o = parseObject(stdout)
        return CaptureOutcome(
            ok = ok(o), heard = o.str("heard"), said = o.strList("said"),
            item = (o["item"] as? JsonObject)?.let { item(it) },
            error = error(o), exit = o.int("exit"), audio = o.str("audio"), rms = o.int("rms"),
            sttRaw = o.str("stt_raw"), stdoutTail = o.str("stdout_tail"),
            vaultRedacted = o.bool("vault_redacted") ?: false,
        )
    }

    fun items(stdout: String): ItemsPage {
        val o = parseObject(stdout)
        if (!ok(o)) throw BridgeParseException(error(o) ?: "Bridge error")
        val arr = o["items"] as? JsonArray ?: JsonArray(emptyList())
        val probs = o.strList("problems").toMutableList()
        val items = arr.mapNotNull { el ->
            (el as? JsonObject)?.let { runCatching { item(it) }.onFailure { e -> probs += "Record error · ${e.message}" }.getOrNull() }
        }
        return ItemsPage(items, o.int("total") ?: items.size, probs)
    }

    fun doctor(stdout: String): DoctorReport {
        val o = parseObject(stdout)
        if (!ok(o)) throw BridgeParseException(error(o) ?: "Bridge error")
        val c = o["checks"] as? JsonObject ?: throw BridgeParseException("Missing checks")
        val w = c["whisper"] as? JsonObject
        return DoctorReport(
            python = c.str("python"), mccHome = c.str("mcc_home"), captureSh = c.bool("capture_sh") ?: false,
            queueDir = c.bool("queue_dir") ?: false, mccRelease = c.str("mcc_release"), flags = c.strList("flags").toSet(),
            whisper = w?.let { WhisperCheck(it.bool("bin") ?: false, it.bool("model") ?: false, it.strList("missing")) },
            audioDir = c.str("audio_dir"), audioDirReadable = c.bool("audio_dir_readable") ?: false,
            llmUp = c.bool("llm_8080") ?: false, mcpPortOpen = c.bool("mcp_8765") ?: false, bridgeVersion = o.str("bridge"),
            bridgeProtocol = o.int("protocol"), bridgeCommands = (o.strList("commands") + o.strList("features")).toSet(), releaseOk = c.strictBool("release_ok"), minRelease = c.str("min_release"),
            coura = (c["coura"] as? JsonObject)?.let {
                CouraCheck(
                    adapter = it.str("adapter"), modulePresent = it.strictBool("module_present") == true,
                    configPresent = it.strictBool("config_present") == true, enabled = it.strictBool("enabled") == true,
                    keyFormat = it.str("key_format"), payloadRole = it.str("payload_role"),
                    unmeasuredFacts = it.strList("unmeasured_facts"),
                )
            },
            stack = (c["stack"] as? JsonObject)?.let { stackStatus(it) },
        )
    }

    /** `item --id=`: one full item */
    fun fullItem(stdout: String): CaptureItem {
        val o = parseObject(stdout)
        if (!ok(o)) throw BridgeParseException(error(o) ?: "Bridge error")
        return item(o["item"] as? JsonObject ?: throw BridgeParseException("Missing item"))
    }

    /** readback-undo / trash / restore: {"ok", "item", "note"} */
    fun itemChange(stdout: String): ItemChange {
        val o = parseObject(stdout)
        if (!ok(o)) throw BridgeParseException(error(o) ?: "Bridge error")
        return ItemChange((o["item"] as? JsonObject)?.let { item(it) }, o.str("note"), o.str("journal_error"))
    }

    /** correct: a capture outcome for the NEW revision plus the superseded old item */
    fun correction(stdout: String): Correction {
        val o = parseObject(stdout)
        return Correction(capture(stdout), (o["superseded"] as? JsonObject)?.let { item(it) })
    }

    fun stackStatus(s: JsonObject) = StackStatus(SvcState.parse(s.str("llm_8080")), SvcState.parse(s.str("mcp_8765")),
        s.strictBool("mcp_by_app") == true, s.str("mcp_mode"))

    /** bridge 0.4 stack commands; a refusal (ok=false) is a reply too, with the error and the measured stack */
    fun stack(stdout: String): StackReply = stackReply(parseObject(stdout))

    private fun stackReply(o: JsonObject): StackReply = StackReply(
        ok = ok(o), cmd = o.str("cmd"), error = error(o), stack = (o["stack"] as? JsonObject)?.let { stackStatus(it) },
        started = o.strictBool("started") == true, already = o.strictBool("already") == true,
        stopped = o.strictBool("stopped") == true, said = o.str("said"), healthy = o.strictBool("healthy"),
        steps = (o["steps"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonObject)?.let { k to stackReply(it) } }?.toMap().orEmpty(),
    )

    /** bridge 0.4 `stage`: null when MCC wrote no marker yet */
    fun stage(stdout: String): CaptureStage? {
        val o = parseObject(stdout)
        if (!ok(o)) throw BridgeParseException(error(o) ?: "Bridge error")
        val s = o["stage"] as? JsonObject ?: return null
        val code = s.str("stage") ?: return null
        return CaptureStage(code, (s["ts"] as? JsonPrimitive)?.contentOrNullSafe()?.toDoubleOrNull(), s.str("id"), s.int("pid"))
    }

    fun vocab(stdout: String): List<String> {
        val o = parseObject(stdout)
        if (!ok(o)) throw BridgeParseException(error(o) ?: "Bridge vocabulary error")
        return o.strList("lines")
    }

    fun item(o: JsonObject): CaptureItem {
        val id = o.str("id") ?: throw BridgeParseException("Record missing ID")
        val t = o["task"] as? JsonObject
        val tasks = (o["tasks"] as? JsonArray)?.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNullSafe()?.let { SubTask(it) }
                is JsonObject -> el.str("title")?.let { SubTask(it, el.str("quadrant"),
                    el.str("target_agent")?.takeUnless { a -> a.isBlank() || a == "null" },
                    (el["after"] as? JsonArray)?.mapNotNull { a -> (a as? JsonPrimitive)?.intOrNull }) }
                else -> null
            }
        } ?: emptyList()
        // Resolve promoted task.subtasks IDs and dependency IDs back to action order.
        val subIds = (t?.get("subtasks") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("subtask_id") } ?: emptyList()
        val tasksWithIds = tasks.mapIndexed { i, st -> if (i < subIds.size) st.copy(subtaskId = subIds[i]) else st }
        val src = o["tasks_source"] as? JsonObject
        val prop = t?.get("proposal") as? JsonObject
        val acc = (prop?.get("acceptance") as? JsonObject) ?: (t?.get("acceptance") as? JsonObject)
        val fixes = (o["suggested_fixes"] as? JsonArray)?.mapNotNull { el ->
            val f = el as? JsonObject ?: return@mapNotNull null
            val h = f.str("heard"); val c = f.str("correct")
            if (h != null && c != null) WordFixSuggestion(h, c) else null
        } ?: emptyList()
        val text = o.str("text") ?: o.str("normalized_text") ?: o.str("raw_text") ?: ""
        return CaptureItem(
            id = id, created = o.str("created"), source = o.str("source"), kind = recordKind(o),
            quadrant = o.str("quadrant"), product = o.str("product"), deadline = o.str("deadline"),
            deadlineRaw = o.str("deadline_raw"), summary = o.str("summary"), text = text,
            textLen = o.int("text_len") ?: text.length, tasks = tasksWithIds, confidence = o.str("confidence"),
            classified = o.bool("classified") ?: false, classifyError = o.str("classify_error"),
            unclearWords = o.strList("unclear_words"), suggestedFixes = fixes, status = o.str("status"),
            readbackOk = readbackOk(o), readbackBy = o.str("readback_by"),
            promotedAt = o.str("promoted_at") ?: t?.str("promoted_at"), pushedAt = o.str("pushed_at"),
            taskId = t?.str("task_id"), taskStatus = TaskStatus.parse(t?.str("status")),
            supersedes = o.str("supersedes"), supersededBy = o.str("superseded_by"), trashedAt = o.str("trashed_at"),
            trashUntil = o.str("trash_until"), readbackUndoAt = o.str("readback_undo_at"), rawText = o.str("raw_text"),
            normalizedText = o.str("normalized_text"), sttRaw = o.str("stt_raw"),
            revision = t?.let { revision(it) },
            proposalRevisionId = (t?.get("proposal_revision") as? JsonObject)?.str("revision_id"),
            proposalSha = (t?.get("proposal_revision") as? JsonObject)?.str("content_digest")?.takeIf { Regex("[0-9a-f]{64}").matches(it) },
            targetAgent = o.str("target_agent")?.takeUnless { it.isBlank() || it == "null" },
            agentBy = o.str("agent_by"),
            timing = (o["timing"] as? JsonObject)?.let {
                CaptureTiming(it.int("stt_ms"), it.int("classify_ms"), it.int("total_ms"), it.int("calls"))
            },
            rawSha256 = o.str("raw_sha256") ?: t?.str("raw_sha256"),
            tasksSource = src?.let { TasksSource(it.str("format"), it.str("by"), it.str("model"), it.str("at"), it.str("file_sha256")) },
            afterWarnings = o.strList("after_warnings"), tasksHistoryN = o.int("tasks_history_n"),
            proposalState = prop?.str("state"),
            acceptance = acc?.let { Acceptance(it.str("acceptance_id"), it.str("decision"), it.str("authority"), it.str("ts"),
                it.str("canonical_ref"), it.str("reason")) },
            statusOrigin = (t?.get("status_origin") as? JsonObject)?.str("kind"),
            taskTrashState = (o["task_trash"] as? JsonObject)?.str("state"),
        )
    }

    /** MCC READBACK_OK_BY: only these answers are a yes; silence, a failed STT, "cancel" never are */
    val READBACK_OK_BY = setOf("yes", "llm_yes", "cli_ok")

    /** strict: a JSON boolean true (not the string "true") AND one of MCC's yes-answers */
    fun readbackOk(o: JsonObject): Boolean = o.strictBool("readback_ok") == true && o.str("readback_by") in READBACK_OK_BY

    fun revision(t: JsonObject): TaskRevision? {
        val rev = t.str("revision")?.takeIf { REV_RX.matches(it) }
        val rec = (t["coura"] as? JsonObject)?.let { receipt(it) }
        if (rev == null && rec == null && t["coura_key"] == null) return null
        val key = t.str("coura_key")?.takeIf { CouraKey.isRevisionKey(it) }
            ?: if (rev != null && t.str("task_id") != null) CouraKey.of(t.str("task_id")!!, rev) else null
        val handed = when {
            rec == null || rev == null || rec.legacyKey || rec.revision == null -> null
            else -> rec.revision == rev && rec.held
        }
        return TaskRevision(
            revision = rev, rev12 = rev?.take(12), couraKey = key, receipt = rec,
            historyCount = t.int("coura_history_n") ?: 0, revisionHanded = handed, payloadRole = t.str("payload_role"),
        )
    }

    fun receipt(r: JsonObject): CouraReceipt? {
        val st = CouraStatus.parse(r.str("status")) ?: return null
        return CouraReceipt(
            status = st, heldStatus = CouraStatus.parse(r.str("held_status")), transportFact = r.str("transport_fact"),
            unmeasuredFacts = r.strList("unmeasured_facts").ifEmpty { UNMEASURED_FACTS }, key = r.str("key"),
            revision = r.str("revision")?.takeIf { REV_RX.matches(it) }, supersedes = r.str("supersedes"),
            heldByKey = r.strictBool("held_by_key") == true, bytesDelivered = r.str("bytes_delivered"),
            attemptId = r.str("attempt_id"), read = r.str("read"), dispatch = r.str("dispatch"), detail = r.str("detail"),
            ts = r.str("ts"), statusRu = r.str("status_ru"),
        )
    }

    /** A Coura payload (schema mcc-coura-task-1). Anything but role capture_proposal is rejected. */
    fun payload(text: String): PayloadCheck {
        val o = try { json.parseToJsonElement(text.trim()) as? JsonObject } catch (e: Exception) { null }
            ?: return PayloadCheck.Rejected("Expected a JSON object")
        val schema = o.str("schema")
        if (schema != "mcc-coura-task-1") return PayloadCheck.Rejected("Schema ${schema ?: "missing"}, expected mcc-coura-task-1")
        val role = o.str("role")
        if (role != "capture_proposal") return PayloadCheck.Rejected("Role ${role ?: "missing"}. Only capture_proposal is allowed")
        if (o.str("target_agent_is") != "suggestion") return PayloadCheck.Rejected("target_agent must be a hint")
        if (o["agenda_ref"] != null && o["agenda_ref"] !is JsonNull) return PayloadCheck.Rejected("agenda_ref is set, so this is not a proposal")
        val t = o["task"] as? JsonObject
        val st = t?.str("status")
        if (st != null && st != "planned") return PayloadCheck.Rejected("Task status $st. A proposal must be planned")
        return PayloadCheck.Ok(
            CouraPayload(schema, role, o.str("revision"), o.str("supersedes"), t?.str("task_id"), o.str("summary"),
                targetAgentIsSuggestion = true, agendaRef = null)
        )
    }

    /**
     * Match the server's vault marker rule. Every present value except boolean false and null counts as marked,
     * including empty strings, zero and containers.
     */
    fun vaultMarked(o: JsonObject): Boolean = listOf("vault", "in_vault", "idea_ref").any { k ->
        val v = o[k]
        v != null && v !is JsonNull && !(v is JsonPrimitive && !v.isString && v.booleanOrNull == false)
    }

    /** Treat non-string kind markers as UNSORTED. */
    private fun JsonObject.kindMark(k: String): String? = when (val v = this[k]) {
        null, is JsonNull -> null
        is JsonPrimitive -> if (v.isString) v.content else NON_STRING_MARK
        else -> NON_STRING_MARK
    }
    private const val NON_STRING_MARK = "\u0000non-string"

    /** Use Kind.ofRecord with vault and type markers consistently across UI, local checks and cloud processing. */
    fun recordKind(o: JsonObject): Kind = Kind.ofRecord(o.str("kind"), vaultMarked(o),
        listOf(o.kindMark("type"), o.kindMark("record_type"), o.kindMark("vault_kind")))

    private val REV_RX = Regex("^[0-9a-f]{64}$")

    private fun JsonPrimitive.contentOrNullSafe(): String? = if (this is JsonNull) null else content
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.let { if (it is JsonNull) null else it.content }
    private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.strictBool(k: String): Boolean? =
        (this[k] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.booleanOrNull
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.strList(k: String): List<String> =
        (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content } ?: emptyList()

    @Suppress("unused") private fun JsonElement.isNull() = this is JsonNull
}

data class ItemChange(val item: CaptureItem?, val note: String?, val journalError: String?)
data class Correction(val outcome: CaptureOutcome, val superseded: CaptureItem?)
