package mcc.core.v080

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.obj(k: String) = this[k] as? JsonObject
internal fun JsonObject.arr(k: String) = (this[k] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

// ---- Ledger: the same rule as mcc_agenda.receipt_state, fail closed --------------------------------------
object LedgerReceipt {
    val OUTCOMES = setOf("COMMITTED", "NOT_COMMITTED", "REJECTED", "ABORTED", "PENDING")
    const val INCOMPLETE = "incomplete receipt"
    enum class Verification(val ru: String) { VERIFIED("signature verified"), UNVERIFIED("signature unchecked (Ledger key missing)"), FAILED("signature verification failed") }
    data class State(val ok: Boolean, val outcome: String, val verification: Verification, val label: String)

    /** [fingerprint] = the configured Ledger key fingerprint (null = none); [verifier] = a built-in signature check */
    fun state(r: JsonObject?, revisionId: String?, fingerprint: String? = null,
              verifier: ((JsonObject, String) -> Boolean)? = null): State {
        if (r == null || r.str("ref").isNullOrBlank()) return State(false, "UNKNOWN", Verification.UNVERIFIED, "missing Ledger receipt (ref)")
        val raw = r.str("outcome")?.trim().orEmpty()
        val o = raw.uppercase()
        val outcome = if (o == "COMMITTED") "COMMITTED" else if (o in OUTCOMES) "NOT_COMMITTED" else "UNKNOWN"
        val v = when {
            fingerprint.isNullOrBlank() -> Verification.UNVERIFIED
            r.obj("signature") == null -> Verification.FAILED
            verifier == null -> Verification.FAILED
            verifier(r, fingerprint) -> Verification.VERIFIED
            else -> Verification.FAILED
        }
        val reason = when {
            revisionId != null && r.str("revision_id") != revisionId -> "Ledger receipt refers to revision ${r.str("revision_id")}, expected $revisionId"
            raw.isEmpty() -> "$INCOMPLETE. Missing outcome. No entry recorded in Ledger"
            outcome == "UNKNOWN" -> "$INCOMPLETE. Unknown outcome “$raw”. No entry recorded in Ledger"
            outcome != "COMMITTED" -> "Ledger returned $o instead of COMMITTED"
            v == Verification.FAILED -> "Ledger receipt - " + if (r.obj("signature") == null) "Ledger key set but receipt has no signature" else "signature checks are not implemented yet"
            else -> null
        }
        return if (reason == null) State(true, outcome, v, "reference, ${v.ru}") else State(false, if (raw.isEmpty()) "NOT_COMMITTED" else outcome, v, reason)
    }
}

// ---- cloud gateway: OpenAI-compatible, the user's own key, per-stage switch, consent, journal ------------
object Cloud {
    val STAGES = listOf("card" to "Card (record summary)", "files" to "Organise files", "vision" to "Image descriptions",
        "help" to "Help answers")
    /** Only card processing currently calls the cloud. File planning and help remain local. */
    val STAGE_NOTES = mapOf(
        "files" to "currently unused. The app plans file organisation with an on-device model",
        "vision" to "currently unused. Neither the app nor the service supports image descriptions yet",
        "help" to "currently unused. The phone provides help locally",
    )
    data class Config(val baseUrl: String, val model: String, val stages: Set<String>, val consent: Boolean, val hasKey: Boolean)

    /** null = ok; https only, except local addresses (Ollama on the phone / home network) */
    fun checkUrl(u: String): String? {
        val s = u.trim()
        if (s.isEmpty()) return "address missing"
        val m = Regex("^(https?)://([^/:?#]+)(:[0-9]{1,5})?(/[^\\s]*)?$").matchEntire(s) ?: return "use an address like https://api.example.com/v1"
        val host = m.groupValues[2].lowercase()
        val local = host == "localhost" || host == "127.0.0.1"
        if (m.groupValues[1] == "http" && !local) return "plain HTTP is allowed only on this phone (Ollama in Termux at http://127.0.0.1:11434/v1)"
        return null
    }

    fun chatUrl(base: String) = base.trim().trimEnd('/').let { if (it.endsWith("/chat/completions")) it else "$it/chat/completions" }

    /** Build a bearer token header for HTTPS requests only. A local HTTP server may belong to another
     *  app, so skip the header and leave [key] unread for HTTP URLs. */
    fun bearer(url: String, key: () -> String?): String? =
        if (!url.trim().startsWith("https://", ignoreCase = true)) null else key()?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }

    /** OpenAI-compatible body; the key goes only into the Authorization header, never into the body or the journal */
    fun body(model: String, system: String, user: String, maxTokens: Int = 1200): String = buildJsonObject {
        put("model", model); put("max_tokens", maxTokens); put("temperature", 0.2)
        put("messages", buildJsonArray {
            add(buildJsonObject { put("role", "system"); put("content", system) })
            add(buildJsonObject { put("role", "user"); put("content", user) })
        })
    }.toString()

    fun parseAnswer(text: String): String? = runCatching {
        Json.parseToJsonElement(text).jsonObject.arr("choices").firstOrNull()?.obj("message")?.str("content")
    }.getOrNull()

    /** may this stage go to the cloud now? -> null = yes, else the English reason */
    fun allowed(c: Config, stage: String): String? = when {
        stage !in c.stages -> "“${STAGES.toMap()[stage] ?: stage}” runs locally (cloud disabled for this stage)"
        !c.hasKey && !local(c.baseUrl) -> "missing cloud key. See Settings → Cloud"
        checkUrl(c.baseUrl) != null -> "cloud address - " + checkUrl(c.baseUrl)
        !c.consent -> "consent required to send data to the cloud"
        else -> null
    }
    /** Allow cloud cards only for known tasks. Reject ideas and unknown types. */
    fun cardKindAllowed(kind: String?): Boolean = mcc.core.mcc.Whitelist.cloud(kind)  // Use cloud_kinds from whitelist.json.
    /** Use the same record classification as the screen, including vault markers. */
    fun cardKindAllowed(p: JsonObject): Boolean =
        mcc.core.mcc.BridgeParser.strictTree(p) && mcc.core.mcc.BridgeParser.recordKind(p) == mcc.core.mcc.Kind.TASK &&
            mcc.core.mcc.Whitelist.cloud(p["kind"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { j -> j.isString }?.content })  // Reject unquoted values returned by the lenient parser.
    const val IDEA_REFUSED = "cloud processing is for tasks only. Ideas stay on this device"
    fun local(u: String) = Regex("^http://(localhost|127\\.0\\.0\\.1)[:/]").containsMatchIn(u.trim() + "/")

    /** one request of MCC `card-prompt` (messages, response_format, max_tokens) -> the OpenAI-compatible body */
    fun bodyFromRequest(model: String, req: JsonObject): String = buildJsonObject {
        put("model", model); put("temperature", 0.2)
        req["messages"]?.let { put("messages", it) }
        req["max_tokens"]?.let { put("max_tokens", it) }
        req["response_format"]?.let { put("response_format", it) }
    }.toString()

    /** mcc-card-reply-1 for MCC `card-ingest --file` */
    fun cardReply(provider: String, model: String, contents: List<String>, promptSha: String?, ms: Long): String = buildJsonObject {
        put("format", "mcc-card-reply-1"); put("provider", provider); put("model", model)
        put("contents", buildJsonArray { contents.forEach { add(JsonPrimitive(it)) } })
        promptSha?.let { put("prompt_sha256", it) }; put("ms", ms)
    }.toString()

    /** provider label for the journal and the card (host only, never the key) */
    fun provider(base: String) = Regex("^https?://([^/:]+)").find(base.trim())?.groupValues?.get(1) ?: "?"

    /** one JSONL line of the cloud journal: what went where, sizes and the result; never the key or the text */
    fun journalLine(atIso: String, stage: String, baseUrl: String, model: String, chars: Int, ok: Boolean, ms: Long, err: String? = null): String =
        buildJsonObject { put("at", atIso); put("stage", stage); put("url", baseUrl); put("model", model); put("chars_sent", chars)
            put("ok", ok); put("ms", ms); err?.let { put("error", it) } }.toString()
}

