/*
 * Ported from FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer (commit 6492cdc).
 * MIT License. Copyright (c) 2025 SysAdminDoc. Full license text: fm/LICENSE-FileExplorer-MIT.txt
 * (also shown in the app: About / Licences).
 * Any changes by PetronusOperationalCentre are licensed under PolyForm Noncommercial 1.0.0.
 * Changes for MCC (0.8.1): move recovery never deletes the only complete copy (keeps both, reports
 * a conflict); manifest paths are confined (staged inside the operation folder, deleted/committed paths direct
 * children of the base folder); a journal with a path outside is kept, not acted on, and reported.
 * 0.8.2: the confinement check also runs on real paths (symlinked ancestors); a failed
 * move back keeps the journal and its data (held) instead of deleting it; the conflict text no longer claims
 * which copy is complete.
 * A journal whose manifest is missing or malformed is never deleted; it is reported as a
 * conflict naming its path on every recovery attempt.
 */
package com.explorer.fileexplorer.core.storage

import java.io.File
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Base64

enum class StagingRecoveryPolicy {
    CLEAN,
    ROLLBACK,
}

data class StagedEntry(
    val originalPath: String,
    val stagedPath: String,
    val committedPath: String? = null,
    val state: String = FileOperationStaging.STATE_PLANNED,
)

data class StagingManifest(
    val operation: String,
    val recoveryPolicy: StagingRecoveryPolicy,
    val entries: List<StagedEntry> = emptyList(),
)

/**
 * Durable, filesystem-local staging for operations that touch more than one path.
 * The manifest is replaced atomically before and after every visible mutation.
 */
object FileOperationStaging {
    const val ROOT_DIRECTORY = ".fileexplorer-staging"
    const val STATE_PLANNED = "PLANNED"
    const val STATE_STAGED = "STAGED"
    const val STATE_BACKUP_MOVED = "BACKUP_MOVED"
    const val STATE_TARGET_COMMITTED = "TARGET_COMMITTED"
    const val STATE_COMMITTED = "COMMITTED"

    private const val MANIFEST_NAME = "manifest"
    private const val TEMP_MANIFEST_NAME = ".manifest.tmp"
    private const val FORMAT = "FILEEXPLORER-STAGING-1"
    const val HELD_MARKER = "held-conflict"

    /**
     * Recovery must not create, move or remove original files under these roots.
     * At startup the app adds its private data directory. A journal in shared storage could otherwise
     * direct recovery into that directory. Such entries fail and the journal stays on hold.
     * Check both the written path and its real location, including symbolic links in parent directories.
     */
    @Volatile
    var forbiddenRoots: Set<File> = emptySet()

    private fun forbidden(original: File): Boolean {
        val roots = forbiddenRoots
        if (roots.isEmpty()) return false
        val p = runCatching { original.absoluteFile.toPath().normalize() }.getOrNull() ?: return true
        val real = realPath(p) ?: p
        return roots.any { r ->
            val rp = runCatching { r.absoluteFile.toPath().normalize() }.getOrNull() ?: return@any false
            val rr = realPath(rp, followLast = true) ?: rp
            p.startsWith(rp) || p.startsWith(rr) || real.startsWith(rp) || real.startsWith(rr)
        }
    }

    fun createOperation(baseDirectory: File, operation: String, recoveryPolicy: StagingRecoveryPolicy): File {
        require(operation.isNotBlank()) { "Staging operation must not be blank" }
        if (!baseDirectory.exists() && !baseDirectory.mkdirs() && !baseDirectory.isDirectory) {
            throw IllegalStateException("Unable to create staging base: ${baseDirectory.path}")
        }
        val root = baseDirectory.resolve(ROOT_DIRECTORY)
        if (!root.exists() && !root.mkdirs() && !root.isDirectory) {
            throw IllegalStateException("Unable to create staging directory: ${root.path}")
        }
        val operationRoot = Files.createTempDirectory(root.toPath(), ".$operation-").toFile()
        writeManifest(operationRoot, StagingManifest(operation, recoveryPolicy))
        return operationRoot
    }

