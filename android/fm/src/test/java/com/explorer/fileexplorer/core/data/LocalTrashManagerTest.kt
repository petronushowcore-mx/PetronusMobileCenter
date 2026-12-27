/*
 * Ported from FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer (commit 6492cdc).
 * MIT License. Copyright (c) 2025 SysAdminDoc. Full license text: fm/LICENSE-FileExplorer-MIT.txt
 * (also shown in the app: About / Licences).
 * Any changes by PetronusOperationalCentre are licensed under PolyForm Noncommercial 1.0.0.
 * Changes for MCC remove tests of obsolete deletion methods and add recovery and path checks for 0.8.1.
 */
package com.explorer.fileexplorer.core.data

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalTrashManagerTest {
    private val manager = LocalTrashManager()
    private val tempRoots = mutableListOf<Path>()

    @AfterTest
    fun cleanup() {
        tempRoots.forEach { root -> deleteRecursive(root) }
        tempRoots.clear()
    }

    @Test
    fun moveToTrashMovesFileAndRecordsMetadata() = runBlocking {
        val root = tempRoot()
        val file = root.resolve("report.txt")
        Files.write(file, "contents".toByteArray())

        val result = manager.moveToTrash(listOf(file.toString()), listOf(root.toString()))

        assertEquals(1, result.getOrThrow())
        assertFalse(Files.exists(file))
        val items = manager.listTrashItems(listOf(root.toString())).getOrThrow()
        assertEquals(1, items.size)
        assertEquals("report.txt", items.single().name)
        assertEquals(file.toAbsolutePath().normalize().toString(), items.single().originalPath)
        assertTrue(Files.exists(root.resolve(LocalTrashManager.TRASH_DIR_NAME)))
    }

    @Test
    fun restoreMovesItemBackToOriginalPath() = runBlocking {
        val root = tempRoot()
        val file = root.resolve("draft.md")
        Files.write(file, "draft".toByteArray())
        manager.moveToTrash(listOf(file.toString()), listOf(root.toString())).getOrThrow()
        val item = manager.listTrashItems(listOf(root.toString())).getOrThrow().single()

        val restored = manager.restore(listOf(item.id), listOf(root.toString()))

        assertEquals(1, restored.getOrThrow())
        assertTrue(Files.exists(file))
        assertEquals("draft", String(Files.readAllBytes(file)))
        assertTrue(manager.listTrashItems(listOf(root.toString())).getOrThrow().isEmpty())
    }

    // Tests for permanentlyDelete and emptyTrash were removed with those functions. mcc.fm.FileOpsTest covers purgeExpired.

    // Recovery of items with missing metadata
    @Test
    fun a3_payloadWithoutInfoRecordStaysListedAndRestorable() = runBlocking {
        val root = tempRoot()
        val file = root.resolve("lost.txt")
        Files.write(file, "keep".toByteArray())
        manager.moveToTrash(listOf(file.toString()), listOf(root.toString())).getOrThrow()
        val infoDir = root.resolve(LocalTrashManager.TRASH_DIR_NAME).resolve("info")
        Files.newDirectoryStream(infoDir).use { s -> s.forEach { Files.delete(it) } }   // crash lost the record

        val items = manager.listTrashItems(listOf(root.toString())).getOrThrow()
        assertEquals(1, items.size)
        assertTrue(items.single().metadataMissing)
        assertEquals("lost.txt", items.single().name)

        assertEquals(1, manager.restore(listOf(items.single().id), listOf(root.toString())).getOrThrow())
        assertEquals("keep", String(Files.readAllBytes(file)))
    }

    // Validation of paths in trash records
    @Test
    fun a2_infoRecordPointingOutsideItsFolderIsNotFollowed() = runBlocking {
        val root = tempRoot()
        val vol = root.resolve("vol").also { Files.createDirectories(it) }
        val elsewhere = root.resolve("elsewhere.txt").also { Files.write(it, "x".toByteArray()) }
        val file = vol.resolve("a.txt").also { Files.write(it, "a".toByteArray()) }
        manager.moveToTrash(listOf(file.toString()), listOf(vol.toString())).getOrThrow()
        val infoDir = vol.resolve(LocalTrashManager.TRASH_DIR_NAME).resolve("info")
        val info = Files.newDirectoryStream(infoDir).use { it.single() }
        val text = String(Files.readAllBytes(info))
            .replace(Regex("(?m)^trashedPath=.*$"), "trashedPath=" + elsewhere.toString().replace("\\", "\\\\"))
            .replace(Regex("(?m)^originalPath=.*$"), "originalPath=" + root.resolve("escaped.txt").toString())
        Files.write(info, text.toByteArray())

        val items = manager.listTrashItems(listOf(vol.toString())).getOrThrow()
        assertEquals(1, items.size)
        assertTrue(items.single().metadataMissing)          // the record is ignored, the real payload is shown
        manager.restore(listOf(items.single().id), listOf(vol.toString())).getOrThrow()
        assertTrue(Files.exists(elsewhere))                 // the outside file was not moved
        assertFalse(Files.exists(root.resolve("escaped.txt")))
        assertEquals("a", String(Files.readAllBytes(vol.resolve("a.txt"))))
    }

    private fun tempRoot(): Path {
        return Files.createTempDirectory("fileexplorer-trash-test").also { tempRoots.add(it) }
    }

    private fun deleteRecursive(path: Path) {
        if (!Files.exists(path)) return
        if (Files.isDirectory(path)) {
            Files.newDirectoryStream(path).use { stream ->
                for (entry in stream) deleteRecursive(entry)
            }
        }
        Files.deleteIfExists(path)
    }
}