// Model compatibility verdict and measured or estimated basis.
object PhoneVerdict {
    data class V(val kind: String, val text: String, val basis: String)
    /** [fileMb] model file, [ramMb] total RAM, [availMb] free now; [measuredSecPerRecord] from mcc-bench (null = estimate) */
    fun of(fileMb: Long, ramMb: Long, availMb: Long, measuredSecPerRecord: Double? = null): V {
        val basis = if (measuredSecPerRecord != null) "measured" else "estimated"
        val need = fileMb + 700          // weights + context + runtime
        val reasons = mutableListOf<String>()
        if (need > ramMb * 0.8) return V("no", "incompatible. Model needs about ${need} MB, phone has ${ramMb} MB", basis)
        if (need > availMb) reasons += "only ${availMb} MB free, about ${need} MB needed. Close other apps"
        if (fileMb > ramMb * 0.45) reasons += "short context"
        measuredSecPerRecord?.let { if (it > 120) reasons += "slow (about ${it.toInt()} s per recording)" }
            ?: run { if (fileMb > 3500) reasons += "likely slow (over 3.5 GB)" }
        return if (reasons.isEmpty()) V("ok", "compatible", basis) else V("limited", "compatible with limitations - " + reasons.joinToString("; "), basis)
    }
    fun ru(kind: String?) = when (kind) { "ok" -> "compatible"; "limited" -> "compatible with limitations"; "no" -> "incompatible"; else -> "?" }
}