    fun writeManifest(operationRoot: File, manifest: StagingManifest) {
        if (!operationRoot.exists() && !operationRoot.mkdirs() && !operationRoot.isDirectory) {
            throw IllegalStateException("Unable to create operation journal: ${operationRoot.path}")
        }
        val temporary = operationRoot.resolve(TEMP_MANIFEST_NAME)
        temporary.outputStream().bufferedWriter(StandardCharsets.UTF_8).use { writer ->
            writer.appendLine(FORMAT)
            writer.appendLine(
                listOf(
                    encode(manifest.operation),
                    manifest.recoveryPolicy.name,
                ).joinToString("|"),
            )
            manifest.entries.forEach { entry ->
                writer.appendLine(
                    listOf(
                        encode(entry.originalPath),
                        encode(entry.stagedPath),
                        encode(entry.committedPath ?: ""),
                        entry.state,
                    ).joinToString("|"),
                )
            }
        }
        forceFile(temporary)
        atomicMove(temporary.toPath(), operationRoot.resolve(MANIFEST_NAME).toPath(), replaceExisting = true)
        forceDirectory(operationRoot)
    }

    fun readManifest(operationRoot: File): StagingManifest? {
        val manifestFile = operationRoot.resolve(MANIFEST_NAME)
        if (!manifestFile.isFile) return null
        return runCatching {
            val lines = manifestFile.readLines(StandardCharsets.UTF_8)
            require(lines.firstOrNull() == FORMAT) { "Unsupported staging manifest" }
            val header = lines.getOrNull(1)?.split('|') ?: error("Missing staging manifest header")
            require(header.size == 2) { "Invalid staging manifest header" }
            val policy = StagingRecoveryPolicy.valueOf(header[1])
            val entries = lines.drop(2).filter { it.isNotBlank() }.map { line ->
                val fields = line.split('|')
                require(fields.size == 4) { "Invalid staging manifest entry" }
                StagedEntry(
                    originalPath = decode(fields[0]),
                    stagedPath = decode(fields[1]),
                    committedPath = decode(fields[2]).ifBlank { null },
                    state = fields[3].also { require(it.isNotBlank()) },
                )
            }
            StagingManifest(decode(header[0]), policy, entries)
        }.getOrNull()
    }

    /**
     * Reconciles abandoned journals from a previous process. ROLLBACK journals restore
     * entries that were moved out of their original location; CLEAN journals discard
     * private staging data. Missing or malformed journals are kept untouched and reported as conflicts.
     */
    fun recoverOrphaned(baseDirectory: File): Int = recoverOrphanedReport(baseDirectory).recovered

    /** MCC 0.8.1: what recovery did, and the conflicts it left for the user (both copies kept) */
    data class RecoveryReport(val recovered: Int, val conflicts: List<String>)

    fun recoverOrphanedReport(baseDirectory: File): RecoveryReport {
        val root = baseDirectory.resolve(ROOT_DIRECTORY)
        val operations = root.listFiles().orEmpty().filter { it.isDirectory }
        var recovered = 0
        val conflicts = mutableListOf<String>()
        operations.forEach { operationRoot ->
            val held = operationRoot.resolve(HELD_MARKER)
            if (held.isFile) {                       // kept on purpose earlier: report again, never act
                conflicts += runCatching { held.readText(StandardCharsets.UTF_8) }.getOrDefault(operationRoot.path)
                return@forEach
            }
            val manifest = readManifest(operationRoot)
            if (manifest == null) {
                // fail-closed: a missing or unreadable journal may sit next to the only copy
                // of deleted or moved bytes. Never delete it, never write a marker; report it on every attempt.
                val state = if (operationRoot.resolve(MANIFEST_NAME).isFile) "corrupted" else "missing"
                conflicts += "manifest $state in journal ${operationRoot.name}. No changes made. Data kept in ${operationRoot.path}"
                return@forEach
            }
            if (manifest.recoveryPolicy == StagingRecoveryPolicy.ROLLBACK) {
                val bad = unconfinedPath(manifest, baseDirectory, operationRoot)
                if (bad != null) {
                    val msg = "journal ${operationRoot.name} references a path outside its folder ($bad). No changes made"
                    runCatching { held.writeText(msg, StandardCharsets.UTF_8) }
                    conflicts += msg
                    return@forEach
                }
                val failed = mutableListOf<String>()
                recoverRollback(manifest, conflicts, failed).also { recovered += it }
                if (failed.isNotEmpty()) {
                    // Rollback failed and the staged data remains inside this
                    // journal: keep the journal (held), report, never delete it
                    val msg = "journal ${operationRoot.name} could not restore ${failed.joinToString()}. Data kept in ${operationRoot.path}"
                    runCatching { held.writeText(msg, StandardCharsets.UTF_8) }
                    conflicts += msg
                    return@forEach
                }
            }
            deleteRecursively(operationRoot)
        }
        return RecoveryReport(recovered, conflicts)
    }

