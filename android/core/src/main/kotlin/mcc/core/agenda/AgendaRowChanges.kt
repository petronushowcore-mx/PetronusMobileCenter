package mcc.core.agenda

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.longOrNull

/** An address in the published projection. A parent and each of its steps are distinct rows. */
data class AgendaRowAddress(val anchor: String, val stepId: String? = null) {
    companion object {
        fun parse(row: JsonObject): AgendaRowAddress? {
            val anchor = row.string("anchor")?.takeIf { it.length <= 256 && OurAgendaSnapshot.anchorForm.matches(it) } ?: return null
            val step = if ("step_id" in row) row.string("step_id")?.takeIf(AgendaStep.ID::matches) ?: return null else null
            return AgendaRowAddress(anchor, step)
        }
    }
}

private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.digest(key: String) = string(key)?.takeIf(OurAgendaSnapshot.sha::matches)

private fun JsonObject.addresses(): Set<AgendaRowAddress>? {
    val entries = this["rows"] as? JsonArray ?: return null
    if (entries.size > 64 || toString().toByteArray(Charsets.UTF_8).size > 4096) return null
    val rows = mutableSetOf<AgendaRowAddress>()
    for (entry in entries) {
        val row = (entry as? JsonObject)?.let(AgendaRowAddress::parse) ?: return null
        if (!rows.add(row)) return null
    }
    return rows
}

data class AgendaRowChanges(val base: String, val target: String, val rows: Set<AgendaRowAddress>,
                            val noticeId: String? = null) {
    companion object {
        fun parse(value: JsonElement?, pageSha: String): AgendaRowChanges? {
            val obj = value as? JsonObject ?: return null
            val base = obj.digest("base_sha256") ?: return null
            val target = obj.digest("target_sha256")?.takeIf { it == pageSha } ?: return null
            return AgendaRowChanges(base, target, obj.addresses() ?: return null, obj.digest("notice_id"))
        }
    }
}

/** A publisher's addressed observation made while the full board still has [base]. */
data class AgendaEarlyNotice(val base: String, val id: String, val rows: Set<AgendaRowAddress>) {
    companion object {
        fun parse(value: JsonElement?, pageSha: String): AgendaEarlyNotice? {
            val obj = value as? JsonObject ?: return null
            val base = obj.digest("base_sha256")?.takeIf { it == pageSha } ?: return null
            val id = obj.digest("notice_id") ?: return null
            return AgendaEarlyNotice(base, id, obj.addresses()?.takeIf { it.isNotEmpty() } ?: return null)
        }
    }
}

/** One stream of full snapshots. Only a verified read of the matching target acknowledges its early notice. */
data class AgendaRowSync(
    val applied: String? = null,
    val pending: Map<AgendaRowAddress, Long> = emptyMap(),
    val versions: Map<AgendaRowAddress, Set<String>> = emptyMap(),
    val unresolved: Set<AgendaRowAddress> = emptySet(),
) {
    fun heard(notice: AgendaEarlyNotice, atMs: Long): AgendaRowSync {
        if (notice.base != applied && versions.values.none { notice.base in it }) return this
        val waiting = pending.toMutableMap()
        val wanted = versions.toMutableMap()
        val key = noticeKey(notice.base, notice.id)
        for (row in notice.rows) {
            waiting.putIfAbsent(row, atMs)
            wanted[row] = wanted[row].orEmpty() + key
        }
        return copy(pending = waiting, versions = wanted)
    }

    fun heard(change: AgendaRowChanges, atMs: Long): AgendaRowSync {
        val extendsPending = versions.values.any { change.base in it }
        val key = change.noticeId?.let { noticeKey(change.base, it) }
        val linkedRows = change.rows.filter { key != null && key in versions[it].orEmpty() }
        val knownBase = change.base == applied || extendsPending
        if (change.base == change.target || !knownBase && linkedRows.isEmpty()) return this
        val waiting = pending.toMutableMap()
        val wanted = versions.mapValues { (_, targets) ->
            if (change.base in targets) targets - change.base + change.target else targets
        }.toMutableMap()
        for (row in if (knownBase) change.rows else linkedRows) {
            waiting.putIfAbsent(row, atMs)
            val existing = wanted[row].orEmpty()
            wanted[row] = (if (key == null) existing else existing - key) + change.target
        }
        val ambiguous = wanted.filterValues { it.size > 1 }.keys
        return copy(pending = waiting, versions = wanted, unresolved = unresolved + ambiguous)
    }

    fun installed(sha: String, unapplied: Set<AgendaRowAddress> = emptySet()): AgendaRowSync {
        if (pending.isEmpty()) return AgendaRowSync(applied = sha)
        val left = versions.mapValues { (row, targets) -> if (row in unapplied) targets else targets - sha }
            .filterValues { it.isNotEmpty() }
        val uncertain = if (sha == applied) unresolved + unapplied else left.filterValues { remaining ->
            remaining.any { !it.startsWith("notice:$sha:") }
        }.keys + unapplied
        return AgendaRowSync(sha, pending.filterKeys { it in left }, left, uncertain.intersect(left.keys))
    }

    /** Only public row addresses, target digests and observation times enter this private checkpoint. */
    fun checkpoint(wallMs: Long, elapsedMs: Long): JsonObject = buildJsonObject {
        put("base", requireNotNull(applied))
        put("rows", buildJsonArray {
            for ((row, since) in pending) addJsonObject {
                put("anchor", row.anchor)
                row.stepId?.let { put("step_id", it) }
                put("seen_at", wallMs - (elapsedMs - since).coerceAtLeast(0))
                put("targets", buildJsonArray { versions.getValue(row).forEach { add(JsonPrimitive(it)) } })
                if (row in unresolved) put("unresolved", true)
            }
        })
    }

    companion object {
        const val NORMAL_WAIT_MS = 90_000L
        private fun noticeKey(base: String, id: String) = "notice:$base:$id"
        private val noticeKeyForm = Regex("notice:[a-f0-9]{64}:[a-f0-9]{64}")

        fun restore(obj: JsonObject, wallMs: Long, elapsedMs: Long): AgendaRowSync {
            val base = requireNotNull(obj.string("base")?.takeIf(OurAgendaSnapshot.sha::matches))
            val entries = requireNotNull(obj["rows"] as? JsonArray)
            val waiting = mutableMapOf<AgendaRowAddress, Long>()
            val versions = mutableMapOf<AgendaRowAddress, Set<String>>()
            val unresolved = mutableSetOf<AgendaRowAddress>()
            for (value in entries) {
                val entry = requireNotNull(value as? JsonObject)
                val row = requireNotNull(AgendaRowAddress.parse(entry))
                val seen = requireNotNull((entry["seen_at"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 })
                val age = (wallMs - seen).coerceIn(0, NORMAL_WAIT_MS)
                val hashes = requireNotNull(entry["targets"] as? JsonArray).map {
                    requireNotNull((it as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { token ->
                        OurAgendaSnapshot.sha.matches(token) || noticeKeyForm.matches(token)
                    })
                }.toSet()
                require(hashes.isNotEmpty() && waiting.put(row, elapsedMs - age) == null)
                versions[row] = hashes
                if (entry["unresolved"] == JsonPrimitive(true)) unresolved += row
            }
            return AgendaRowSync(base, waiting, versions, unresolved)
        }
    }
}
