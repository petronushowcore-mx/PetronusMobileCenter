package mcc.app.programs

import android.content.Context
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

internal data class Piece(val file: String, val size: Long, val sha: String, val entries: Set<String>)
internal data class Program(val id: String, val title: String, val parts: Set<String>)
internal data class Inventory(val programs: List<Program>, val pieces: Map<String, Piece>, val installed: Set<String>, val requested: Set<String> = installed) {
    fun required(ids: Set<String>) = programs.filter { it.id in ids }.flatMap { it.parts }.toSet()
    fun bytes(id: String) = (required(setOf(id)) - required(installed)).sumOf { pieces.getValue(it).size }
    fun reclaimed(id: String) = (required(installed) - required(installed - id)).sumOf { pieces.getValue(it).size }
}

internal object ProgramStore {
    private const val PIN = "a3712fe234b4324c81ed7a0fd327d32e94e1863aa28630556efb8c719aed7fad"
    private fun JSONArray.strings() = (0 until length()).map { getString(it) }.toSet()
    private fun InputStream.sha(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun dir(c: Context) = File(c.noBackupFilesDir, "program-packs-v1").also {
        if (!it.isDirectory && !it.mkdirs()) throw IOException("Storage unavailable")
    }
    private var definitions: Inventory? = null
    @Synchronized private fun catalog(c: Context): Inventory {
        definitions?.let { return it }
        val raw = c.assets.open("programs-v1.json").use { it.readBytes() }
        check(raw.inputStream().sha() == PIN)
        val root = JSONObject(String(raw, Charsets.UTF_8))
        check(root.getInt("schema") == 1)
        val parts = root.getJSONObject("parts")
        val pieces = parts.keys().asSequence().associateWith { key ->
            val p = parts.getJSONObject(key)
            Piece(p.getString("path"), p.getLong("bytes"), p.getString("sha256"),
                p.getJSONObject("members").keys().asSequence().toSet())
        }
        val choices = root.getJSONObject("programs")
        val products = choices.keys().asSequence().map { key ->
            val p = choices.getJSONObject(key)
            Program(key, p.getString("title"), p.getJSONArray("parts").strings())
        }.sortedBy { it.title }.toList()
        return Inventory(products, pieces, emptySet()).also { definitions = it }
    }

    // Share the short commit lock with open(), but never hold it over a download.
    @Synchronized private fun commit(folder: File, ids: Set<String>) {
        val target = File(folder, "selected.json")
        val temp = File.createTempFile("part-", ".tmp", folder)
        try {
            FileOutputStream(temp).use { output ->
                output.write(JSONArray(ids.sorted()).toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            // Fail closed on filesystems without atomic replacement. Never unlink the old selection.
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            check(target.isFile && selected(folder) == ids) { "Selection readback failed" }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    @Synchronized private fun selected(folder: File): Set<String> {
        val file = File(folder, "selected.json")
        val backup = File(folder, "selected.json.bak")
        if (backup.isFile) {
            // Recover a legacy AtomicFile backup only after validating the JSON.
            val recovered = JSONArray(backup.readText(Charsets.UTF_8)).strings()
            Files.move(backup.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            check(file.isFile && JSONArray(file.readText(Charsets.UTF_8)).strings() == recovered)
        }
        if (!file.exists()) return emptySet()
        return JSONArray(file.readText(Charsets.UTF_8)).strings()
    }

    private fun valid(folder: File, piece: Piece): Boolean {
        val file = File(folder, piece.file)
        return file.isFile && file.length() == piece.size && file.inputStream().use { it.sha() } == piece.sha
    }
    private fun obsolete(file: File, view: Inventory): Boolean {
        val key = file.name.substringBeforeLast('-', "")
        val suffix = file.name.substringAfterLast('-')
        return key in view.pieces && suffix.matches(Regex("[0-9a-f]{16}[.]zip")) &&
            file.inputStream().use { it.sha() }.startsWith(suffix.take(16))
    }
    @Volatile private var ready = emptySet<String>()
    private fun tidy(folder: File, view: Inventory) {
        val keep = view.required(view.installed).map { view.pieces.getValue(it).file }.toSet()
        val names = view.pieces.values.map { it.file }.toSet()
        folder.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in keep &&
                (file.name in names || obsolete(file, view) || file.name.matches(Regex("part-[-]?[0-9]+[.]tmp")))) {
                if (!file.delete()) throw IOException("Cleanup failed")
            }
        }
    }

    private fun readState(c: Context): Inventory {
        val folder = dir(c)
        val view = catalog(c)
        val prior = selected(folder)
        val active = view.programs.filter { it.id in prior }.flatMap { it.parts }.toSet()
        val ok = active.filter { valid(folder, view.pieces.getValue(it)) }.toSet()
        val ids = view.programs.filter { it.id in prior && ok.containsAll(it.parts) }.map { it.id }.toSet()
        ready = ids
        return view.copy(installed = ids, requested = prior).also { tidy(folder, it) }
    }

    // Only writers share this lock. Existing WebViews can read their packages during a download.
    private val writes = Any()

    fun inventory(c: Context): Inventory = synchronized(writes) { readState(c) }

    fun remove(c: Context, id: String): Inventory =
        synchronized(writes) { applySelection(c, id, null) }

    fun install(c: Context, id: String, open: (String) -> InputStream): Inventory =
        synchronized(writes) { applySelection(c, id, { open(it.file) }) }

    fun download(c: Context, id: String, task: ProgramDownload, source: (Piece) -> InputStream,
                 progress: (Long, Long) -> Unit): Inventory =
        synchronized(writes) { applySelection(c, id, source, task, progress) }

    private fun applySelection(c: Context, id: String, source: ((Piece) -> InputStream)?,
                               task: ProgramDownload? = null,
                               progress: (Long, Long) -> Unit = { _, _ -> }): Inventory {
        task?.checkActive()
        val old = readState(c)
        require(old.programs.any { it.id == id })
        val folder = dir(c)
        val desired = if (source == null) old.installed - id else old.installed + id
        val wanted = if (source == null) old.requested - id else old.requested + id
        val next = old.copy(installed = desired, requested = wanted)
        val missing = (old.required(desired) - old.required(old.installed)).map { old.pieces.getValue(it) }
        val total = missing.sumOf { it.size }
        var done = 0L
        var writingSelection = false
        try {
            if (source != null && missing.isNotEmpty()) {
                if (folder.usableSpace < total + 1024L * 1024L) throw ProgramDownload.NoSpace()
                progress(0L, total)
                val buf = ByteArray(65536)
                for (p in missing) {
                    task?.checkActive()
                    val tmp = File.createTempFile("part-", ".tmp", folder)
                    try {
                        source(p).use { src ->
                            FileOutputStream(tmp).use { dst ->
                                var remaining = p.size
                                while (remaining > 0) {
                                    task?.checkActive()
                                    val count = src.read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
                                    if (count <= 0) throw ProgramDownload.WrongFile()
                                    dst.write(buf, 0, count)
                                    remaining -= count
                                    done += count
                                    progress(done, total)
                                }
                                task?.checkActive()
                                if (src.read() != -1) throw ProgramDownload.WrongFile()
                                dst.fd.sync()
                            }
                        }
                        task?.checkActive()
                        if (tmp.inputStream().use { it.sha() } != p.sha) throw ProgramDownload.WrongFile()
                        val target = File(folder, p.file)
                        check(!target.exists() && tmp.renameTo(target))
                    } finally { if (tmp.exists()) tmp.delete() }
                }
            }
            task?.beginCommit()
            writingSelection = true
            commit(folder, wanted)
            ready = desired
            writingSelection = false
        } finally {
            // On an uncertain commit, leave both sets intact until readState reads the disk again.
            if (!writingSelection) tidy(folder, next.copy(installed = ready))
        }
        return next
    }

    @Synchronized fun open(c: Context, id: String, path: String): InputStream {
        val folder = dir(c)
        val view = catalog(c)
        if (id !in ready || id !in selected(folder)) throw FileNotFoundException()
        val piece = view.required(setOf(id)).map { view.pieces.getValue(it) }
            .singleOrNull { path in it.entries } ?: throw FileNotFoundException()
        val zip = ZipFile(File(folder, piece.file))
        try {
            val entry = zip.getEntry(path) ?: throw FileNotFoundException()
            val stream = object : FilterInputStream(zip.getInputStream(entry)) {
                override fun close() { try { super.close() } finally { zip.close() } }
            }
            return if (path == "projects/catalog.json") Language.catalog(stream) else stream
        } catch (e: Throwable) {
            zip.close()
            throw e
        }
    }
}