    /** First ROLLBACK manifest path that recovery would delete or overwrite outside its own folder. */
    private fun unconfinedPath(manifest: StagingManifest, base: File, operationRoot: File): String? {
        val opRoot = operationRoot.absoluteFile.toPath().normalize()
        val baseDir = base.absoluteFile.toPath().normalize()
        fun normal(p: String) = runCatching { File(p).absoluteFile.toPath().normalize() }.getOrNull()
        lexicalUnconfined(manifest, opRoot, baseDir, ::normal)?.let { return it }
        // Check real paths as well so that a symlinked ancestor cannot lead outside the directory.
        val realOp = realPath(opRoot, followLast = true) ?: return operationRoot.path
        val realBase = realPath(baseDir, followLast = true) ?: return base.path
        return lexicalUnconfined(manifest, realOp, realBase) { p -> normal(p)?.let(::realPath) }
    }

    /** the real path of [p]: the nearest existing ancestor resolved with toRealPath, the missing rest appended */
    private fun realPath(p: Path, followLast: Boolean = false): Path? = runCatching {
        var head: Path? = p
        val tail = ArrayDeque<Path>()
        while (head != null && !Files.exists(head, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            tail.addFirst(head.fileName ?: return null); head = head.parent
        }
        // an existing last element that is itself a symlink stays as the link (it is moved, not followed)
        var r = when {
            head == null -> p.root ?: return null
            !followLast && head == p && Files.isSymbolicLink(head) -> (head.parent?.toRealPath() ?: return null).resolve(head.fileName)
            else -> head.toRealPath()
        }
        tail.forEach { r = r.resolve(it) }
        r.normalize()
    }.getOrNull()

    private fun lexicalUnconfined(manifest: StagingManifest, opRoot: Path, baseDir: Path, normal: (String) -> Path?): String? {
        manifest.entries.forEachIndexed { index, entry ->
            val staged = normal(entry.stagedPath)
            if (staged == null || staged == opRoot || !staged.startsWith(opRoot)) return entry.stagedPath
            val committed = entry.committedPath
            if (committed != null && entry.state == STATE_TARGET_COMMITTED && normal(committed)?.parent != baseDir) {
                return committed
            }
            // the original of a delete or of a replaced target is deleted on rollback: it must be in the base folder.
            // The original of a move (index 0) lives elsewhere; recovery only creates it, never overwrites it.
            val originalDeletable = manifest.operation == "delete" || index > 0 || entry.state == STATE_BACKUP_MOVED
            if (originalDeletable && normal(entry.originalPath)?.parent != baseDir) return entry.originalPath
            if (normal(entry.originalPath) == null) return entry.originalPath
        }
        return null
    }

    /** true when [a] and [b] hold the same tree: same names, same bytes */
    private fun sameTree(a: File, b: File): Boolean {
        if (Files.isSymbolicLink(a.toPath()) || Files.isSymbolicLink(b.toPath())) return false
        if (a.isDirectory != b.isDirectory) return false
        if (!a.isDirectory) return a.isFile && b.isFile && a.length() == b.length() &&
            runCatching { sameBytes(a, b) }.getOrDefault(false)
        val na = a.list().orEmpty().sorted()
        val nb = b.list().orEmpty().sorted()
        return na == nb && na.all { sameTree(File(a, it), File(b, it)) }
    }

    private fun sameBytes(a: File, b: File): Boolean {
        a.inputStream().buffered().use { x ->
            b.inputStream().buffered().use { y ->
                while (true) {
                    val p = x.read()
                    if (p != y.read()) return false
                    if (p < 0) return true
                }
            }
        }
    }

    private fun recoverRollback(manifest: StagingManifest, conflicts: MutableList<String> = mutableListOf(),
                                failed: MutableList<String> = mutableListOf()): Int {
        var recovered = 0
        val restoredBackups = hashSetOf<String>()
        manifest.entries
            .filter { it.state == STATE_BACKUP_MOVED }
            .forEach { entry ->
                val original = File(entry.originalPath)
                val staged = File(entry.stagedPath)
                if (staged.exists() && forbidden(original)) {
                    failed += original.path
                } else if (staged.exists()) {
                    deleteIfExists(original)
                    original.parentFile?.mkdirs()
                    runCatching { atomicMove(staged.toPath(), original.toPath(), replaceExisting = false) }
                        .onSuccess {
                            recovered++
                            restoredBackups += original.path
                        }
                        .onFailure { failed += original.path }
                }
            }

        manifest.entries.forEach { entry ->
            if (entry.state == STATE_COMMITTED) {
                deleteIfExists(File(entry.stagedPath))
                return@forEach
            }
            val original = File(entry.originalPath)
            val staged = File(entry.stagedPath)
            when (entry.state) {
                STATE_TARGET_COMMITTED -> {
                    val committed = entry.committedPath?.let(::File)
                    if (manifest.operation == "move" && !original.exists() && committed?.exists() == true) {
                        if (forbidden(original)) {
                            failed += original.path
                        } else {
                            original.parentFile?.mkdirs()
                            runCatching { atomicMove(committed.toPath(), original.toPath(), replaceExisting = false) }
                                .onSuccess { recovered++ }
                                .onFailure { failed += original.path }
                        }
                    } else if (manifest.operation == "move" && original.exists() && committed?.exists() == true &&
                        !sameTree(original, committed)) {
                        // The source was partly deleted already; the committed copy may be the only complete
                        // one. Keep both, tell the user.
                        conflicts += "Move of “${original.name}” interrupted. Source ${original.path} and copy ${committed.path} " +
                            "differ (incomplete source, changed bytes or read error). Both kept. " +
                            "Neither file has been verified as complete"
                    } else {
                        if (committed?.path !in restoredBackups) committed?.let(::deleteIfExists)
                    }
                    if (staged.exists()) deleteRecursively(staged)
                }
                STATE_STAGED -> {
                    if (manifest.operation in setOf("delete", "move") && !original.exists() && staged.exists()) {
                        if (forbidden(original)) {
                            failed += original.path
                        } else {
                            original.parentFile?.mkdirs()
                            runCatching { atomicMove(staged.toPath(), original.toPath(), replaceExisting = false) }
                                .onSuccess { recovered++ }
                                .onFailure { failed += original.path }
                        }
                    } else if (staged.exists()) {
                        deleteRecursively(staged)
                    }
                }
                else -> {
                    // Keep a backup in the held journal if a forbidden root or a failed move prevented restoration.
                    if (staged.exists() && original.path !in failed) deleteRecursively(staged)
                }
            }
        }
        return recovered
    }

    fun deleteIfExists(file: File) {
        if (file.exists() || Files.isSymbolicLink(file.toPath())) deleteRecursively(file)
    }

    fun deleteRecursively(file: File) {
        if (Files.isSymbolicLink(file.toPath())) {
            Files.deleteIfExists(file.toPath())
            return
        }
        file.listFiles().orEmpty().forEach(::deleteRecursively)
        Files.deleteIfExists(file.toPath())
    }

    fun atomicMove(source: Path, target: Path, replaceExisting: Boolean) {
        val options = if (replaceExisting) {
            arrayOf(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } else {
            arrayOf(StandardCopyOption.ATOMIC_MOVE)
        }
        try {
            Files.move(source, target, *options)
        } catch (_: AtomicMoveNotSupportedException) {
            val fallback = if (replaceExisting) {
                arrayOf(StandardCopyOption.REPLACE_EXISTING)
            } else {
                emptyArray()
            }
            Files.move(source, target, *fallback)
        }
    }

    fun forceFile(file: File) {
        if (!file.isFile) return
        runCatching {
            FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { channel -> channel.force(true) }
        }
    }

    fun forceDirectory(directory: File) {
        runCatching {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { channel -> channel.force(true) }
        }
    }

    private fun encode(value: String): String = Base64.getEncoder()
        .encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun decode(value: String): String = String(
        Base64.getDecoder().decode(value),
        StandardCharsets.UTF_8,
    )
}
