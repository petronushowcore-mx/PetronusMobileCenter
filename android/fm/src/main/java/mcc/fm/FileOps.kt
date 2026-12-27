package mcc.fm

import com.explorer.fileexplorer.core.data.LocalFileRepository
import com.explorer.fileexplorer.core.data.LocalTrashManager
import com.explorer.fileexplorer.core.data.TrashItem
import com.explorer.fileexplorer.core.model.ConflictResolution
import com.explorer.fileexplorer.core.storage.FileOperationStaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths

/**
 * File operations over LocalFileRepository and LocalTrashManager. Move deletions to trash. On cancellation, use
 * the FileOperationStaging journal to clean up incomplete writes and retain completed files.
 */
class FileOps(private val volumeRoots: () -> List<String>) {
    private val repo = LocalFileRepository()
    private val trash = LocalTrashManager()

    /** what to do when the target already has an item with the same name */
    enum class Conflict(val ru: String) { SKIP("skip"), KEEP_BOTH("keep both"), REPLACE("replace (move old item to trash)") }

    class CancelToken { @Volatile var cancelled = false; fun cancel() { cancelled = true } }
    private class Cancelled : RuntimeException("cancelled")

    data class Progress(val done: Long, val total: Long, val name: String)

    data class Outcome(val done: Int = 0, val skipped: Int = 0, val trashed: Int = 0, val cancelled: Boolean = false, val error: String? = null,
                       val conflicts: List<String> = emptyList()) {
        val ok get() = error == null && !cancelled
        /** one English line for the screen, hyphen only */
        fun ru(verb: String): String = baseRu(verb) +
            (if (conflicts.isEmpty()) "" else " Restore conflict (nothing deleted) - " + conflicts.joinToString("; "))
        // Completed moves remain in place on cancellation. Roll back only the unfinished move.
        private fun baseRu(verb: String): String = when {
            cancelled -> "Cancelled. $verb · $done" + (if (trashed > 0) ", previous items moved to trash · $trashed" else "") +
                ". Partial file removed." + (if (done > 0) " Completed items ($done) remain in the destination folder. The others stayed in place." else " Originals remain in place.")
            error != null -> "Failed - $error" + (if (done > 0) " ($verb before error · $done)" else "")
            else -> "$verb: $done" + (if (skipped > 0) ", skipped · $skipped" else "") + (if (trashed > 0) ", previous items moved to trash · $trashed" else "")
        }
    }

    /** names of [sources] that already exist in [destination] (not counting a source that IS that target) */
    fun conflicts(sources: List<String>, destination: String): List<String> = sources.mapNotNull { s ->
        val src = File(s); val t = File(destination, src.name)
        if (t.exists() && t.canonicalPath != src.canonicalPath) src.name else null
    }

    suspend fun copy(sources: List<String>, destination: String, conflict: Conflict, cancel: CancelToken = CancelToken(),
                     onProgress: (Progress) -> Unit = {}): Outcome = transfer(sources, destination, conflict, cancel, onProgress, move = false)

    suspend fun move(sources: List<String>, destination: String, conflict: Conflict, cancel: CancelToken = CancelToken(),
                     onProgress: (Progress) -> Unit = {}): Outcome = transfer(sources, destination, conflict, cancel, onProgress, move = true)

    private suspend fun transfer(sources: List<String>, destination: String, conflict: Conflict, cancel: CancelToken,
                                 onProgress: (Progress) -> Unit, move: Boolean): Outcome = withContext(Dispatchers.IO) {
        val dest = File(destination)
        if (!dest.isDirectory) return@withContext Outcome(error = "destination folder missing - $destination")
        for (s in sources) {
            val src = File(s)
            if (!src.exists()) return@withContext Outcome(error = "file missing - ${src.name}")
            if (src.isDirectory && dest.canonicalFile.toPath().startsWith(src.canonicalFile.toPath()))
                return@withContext Outcome(error = "cannot ${if (move) "move" else "copy"} folder “${src.name}” into itself")
        }
        var done = 0; var skipped = 0; var trashed = 0
        for (s in sources) {
            if (cancel.cancelled) return@withContext Outcome(done, skipped, trashed, cancelled = true)
            val src = File(s); val target = File(dest, src.name)
            val same = target.exists() && target.canonicalPath == src.canonicalPath
            if (same && move) { skipped++; continue }
            var resolution = ConflictResolution.RENAME
            if (target.exists() && !same) when (conflict) {
                Conflict.SKIP -> { skipped++; continue }
                Conflict.KEEP_BOTH -> resolution = ConflictResolution.RENAME
                Conflict.REPLACE -> {
                    val r = trash.moveToTrash(listOf(target.path), volumeRoots())
                    if (r.isFailure) return@withContext Outcome(done, skipped, trashed, error = "could not move previous “${target.name}” to trash - ${r.exceptionOrNull()?.message}")
                    trashed++
                    resolution = ConflictResolution.SKIP // target is gone now; SKIP never overwrites
                }
            }
            val progress: (Long, Long, String) -> Unit = { d, t, n -> if (cancel.cancelled) throw Cancelled(); onProgress(Progress(d, t, n)) }
            val r = try {
                if (move) repo.moveFiles(listOf(s), destination, resolution, null, progress)
                else repo.copyFiles(listOf(s), destination, resolution, null, progress)
            } catch (e: Cancelled) { Result.failure(e) }
            if (r.isFailure) {
                val cancelled = cancel.cancelled || generateSequence(r.exceptionOrNull()) { it.cause }.any { it is Cancelled }
                val rep = FileOperationStaging.recoverOrphanedReport(dest)
                File(dest, FileOperationStaging.ROOT_DIRECTORY).takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
                return@withContext if (cancelled) Outcome(done, skipped, trashed, cancelled = true, conflicts = rep.conflicts)
                    else Outcome(done, skipped, trashed, error = r.exceptionOrNull()?.message ?: "error", conflicts = rep.conflicts)
            }
            File(dest, FileOperationStaging.ROOT_DIRECTORY).takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
            done++
        }
        Outcome(done, skipped, trashed)
    }

