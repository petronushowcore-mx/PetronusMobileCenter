/*
 * Ported from FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer (commit 6492cdc).
 * MIT License. Copyright (c) 2025 SysAdminDoc. Full license text: fm/LICENSE-FileExplorer-MIT.txt
 * (also shown in the app: About / Licences).
 * Any changes by PetronusOperationalCentre are licensed under PolyForm Noncommercial 1.0.0.
 * MCC 0.8.1 regression tests cover preserving the only complete copy during recovery and keeping manifest paths
 * within their permitted directories. Tests for 0.8.2 cover symlinked ancestors and failed rollback (recovery
 * keeps the journal).
 */
package com.explorer.fileexplorer.core.storage

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileOperationStagingTest {
    private val roots = mutableListOf<java.nio.file.Path>()

    @AfterTest
    fun cleanup() {
        roots.forEach { FileOperationStaging.deleteRecursively(it.toFile()) }
        roots.clear()
    }

    @Test
    fun interruptedMoveRestoresTheOriginalPath() {
        val root = tempRoot()
        val original = root.resolve("source.txt").toFile().apply { writeText("payload") }
        val operation = FileOperationStaging.createOperation(root.toFile(), "move", StagingRecoveryPolicy.ROLLBACK)
        val staged = operation.toPath().resolve("payload/source.txt")
        Files.createDirectories(staged.parent)
        FileOperationStaging.writeManifest(
            operation,
            StagingManifest(
                "move",
                StagingRecoveryPolicy.ROLLBACK,
                listOf(StagedEntry(original.path, staged.toString(), "/destination/source.txt", FileOperationStaging.STATE_STAGED)),
            ),
        )
        FileOperationStaging.atomicMove(original.toPath(), staged, replaceExisting = false)

        assertEquals(1, FileOperationStaging.recoverOrphaned(root.toFile()))
        assertEquals("payload", original.readText())
        assertFalse(operation.exists())
    }

    @Test
    fun interruptedCopyRemovesTheUncommittedDestination() {
        val root = tempRoot()
        val source = root.resolve("source.txt").toFile().apply { writeText("source") }
        val target = root.resolve("target.txt").toFile().apply { writeText("new") }
        val operation = FileOperationStaging.createOperation(root.toFile(), "copy", StagingRecoveryPolicy.ROLLBACK)
        val staged = operation.toPath().resolve("payload/source.txt")
        Files.createDirectories(staged.parent)
        staged.toFile().writeText("staged")
        FileOperationStaging.writeManifest(
            operation,
            StagingManifest(
                "copy",
                StagingRecoveryPolicy.ROLLBACK,
                listOf(StagedEntry(source.path, staged.toString(), target.path, FileOperationStaging.STATE_TARGET_COMMITTED)),
            ),
        )

        FileOperationStaging.recoverOrphaned(root.toFile())

        assertTrue(source.exists())
        assertFalse(target.exists())
    }

    @Test
    fun interruptedOverwriteRestoresTheDestinationBackup() {
        val root = tempRoot()
        val target = root.resolve("target.txt").toFile().apply { writeText("old") }
        val operation = FileOperationStaging.createOperation(root.toFile(), "copy", StagingRecoveryPolicy.ROLLBACK)
        val staged = operation.toPath().resolve("payload/source.txt")
        val backup = operation.toPath().resolve("backup/target.txt")
        Files.createDirectories(staged.parent)
        Files.createDirectories(backup.parent)
        staged.toFile().writeText("new")
        FileOperationStaging.atomicMove(target.toPath(), backup, replaceExisting = false)
        FileOperationStaging.writeManifest(
            operation,
            StagingManifest(
                "copy",
                StagingRecoveryPolicy.ROLLBACK,
                listOf(
                    StagedEntry("/source.txt", staged.toString(), target.path, FileOperationStaging.STATE_TARGET_COMMITTED),
                    StagedEntry(target.path, backup.toString(), state = FileOperationStaging.STATE_BACKUP_MOVED),
                ),
            ),
        )
        target.writeText("new")

        FileOperationStaging.recoverOrphaned(root.toFile())

        assertEquals("old", target.readText())
    }

    // Recovery when only one complete copy remains
    private fun moveJournal(base: java.nio.file.Path, original: java.io.File, committed: java.io.File): java.io.File {
        val operation = FileOperationStaging.createOperation(base.toFile(), "move", StagingRecoveryPolicy.ROLLBACK)
        FileOperationStaging.writeManifest(
            operation,
            StagingManifest(
                "move",
                StagingRecoveryPolicy.ROLLBACK,
                listOf(StagedEntry(original.path, operation.toPath().resolve("payload/${original.name}").toString(),
                    committed.path, FileOperationStaging.STATE_TARGET_COMMITTED)),
            ),
        )
        return operation
    }

    @Test
    fun a1_moveRecoveryKeepsTheOnlyCompleteCopyWhenSourceWasPartlyDeleted() {
        val root = tempRoot()
        val src = root.resolve("a/folder").toFile().apply { mkdirs() }
        java.io.File(src, "f2.txt").writeText("two")              // f1 already deleted before the crash
        val dest = root.resolve("b").toFile().apply { mkdirs() }
        val committed = java.io.File(dest, "folder").apply { mkdirs() }
        java.io.File(committed, "f1.txt").writeText("one")
        java.io.File(committed, "f2.txt").writeText("two")
        moveJournal(dest.toPath(), src, committed)

        val report = FileOperationStaging.recoverOrphanedReport(dest)

        assertEquals("one", java.io.File(committed, "f1.txt").readText())
        assertEquals("two", java.io.File(committed, "f2.txt").readText())
        assertEquals("two", java.io.File(src, "f2.txt").readText())
        assertEquals(1, report.conflicts.size)
        assertTrue(report.conflicts[0].contains("Both kept"))
        // Since 0.8.3 the message makes no claim about which copy is complete.
        val c = report.conflicts[0]
        assertTrue(c.contains("Neither file has been verified as complete"), c)
        for (claim in listOf("complete copy", "copy is complete", "copy is intact", "full copy", "complete copy"))
            assertFalse(c.contains(claim), "claim “$claim” in: $c")
    }

    @Test
    fun a1_moveRecoveryStillRollsBackWhenSourceIsIntact() {
        val root = tempRoot()
        val src = root.resolve("a/folder").toFile().apply { mkdirs() }
        java.io.File(src, "f1.txt").writeText("one")
        val dest = root.resolve("b").toFile().apply { mkdirs() }
        val committed = java.io.File(dest, "folder").apply { mkdirs() }
        java.io.File(committed, "f1.txt").writeText("one")
        moveJournal(dest.toPath(), src, committed)

        val report = FileOperationStaging.recoverOrphanedReport(dest)

        assertTrue(report.conflicts.isEmpty())
        assertFalse(committed.exists())
        assertEquals("one", java.io.File(src, "f1.txt").readText())
    }

    // Manifest path confinement
    @Test
    fun a2_stagedPathOutsideTheOperationFolderIsNotDeleted() {
        val root = tempRoot()
        val base = root.resolve("base").toFile().apply { mkdirs() }
        val victim = root.resolve("victim").toFile().apply { mkdirs(); java.io.File(this, "keep.txt").writeText("k") }
        val operation = FileOperationStaging.createOperation(base, "copy", StagingRecoveryPolicy.ROLLBACK)
        FileOperationStaging.writeManifest(operation, StagingManifest("copy", StagingRecoveryPolicy.ROLLBACK,
            listOf(StagedEntry("/x", victim.path, null, FileOperationStaging.STATE_PLANNED))))

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertEquals("k", java.io.File(victim, "keep.txt").readText())
        assertEquals(1, report.conflicts.size)
        assertTrue(operation.exists())                                     // journal kept for inspection
        assertEquals(1, FileOperationStaging.recoverOrphanedReport(base).conflicts.size)  // reported again, not acted on
        assertEquals("k", java.io.File(victim, "keep.txt").readText())
    }

    @Test
    fun a2_committedAndBackupOriginalOutsideTheBaseFolderAreNotDeleted() {
        val root = tempRoot()
        val base = root.resolve("base").toFile().apply { mkdirs() }
        val outside = root.resolve("other.txt").toFile().apply { writeText("o") }
        val operation = FileOperationStaging.createOperation(base, "copy", StagingRecoveryPolicy.ROLLBACK)
        val staged = operation.toPath().resolve("payload/x.txt").toString()
        FileOperationStaging.writeManifest(operation, StagingManifest("copy", StagingRecoveryPolicy.ROLLBACK,
            listOf(StagedEntry("/x", staged, outside.path, FileOperationStaging.STATE_TARGET_COMMITTED))))
        assertEquals(1, FileOperationStaging.recoverOrphanedReport(base).conflicts.size)
        assertEquals("o", outside.readText())

        val base2 = root.resolve("base2").toFile().apply { mkdirs() }
        val op2 = FileOperationStaging.createOperation(base2, "copy", StagingRecoveryPolicy.ROLLBACK)
        val backup = op2.toPath().resolve("backup/t.txt").also { Files.createDirectories(it.parent) }
        backup.toFile().writeText("b")
        FileOperationStaging.writeManifest(op2, StagingManifest("copy", StagingRecoveryPolicy.ROLLBACK,
            listOf(StagedEntry(outside.path, backup.toString(), state = FileOperationStaging.STATE_BACKUP_MOVED))))
        assertEquals(1, FileOperationStaging.recoverOrphanedReport(base2).conflicts.size)
        assertEquals("o", outside.readText())
    }

    // Symlinked ancestors and failed rollback
    @Test
    fun r2_symlinkedAncestorInsideTheOperationFolderDoesNotLeadOut() {
        val root = tempRoot()
        val base = root.resolve("base").toFile().apply { mkdirs() }
        val victim = root.resolve("victim").toFile().apply { mkdirs(); java.io.File(this, "keep.txt").writeText("k") }
        val operation = FileOperationStaging.createOperation(base, "copy", StagingRecoveryPolicy.ROLLBACK)
        Files.createSymbolicLink(operation.toPath().resolve("esc"), victim.toPath())
        val staged = operation.toPath().resolve("esc/keep.txt").toString()   // lexically inside, really outside
        FileOperationStaging.writeManifest(operation, StagingManifest("copy", StagingRecoveryPolicy.ROLLBACK,
            listOf(StagedEntry(base.resolve("keep.txt").path, staged, null, FileOperationStaging.STATE_STAGED))))

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertEquals("k", java.io.File(victim, "keep.txt").readText())
        assertEquals(1, report.conflicts.size)
        assertTrue(operation.exists())
    }

    @Test
    fun r2_symlinkedBaseItselfStillRecovers() {
        val root = tempRoot()
        val real = root.resolve("real").toFile().apply { mkdirs() }
        val base = root.resolve("alias").also { Files.createSymbolicLink(it, real.toPath()) }.toFile()
        val original = java.io.File(base, "x.txt")
        val operation = FileOperationStaging.createOperation(base, "delete", StagingRecoveryPolicy.ROLLBACK)
        val staged = operation.toPath().resolve("payload/x.txt").also { Files.createDirectories(it.parent) }
        staged.toFile().writeText("p")
        FileOperationStaging.writeManifest(operation, StagingManifest("delete", StagingRecoveryPolicy.ROLLBACK,
            listOf(StagedEntry(original.path, staged.toString(), null, FileOperationStaging.STATE_STAGED))))

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertTrue(report.conflicts.isEmpty(), report.conflicts.toString())
        assertEquals("p", original.readText())
    }

    @Test
    fun r4_failedMoveBackKeepsTheJournalAndItsData() {
        val root = tempRoot()
        val blocker = root.resolve("blocker").toFile().apply { writeText("not a folder") }
        val original = java.io.File(blocker, "x.txt")                     // parent is a file: the move back fails
        val base = root.resolve("b").toFile().apply { mkdirs() }
        val operation = FileOperationStaging.createOperation(base, "move", StagingRecoveryPolicy.ROLLBACK)
        val staged = operation.toPath().resolve("payload/x.txt").also { Files.createDirectories(it.parent) }
        staged.toFile().writeText("only copy")
        FileOperationStaging.writeManifest(operation, StagingManifest("move", StagingRecoveryPolicy.ROLLBACK,
            listOf(StagedEntry(original.path, staged.toString(), null, FileOperationStaging.STATE_STAGED))))

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertEquals("only copy", staged.toFile().readText())              // before 0.8.2 the journal was deleted
        assertEquals(1, report.conflicts.size)
        assertTrue(report.conflicts[0].contains("could not restore"))
        assertEquals(1, FileOperationStaging.recoverOrphanedReport(base).conflicts.size)   // held: reported, not acted on
        assertEquals("only copy", staged.toFile().readText())
    }

    // Recovery with a missing or malformed manifest
    private fun payloadJournal(base: java.io.File): Pair<java.io.File, java.io.File> {
        val operation = FileOperationStaging.createOperation(base, "delete", StagingRecoveryPolicy.ROLLBACK)
        val payload = java.io.File(operation, "payload/only.txt").apply { parentFile!!.mkdirs(); writeText("only copy") }
        return operation to payload
    }

    @Test
    fun failClosed_malformedManifestWithPayloadIsKeptAndReported() {
        val base = tempRoot().toFile()
        val (operation, payload) = payloadJournal(base)
        java.io.File(operation, "manifest").writeText("garbage|not|a|manifest")

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertEquals(0, report.recovered)
        assertEquals(1, report.conflicts.size)
        assertTrue(report.conflicts[0].contains(operation.path))
        assertTrue(report.conflicts[0].contains("corrupted"))
        assertEquals("only copy", payload.readText())
        assertEquals("garbage|not|a|manifest", java.io.File(operation, "manifest").readText())
        assertFalse(java.io.File(operation, FileOperationStaging.HELD_MARKER).exists())
    }

    @Test
    fun failClosed_missingManifestWithPayloadIsKeptAndReported() {
        val base = tempRoot().toFile()
        val (operation, payload) = payloadJournal(base)
        assertTrue(java.io.File(operation, "manifest").delete())

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertEquals(1, report.conflicts.size)
        assertTrue(report.conflicts[0].contains(operation.path))
        assertTrue(report.conflicts[0].contains("missing"))
        assertEquals("only copy", payload.readText())
        assertEquals(listOf("payload"), operation.list()!!.sorted())   // nothing added, nothing removed
    }

    @Test
    fun failClosed_repeatedRecoveryNeverDeletes() {
        val base = tempRoot().toFile()
        val (operation, payload) = payloadJournal(base)
        java.io.File(operation, "manifest").writeText("FILEEXPLORER-STAGING-1\nbroken")
        val before = operation.walkTopDown().map { it.relativeTo(operation).path }.sorted().toList()

        repeat(3) {
            val report = FileOperationStaging.recoverOrphanedReport(base)
            assertEquals(1, report.conflicts.size)
            assertEquals(0, FileOperationStaging.recoverOrphaned(base))
        }

        assertEquals("only copy", payload.readText())
        assertEquals(before, operation.walkTopDown().map { it.relativeTo(operation).path }.sorted().toList())
    }

    @Test
    fun control_emptyCleanJournalIsStillRemoved() {
        val base = tempRoot().toFile()
        val operation = FileOperationStaging.createOperation(base, "copy", StagingRecoveryPolicy.CLEAN)

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertTrue(report.conflicts.isEmpty())
        assertFalse(operation.exists())
    }

    @Test
    fun control_validCleanManifestWithStagedDataIsStillRemoved() {
        val base = tempRoot().toFile()
        val operation = FileOperationStaging.createOperation(base, "copy", StagingRecoveryPolicy.CLEAN)
        val staged = java.io.File(operation, "payload/tmp.txt").apply { parentFile!!.mkdirs(); writeText("tmp") }
        FileOperationStaging.writeManifest(operation, StagingManifest("copy", StagingRecoveryPolicy.CLEAN,
            listOf(StagedEntry(java.io.File(base, "x.txt").path, staged.path, null, FileOperationStaging.STATE_STAGED))))
        assertTrue(FileOperationStaging.readManifest(operation) != null)

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertTrue(report.conflicts.isEmpty())
        assertFalse(operation.exists())
    }

    private fun tempRoot() = Files.createTempDirectory("fileexplorer-staging").also(roots::add)
}
