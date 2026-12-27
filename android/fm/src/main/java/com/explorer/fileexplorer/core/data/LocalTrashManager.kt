/*
 * Ported from FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer (commit 6492cdc).
 * MIT License. Copyright (c) 2025 SysAdminDoc. Full license text: fm/LICENSE-FileExplorer-MIT.txt
 * (also shown in the app: About / Licences).
 * Any changes by PetronusOperationalCentre are licensed under PolyForm Noncommercial 1.0.0.
 * Changes for MCC: trash folder renamed to .MCC-Trash, kept for the user period (default DEFAULT_TTL_DAYS from trash_period.json); permanentlyDelete and emptyTrash removed;
 * purgeExpired returned in 0.8.4 (each trash category uses its own retention period); Hilt annotations removed.
 * 0.8.1: info record written before the payload moves; trashed/original paths from the info
 * record confined to their own trash item folder / volume; a payload without a valid info record stays listed
 * and restorable (to the volume root) - restore is still only the human button plus confirmation in the UI.
 */
package com.explorer.fileexplorer.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Properties
import java.util.UUID

data class TrashItem(
    val id: String,
    val name: String,
    val originalPath: String,
    val trashedPath: String,
    val deletedAt: Long,
    val size: Long,
    val isDirectory: Boolean,
    /** 0.8.1: info record missing or invalid; restore goes to the volume root under the payload name */
    val metadataMissing: Boolean = false,
)


class LocalTrashManager constructor() {

