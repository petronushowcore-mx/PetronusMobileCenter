package mcc.core.ideas

import java.io.File

/**
 * Cache only task IDs and quadrant codes outside the vault. Refresh from ideas while unlocked and mirror writes
 * there when possible.
 */
class QuadrantCache(private val file: File) {
    private val lock = Any()
    private fun load(): MutableMap<String, String> = runCatching {
        file.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap(LinkedHashMap())
    }.getOrDefault(LinkedHashMap())

    fun get(id: String): String? = synchronized(lock) { load()[id] }

    fun put(id: String, code: String?) = synchronized(lock) {
        require(code == null || code in mcc.core.mcc.Eisenhower.ORDER) { "Use q1..q4 or unsorted for the quadrant" }
        val m = load()
        if (m[id] == code) return@synchronized
        if (code == null) m.remove(id) else m[id] = code
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        part.writeText(m.entries.joinToString("") { "${it.key}\t${it.value}\n" })
        if (!part.renameTo(file)) { file.delete(); part.renameTo(file) }
    }
}

/** Read and update ideas only while the vault is open. */
class TaskQuadrants(
    private val cache: QuadrantCache,
    private val isOpen: () -> Boolean,
    private val ideasGet: (String) -> String?,
    private val ideasSet: (String, String?) -> Unit,
) {
    fun get(id: String): String? {
        if (!isOpen()) return cache.get(id)
        val q = runCatching { ideasGet(id) }.getOrElse { return cache.get(id) }
        runCatching { cache.put(id, q) }
        return q
    }

    /** True indicates that both stores were updated. False means cache only. */
    fun set(id: String, code: String?): Boolean {
        cache.put(id, code)
        if (!isOpen()) return false
        ideasSet(id, code)
        return true
    }
}
