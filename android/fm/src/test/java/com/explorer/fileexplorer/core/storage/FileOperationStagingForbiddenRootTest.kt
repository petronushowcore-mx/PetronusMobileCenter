/*
 * PetronusOperationalCentre tests under PolyForm Noncommercial 1.0.0.
 * Recovery must reject a journal entry targeting a forbidden root and retain the journal.
 */
package com.explorer.fileexplorer.core.storage

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileOperationStagingForbiddenRootTest {
    private val roots = mutableListOf<Path>()

    @AfterTest
    fun cleanup() {
        FileOperationStaging.forbiddenRoots = emptySet()
        roots.forEach { FileOperationStaging.deleteRecursively(it.toFile()) }
        roots.clear()
    }

    private fun tempRoot(): Path = Files.createTempDirectory("staging-forbidden").also(roots::add)

    /** a "move" journal planted in [base]: its staged payload waits to be restored to [original] */
    private fun plantedMove(base: java.io.File, original: java.io.File, state: String, committed: java.io.File? = null): java.io.File {
        val operation = FileOperationStaging.createOperation(base, "move", StagingRecoveryPolicy.ROLLBACK)
        val staged = operation.toPath().resolve("payload/${original.name}")
        Files.createDirectories(staged.parent)
        if (committed == null) staged.toFile().writeText("planted")
        FileOperationStaging.writeManifest(operation, StagingManifest("move", StagingRecoveryPolicy.ROLLBACK,
            listOf(StagedEntry(original.path, staged.toString(), committed?.path ?: "/destination/${original.name}", state))))
        return operation
    }

    @Test
    fun a6_stagedMoveIsNotRestoredIntoTheForbiddenRoot() {
        val base = tempRoot().toFile()
        val appData = tempRoot().toFile()
        FileOperationStaging.forbiddenRoots = setOf(appData)
        val original = java.io.File(appData, "files/planted.txt")
        val operation = plantedMove(base, original, FileOperationStaging.STATE_STAGED)

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertFalse(original.exists(), "a file appeared in the forbidden root")
        assertEquals(0, report.recovered)
        assertTrue(report.conflicts.any { "could not restore" in it }, report.conflicts.toString())
        assertTrue(operation.exists(), "the journal is kept (held)")
    }

    @Test
    fun a6_committedMoveIsNotMovedBackIntoTheForbiddenRoot() {
        val base = tempRoot().toFile()
        val appData = tempRoot().toFile()
        FileOperationStaging.forbiddenRoots = setOf(appData)
        val original = java.io.File(appData, "databases/planted.db")
        val committed = java.io.File(base, "planted.db").apply { writeText("only copy") }
        plantedMove(base, original, FileOperationStaging.STATE_TARGET_COMMITTED, committed)

        val report = FileOperationStaging.recoverOrphanedReport(base)

        assertFalse(original.exists(), "a file appeared in the forbidden root")
        assertEquals("only copy", committed.readText())
        assertEquals(0, report.recovered)
    }

    /** the root as the app knows it (/data/user/0/...) and the path in the journal through another name (/data/data/...) */
    @Test
    fun a6_forbiddenRootReachedThroughASymlinkedName() {
        val base = tempRoot().toFile()
        val appData = tempRoot().toFile()
        val aliasDir = tempRoot()
        val alias = Files.createSymbolicLink(aliasDir.resolve("alias"), appData.toPath()).toFile()
        FileOperationStaging.forbiddenRoots = setOf(appData)
        val original = java.io.File(alias, "planted.txt")
        plantedMove(base, original, FileOperationStaging.STATE_STAGED)

        FileOperationStaging.recoverOrphanedReport(base)

        assertFalse(java.io.File(appData, "planted.txt").exists(), "a file appeared in the forbidden root through the alias")
    }

    @Test
    fun a6_withoutForbiddenRootsTheSameJournalStillRecovers() {
        val base = tempRoot().toFile()
        val elsewhere = tempRoot().toFile()
        val original = java.io.File(elsewhere, "ok.txt")
        plantedMove(base, original, FileOperationStaging.STATE_STAGED)

        assertEquals(1, FileOperationStaging.recoverOrphaned(base))
        assertEquals("planted", original.readText())
    }
}