    suspend fun moveToTrash(
        paths: List<String>,
        volumeRoots: List<String> = emptyList(),
        onProgress: (String) -> Unit = {},
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val roots = normalizeRoots(volumeRoots)
            var count = 0
            for (path in paths) {
                val source = Paths.get(path).toAbsolutePath().normalize()
                if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) throw NoSuchFileException(path)
                if (isInsideTrash(source)) throw IOException("Items already in Trash must be restored or permanently deleted")

                val trashRoot = trashRootFor(source, roots)
                val filesDir = trashRoot.resolve(FILES_DIR)
                val infoDir = trashRoot.resolve(INFO_DIR)
                Files.createDirectories(filesDir)
                Files.createDirectories(infoDir)
                Files.write(
                    trashRoot.resolve(".nomedia"),
                    ByteArray(0),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                )

                val id = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
                val itemDir = filesDir.resolve(id)
                Files.createDirectories(itemDir)
                val target = itemDir.resolve(source.fileName.toString())
                onProgress(source.fileName.toString())

                // The info record goes first (atomic rename); if the payload move fails it is removed again,
                // and an info record whose payload never arrived is dropped by listTrashItems.
                val infoPath = infoDir.resolve("$id$INFO_EXTENSION")
                writeInfo(
                    infoPath,
                    id = id,
                    source = source,
                    target = target,
                    deletedAt = System.currentTimeMillis(),
                    isDirectory = Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS),
                )
                try {
                    movePath(source, target)
                } catch (e: Exception) {
                    Files.deleteIfExists(infoPath)
                    runCatching { Files.deleteIfExists(itemDir) }
                    throw e
                }
                count++
            }
            Result.success(count)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun listTrashItems(volumeRoots: List<String>): Result<List<TrashItem>> = withContext(Dispatchers.IO) {
        try {
            val items = trashRootsFor(volumeRoots).flatMap { trashRoot ->
                val infoDir = trashRoot.resolve(INFO_DIR)
                val withInfo = if (!Files.isDirectory(infoDir, LinkOption.NOFOLLOW_LINKS)) {
                    emptyList()
                } else {
                    Files.newDirectoryStream(infoDir, "*$INFO_EXTENSION").use { stream ->
                        stream.mapNotNull { infoPath ->
                            try {
                                val item = readConfinedInfo(infoPath, trashRoot) ?: return@mapNotNull null
                                if (Files.exists(Paths.get(item.trashedPath), LinkOption.NOFOLLOW_LINKS)) {
                                    item
                                } else {
                                    Files.deleteIfExists(infoPath)
                                    null
                                }
                            } catch (_: Exception) {
                                null
                            }
                        }.toList()
                    }
                }
                val known = withInfo.map { it.id }.toSet()
                withInfo + orphanItems(trashRoot).filter { it.id !in known }
            }
            Result.success(items.sortedByDescending { it.deletedAt })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Purge .MCC-Trash entries past [days] from deletion. Leave recent files and entries without a deletion
     * timestamp. Avoid following symlinks. Return removed, recent and undated counts.
     */
    suspend fun purgeExpired(volumeRoots: List<String>, days: Int, now: Long = System.currentTimeMillis()): Result<Triple<Int, Int, Int>> =
        withContext(Dispatchers.IO) {
            try {
                require(days in mcc.fm.TrashPeriodSource.MIN..mcc.fm.TrashPeriodSource.MAX) { "trash retention of $days days is outside ${mcc.fm.TrashPeriodSource.MIN}..${mcc.fm.TrashPeriodSource.MAX}" }
                var purged = 0; var fresh = 0; var unknown = 0
                val items = listTrashItems(volumeRoots).getOrThrow()
                for (it in items) {
                    if (it.metadataMissing) { unknown++; continue }
                    if (it.deletedAt + days * 86_400_000L > now) { fresh++; continue }
                    val trashed = Paths.get(it.trashedPath)
                    deleteTree(trashed)
                    cleanupItemContainer(trashed)
                    for (root in trashRootsFor(volumeRoots)) Files.deleteIfExists(root.resolve(INFO_DIR).resolve("${it.id}$INFO_EXTENSION"))
                    purged++
                }
                Result.success(Triple(purged, fresh, unknown))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /** Count expired trash entries without deleting them. */
    suspend fun expiredCount(volumeRoots: List<String>, days: Int, now: Long = System.currentTimeMillis()): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching { listTrashItems(volumeRoots).getOrThrow().count { !it.metadataMissing && it.deletedAt + days * 86_400_000L <= now } }
        }

    private fun deleteTree(p: Path) {
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            Files.newDirectoryStream(p).use { st -> st.toList() }.forEach { deleteTree(it) }
        }
        Files.deleteIfExists(p)
    }

    suspend fun restore(ids: List<String>, volumeRoots: List<String>): Result<Int> = withContext(Dispatchers.IO) {
        try {
            var count = 0
            for (id in ids.toSet()) {
                if (!validId(id)) continue
                for (trashRoot in trashRootsFor(volumeRoots)) {
                    val infoPath = trashRoot.resolve(INFO_DIR).resolve("$id$INFO_EXTENSION")
                    val item = (if (Files.exists(infoPath, LinkOption.NOFOLLOW_LINKS))
                        runCatching { readConfinedInfo(infoPath, trashRoot) }.getOrNull() else null)
                        ?: orphanItems(trashRoot).firstOrNull { it.id == id }
                        ?: continue
                    val trashed = Paths.get(item.trashedPath).toAbsolutePath().normalize()
                    val original = Paths.get(item.originalPath).toAbsolutePath().normalize()
                    Files.createDirectories(original.parent)
                    val restoreTarget = resolveConflict(original)
                    movePath(trashed, restoreTarget)
                    cleanupItemContainer(trashed)
                    Files.deleteIfExists(infoPath)
                    count++
                    break
                }
            }
            Result.success(count)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Use a trash record only if its paths stay within this item folder and volume. */
    private fun readConfinedInfo(infoPath: Path, trashRoot: Path): TrashItem? {
        val item = readInfo(infoPath)
        val idFromName = infoPath.fileName.toString().removeSuffix(INFO_EXTENSION)
        if (item.id != idFromName || !validId(item.id)) return null
        val root = trashRoot.toAbsolutePath().normalize()
        val trashed = Paths.get(item.trashedPath).toAbsolutePath().normalize()
        if (trashed.parent != root.resolve(FILES_DIR).resolve(item.id)) return null
        val volume = root.parent ?: return null
        val original = Paths.get(item.originalPath).toAbsolutePath().normalize()
        if (original == volume || !original.startsWith(volume) || original.startsWith(root)) return null
        return item
    }

    /** Keep files/<id>/<name> payloads visible and restorable even if their metadata is unusable. */
    private fun orphanItems(trashRoot: Path): List<TrashItem> {
        val root = trashRoot.toAbsolutePath().normalize()
        val filesDir = root.resolve(FILES_DIR)
        val volume = root.parent ?: return emptyList()
        if (!Files.isDirectory(filesDir, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        return Files.newDirectoryStream(filesDir).use { stream ->
            stream.mapNotNull { itemDir ->
                val id = itemDir.fileName.toString()
                if (!validId(id) || !Files.isDirectory(itemDir, LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
                val info = root.resolve(INFO_DIR).resolve("$id$INFO_EXTENSION")
                if (Files.exists(info, LinkOption.NOFOLLOW_LINKS) &&
                    runCatching { readConfinedInfo(info, root) }.getOrNull() != null) return@mapNotNull null
                val payload = Files.newDirectoryStream(itemDir).use { it.toList() }.singleOrNull() ?: return@mapNotNull null
                val name = payload.fileName.toString()
                TrashItem(
                    id = id,
                    name = name,
                    originalPath = volume.resolve(name).toString(),
                    trashedPath = payload.toString(),
                    deletedAt = id.substringBefore('-').toLongOrNull()
                        ?: Files.getLastModifiedTime(itemDir, LinkOption.NOFOLLOW_LINKS).toMillis(),
                    size = calculateSize(payload),
                    isDirectory = Files.isDirectory(payload, LinkOption.NOFOLLOW_LINKS),
                    metadataMissing = true,
                )
            }.toList()
        }
    }

    private fun validId(id: String): Boolean =
        id.isNotEmpty() && id != "." && id != ".." && !id.contains('/') && !id.contains('\\')

    // MCC: permanentlyDelete and emptyTrash are removed on purpose; purgeExpired (above) deletes only what is older than the user period.
    // Items stay for the user period (DEFAULT_TTL_DAYS, from trash_period.json); purgeExpired then deletes them for good.

    private fun trashRootFor(source: Path, volumeRoots: List<Path>): Path {
        val matchingRoot = volumeRoots
            .filter { source.startsWith(it) }
            .maxByOrNull { it.nameCount }

        if (matchingRoot != null) return matchingRoot.resolve(TRASH_DIR_NAME)

        val slashPath = source.toString().replace('\\', '/')
        return when {
            slashPath == "/storage/emulated/0" || slashPath.startsWith("/storage/emulated/0/") ->
                Paths.get("/storage/emulated/0", TRASH_DIR_NAME)
            slashPath == "/sdcard" || slashPath.startsWith("/sdcard/") ->
                Paths.get("/sdcard", TRASH_DIR_NAME)
            slashPath.startsWith("/storage/") -> {
                val parts = slashPath.split('/').filter { it.isNotEmpty() }
                if (parts.size >= 2) Paths.get("/storage", parts[1], TRASH_DIR_NAME)
                else source.parent.resolve(TRASH_DIR_NAME)
            }
            else -> source.parent.resolve(TRASH_DIR_NAME)
        }
    }

    private fun trashRootsFor(volumeRoots: List<String>): List<Path> {
        return normalizeRoots(volumeRoots)
            .map { it.resolve(TRASH_DIR_NAME) }
            .distinctBy { it.toString() }
    }

    private fun normalizeRoots(volumeRoots: List<String>): List<Path> {
        return volumeRoots
            .mapNotNull { root -> runCatching { Paths.get(root).toAbsolutePath().normalize() }.getOrNull() }
            .distinctBy { it.toString() }
    }

    private fun findInfoFiles(ids: List<String>, volumeRoots: List<String>): List<Path> {
        val idSet = ids.toSet()
        return trashRootsFor(volumeRoots).flatMap { trashRoot ->
            val infoDir = trashRoot.resolve(INFO_DIR)
            if (!Files.isDirectory(infoDir, LinkOption.NOFOLLOW_LINKS)) {
                emptyList()
            } else {
                idSet.mapNotNull { id ->
                    val info = infoDir.resolve("$id$INFO_EXTENSION")
                    if (Files.exists(info, LinkOption.NOFOLLOW_LINKS)) info else null
                }
            }
        }
    }

    private fun movePath(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target)
        }
    }

    private fun writeInfo(infoPath: Path, id: String, source: Path, target: Path, deletedAt: Long, isDirectory: Boolean) {
        val props = Properties().apply {
            setProperty(KEY_ID, id)
            setProperty(KEY_NAME, source.fileName.toString())
            setProperty(KEY_ORIGINAL_PATH, source.toString())
            setProperty(KEY_TRASHED_PATH, target.toString())
            setProperty(KEY_DELETED_AT, deletedAt.toString())
            setProperty(KEY_IS_DIRECTORY, isDirectory.toString())
        }
        val tmp = infoPath.resolveSibling(infoPath.fileName.toString() + ".tmp")
        Files.newBufferedWriter(tmp, StandardCharsets.UTF_8).use { writer -> props.store(writer, null) }
        movePath(tmp, infoPath)
    }

    private fun readInfo(infoPath: Path): TrashItem {
        val props = Properties()
        Files.newBufferedReader(infoPath, StandardCharsets.UTF_8).use { reader ->
            props.load(reader)
        }
        val trashedPath = requireProperty(props, KEY_TRASHED_PATH)
        return TrashItem(
            id = requireProperty(props, KEY_ID),
            name = props.getProperty(KEY_NAME) ?: Paths.get(trashedPath).fileName.toString(),
            originalPath = requireProperty(props, KEY_ORIGINAL_PATH),
            trashedPath = trashedPath,
            deletedAt = requireProperty(props, KEY_DELETED_AT).toLong(),
            size = calculateSize(Paths.get(trashedPath)),
            isDirectory = props.getProperty(KEY_IS_DIRECTORY)?.toBoolean() ?: Files.isDirectory(
                Paths.get(trashedPath),
                LinkOption.NOFOLLOW_LINKS,
            ),
        )
    }

    private fun requireProperty(props: Properties, key: String): String {
        return props.getProperty(key) ?: throw IOException("Trash metadata missing $key")
    }

    private fun cleanupItemContainer(trashedPath: Path) {
        val itemDir = trashedPath.parent
        if (itemDir?.parent?.fileName?.toString() == FILES_DIR) {
            Files.deleteIfExists(itemDir)
        }
    }

    private fun resolveConflict(target: Path): Path {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return target
        val fileName = target.fileName.toString()
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var counter = 1
        var candidate: Path
        do {
            candidate = target.resolveSibling("${base} (restored $counter)$ext")
            counter++
        } while (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS))
        return candidate
    }

    private fun calculateSize(path: Path): Long {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return 0L
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return Files.size(path)

        var total = 0L
        Files.walk(path).use { stream ->
            stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                .forEach { total += Files.size(it) }
        }
        return total
    }

    private fun isInsideTrash(path: Path): Boolean {
        return path.any { it.toString() == TRASH_DIR_NAME }
    }

    companion object {
        const val TRASH_DIR_NAME = ".MCC-Trash"
        const val DEFAULT_TTL_DAYS = mcc.fm.TrashPeriodSource.DEFAULT   // Use the same retention default as the app.
        private const val FILES_DIR = "files"
        private const val INFO_DIR = "info"
        private const val INFO_EXTENSION = ".trashinfo"
        private const val KEY_ID = "id"
        private const val KEY_NAME = "name"
        private const val KEY_ORIGINAL_PATH = "originalPath"
        private const val KEY_TRASHED_PATH = "trashedPath"
        private const val KEY_DELETED_AT = "deletedAt"
        private const val KEY_IS_DIRECTORY = "isDirectory"
        private const val DAY_MILLIS = 24L * 60L * 60L * 1000L
    }
}