    /** new name in the same folder; never replaces an existing item */
    suspend fun rename(path: String, newName: String): Result<String> = withContext(Dispatchers.IO) {
        val n = newName.trim()
        val bad = badName(n)
        if (bad != null) return@withContext Result.failure(IllegalArgumentException(bad))
        val src = File(path)
        val target = File(src.parentFile, n)
        if (!src.exists()) return@withContext Result.failure(IllegalStateException("file missing - ${src.name}"))
        if (target.exists() && target.canonicalPath != src.canonicalPath)
            return@withContext Result.failure(IllegalStateException("“$n” already exists in this folder"))
        // own move without REPLACE_EXISTING: an existing target makes it fail instead of being overwritten
        runCatching { Files.move(src.toPath(), target.toPath()); target.path }
            .recoverCatching { throw IllegalStateException("could not rename - ${it.message}") }
    }

    suspend fun mkdir(parent: String, name: String): Result<String> = withContext(Dispatchers.IO) {
        val n = name.trim()
        badName(n)?.let { return@withContext Result.failure(IllegalArgumentException(it)) }
        val d = File(parent, n)
        if (d.exists()) return@withContext Result.failure(IllegalStateException("“$n” already exists in this folder"))
        runCatching { Files.createDirectory(d.toPath()); d.path }.recoverCatching { throw IllegalStateException("could not create folder - ${it.message}") }
    }

    /** Move to the app trash. */
    suspend fun toTrash(paths: List<String>): Result<Int> = trash.moveToTrash(paths, volumeRoots())

    suspend fun trashItems(): List<TrashItem> = trash.listTrashItems(volumeRoots()).getOrDefault(emptyList()).sortedByDescending { it.deletedAt }

    /** back to the original place; a name that is taken gets “ (restored N)” */
    suspend fun restore(ids: List<String>): Result<Int> = trash.restore(ids, volumeRoots())
    /** Purge .MCC-Trash items when deletedAt plus the user period reaches the current time. */
    suspend fun purgeExpired(days: Int = trashDays): Result<Triple<Int, Int, Int>> = trash.purgeExpired(volumeRoots(), days)
    /** Count expired files without removing them while waiting for a user decision. */
    suspend fun expiredCount(days: Int = trashDays): Result<Int> = trash.expiredCount(volumeRoots(), days)

    fun list(dir: String, showHidden: Boolean = false): List<File> =
        File(dir).listFiles().orEmpty()
            .filter { it.name != LocalTrashManager.TRASH_DIR_NAME && it.name != FileOperationStaging.ROOT_DIRECTORY && (showHidden || !it.name.startsWith(".")) }
            .sortedWith(compareBy<File>({ !Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) }, { it.name.lowercase() }))

    companion object {
        const val TRASH_DAYS = LocalTrashManager.DEFAULT_TTL_DAYS
        private const val DAY = 24L * 3600 * 1000
        /** Use the retention setting with [TRASH_DAYS] from trash_period.json by default. */
        @Volatile var trashDays: Int = TRASH_DAYS
        fun keptUntil(item: TrashItem, days: Int = trashDays): Long = item.deletedAt + days * DAY
        fun badName(n: String): String? = when {
            n.isEmpty() -> "name is empty"
            n == "." || n == ".." -> "invalid name"
            '/' in n || '\u0000' in n -> "name cannot contain “/”"
            n.toByteArray().size > 255 -> "name is too long"
            else -> null
        }
        fun parentOf(path: String): String? = Paths.get(path).parent?.toString()
    }
}
