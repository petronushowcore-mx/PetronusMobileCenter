package mcc.core.agenda

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.json.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mcc.core.mcc.Whitelist
import mcc.core.mcc.MccPaths
import mcc.core.termux.RunOutcome
import mcc.core.termux.TermuxCommand
import mcc.core.termux.TermuxPaths
import mcc.core.termux.TermuxRunner
import mcc.core.termux.TermuxSetup

/** Private board bridge. Snapshot pages are bound to one immutable digest before any bytes reach the cache. */
class OurAgendaTransport(private val runner: TermuxRunner, private val paths: MccPaths = MccPaths(),
                         private val bundle: (() -> Bundle)? = null) {
    data class Bundle(val installer: String, val helper: String)
    private val installLock = Mutex()
    @Volatile private var verifiedScript: String? = null
    private data class VerdictBridge(val script: String, val formats: Set<String>)
    @Volatile private var verdictBridge: VerdictBridge? = null

    private suspend fun script(): String {
        val load = bundle ?: return paths.mccHome + "/mcc_agenda_board.py"
        return installLock.withLock {
            verifiedScript?.let { return@withLock it }
            val b = load()
            val bytes = b.helper.toByteArray(Charsets.UTF_8)
            val sha = digest(bytes)
            val cmd = TermuxCommand(TermuxPaths.PYTHON, listOf("-c", b.installer, paths.mccHome, bytes.size.toString(), sha),
                stdin = b.helper, label = "Install Agenda bridge", kind = "our-agenda-install", mutating = true)
            val o = jsonReply(cmd)
            val name = o.text("name")
            val privateName = Regex("[.]mcc-app-agenda-$sha(?:-[1-9][0-9]*)?/mcc_agenda_board[.]py")
            require(o.text("sha256") == sha && name != null && (name == "mcc_agenda_board.py" || privateName.matches(name))) {
                "Agenda bridge installation could not be verified"
            }
            (paths.mccHome + "/" + name).also { verifiedScript = it }
        }
    }

    private suspend fun call(verb: String, vararg args: String): JsonObject = callOn(script(), verb, *args)

    private suspend fun callOn(selected: String, verb: String, vararg args: String): JsonObject {
        val prefix = if (selected == paths.mccHome + "/mcc_agenda_board.py") listOf(selected) else
            listOf("-c", RUN_FROM_MCC, paths.mccHome, selected)
        val cmd = TermuxCommand(TermuxPaths.PYTHON, prefix + verb + args, label = "Agenda",
            kind = "our-agenda", mutating = verb !in setOf("read", "receipt-v2", "receipt-close-readonly",
                "receipt-signed-verdict", "receipt-signed-message", "receipt-signed-close"))
        return jsonReply(cmd, signedMessageSubmit = verb == "submit-signed-message")
    }

    class MessageNotStarted(reason: String) : IllegalStateException(reason)

    private suspend fun jsonReply(cmd: TermuxCommand, signedMessageSubmit: Boolean = false): JsonObject {
        val result = when (val response = runner.run(cmd)) {
            is RunOutcome.Completed -> response.result
            is RunOutcome.NotDelivered -> {
                if (signedMessageSubmit && response.kind in setOf(TermuxSetup.State.NOT_INSTALLED, TermuxSetup.State.NO_PERMISSION)) {
                    throw MessageNotStarted(response.reason)
                }
                error(response.reason)
            }
            RunOutcome.TimedOut -> error("No response from the Agenda bridge")
        }
        require(result.ran && !result.truncated) { "Incomplete response from the Agenda bridge" }
        if (result.exitCode != 0 && result.stderr.contains("[Errno 2]") &&
            verifiedScript?.let { result.stderr.contains(it) } == true) {
            verifiedScript = null
            verdictBridge = null
        }
        val o = runCatching { Json.parseToJsonElement(result.stdout.trim()).jsonObject }.getOrNull()
        require(result.exitCode == 0 && o != null && o["ok"] == JsonPrimitive(true)) {
            o?.text("reason") ?: o?.text("error") ?: "The Agenda bridge did not confirm the operation"
        }
        return o
    }

    /** [which]: "agenda" (board/agenda.json) or, 0.8.23, "decisions" (board/decisions.json), the same paging and digest */
    suspend fun snapshot(which: String = "agenda", onChanges: (AgendaRowChanges) -> Unit = {}): ByteArray =
        snapshot(which, onChanges, {})

    suspend fun snapshot(which: String, onChanges: (AgendaRowChanges) -> Unit,
                         onNotice: (AgendaEarlyNotice) -> Unit,
                         onWritableBridgeFormats: (Set<String>?) -> Unit = {}): ByteArray =
        collectSnapshot(which, onChanges, onNotice, onWritableBridgeFormats, requireRemote = false).bytes

    /** Alerts use confirmed remote reads. The displayed board can still use the ordinary cached route. */
    suspend fun remoteDecisions(onChanges: (AgendaRowChanges) -> Unit): ByteArray =
        decisionSnapshot(true, onChanges).bytes

    // Keep provenance attached to the fully assembled, verified bytes of this particular read.
    class SnapshotRead(val bytes: ByteArray, val remote: Boolean, val cached: Boolean = false)

    suspend fun boardSnapshot(previous: ByteArray?, onChanges: (AgendaRowChanges) -> Unit,
                              onNotice: (AgendaEarlyNotice) -> Unit,
                              onWritableBridgeFormats: (Set<String>?) -> Unit): SnapshotRead =
        collectSnapshot("agenda", onChanges, onNotice, onWritableBridgeFormats, requireRemote = false,
            previous = previous, live = bundle != null)

    private fun inflateBoard(wire: ByteArray, size: Int): ByteArray {
        val inflater = java.util.zip.Inflater()
        try {
            inflater.setInput(wire)
            // One extra byte detects expansion past the declared size without a second allocation.
            val raw = ByteArray(size + 1)
            var n = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(raw, n, raw.size - n)
                require((count > 0 || inflater.finished()) && n + count <= size) { "Corrupt compressed snapshot" }
                n += count
            }
            require(n == size && inflater.remaining == 0) { "Snapshot length mismatch" }
            return raw.copyOf(n)
        } finally {
            inflater.end()
        }
    }

    suspend fun decisionSnapshot(requireRemote: Boolean, onChanges: (AgendaRowChanges) -> Unit): SnapshotRead =
        collectSnapshot("decisions", onChanges, {}, {}, requireRemote)

    private suspend fun collectSnapshot(which: String, onChanges: (AgendaRowChanges) -> Unit,
                                        onNotice: (AgendaEarlyNotice) -> Unit,
                                        onWritableBridgeFormats: (Set<String>?) -> Unit,
                                        requireRemote: Boolean, previous: ByteArray? = null,
                                        live: Boolean = false): SnapshotRead {
        require(which == "agenda" || which == "decisions") { "Unknown board file" }
        if (which == "agenda") verdictBridge = null
        val selected = script()
        var writableBridgeFormats: Set<String>? = null
        val out = ByteArrayOutputStream()
        var digest: String? = null
        var total: Int? = null
        var remote = false
        var cached = false
        var wireSize = 0
        var packed = false
        var reuse: ByteArray? = null
        do {
            val offset = out.size()
            val p = if (live) callOn(selected, "read", offset.toString(), digest ?: "-", "agenda-live")
                else if (which == "agenda") callOn(selected, "read", offset.toString(), digest ?: "-")
                else callOn(selected, "read", offset.toString(), digest ?: "-", which)
            val hash = p.text("sha256") ?: error("Missing snapshot checksum")
            val size = p.number("size") ?: error("Missing snapshot size")
            require(OurAgendaSnapshot.sha.matches(hash) && (digest == null || hash == digest) &&
                size in 1..OurAgendaSnapshot.LIMIT && (total == null || size == total) && p.number("offset") == offset) {
                "Pages belong to different snapshots"
            }
            digest = hash
            total = size
            val compressed = "encoding" in p || "wire_size" in p
            val length = if (compressed) {
                require(live && p["encoding"] == JsonPrimitive("zlib")) { "Unknown snapshot format" }
                requireNotNull(p.number("wire_size")).also { require(it in 1 until size) }
            } else size
            if (offset == 0) {
                wireSize = length
                packed = compressed
            }
            require(length == wireSize && packed == compressed) { "Page format changed" }
            val bytes = Base64.getDecoder().decode(p.text("data") ?: error("Missing page data"))
            require(bytes.isNotEmpty() && bytes.size <= 24 * 1024 && bytes.size <= wireSize - offset) { "Invalid page size" }
            out.write(bytes)
            if (out.size() == wireSize) {
                require(p["next"] == JsonNull) { "Snapshot has extra pages" }
            } else {
                require(p.number("next") == out.size()) { "Missing snapshot page" }
            }
            if (offset == 0) {
                remote = p.text("refresh") == "remote"
                cached = p.text("refresh") == "cache" || (live && !remote)
                require(!requireRemote || remote) { "Could not confirm a question refresh from the computer" }
                AgendaRowChanges.parse(p["row_changes"], hash)?.let(onChanges)
                if (which == "agenda") {
                    AgendaEarlyNotice.parse(p["row_notice"], hash)?.let(onNotice)
                    if (remote) {
                        val entries = p["bridge_formats"] as? JsonArray
                        if (entries != null && entries.size <= OurAgendaRequests.FORMATS_LIMIT) {
                            val parsed = entries.mapNotNull { value ->
                                (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                                    ?.takeIf(OurAgendaRequests.FORMAT::matches)
                            }
                            if (parsed.size == entries.size && parsed.distinct().size == entries.size) {
                                writableBridgeFormats = parsed.toSet()
                            }
                        }
                    }
                }
            }
            // The first page may carry a new notice for an unchanged base.
            // Reuse only independently hashed local bytes, never the received prefix.
            if (offset == 0 && previous != null && previous.size == size &&
                OurAgendaTransport.digest(previous) == hash) {
                reuse = previous
                break
            }
            if (out.size() == wireSize) break
        } while (true)
        val bytes = reuse ?: if (packed) inflateBoard(out.toByteArray(), requireNotNull(total)) else out.toByteArray()
        val actual = digest(bytes)
        require(actual == digest) { "Snapshot checksum mismatch" }
        if (which == "agenda") {
            verdictBridge = writableBridgeFormats?.let { VerdictBridge(selected, it) }
            onWritableBridgeFormats(writableBridgeFormats)
        }
        return SnapshotRead(bytes, remote, cached)
    }

    companion object {
        fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private const val RUN_FROM_MCC = "import runpy, sys; sys.path.insert(0, sys.argv[1]); sys.argv = sys.argv[2:]; runpy.run_path(sys.argv[0], run_name='__main__')"
    }

    /** [receivedAt], [appliedAt] (0.8.24): the computer's own times from the receipt, each a time with its zone; absent
     *  from a computer of 0.8.23 */
    data class Response(val status: String, val reason: String?, val delivery: String?,
                        val receivedAt: String? = null, val appliedAt: String? = null)

    /** 0.8.24: the request leaves the app in the bytes the bridge itself writes (OurAgendaRequests.bytes) */
    suspend fun submit(event: JsonObject): Response {
        val id = event.text("event_id") ?: error("Missing decision ID")
        val selected = script()
        val format = event.text("format")
        if (format == SignedAgendaMessage.FORMAT) {
            require(verdictBridge?.let { it.script == selected && format in it.formats } == true) {
                "Bridge did not confirm support for signed messages"
            }
            val raw = OurAgendaRequests.bytes(event)
            val stored = SignedAgendaMessage.restore(raw)
            val reply = callOn(selected, "submit-signed-message", OurAgendaRequests.payload(event), Whitelist.SHA256)
            return messageResponse(reply, id, digest(raw), digest(OurAgendaRequests.bytes(stored.request)), setOf("queued", "delivered"))
        }
        if (format == SignedPlannedClose.FORMAT) {
            require(verdictBridge?.let { it.script == selected && format in it.formats } == true) {
                "Bridge did not confirm support for signed closure"
            }
            SignedPlannedClose.restore(OurAgendaRequests.bytes(event))
            val reply = callOn(selected, "submit-signed-close", OurAgendaRequests.payload(event), Whitelist.SHA256)
            return response(reply, id, setOf("queued", "delivered"))
        }
        require(format != OurAgendaRequests.CLOSE_V2) { "Closing a plan requires a signature" }
        val signed = format == SignedStepVerdict.FORMAT
        if (signed || format == OurAgendaRequests.STEP_VERDICT_V2) {
            require(format != null && verdictBridge?.let { it.script == selected && format in it.formats } == true) {
                "Bridge did not confirm support for the current submission"
            }
        }
        val verb = if (signed) "submit-signed-verdict" else "submit"
        return response(callOn(selected, verb, OurAgendaRequests.payload(event), Whitelist.SHA256),
            id, setOf("queued", "delivered"))
    }

    suspend fun receipt(id: String, readOnlyV2: Boolean = false): Response {
        // An old helper may retry submission from its outbox when handling receipt.
        return receiptFor(if (readOnlyV2) "receipt-v2" else "receipt", id)
    }

    suspend fun receiptLegacyCloseReadOnly(id: String): Response = receiptFor("receipt-close-readonly", id)

    suspend fun receiptSignedVerdict(id: String, eventSha: String, requestSha: String): Response {
        val receipt = call("receipt-signed-verdict", id, Whitelist.SHA256)
        val answer = response(receipt, id, setOf("pending", "applied", "conflict", "rejected"))
        require(answer.status == "pending" ||
            (receipt.text("event_sha256") == eventSha && receipt.text("request_sha256") == requestSha)) {
            "Receipt does not match signed request"
        }
        return answer
    }

    suspend fun receiptSignedClose(id: String, eventSha: String, requestSha: String): Response {
        val receipt = call("receipt-signed-close", id, Whitelist.SHA256)
        val answer = response(receipt, id, setOf("pending", "applied", "conflict", "rejected"))
        val hashesAbsent = "event_sha256" !in receipt && "request_sha256" !in receipt
        require((answer.status == "pending" && hashesAbsent) ||
            (receipt["event_sha256"] == JsonPrimitive(eventSha) &&
                receipt["request_sha256"] == JsonPrimitive(requestSha))) {
            "Receipt does not match signed closure"
        }
        return answer
    }

    suspend fun receiptSignedMessage(id: String, eventSha: String, requestSha: String): Response =
        messageResponse(call("receipt-signed-message", id, Whitelist.SHA256), id, eventSha, requestSha,
            setOf("pending", "accepted", "applied", "conflict", "rejected"))

    private fun messageResponse(reply: JsonObject, id: String, eventSha: String, requestSha: String,
                                allowed: Set<String>): Response {
        require(reply["event_sha256"] == JsonPrimitive(eventSha) && reply["request_sha256"] == JsonPrimitive(requestSha)) {
            "Receipt does not match signed message"
        }
        return response(reply, id, allowed)
    }

    private suspend fun receiptFor(verb: String, id: String): Response =
        response(call(verb, id, Whitelist.SHA256), id, setOf("pending", "accepted", "applied", "conflict", "rejected"),
            allowUnstored = verb == "receipt-close-readonly")

    private fun response(o: JsonObject, id: String, allowed: Set<String>, allowUnstored: Boolean = false): Response {
        require(o.text("event_id") == id) { "Receipt belongs to another decision" }
        val status = o.text("status")
        require(status != null && status in allowed) { "Unknown decision status" }
        val delivery = o.text("delivery")
        require(delivery == null || delivery == "queued" || delivery == "delivered" ||
            (allowUnstored && status == "pending" && delivery == "not_stored")) { "Unknown delivery result" }
        return Response(status, o.text("reason"), delivery, o.time("received_at"), o.time("applied_at"))
    }
}
