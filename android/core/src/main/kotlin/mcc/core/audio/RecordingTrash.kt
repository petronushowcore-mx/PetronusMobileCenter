package mcc.core.audio

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import mcc.core.v080.TrashPeriod

/**
 * App-managed Opus trash lives in files/rec-trash outside the idea vault. Retain according to trash_period.json
 * and user settings. Verify length and SHA-256, then rename the copy before deleting the original MediaStore
 * row.
 */
class RecordingTrash(private val dir: File) {
    data class Entry(val name: String, val size: Long, val sha256: String, val trashedAtMs: Long, val untilMs: Long)

    private val NAME = Regex("^[A-Za-z0-9][A-Za-z0-9 ()._-]{0,120}\\.(opus|ogg)$")
    private fun data(n: String) = File(dir, n)
    private fun meta(n: String) = File(dir, "$n.meta")

    private fun sha(f: File): String = f.inputStream().use { sha(it).first }
    private fun sha(i: InputStream): Pair<String, Long> {
        val md = MessageDigest.getInstance("SHA-256"); val b = ByteArray(64 * 1024); var n = 0L
        while (true) { val r = i.read(b); if (r < 0) break; md.update(b, 0, r); n += r }
        return md.digest().joinToString("") { "%02x".format(it) } to n
    }

    /**
     * Return true only when the verified copy is in trash and the original is gone. Call [open] twice for
     * independent verification. On failure discard the copy and leave the original in place.
     */
    fun moveIn(name: String, expectedSize: Long, open: () -> InputStream, deleteOriginal: () -> Boolean, nowMs: Long, periodDays: Int): Boolean {
        if (!NAME.matches(name) || periodDays < TrashPeriod.MIN || periodDays > TrashPeriod.MAX) return false
        dir.mkdirs()
        if (data(name).exists() || meta(name).exists()) return false          // Never overwrite an existing trash entry.
        val part = File(dir, ".$name.part")
        try {
            java.io.FileOutputStream(part).use { out -> open().use { it.copyTo(out) }; out.fd.sync() }
            val (srcSha, srcLen) = open().use { sha(it) }
            if (part.length() != expectedSize || srcLen != expectedSize || sha(part) != srcSha) { part.delete(); return false }
            if (!part.renameTo(data(name))) { part.delete(); return false }
            val e = Entry(name, expectedSize, srcSha, nowMs, nowMs + periodDays * 86_400_000L)
            meta(name).writeText("${e.size}\n${e.sha256}\n${e.trashedAtMs}\n${e.untilMs}\n")
            if (!deleteOriginal()) { data(name).delete(); meta(name).delete(); return false }   // The original remains intact. Remove the redundant copy.
            return true
        } catch (_: Exception) {
            part.delete(); data(name).delete(); meta(name).delete()    // Deletion failed or the error happened before deletion.
            return false
        }
    }

    fun list(): List<Entry> = dir.listFiles()?.filter { it.isFile && NAME.matches(it.name) && meta(it.name).isFile }?.mapNotNull { f ->
        val l = runCatching { meta(f.name).readLines() }.getOrNull() ?: return@mapNotNull null
        if (l.size < 4) null else Entry(f.name, l[0].toLong(), l[1], l[2].toLong(), l[3].toLong())
    }?.sortedBy { it.trashedAtMs } ?: emptyList()

    fun usedBytes(): Long = list().sumOf { data(it.name).length() + meta(it.name).length() }

    /** Return the number removed. When automatic cleanup is off, remove nothing. */
    fun purgeAgedRecordings(nowMs: Long, autoClean: Boolean): Int {
        if (!autoClean) return 0
        var n = 0
        list().filter { it.untilMs <= nowMs }.forEach { if (remove(it.name)) n++ }
        return n
    }

    /** Explicit permanent deletion requested by the user. */
    fun deleteForever(name: String): Boolean = NAME.matches(name) && remove(name)
    private fun remove(n: String): Boolean { val ok = data(n).delete(); meta(n).delete(); return ok }

    /** Choose an unused name such as x.opus or x (1).opus, or return null. */
    fun freeName(name: String, taken: (String) -> Boolean): String? {
        if (!taken(name)) return name
        val ext = name.substringAfterLast('.'); val base = name.removeSuffix(".$ext")
        for (i in 1..999) { val c = "$base ($i).$ext"; if (!taken(c)) return c }
        return null
    }

    /**
     * [write] creates a new file in Download/MCC. Remove the trash entry only after success and return its final
     * name. Return null on failure.
     */
    fun restore(name: String, taken: (String) -> Boolean, write: (String, InputStream) -> Boolean): String? {
        val e = list().firstOrNull { it.name == name } ?: return null
        if (sha(data(name)) != e.sha256) return null
        val target = freeName(name, taken) ?: return null
        val ok = runCatching { data(name).inputStream().use { write(target, it) } }.getOrDefault(false)
        if (!ok) return null
        remove(name)
        return target
    }
}
