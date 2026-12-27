package mcc.core.ideas

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime

/** Short or long time horizon. Null means unspecified. */
enum class IdeaHorizon(val code: String, val ru: String) {
    QUICK("quick", "short term"), LONG("long", "long term");
    companion object { fun parse(s: String?) = entries.firstOrNull { it.code == s } }
}

/** Idea type; three defaults, the user can add more (stored in the app's own files). */
data class IdeaType(val code: String, val ru: String) {
    companion object {
        val DEFAULTS = listOf(IdeaType("strategic", "strategic"), IdeaType("tactical", "tactical"),
            IdeaType("product", "product"))
        private val CODE = Regex("^[a-z0-9_-]{1,40}$")
        fun valid(code: String) = CODE.matches(code)
    }
}

/** One edit of an idea, kept forever (append-only). */
data class IdeaRevision(val ts: String, val field: String, val value: String?)

/** What the app keeps about one MCC idea, on the phone only. MCC's raw_text is never touched here. */
data class IdeaLocal(
    val id: String,
    val title: String? = null,
    val horizon: IdeaHorizon? = null,
    val type: String? = null,
    val source: String? = null,
    /** phone-local quadrant (q1..q4/unsorted) chosen by the user; MCC's own quadrant is not changed */
    val quadrant: String? = null,
    val revisions: List<IdeaRevision> = emptyList(),
    /** id of the MCC item this one replaced (text edit = MCC `correct`, new revision) */
    val carriedFrom: String? = null,
    /** v0.5 phone-side trash (used when the installed bridge has no `trash`): when it went there and until when */
    val trashedAt: String? = null,
    val trashUntil: String? = null,
    val textCapturedAt: OffsetDateTime? = null,
    val textCaptureZone: String? = null,
) {
    val inLocalTrash: Boolean get() = trashedAt != null
}

/** Moving an idea to trash records the end of its retention period. Cleanup is a separate operation. */
object TrashPolicy {
    /** Use the retention setting from TrashPeriod with the default from trash_period.json. */
    val DAYS: Int get() = mcc.core.v080.TrashPeriod.days
    /** ISO date-time [DAYS] after [nowIso] (UTC, seconds), e.g. 2027-10-26T18:00:00Z */
    fun until(nowIso: String): String = java.time.Instant.parse(nowIso).plus(java.time.Duration.ofDays(DAYS.toLong()))
        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
    fun untilRu(iso: String?): String = iso?.take(10)?.let { "until $it" } ?: "deadline unknown"
}

/**
 * Keep app-local idea metadata as an append-only JSONL event stream. Derive current state by folding events.
 * Only [purgeExpired] removes an expired trashed idea.
 */