// ---- model download: resume + sha256 ------------------------------------------------------------------
object Download {
    /** Range header for a resumed download (null = start from zero) */
    fun range(have: Long) = if (have > 0) "bytes=$have-" else null
    /** after the server answers: 206 = continue appending, 200 = the server ignored Range, start over */
    fun appendMode(httpCode: Int, have: Long) = httpCode == 206 && have > 0
    fun hfFileUrl(repo: String, file: String): String {
        require(Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$").matches(repo)) { "invalid repository - $repo" }
        require(modelName(file)) { NAME_REFUSED }
        return "https://huggingface.co/$repo/resolve/main/" + java.net.URLEncoder.encode(file, "UTF-8").replace("+", "%20")
    }

    /** Use only a plain file name from models or models-search. A path from a model listing must
     *  never redirect a download outside Download/MCC/models. */
    private val MODEL_NAME = Regex("^[A-Za-z0-9._-]{1,200}\\.gguf$")
    const val NAME_REFUSED = "model filename must end in .gguf and contain only Latin letters, digits and ._-"
    fun modelName(file: String): Boolean = MODEL_NAME.matches(file)

    /** the download file and its “.part” directly inside [dir]; refused (IllegalArgumentException) when the name does
     *  not pass [modelName], when a symlink sits under either name (the stream would follow it, even a dangling one),
     *  or when a canonical path is not a child of [dir] */
    fun modelFiles(dir: java.io.File, file: String): Pair<java.io.File, java.io.File> {
        require(modelName(file)) { NAME_REFUSED }
        val d = dir.canonicalFile
        val part = java.io.File(dir, "$file.part"); val dst = java.io.File(dir, file)
        require(listOf(part, dst).none { java.nio.file.Files.isSymbolicLink(it.toPath()) }) { "symbolic link in place of model file - $file" }
        require(part.canonicalFile.parentFile == d && dst.canonicalFile.parentFile == d) { "model file outside models folder - $file" }
        return part to dst
    }
    fun ollamaTagsUrl(base: String) = base.trim().trimEnd('/').removeSuffix("/v1") + "/api/tags"
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    /** Return null on success and a reason otherwise. Missing expected digests mean verification was skipped. */
    fun verify(actual: String, expected: String?): String? = when {
        expected.isNullOrBlank() -> null
        !actual.equals(expected.trim(), ignoreCase = true) -> "Download corrupted (checksum mismatch). Model slot unchanged"
        else -> null
    }
}

// Apply file organisation plans with user selections, a journal and rollback.
data class PlanOp(val i: Int, val src: String, val dstDir: String, val dst: String, val reason: String, val by: String, val checked: Boolean)
/** [dropped]: ops of the server's reply that [FilesSort.confine] did not take, each with its English reason */
data class FilesPlan(val planId: String, val root: String, val folders: List<String>, val ops: List<PlanOp>, val basisRu: String, val modelError: String?,
                     val dropped: List<String> = emptyList())

/** what the app does with files; :fm implements it on real storage, the tests on a map */
interface FileOps {
    fun exists(path: String): Boolean
    fun mkdirs(path: String)
    fun move(src: String, dst: String)
    fun sha256(path: String): String?
}

object FilesSort {
    fun parse(o: JsonObject): FilesPlan {
        val p = o.obj("plan") ?: o
        return FilesPlan(p.str("plan_id").orEmpty(), p.str("target_root").orEmpty(),
            (p["folders"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList(),
            p.arr("ops").map { x -> PlanOp((x["i"] as? JsonPrimitive)?.intOrNull ?: 0, x.str("src").orEmpty(), x.str("dst_dir").orEmpty(),
                x.str("dst").orEmpty(), x.str("reason").orEmpty(), x.str("by").orEmpty(), (x["checked"] as? JsonPrimitive)?.booleanOrNull ?: true) },
            p.str("basis_ru").orEmpty(), p.str("model_error"))
    }

    /**
     * Treat all paths in the server response as untrusted. Keep only operations on files from [sent].
     * Rebuild each destination under [root] from the relative destination directory and original file name.
     * Ignore the root supplied by the server. Validate each path component with [badName].
     * Reject symbolic links and paths outside the canonical root.
     * [FilesPlan.dropped] lists the skipped operations and their reasons.
     */
    fun confine(plan: FilesPlan, root: String, sent: Set<String>, badName: (String) -> String?): FilesPlan {
        val base = root.trimEnd('/')
        val rootC = java.io.File(base).canonicalFile.toPath()
        val kept = mutableListOf<PlanOp>(); val dropped = mutableListOf<String>()
        for (o in plan.ops) {
            val name = o.src.substringAfterLast('/')
            val dir = o.dstDir.trimEnd('/')
            val dst = "$base/$dir/$name"
            val why = when {
                o.src !in sent -> "the app did not send this file"
                else -> dirProblem(dir, badName) ?: badName(name) ?: outside(base, rootC, dir, name)
            }
            if (why != null) dropped += "${o.src}: $why" else kept += o.copy(dstDir = dir, dst = dst)
        }
        return plan.copy(root = base, ops = kept, folders = kept.map { it.dstDir }.distinct().sorted(), dropped = dropped)
    }

    /** null = base/dir/name lies inside the canonical root [rootC] and no part of dir (nor the file) is a symlink; a
     *  dangling symlink is not resolved by the canonical path, so symlinks are refused by name, not only by canonical path */
    private fun outside(base: String, rootC: java.nio.file.Path, dir: String, name: String): String? {
        val parts = dir.split('/').runningReduce { a, b -> "$a/$b" } + "$dir/$name"
        if (parts.any { java.nio.file.Files.isSymbolicLink(java.io.File("$base/$it").toPath()) }) return "path “$dir” contains a symbolic link"
        val c = runCatching { java.io.File("$base/$dir/$name").canonicalFile.toPath() }.getOrNull()
        return if (c == null || c == rootC || !c.startsWith(rootC)) "folder “$dir” points outside $base" else null
    }

    /** null = [dir] is a relative folder of plain names (each passes [badName]); else the English reason */
    fun dirProblem(dir: String, badName: (String) -> String?): String? = when {
        dir.isBlank() -> "folder missing"
        dir.startsWith("/") -> "folder “$dir” is an absolute path"
        else -> dir.split('/').firstNotNullOfOrNull { s -> badName(s)?.let { "folder “$dir” - $it" } }
    }

    /** the user changed the folder of one op: recompute dst; '..' and absolute paths are refused */
    fun retarget(plan: FilesPlan, i: Int, dir: String): FilesPlan {
        val d = dir.trim().trim('/')
        require(d.isNotEmpty() && ".." !in d.split('/')) { "folder must be nonempty and exclude '..'" }
        return plan.copy(ops = plan.ops.map { if (it.i == i) it.copy(dstDir = d, dst = plan.root + "/" + d + "/" + it.src.substringAfterLast('/')) else it },
            folders = (plan.ops.map { if (it.i == i) d else it.dstDir }).distinct().sorted())
    }

    data class Applied(val journal: List<String>, val moved: Int, val skipped: List<String>, val error: String? = null)

    /** apply only the checked ops; every move journaled (JSONL: plan, src, dst, sha256, time). Never deletes.
     *  Since 0.8.1 each journal line goes to [sink] for durable storage before its move. A failed move gets a
     *  "move_failed" line and stops the run, so every move done so far has a rollback record on disk.
     *  If the destination is taken, [freeName] finds a free name in the same folder. The move (a rename) would replace
     *  a file, so the place is checked again right before it: one taken since stays as it is, the op gets a
     *  "move_failed" line (rollback leaves it alone) and is named in skipped, the run goes on. */
    fun apply(plan: FilesPlan, ops: FileOps, sink: (String) -> Unit = {}, nowIso: () -> String): Applied {
        val j = mutableListOf<String>(); val skipped = mutableListOf<String>(); var n = 0
        for (o in plan.ops.filter { it.checked }) {
            if (!ops.exists(o.src)) { skipped += "file ${o.src} no longer exists"; continue }
            val dst = freeName(o.dst) { ops.exists(it) }
            val sha = ops.sha256(o.src)
            val line = buildJsonObject { put("at", nowIso()); put("plan_id", plan.planId); put("op", "move"); put("src", o.src); put("dst", dst)
                put("sha256", sha ?: ""); put("reason", o.reason) }.toString()
            sink(line); j += line
            try {
                ops.mkdirs(dst.substringBeforeLast('/'))
                if (ops.exists(dst)) {
                    val taken = buildJsonObject { put("at", nowIso()); put("plan_id", plan.planId); put("op", "move_failed"); put("src", o.src); put("dst", dst)
                        put("reason", "destination taken before move") }.toString()
                    runCatching { sink(taken) }; j += taken
                    skipped += "kept ${o.src} in place because “$dst” was taken before the move"
                } else { ops.move(o.src, dst); n++ }
            } catch (e: Exception) {
                val failed = buildJsonObject { put("at", nowIso()); put("plan_id", plan.planId); put("op", "move_failed"); put("src", o.src); put("dst", dst) }.toString()
                runCatching { sink(failed) }; j += failed
                return Applied(j, n, skipped, "${o.src}: ${e.message ?: "move failed"}")
            }
        }
        return Applied(j, n, skipped)
    }

    /** Return [dst] if free or “name (k).ext” in the same folder. Extract the suffix from the file name
     *  only. A dot in a parent folder once sent /tmp/x.y/selected/inbox/README to /tmp/x (1).
     *  A name that starts with a dot (.env) has no extension: “.env (1)”. */
    private fun freeName(dst: String, taken: (String) -> Boolean): String {
        val cut = dst.lastIndexOf('/') + 1
        val dir = dst.substring(0, cut); val name = dst.substring(cut)
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var c = dst; var k = 1
        while (taken(c)) { c = "$dir$base ($k)$ext"; k++ }
        return c
    }

    /** Undo moves in reverse order. Identify and preserve files whose hash changed. */
    fun rollback(journal: List<String>, planId: String, ops: FileOps, nowIso: () -> String): Applied {
        val out = mutableListOf<String>(); val skipped = mutableListOf<String>(); var n = 0
        val lines = journal.mapNotNull { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        val failed = lines.filter { it.str("plan_id") == planId && it.str("op") == "move_failed" }.map { it.str("src") to it.str("dst") }.toSet()
        lines.filter { it.str("plan_id") == planId && it.str("op") == "move" && (it.str("src") to it.str("dst")) !in failed }.reversed().forEach { e ->
                val src = e.str("src")!!; val dst = e.str("dst")!!
                when {
                    !ops.exists(dst) -> skipped += "missing file at $dst"
                    ops.exists(src) -> skipped += "file already exists at original location $src"
                    !e.str("sha256").isNullOrEmpty() && ops.sha256(dst) != e.str("sha256") -> skipped += "kept $dst because it changed after sorting"
                    else -> { ops.mkdirs(src.substringBeforeLast('/'))
                        // Check again immediately before moving. Leave any new occupant untouched.
                        if (ops.exists(src)) { skipped += "file already exists at original location $src" }
                        else { ops.move(dst, src); n++
                            out += buildJsonObject { put("at", nowIso()); put("plan_id", planId); put("op", "rollback"); put("src", dst); put("dst", src) }.toString() } }
                }
            }
        return Applied(out, n, skipped)
    }
}

// ---- service watchdog: retries, then sound + vibration -------------------------------------------------
object Watchdog {
    val BACKOFF_S = listOf(15L, 30L, 60L, 120L, 300L)
    const val ALARM_AFTER = 3
    data class Step(val waitS: Long, val alarm: Boolean, val text: String)
    fun next(failures: Int, what: List<String>): Step {
        val w = BACKOFF_S[minOf(failures, BACKOFF_S.size - 1)]
        val alarm = failures + 1 >= ALARM_AFTER
        return Step(w, alarm, if (what.isEmpty()) "all services running" else "failed to start ${what.joinToString(", ")}. Retrying in $w s" +
            if (alarm) " (sound and vibration after ${failures + 1} consecutive failures)" else "")
    }
}

// ---- no-call templates: work without a model, no jokes in errors ---------------------------------------
object NoCall {
    val TONES = listOf("mixed" to "Mixed", "playful" to "Playful", "straight" to "Serious")
    val CHOICES = listOf("make_task" to "Create task", "append" to "Add to task", "note" to "Save as note", "nothing" to "Nothing")
    fun question(fact: String, tone: String, seed: Int): String {
        val straight = "Recorded “$fact”. What would you like to do with it?"
        val playful = listOf("Noted “$fact”. Make it a task or just sigh together?",
            "Recorded “$fact”. Is this an action item or an observation?")
        return when (tone) { "straight" -> straight; "playful" -> playful[Math.floorMod(seed, playful.size)]
            else -> if (Math.floorMod(seed, 2) == 0) straight else playful[Math.floorMod(seed / 2, playful.size)] }
    }
}

/** In persistent context mode, request context-compress and display the updated counters reported by the bridge. */
object ContextCompress {
    /** Offer compression only for persistent contexts. Per-task contexts start clean. */
    fun offered(mode: String): Boolean = mode == "keep"
    fun okLine(o: JsonObject): String {
        val r = o["result"] as? JsonObject
        val before = (r?.get("tokens_before") as? JsonPrimitive)?.intOrNull
        val after = (r?.get("tokens_after") as? JsonPrimitive)?.intOrNull
        val left = ((o["context"] as? JsonObject)?.get("remaining") as? JsonObject)?.get("left_pct")?.jsonPrimitive?.contentOrNull
        if (before == null || after == null) return "context compressed"
        return "context compressed from $before to $after tokens" + (left?.let { ". $it% of context window free" } ?: "")
    }
}

/** One numbered entry in the list returned by models or models-search, including file details, compatibility and license information. */
data class ModelRow(val n: Int, val file: String, val repo: String?, val bytes: Long?, val present: Boolean, val verdict: String?,
                    val verdictRu: String, val basis: String, val url: String?, val sha256: String?, val license: String,
                    val licenseSeparate: Boolean, val licenseUrl: String?, val licenseNote: String?, val path: String?)

object Models {
    fun parse(o: JsonObject): List<ModelRow> = (o.arr("models").ifEmpty { o.arr("results") }).map { r ->
        val l = r.obj("license")
        ModelRow((r["n"] as? JsonPrimitive)?.intOrNull ?: 0, r.str("file").orEmpty(), r.str("repo"), (r["bytes"] as? JsonPrimitive)?.longOrNull,
            (r["present"] as? JsonPrimitive)?.booleanOrNull ?: false, r.str("verdict"), r.str("verdict_ru") ?: PhoneVerdict.ru(r.str("verdict")),
            r.str("basis") ?: "estimated", r.str("url"), r.str("sha256"), l?.str("name") ?: "licence unspecified",
            (l?.get("separate") as? JsonPrimitive)?.booleanOrNull ?: true, l?.str("url"), l?.str("note"), r.str("path"))
    }
    /** Normalise older benchmark wording to the current three verdicts. */
    fun clean(text: String) = text.replace("barely works", "compatible with limitations")
}
