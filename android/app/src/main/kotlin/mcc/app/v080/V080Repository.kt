package mcc.app.v080

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mcc.app.data.ExecOp
import mcc.app.data.Settings
import mcc.core.exec.Exec3111
import mcc.core.exec.ExecClient
import mcc.core.exec.ExecCommand
import mcc.core.mcc.InvalidCommandArgument
import mcc.core.mcc.MccResult
import mcc.core.v080.Cloud
import mcc.core.v080.Download
import mcc.core.v080.Help
import mcc.core.v080.HelpMapFile
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Manage bridge commands, help, cloud access, resumable downloads and the error log.
 * Keep the cloud key in the Android Keystore and expose operation progress to the UI.
 */
class V080Repository(private val ctx: Context, private val scope: CoroutineScope, private val exec: ExecClient,
                     private val settings: Settings, private val say: (String) -> Unit) {
    val ops = MutableStateFlow<Map<String, ExecOp>>(emptyMap())
    /** the last JSON answer per op key (screens render from here) */
    val results = MutableStateFlow<Map<String, JsonObject>>(emptyMap())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 16)

    fun op(key: String) = ops.value[key] ?: ExecOp()
    private fun set(key: String, o: ExecOp) { ops.value = ops.value + (key to o) }
    fun emit(s: String) { messages.tryEmit(s); say(s) }

    /** one MCC 3.1.11 call from a tap; the answer is kept under [key], the line says what came out */
    fun call(key: String, running: String, c: () -> Exec3111, ok: (JsonObject) -> String = { "done" }): Job =
        raw(key, running, { exec.b3111(c()) }, ok)

    /** Export only approved app logs, exclude ideas and honor the upload opt-in. */
    val github by lazy { GitHubSecret(ctx) }

    fun sendLogs(): Job = raw("logs", "Collecting logs and removing secrets…", {
        val gh = github
        val own = listOfNotNull(gh.token())
        val viaApp = gh.uploadOn && gh.repo.isNotBlank() && own.isNotEmpty()
        // Write the local archive in the app and report write failures.
        val (arch, appMsg) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            // Use the sole allowlist. Exclude idea contents and logcat.
            val sb = StringBuilder(mcc.core.logs.AppLogExport.build(ctx.filesDir))
            val ts = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
            val name = "mcc-app-logs-$ts.txt"
            val body = mcc.core.logs.LogRedact.text(sb.toString(), own).toByteArray()
            val dirs = listOfNotNull(File(mcc.core.audio.RecordingStorage.SHARED_DIR), ctx.getExternalFilesDir("logs"), File(ctx.filesDir, "logs-out"))
            val r = mcc.core.logs.LocalLogArchive.write(dirs, name, body)
            r to (if (!viaApp || !r.ok) null else mcc.core.logs.GitHubLogs.upload(true, gh.repo, own.first(), name, body, ::httpCall).second)
        }
        if (!arch.ok) return@raw MccResult.Fail(arch.error!!)
        // Without configured GitHub settings, Termux only creates a local archive. Explain upload refusal.
        val termux = if (appMsg != null) null else exec.b3111(Exec3111("logs", opts = emptyMap(), byUser = true))
        val tMsg = when (termux) {
            is MccResult.Ok -> ((termux.value.value?.get("upload") as? JsonObject)?.get("message") as? kotlinx.serialization.json.JsonPrimitive)?.content
            else -> null
        }
        val msg = mcc.core.logs.LocalLogArchive.message(arch, appMsg ?: tMsg, (termux as? MccResult.Fail)?.message)
        MccResult.Ok(mcc.core.exec.ExecReply(rc = 0, ok = true, mcc = null, bridge = null, error = null,
            value = buildJsonObject { put("upload", buildJsonObject { put("message", msg) }) }))
    }) { o -> ((o["upload"] as? JsonObject)?.get("message") as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "archive ready on phone" }

    private fun httpCall(m: String, u: String, body: String?): Pair<Int, String> {
        val tok = github.token() ?: return 401 to ""
        val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
        return try {
            c.requestMethod = m; c.connectTimeout = 15000; c.readTimeout = 30000
            c.setRequestProperty("Authorization", "Bearer $tok"); c.setRequestProperty("Accept", "application/vnd.github+json")
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            code to runCatching { (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "" }.getOrDefault("")
        } catch (e: java.io.IOException) { 0 to "" } finally { c.disconnect() }
    }

    /** a second tap on the same button while its action runs starts nothing (mcc.app.data.OneAtATime) */
    private val once = mcc.app.data.OneAtATime()

    /** any JSON-returning MCC call with the same progress / result / error-journal handling */
    fun raw(key: String, running: String, c: suspend () -> MccResult<mcc.core.exec.ExecReply<JsonObject>>, ok: (JsonObject) -> String = { "done" }): Job =
        once.launch(key, running) {
            set(key, ExecOp(running = running)); emit(running)
            scope.launch {
                val o = try {
                    when (val r = c()) {
                        is MccResult.Ok -> { val v = r.value.value ?: JsonObject(emptyMap()); results.value = results.value + (key to v); ExecOp(message = ok(v)) }
                        is MccResult.Fail -> ExecOp(message = r.message, error = true, detail = r.detail).also { journalError(running, r.message) }
                    }
                } catch (e: InvalidCommandArgument) { ExecOp(message = "$running: ${e.message}", error = true) }
                set(key, o); emit(o.message ?: "")
            }
        }

    // Track the stage, elapsed time and retry status of each card job.
    fun cardQueue() = raw("queue", "Reading card queue…", { exec.cardQueue() }) { o ->
        val q = o["queue"] as? JsonObject
        if (q == null) "no queue data" else "queued · ${q["waiting"] ?: 0}, in progress · ${q["composing"] ?: 0}, failed · ${q["failed"] ?: 0}" }
    fun cardRetry(id: String) = raw("queue_retry", "Retrying $id in queue…", { exec.cardRetry(id) }) { "requeued · $id" }

    /** local (no MCC) action with a progress line and a result line */
    fun local(key: String, running: String, block: suspend () -> String): Job =
        once.launch(key, running) {
            set(key, ExecOp(running = running)); emit(running)
            scope.launch {
                val o = try { ExecOp(message = withContext(Dispatchers.IO) { block() }) }
                catch (e: Exception) { journalError(running, e.message ?: e.javaClass.simpleName); ExecOp(message = "$running: ${e.message ?: "error"}", error = true) }
                set(key, o); emit(o.message ?: "")
            }
        }

    // ---- help map -------------------------------------------------------------------------------------
    val help: HelpMapFile by lazy { Help.parse(ctx.assets.open("help.json").bufferedReader().readText()) }
    val helpOpen = MutableStateFlow<String?>(null)
    fun openHelp(id: String) { helpOpen.value = id }
    fun closeHelp() { helpOpen.value = null }

    /** Write the help map to Download/MCC before importing it in Termux. */
    fun exportHelpMap() = local("help_export", "Exporting help map to ${ExecCommand.SHARED_DIR}…") {
        val dir = File(ExecCommand.SHARED_DIR)
        // a random part in the name and a new file (mcc.core.v080.HandOff), never one another app put there first
        val f = runCatching { mcc.core.v080.HandOff.create(dir, "mcc-help-map-${help.appVersion}", ".json").also { it.writeText(Help.export(help)) } }
            .getOrElse { throw IllegalStateException("cannot access ${dir.path} · ${it.message}") }
        call("help_import", "Sending help map to Termux…", { Exec3111("help-import", opts = mapOf("file" to f.path), byUser = true) }) { "Help map sent to Termux" }
        "file ${f.name} saved"
    }

    // Error log and monitoring.
    private val errFile get() = File(ctx.filesDir, "errors.jsonl")
    fun journalError(stage: String, msg: String) {
        runCatching { errFile.appendText(buildJsonObject { put("at", Instant.now().toString()); put("stage", stage); put("error", msg.take(400)) }.toString() + "\n") }
    }
    fun appErrors(n: Int = 100): List<JsonObject> = runCatching { errFile.readLines().takeLast(n).mapNotNull { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }.reversed() }.getOrDefault(emptyList())

    // ---- cloud gateway --------------------------------------------------------------------------------------
    private val alias = "mcc_cloud_key"
    private fun aes(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }
    fun hasKey() = settings.cloudKeyBlob != null
    /** the key is encrypted with an AES key that never leaves the Android Keystore; never logged, never shown */
    fun saveKey(key: String): String = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, aes())
        settings.cloudKeyBlob = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(key.trim().toByteArray()), Base64.NO_WRAP)
        "encrypted key saved using Android Keystore and hidden from view"
    } catch (e: Exception) { "Android Keystore unavailable · ${e.javaClass.simpleName}. Key not saved" }
    fun forgetKey(): String { settings.cloudKeyBlob = null; return "key removed" }
    private fun key(): String? = settings.cloudKeyBlob?.let { b -> runCatching {
        val (iv, ct) = b.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, iv)); String(c.doFinal(ct))
    }.getOrNull() }

    fun cloudConfig() = Cloud.Config(settings.cloudUrl, settings.cloudModel, settings.cloudStages, settings.cloudConsent, hasKey())
    private val cloudJournal get() = File(ctx.filesDir, "cloud-journal.jsonl")
    fun cloudJournal(n: Int = 50) = runCatching { cloudJournal.readLines().takeLast(n).reversed() }.getOrDefault(emptyList())

    /** one OpenAI-compatible call; journaled (what, where, sizes, result; never the key or the text) */
    private fun chat(stage: String, body: String): String {
        val cfg = cloudConfig()
        Cloud.allowed(cfg, stage)?.let { throw IllegalStateException(it) }
        val t0 = System.currentTimeMillis()
        try {
            val url = Cloud.chatUrl(cfg.baseUrl)
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 180000
            c.setRequestProperty("Content-Type", "application/json")
            Cloud.bearer(url, ::key)?.let { c.setRequestProperty("Authorization", it) }   // the key only over https
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) throw IllegalStateException("cloud response $code · ${text.take(160)}")
            val ans = Cloud.parseAnswer(text) ?: throw IllegalStateException("cloud response differs from OpenAI format")
            cloudJournal.appendText(Cloud.journalLine(Instant.now().toString(), stage, cfg.baseUrl, cfg.model, body.length, true, System.currentTimeMillis() - t0) + "\n")
            return ans
        } catch (e: Exception) {
            cloudJournal.appendText(Cloud.journalLine(Instant.now().toString(), stage, cfg.baseUrl, cfg.model, body.length, false, System.currentTimeMillis() - t0, e.message?.take(160)) + "\n")
            throw e
        }
    }

    fun cloudTest() = local("cloud_test", "Checking cloud connection…") {
        val cfg = cloudConfig()
        Cloud.checkUrl(cfg.baseUrl)?.let { return@local "Cloud · $it" }
        if (cfg.model.isBlank()) return@local "Select a cloud model"
        val a = chat("card", Cloud.body(cfg.model, "Reply with one word.", "Say “working”", 10))
        "Cloud response · ${a.take(60)}"
    }

    /** “Compose in the cloud”: card-prompt -> the cloud (each request) -> card-ingest --file (user's tap) */
    fun cloudCard(id: String) = local("cloudcard:$id", "Generating card in cloud…") {
        Cloud.allowed(cloudConfig(), "card")?.let { return@local "Cloud · $it" }
        val p = when (val r = exec.b3111(Exec3111("card-prompt", id))) { is MccResult.Ok -> r.value.value?.get("prompt") as? JsonObject
            is MccResult.Fail -> return@local r.message } ?: return@local "MCC returned no model task"
        // Recheck before sending. Reject responses missing the kind field, including legacy responses.
        if (!Cloud.cardKindAllowed(p)) return@local "Cloud · " + Cloud.IDEA_REFUSED
        val reqs = (p["requests"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val t0 = System.currentTimeMillis()
        val contents = reqs.map { chat("card", Cloud.bodyFromRequest(settings.cloudModel, it)) }
        // a random part in the name and a new file (mcc.core.v080.HandOff), never one another app put there first
        val f = mcc.core.v080.HandOff.create(File(ExecCommand.SHARED_DIR), "cloud-reply-${id.filter { it.isLetterOrDigit() || it in "-_." }}", ".json")
        f.writeText(Cloud.cardReply(Cloud.provider(settings.cloudUrl), settings.cloudModel, contents,
            (p["sha256"] as? JsonPrimitive)?.contentOrNull, System.currentTimeMillis() - t0))
        when (val r = exec.b3111(Exec3111("card-ingest", id, mapOf("file" to f.path), byUser = true))) {
            is MccResult.Ok -> "card generated in cloud (${contents.size} requests, ${(System.currentTimeMillis() - t0) / 1000} s)"
            is MccResult.Fail -> r.message
        }
    }

    // ---- model download: resume + sha256, into Download/MCC/models ------------------------------------------
    val download = MutableStateFlow<Pair<String, Long>?>(null)
    fun downloadModel(url: String, file: String, sha: String?, slot: String?, repo: String?, license: String?) =
        local("download", "Downloading $file (resuming if interrupted)…") {
            // the name comes from a reply; one plain .gguf name inside models/, checked before anything is opened
            val dir = File(ExecCommand.SHARED_DIR, "models")
            val (part, dst) = Download.modelFiles(dir, file)
            dir.mkdirs()
            val have = if (part.exists()) part.length() else 0L
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 60000
            Download.range(have)?.let { c.setRequestProperty("Range", it) }
            val code = c.responseCode
            if (code !in listOf(200, 206)) throw IllegalStateException("server returned $code")
            val append = Download.appendMode(code, have)
            var got = if (append) have else 0L
            c.inputStream.use { inp -> java.io.FileOutputStream(part, append).use { out ->
                val buf = ByteArray(1 shl 16); while (true) { val n = inp.read(buf); if (n < 0) break; out.write(buf, 0, n); got += n
                    if (got % (8 shl 20) < n) download.value = file to got } } }
            val md = MessageDigest.getInstance("SHA-256"); part.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
            val actual = Download.hex(md.digest())
            Download.verify(actual, sha)?.let { throw IllegalStateException(it) }
            part.renameTo(dst); download.value = null
            if (slot != null) call("install", "Installing in slot $slot…", { Exec3111("model-install", opts = buildMap {
                put("slot", slot); put("file", dst.path); put("sha256", actual); repo?.let { put("repo", it) }; license?.let { put("license", it) } }, byUser = true) }) { "model in slot $slot" }
            "Downloaded $file. Integrity check · " + if (sha.isNullOrBlank()) "skipped (no reference)" else "matched"
        }

    /** Use existing GGUF files directly in Download. */
    fun ownGguf(): List<File> = listOf(File("/storage/emulated/0/Download"), File(ExecCommand.SHARED_DIR, "models"))
        .flatMap { d -> d.listFiles()?.filter { it.isFile && it.name.endsWith(".gguf") }.orEmpty() }

    /** Ollama on the phone (Termux) through its OpenAI-compatible endpoint: list of local models */
    fun ollamaTags() = local("ollama", "Reading Ollama models at 127.0.0.1:11434…") {
        // Explain the connection error without the raw socket message. Ollama is optional for GGUF use.
        val o = try {
            val c = URL(Download.ollamaTagsUrl("http://127.0.0.1:11434")).openConnection() as HttpURLConnection
            c.connectTimeout = 3000; c.readTimeout = 5000
            Json.parseToJsonElement(c.inputStream.bufferedReader().readText()).jsonObject
        } catch (e: Exception) { journalError("ollama", e.message ?: e.javaClass.simpleName); return@local mcc.core.v080.OllamaExplain.explain(e) }
        val names = (o["models"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.get("name")?.let { n -> (n as JsonPrimitive).content } }.orEmpty()
        if (names.isEmpty()) "Ollama running without models (ollama pull …)" else "Ollama: " + names.joinToString(", ")
    }

    // ---- “Organize files”: the list -> MCC plan -> the user's checkboxes -> apply / rollback ----------------
    val plan = MutableStateFlow<mcc.core.v080.FilesPlan?>(null)
    private val filesJournal get() = File(ctx.filesDir, "files-journal.jsonl")
    fun proposePlan(dir: String, useCloudVision: Boolean) = local("files_plan", "Listing files and requesting a plan…") {
        val root = File(dir)
        val files = root.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.take(300).orEmpty()
        if (files.isEmpty()) return@local "no files in ${root.path}"
        val list = mcc.core.v080.HandOff.create(File(ExecCommand.SHARED_DIR), "files", ".json")   // a name nobody can guess, never over an existing file
        list.writeText(buildJsonObject {
            put("target_root", root.path); put("vision", useCloudVision)
            put("files", buildJsonArray { files.forEach { f -> add(buildJsonObject { put("path", f.path); put("name", f.name); put("size", f.length())
                put("mtime", Instant.ofEpochMilli(f.lastModified()).toString()) }) } })
        }.toString())
        when (val r = exec.b3111(Exec3111("files-plan", opts = mapOf("file" to list.path, "dst" to root.path)))) {
            is MccResult.Ok -> { val p = planFrom(r.value.value ?: JsonObject(emptyMap()), root, files); plan.value = p
                "plan · ${p.ops.size} files, ${p.folders.size} folders (${p.basisRu.ifBlank { "by metadata" }})" +
                    (p.dropped.takeIf { it.isNotEmpty() }?.let { ", excluded from reply · ${it.size} · " + it.first() } ?: "") }
            is MccResult.Fail -> r.message
        }
    }
    fun applyPlan() = local("files_apply", "Moving selected files…") {
        val p = plan.value ?: return@local "No plan. Tap Suggest plan."
        // Append each journal record and sync it to disk before moving the file.
        val a = applyJournaled(p, RealFiles, filesJournal)
        (a.error?.let { "stopped on error · $it · " } ?: "") + "moved ${a.moved}" + (a.skipped.takeIf { it.isNotEmpty() }?.let { ", skipped ${it.size} · " + it.first() } ?: "")
    }
    fun rollbackPlan() = local("files_rollback", "Rolling back plan…") {
        val p = plan.value?.planId ?: lastPlanId() ?: return@local "Nothing to undo. Organization log empty."
        val r = mcc.core.v080.FilesSort.rollback(runCatching { filesJournal.readLines() }.getOrDefault(emptyList()), p, RealFiles) { Instant.now().toString() }
        filesJournal.appendText(r.journal.joinToString("") { "$it\n" })
        "restored ${r.moved}" + (r.skipped.takeIf { it.isNotEmpty() }?.let { ", kept ${it.size} · " + it.first() } ?: "")
    }
    companion object {
        /** The production sync function. A test may wrap it to observe
         *  the order (it still calls FileDescriptor.sync), production never changes it */
        internal var fdSync: (java.io.FileDescriptor) -> Unit = { it.sync() }
        /** Flush one journal entry to disk before the caller moves a file. Tests can supply [sync].
         *  The default [fdSync] calls FileDescriptor.sync. */
        internal fun appendDurable(f: File, line: String, sync: (java.io.FileDescriptor) -> Unit = { fdSync(it) }) {
            java.io.FileOutputStream(f, true).use { o -> o.write((line + "\n").toByteArray(Charsets.UTF_8)); o.flush(); sync(o.fd) }
        }
        /** Apply a plan and persist each move in the journal. */
        internal fun applyJournaled(p: mcc.core.v080.FilesPlan, ops: mcc.core.v080.FileOps, journal: File) =
            mcc.core.v080.FilesSort.apply(p, ops, { line -> appendDurable(journal, line) }) { Instant.now().toString() }
        /** the server's plan, held to the files the app sent from [root] and to [root] itself (FilesSort.confine
         *  with the file manager's own name rule); [proposePlan] keeps only this */
        internal fun planFrom(reply: JsonObject, root: File, sent: List<File>): mcc.core.v080.FilesPlan =
            mcc.core.v080.FilesSort.confine(mcc.core.v080.FilesSort.parse(reply), root.path, sent.map { it.path }.toSet()) { mcc.fm.FileOps.badName(it) }
    }
    private fun lastPlanId() = runCatching { filesJournal.readLines().lastOrNull()?.let { Json.parseToJsonElement(it).jsonObject["plan_id"]?.let { p -> (p as JsonPrimitive).content } } }.getOrNull()
    fun filesJournalLines() = runCatching { filesJournal.readLines().takeLast(50).reversed() }.getOrDefault(emptyList())
    /** Restore by moving from .MCC-Trash under the shared storage root. */
    /** Apply each app trash folder’s configured retention when cleaning on request. */
    fun purgeAppTrash(kind: String, ideas: mcc.core.ideas.IdeaStore): Job {
        val running = "Cleanup · " + (mcc.core.v080.TrashKinds.ALL[kind] ?: kind) + "..."
        return once.launch("trashkind", running) {
            set("trashkind", ExecOp(running = running)); emit(running)
            scope.launch {
                val days = mcc.core.v080.TrashPeriod.daysOf(kind)
                val msg = runCatching {
                    when (kind) {
                        "ideas" -> ideas.purgeExpired(days).let { (p, f) -> "idea trash · deleted $p, current $f (retention $days days)" + closedNote(ideas) }
                        "files" -> mcc.fm.FileOps { listOf("/storage/emulated/0") }.purgeExpired(days).getOrThrow()
                            .let { (p, f, u) -> "file trash · deleted $p, current $f, undated $u (retention $days days)" }
                        else -> error("unknown app trash folder · $kind")
                    }
                }.getOrElse { "cleanup failed · " + (it.message ?: it.javaClass.simpleName) }
                set("trashkind", ExecOp(message = msg)); emit(msg)
            }
        }
    }

    /** Explain that encrypted retention is unreadable while the vault is locked. */
    private fun closedNote(ideas: mcc.core.ideas.IdeaStore): String =
        runCatching { ideas.unreadableCount() }.getOrDefault(0).takeIf { it > 0 }
            ?.let { ", unread $it. Open the locked vault to clean up trash." } ?: ""

    /** Defer enabled idea cleanup until the vault unlocks. */
    fun purgeIdeasAfterVaultOpen(ideas: mcc.core.ideas.IdeaStore): Job? {
        if (!mcc.core.v080.TrashPeriod.autoOf("ideas")) return null
        return scope.launch(Dispatchers.IO) {
            val d = mcc.core.v080.TrashPeriod.daysOf("ideas")
            runCatching { ideas.purgeExpired(d) }
                .onSuccess { (p, _) -> if (p > 0) emit("idea trash · deleted $p on unlock (retention $d days)") }
                .onFailure { emit("idea trash · cleanup failed on unlock · " + (it.message ?: it.javaClass.simpleName)) }
        }
    }

    /** Read MCC automatic cleanup flags from the server and return the applied count. */
    @Volatile var serverAutoRev = 0; private set
    fun loadServerAuto(): Job = scope.launch(Dispatchers.IO) {
        val r = exec.b3111(Exec3111("trash-kinds"))
        if (r is MccResult.Ok) r.value.value?.let { if (mcc.core.v080.TrashPeriod.applyServerAuto(it) > 0) serverAutoRev++ }
    }

    /** Last startup cleanup result. Null means no run yet. */
    @Volatile var lastAutoPurge: Map<String, String>? = null; private set
    /** At startup, clean eligible app trash only with the corresponding opt-in. */
    fun autoPurgeAppTrash(ideas: mcc.core.ideas.IdeaStore): Job = scope.launch(Dispatchers.IO) {
        lastAutoPurge = mcc.core.v080.AppTrashAuto.run(mapOf(
            "ideas" to mcc.core.v080.AppTrashAuto.job { d: Int -> ideas.purgeExpired(d).let { (p, f) -> "deleted $p, current $f (retention $d days)" + closedNote(ideas) } },
            "files" to mcc.core.v080.AppTrashAuto.job { d: Int -> mcc.fm.FileOps { listOf("/storage/emulated/0") }.purgeExpired(d).getOrThrow()
                .let { (p, f, u) -> "deleted $p, current $f, undated $u (retention $d days)" } },
        ), ::trashAccess, automationLog)
        lastAutoPurge?.get("files")?.takeIf { it == mcc.core.v080.AppTrashAuto.NO_ACCESS }?.let { android.util.Log.w("MCC", "file trash · $it") }
    }

    /** Report NO_ACCESS when file trash lacks All files access. */
    fun trashAccess(kind: String): Boolean = kind !in mcc.core.v080.AppTrashAuto.NEEDS_STORAGE || mcc.app.files.FmEnv.allFiles(ctx)

    /** When automatic cleanup is off, ask before removing expired entries. */
    val pendingTrash = MutableStateFlow<List<mcc.core.v080.TrashPending.Request>>(emptyList())
    fun checkPendingTrash(ideas: mcc.core.ideas.IdeaStore): Job = scope.launch(Dispatchers.IO) {
        if (settings.automateAll) {   // Automate everything logs the outcome without displaying a prompt.
            pendingTrash.value = emptyList(); automationLog.decision("Automate everything is on. Skipped trash cleanup prompt."); return@launch }
        val TP = mcc.core.v080.TrashPeriod
        val counts = linkedMapOf<String, Int>()
        if (!TP.autoOf("ideas")) runCatching { counts["ideas"] = ideas.expiredCount(TP.daysOf("ideas")) }
        if (!TP.autoOf("files")) mcc.fm.FileOps { listOf("/storage/emulated/0") }.expiredCount(TP.daysOf("files")).getOrNull()?.let { counts["files"] = it }
        val r = runCatching { exec.b3111(Exec3111("trash-kinds")) }.getOrNull()
        if (r is MccResult.Ok) r.value.value?.let { TP.applyServerAuto(it); counts += mcc.core.v080.TrashPending.fromServer(it) }
        pendingTrash.value = mcc.core.v080.TrashPending.requests(counts)
        pendingTrash.value.forEach { emit(it.text) }
    }
    /** When approved, remove only expired entries from this trash folder. Otherwise retain all. */
    fun resolvePendingTrash(req: mcc.core.v080.TrashPending.Request, clean: Boolean, ideas: mcc.core.ideas.IdeaStore) {
        pendingTrash.value = pendingTrash.value.filter { it.kind != req.kind }
        if (!clean) { emit(req.ru + " · kept, nothing deleted"); return }
        if (req.kind in mcc.core.v080.TrashKinds.MCC) call("trashkind", req.ru + " · cleaning…",
            { Exec3111("trash-clean", null, mapOf("kind" to req.kind), byUser = true) }) { o -> req.ru + ": " + mcc.core.v080.TrashKinds.cleanedRu(o) }
        else purgeAppTrash(req.kind, ideas)
    }

    /** Return null on success or an error so the UI can roll back the server switch. */
    suspend fun trashAutoOnServer(kind: String, on: Boolean): String? = withContext(Dispatchers.IO) {
        val r = exec.b3111(Exec3111("trash-auto", if (on) "on" else "off", mapOf("kind" to kind), byUser = true))
        if (r is MccResult.Ok) { mcc.core.v080.TrashPeriod.setAuto(kind, on); null } else r.toString().take(200)
    }

    /** Keep the automation log local in filesDir. */
    val automationLog by lazy { mcc.core.v080.AutomationLog(File(ctx.filesDir, mcc.core.v080.AutomationLog.FILE)) }
    val automationRev = MutableStateFlow(0)

    /** Set each automation action and propagate server flags. Record failures and continue with the next step. */
    fun setAutomateAll(on: Boolean): Job = scope.launch(Dispatchers.IO) {
        val AA = mcc.core.v080.AutomateAll
        val serverSet: suspend (mcc.core.v080.AutomateAll.Action, Boolean) -> String = { a, v ->
            val r = exec.b3111(Exec3111("trash-auto", if (v) "on" else "off", mapOf("kind" to a.kind), byUser = true))
            if (r is MccResult.Ok) "saved" else error(r.toString().take(200)) }
        if (!on) {
            settings.automateAll = false
            automationLog.decision("You turned off Automate everything. Prompts are back on.")
            // Restore earlier switch values from the PREV_KEY snapshot.
            val prev = AA.decode(settings.automatePrev)
            val acts = AA.restore(automationLog, prev) { a, v -> settings.setTrashAuto(a.kind, v) }
            mcc.core.v080.AutomationRunner(automationLog).run(acts.filter { mcc.core.v080.TrashPeriod.ownerOf(it.kind) == "server" }.map { a ->
                mcc.core.v080.AutomationRunner.Step("server · ${a.key} ${if (prev[a.key] == true) "on" else "off"}") { serverSet(a, prev[a.key] == true) } })
            settings.automatePrev = null
            automationRev.value++; return@launch
        }
        if (!settings.automateAll || settings.automatePrev == null) settings.automatePrev = AA.encode(AA.snapshot { a -> settings.trashAuto(a.kind) })
        settings.automateAll = true
        val acts = AA.enable(automationLog) { a -> settings.setTrashAuto(a.kind, true) }
        mcc.core.v080.AutomationRunner(automationLog).run(acts.filter { mcc.core.v080.TrashPeriod.ownerOf(it.kind) == "server" }.map { a ->
            mcc.core.v080.AutomationRunner.Step("server · ${a.key} on") { serverSet(a, true) } })
        pendingTrash.value = emptyList(); automationRev.value++
    }

    /** Log each automated startup step and failure. Report counts without private data. */
    fun runAutomatedStart(ideas: mcc.core.ideas.IdeaStore): Job = scope.launch(Dispatchers.IO) {
        mcc.core.v080.AutomationRunner(automationLog).run(mcc.core.v080.AppTrashAuto.steps(automationLog, mapOf(
            "ideas" to mcc.core.v080.AppTrashAuto.job { d: Int -> ideas.purgeExpired(d).let { (p, f) -> "deleted $p, current $f (retention $d days)" + closedNote(ideas) } },
            "files" to mcc.core.v080.AppTrashAuto.job { d: Int -> mcc.fm.FileOps { listOf("/storage/emulated/0") }.purgeExpired(d).getOrThrow()
                .let { (p, f, u) -> "deleted $p, current $f, undated $u (retention $d days)" } },
        ), ::trashAccess))
        automationRev.value++
    }

    fun fileTrash(): List<File> = File("/storage/emulated/0/.MCC-Trash").listFiles()?.toList().orEmpty()

    object RealFiles : mcc.core.v080.FileOps {
        override fun exists(path: String) = File(path).exists()
        override fun mkdirs(path: String) { File(path).mkdirs() }
        override fun move(src: String, dst: String) { if (!File(src).renameTo(File(dst))) throw IllegalStateException("cannot move $src") }
        override fun sha256(path: String): String? = runCatching { val md = MessageDigest.getInstance("SHA-256")
            File(path).inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
            Download.hex(md.digest()) }.getOrNull()
    }
}