class IdeaStore(private val dir: File, private val cipher: LineCipher, private val clock: () -> String) {
    private val json = Json { ignoreUnknownKeys = true }
    private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]{2,80}$")

    private fun file(id: String): File {
        require(ID.matches(id)) { "Invalid ID" }
        return File(dir, id.replace(':', '_') + ".jsonl")
    }

    private fun append(id: String, ev: JsonObject) {
        dir.mkdirs()
        file(id).appendText(cipher.seal(ev.toString()) + "\n", Charsets.UTF_8)
    }

    private fun event(field: String, value: String?, extra: Map<String, String> = emptyMap(), ts: String = clock()) = buildJsonObject {
        put("ts", ts); put("ev", field); put("value", value?.let { JsonPrimitive(it) } ?: JsonPrimitive(null as String?))
        extra.forEach { (k, v) -> put(k, v) }
    }

    fun setTitle(id: String, title: String?) {
        val t = title?.trim()?.takeIf { it.isNotEmpty() }
        require(t == null || (t.length <= 200 && '\n' !in t)) { "Title must fit on one line of up to 200 characters" }
        append(id, event("title", t))
    }

    fun setHorizon(id: String, h: IdeaHorizon?) = append(id, event("horizon", h?.code))
    fun setType(id: String, code: String?) {
        require(code == null || IdeaType.valid(code)) { "Invalid type" }
        append(id, event("type", code))
    }
    /** phone-local quadrant for any record (task or idea); null = back to MCC's value */
    fun setQuadrant(id: String, code: String?) {
        require(code == null || code in mcc.core.mcc.Eisenhower.ORDER) { "Use q1..q4 or unsorted for the quadrant" }
        append(id, event("quadrant", code))
    }
    fun markSource(id: String, source: String) = append(id, event("source", source))

    /** after a text correction MCC made a new item: keep title/meta/history under the new id, log the link */
    fun carry(oldId: String, newId: String) {
        val old = get(oldId)
        append(newId, event("carry", oldId))
        old.title?.let { append(newId, event("title", it, mapOf("carried" to oldId))) }
        old.horizon?.let { append(newId, event("horizon", it.code, mapOf("carried" to oldId))) }
        old.type?.let { append(newId, event("type", it, mapOf("carried" to oldId))) }
        old.source?.let { append(newId, event("source", it, mapOf("carried" to oldId))) }
        old.quadrant?.let { append(newId, event("quadrant", it, mapOf("carried" to oldId))) }
        append(oldId, event("superseded_by", newId))
    }

    /**
     * v0.5: phone-side trash for an idea (an append-only "trashed" event with trash_until = now + the user period).
     * Used only when the installed bridge cannot do it in MCC; the MCC record itself is not touched.
     */
    fun trash(id: String): String {
        val now = clock()
        val until = TrashPolicy.until(now)
        append(id, event("trashed", until))
        return until
    }

    /**
     * Remove logs of ideas that have spent at least [days] in app trash. Leave active ideas and server records
     * untouched. Return removed and retained counts.
     */
    fun purgeExpired(days: Int = mcc.core.v080.TrashPeriod.daysOf("ideas"), nowIso: String = clock()): Pair<Int, Int> {
        require(days in mcc.core.v080.TrashPeriod.MIN..mcc.core.v080.TrashPeriod.MAX) { "Trash retention $days outside ${mcc.core.v080.TrashPeriod.MIN}..${mcc.core.v080.TrashPeriod.MAX}" }
        val now = java.time.Instant.parse(nowIso)
        var purged = 0; var fresh = 0
        dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".jsonl") && !it.name.startsWith("_") }.forEach { f ->
            val id = f.name.removeSuffix(".jsonl")
            val cur = runCatching { get(id) }.getOrNull() ?: return@forEach
            val at = cur.trashedAt?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() } ?: return@forEach
            if (!at.plus(java.time.Duration.ofDays(days.toLong())).isAfter(now)) { if (f.delete()) purged++ } else fresh++
        }
        return purged to fresh
    }

    /** Count expired ideas without removing them. */
    fun expiredCount(days: Int = mcc.core.v080.TrashPeriod.daysOf("ideas"), nowIso: String = clock()): Int {
        val now = java.time.Instant.parse(nowIso)
        return dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".jsonl") && !it.name.startsWith("_") }.count { f ->
            val cur = runCatching { get(f.name.removeSuffix(".jsonl")) }.getOrNull() ?: return@count false
            val at = cur.trashedAt?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() } ?: return@count false
            !at.plus(java.time.Duration.ofDays(days.toLong())).isAfter(now)
        }
    }

    /** Count unreadable logs separately. Locked logs have unknown expiry, so [purgeExpired] skips them. */
    fun unreadableCount(): Int = dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".jsonl") && !it.name.startsWith("_") }
        .count { f -> f.readLines(Charsets.UTF_8).any { l -> l.isNotBlank() && LineCipher.isSealed(l) && cipher.open(l) == null } }

    /** v0.5: back from the phone-side trash (an append-only "restored" event; the history stays) */
    fun restore(id: String) = append(id, event("restored", null))

    /** which of [ids] are in the phone-side trash (the MCC record stays queued, so it is still in the MCC list) */
    fun trashedAmong(ids: Collection<String>): List<IdeaLocal> = ids.mapNotNull { id -> runCatching { get(id) }.getOrNull()?.takeIf { it.inLocalTrash } }

    fun get(id: String): IdeaLocal {
        val f = file(id)
        if (!f.isFile) return IdeaLocal(id)
        var cur = IdeaLocal(id)
        val revs = mutableListOf<IdeaRevision>()
        readPlain(f).forEach { line ->
            val o = runCatching { json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: return@forEach
            val ev = o["ev"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val v = o["value"]?.jsonPrimitive?.contentOrNull
            val ts = o["ts"]?.jsonPrimitive?.contentOrNull ?: ""
            revs += IdeaRevision(ts, ev, v)
            cur = when (ev) {
                "text" -> if (revs.size == 1) {
                    val capturedAt = o["capturedAt"]?.let { raw ->
                        runCatching { OffsetDateTime.parse(raw.jsonPrimitive.content) }.getOrNull()
                    }
                    val captureZone = (o["captureZone"] as? JsonPrimitive)?.contentOrNull
                    cur.copy(textCapturedAt = capturedAt, textCaptureZone = captureZone?.takeIf { capturedAt != null })
                } else cur
                "title" -> cur.copy(title = v)
                "horizon" -> cur.copy(horizon = IdeaHorizon.parse(v))
                "type" -> cur.copy(type = v)
                "source" -> cur.copy(source = v)
                "quadrant" -> cur.copy(quadrant = v)
                "carry" -> cur.copy(carriedFrom = v)
                "trashed" -> cur.copy(trashedAt = ts, trashUntil = v)
                "restored" -> cur.copy(trashedAt = null, trashUntil = null)
                else -> cur
            }
        }
        return cur.copy(revisions = revs)
    }

    fun all(ids: Collection<String>): Map<String, IdeaLocal> = ids.associateWith { get(it) }

    // ---- extensible types: <dir>/_types.jsonl (append-only) ----
    private val typesFile get() = File(dir, "_types.jsonl")

    fun addType(code: String, ru: String) {
        require(IdeaType.valid(code)) { "Type code can use a-z, 0-9, _ and -" }
        val name = ru.trim(); require(name.isNotEmpty() && name.length <= 40 && '\n' !in name) { "Type name" }
        dir.mkdirs()
        typesFile.appendText(cipher.seal(buildJsonObject { put("ts", clock()); put("code", code); put("ru", name) }.toString()) + "\n", Charsets.UTF_8)
    }

    fun types(): List<IdeaType> {
        val extra = if (typesFile.isFile) readPlain(typesFile).mapNotNull { l ->
            runCatching {
                val o = json.parseToJsonElement(l) as JsonObject
                IdeaType(o["code"]!!.jsonPrimitive.content, o["ru"]!!.jsonPrimitive.content)
            }.getOrNull()
        } else emptyList()
        return (IdeaType.DEFAULTS + extra).distinctBy { it.code }
    }

    /** Read through [cipher], allowing legacy plaintext from before vc24. */
    private fun readPlain(f: File): List<String> = f.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        .mapNotNull { l -> if (LineCipher.isSealed(l)) cipher.open(l) else l }

    /**
     * Rewrite legacy journals containing plaintext through a temporary encrypted file and rename. Preserve
     * undecipherable lines. Return the number of rewritten files.
     */
    fun migrateLegacy(): Int {
        var n = 0
        dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".jsonl") }.forEach { f ->
            val lines = f.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
            if (lines.none { !LineCipher.isSealed(it) || cipher.needsRewrap(it) }) return@forEach
            val tmp = File(dir, f.name + ".tmp")
            // Fail if rewrapping was required. A fallback to the original value would leave Keystore-only protection.
            val out = lines.map { line ->
                when {
                    !LineCipher.isSealed(line) -> cipher.seal(line)
                    cipher.needsRewrap(line) -> {
                        val plain = cipher.open(line) ?: throw PasswordLayer.CaptureRefused()
                        cipher.seal(plain)
                    }
                    else -> line
                }
            }
            tmp.writeText(out.joinToString("") { it + "\n" }, Charsets.UTF_8)
            if (tmp.renameTo(f)) n++ else tmp.delete()
        }
        return n
    }

    /** Check for password-protected ciphertext before treating a missing vault record as a new vault. */
    fun hasPasswordData(): Boolean = dir.listFiles().orEmpty().any { f ->
        f.isFile && f.name.endsWith(".jsonl") && runCatching { f.useLines { s -> s.any { it.startsWith(PasswordLayer.LINE_PREFIX) } } }.getOrDefault(true)
    }
    /** Check whether any idea journals exist. */
    fun hasAnyData(): Boolean = dir.listFiles().orEmpty().any { it.isFile && it.name.endsWith(".jsonl") }

    /**
     * Store a typed idea in the encrypted app journal and return its ID. Never send it to the service, Termux or
     * Download/MCC.
     */
    fun addLocalIdea(text: String, openedAt: ZonedDateTime? = null): String {
        val t = text.trim()
        require(t.isNotEmpty() && t.length <= 20000) { "Use 1 to 20000 characters for the idea" }
        val id = LOCAL_PREFIX + clock().filter { it.isDigit() }.take(14) + "-" + java.util.UUID.randomUUID().toString().take(8)
        // Keep the journal event time as the write time. The quick editor has its own source time.
        val capture = openedAt?.let {
            mapOf("capturedAt" to it.toOffsetDateTime().toString(), "captureZone" to it.zone.id)
        }.orEmpty()
        append(id, event("text", t, capture))
        markSource(id, SOURCE_KEYBOARD)
        return id
    }

    /** Make a voice idea visible only once both encrypted attachments are saved. */
    @Synchronized
    fun addLocalVoiceIdea(text: String, opus: ByteArray, audio: IdeaAudioVault, startedAt: Instant? = null): String {
        val t = text.trim()
        require(t.isNotEmpty() && t.length <= 20000) { "Use 1 to 20000 characters for the idea" }
        require(opus.isNotEmpty()) { "Empty idea" }
        val at = startedAt?.toString() ?: clock()
        val id = LOCAL_PREFIX + at.filter { it.isDigit() }.take(14) + "-" + java.util.UUID.randomUUID()
        val journal = file(id)
        check(!journal.exists() && !audio.has(id)) { "An idea with this ID already exists" }

        val first = cipher.seal(event("text", t, ts = at).toString())
        val source = cipher.seal(event("source", SOURCE_VOICE, ts = at).toString())
        audio.save(id, opus, "")
        VaultKeys.writeAtomic(journal, "$first\n$source\n")
        return id
    }

    /** Append edits to a local idea as text events without involving the bridge. */
    fun reviseLocal(id: String, text: String) {
        require(isLocal(id)) { "Not a local idea" }
        val t = text.trim()
        require(t.isNotEmpty() && t.length <= 20000) { "Use 1 to 20000 characters for the idea" }
        append(id, event("text", t))
    }

    /** Latest text of a local idea from [addLocalIdea]. Null for other ideas. */
    fun localText(id: String): String? = get(id).revisions.lastOrNull { it.field == "text" }?.value

    /** Present typed and spoken local ideas as list entries. */
    fun localIdeaItems(): List<mcc.core.mcc.CaptureItem> =
        dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(LOCAL_PREFIX) && it.name.endsWith(".jsonl") }
            .sortedByDescending { it.name }.mapNotNull { f ->
                val id = f.name.removeSuffix(".jsonl")
                val cur = runCatching { get(id) }.getOrNull() ?: return@mapNotNull null
                val text = cur.revisions.lastOrNull { it.field == "text" }?.value ?: return@mapNotNull null
                val created = cur.textCapturedAt?.toInstant()?.toString() ?: cur.revisions.firstOrNull()?.ts
                mcc.core.mcc.CaptureItem(id = id, created = created,
                    source = cur.source ?: SOURCE_KEYBOARD,
                    kind = mcc.core.mcc.Kind.IDEA, quadrant = null, product = null, deadline = null, deadlineRaw = null,
                    summary = null, text = text, textLen = text.length, tasks = emptyList(), confidence = null,
                    classified = false, classifyError = null, unclearWords = emptyList(), suggestedFixes = emptyList(),
                    status = "queued", readbackOk = false, readbackBy = null, promotedAt = null, pushedAt = null,
                    taskId = null, taskStatus = null, rawText = text)
            }

    companion object {
        const val SOURCE_KEYBOARD = "keyboard"
        const val SOURCE_VOICE = "voice"
        /** Identifier of a locally created idea. */
        const val LOCAL_PREFIX = "local-"
        /** Keep local ideas out of the bridge, MccClient and command arguments. */
        fun isLocal(id: String): Boolean = id.startsWith(LOCAL_PREFIX)
        const val LOCAL_ONLY = "This idea exists only on the phone and does not support this command"
    }
}
