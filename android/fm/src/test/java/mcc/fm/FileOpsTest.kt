package mcc.fm

import com.explorer.fileexplorer.core.data.LocalTrashManager
import com.explorer.fileexplorer.core.storage.FileOperationStaging
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** MCC file operations: copy, move, rename, trash, restore, conflicts, cancel. Nothing is ever deleted for good. */
class FileOpsTest {
    private val root: File = Files.createTempDirectory("mcc-fm").toFile()
    private val ops = FileOps { listOf(root.path) }
    private val a = File(root, "a").apply { mkdirs() }
    private val b = File(root, "b").apply { mkdirs() }
    @After fun cleanup() { root.deleteRecursively() }

    private fun file(dir: File, name: String, text: String) = File(dir, name).apply { parentFile.mkdirs(); writeText(text) }
    private fun trashDir() = File(root, LocalTrashManager.TRASH_DIR_NAME)
    private fun noStaging(dir: File) = assertFalse("staging left in $dir", File(dir, FileOperationStaging.ROOT_DIRECTORY).exists())

    @Test fun copy_filesAndFolder_sourceStays() = runBlocking {
        file(a, "x.txt", "x"); file(a, "dir/y.txt", "y")
        val o = ops.copy(listOf(File(a, "x.txt").path, File(a, "dir").path), b.path, FileOps.Conflict.SKIP)
        assertTrue(o.ok); assertEquals(2, o.done)
        assertEquals("x", File(b, "x.txt").readText()); assertEquals("y", File(b, "dir/y.txt").readText())
        assertTrue(File(a, "x.txt").exists() && File(a, "dir/y.txt").exists())
        noStaging(b)
    }

    @Test fun move_fileAndFolder_sourceGone() = runBlocking {
        file(a, "x.txt", "x"); file(a, "dir/y.txt", "y")
        val o = ops.move(listOf(File(a, "x.txt").path, File(a, "dir").path), b.path, FileOps.Conflict.SKIP)
        assertTrue(o.ok); assertEquals(2, o.done)
        assertEquals("x", File(b, "x.txt").readText()); assertEquals("y", File(b, "dir/y.txt").readText())
        assertFalse(File(a, "x.txt").exists()); assertFalse(File(a, "dir").exists())
        noStaging(b)
    }

    @Test fun copyInPlace_makesSecondCopy() = runBlocking {
        file(a, "x.txt", "x")
        val o = ops.copy(listOf(File(a, "x.txt").path), a.path, FileOps.Conflict.SKIP)
        assertTrue(o.ok); assertEquals("x", File(a, "x (1).txt").readText())
    }

    @Test fun folderIntoItself_refused() = runBlocking {
        file(a, "dir/y.txt", "y")
        val o = ops.copy(listOf(File(a, "dir").path), File(a, "dir").path, FileOps.Conflict.SKIP)
        assertNotNull(o.error); assertTrue(o.ru("Copied").contains("into itself"))
        val m = ops.move(listOf(a.path), File(a, "dir").path, FileOps.Conflict.SKIP)
        assertNotNull(m.error); assertTrue(File(a, "dir/y.txt").exists())
    }

    @Test fun conflicts_skip_keepBoth_replaceToTrash() = runBlocking {
        file(a, "x.txt", "new"); file(b, "x.txt", "old")
        assertEquals(listOf("x.txt"), ops.conflicts(listOf(File(a, "x.txt").path), b.path))
        val s = ops.copy(listOf(File(a, "x.txt").path), b.path, FileOps.Conflict.SKIP)
        assertEquals(1, s.skipped); assertEquals("old", File(b, "x.txt").readText())
        val k = ops.copy(listOf(File(a, "x.txt").path), b.path, FileOps.Conflict.KEEP_BOTH)
        assertEquals(1, k.done); assertEquals("old", File(b, "x.txt").readText()); assertEquals("new", File(b, "x (1).txt").readText())
        val r = ops.copy(listOf(File(a, "x.txt").path), b.path, FileOps.Conflict.REPLACE)
        assertEquals(1, r.done); assertEquals(1, r.trashed); assertEquals("new", File(b, "x.txt").readText())
        // the old one is in the trash, restorable
        val t = ops.trashItems().single()
        assertEquals(File(b, "x.txt").canonicalPath, File(t.originalPath).canonicalPath)
        assertEquals("old", File(t.trashedPath).readText())
        ops.restore(listOf(t.id)).getOrThrow()
        assertEquals("old", File(b, "x (restored 1).txt").readText()); assertEquals("new", File(b, "x.txt").readText())
    }

    @Test fun moveConflict_replace_keepsOldInTrash() = runBlocking {
        file(a, "x.txt", "new"); file(b, "x.txt", "old")
        val r = ops.move(listOf(File(a, "x.txt").path), b.path, FileOps.Conflict.REPLACE)
        assertTrue(r.ok); assertFalse(File(a, "x.txt").exists()); assertEquals("new", File(b, "x.txt").readText())
        assertEquals("old", File(ops.trashItems().single().trashedPath).readText())
    }

    @Test fun rename_okConflictAndBadNames() = runBlocking {
        file(a, "x.txt", "x"); file(a, "y.txt", "y")
        assertEquals(File(a, "z.txt").path, ops.rename(File(a, "x.txt").path, "z.txt").getOrThrow())
        assertEquals("x", File(a, "z.txt").readText()); assertFalse(File(a, "x.txt").exists())
        val c = ops.rename(File(a, "z.txt").path, "y.txt")
        assertTrue(c.isFailure); assertTrue(c.exceptionOrNull()!!.message!!.contains("already exists"))
        assertEquals("y", File(a, "y.txt").readText()); assertEquals("x", File(a, "z.txt").readText())
        assertTrue(ops.rename(File(a, "z.txt").path, "a/b").isFailure)
        assertTrue(ops.rename(File(a, "z.txt").path, "  ").isFailure)
        assertTrue(ops.rename(File(a, "z.txt").path, "..").isFailure)
    }

    @Test fun mkdir_newAndTaken() = runBlocking {
        assertTrue(ops.mkdir(a.path, "New folder").isSuccess); assertTrue(File(a, "New folder").isDirectory)
        assertTrue(ops.mkdir(a.path, "New folder").isFailure)
    }

    @Test fun delete_goesToTrash_userPeriod_thenRestore() = runBlocking {
        file(a, "x.txt", "x"); file(a, "dir/y.txt", "y")
        assertEquals(2, ops.toTrash(listOf(File(a, "x.txt").path, File(a, "dir").path)).getOrThrow())
        assertFalse(File(a, "x.txt").exists()); assertFalse(File(a, "dir").exists())
        assertTrue(trashDir().isDirectory)
        val items = ops.trashItems(); assertEquals(2, items.size)
        items.forEach { assertTrue("payload kept", File(it.trashedPath).exists()) }
        val i = items.first()
        assertEquals(21L * 24 * 3600 * 1000, FileOps.keptUntil(i) - i.deletedAt)   // The default is 21 days.
        // the trash folder is not shown in the panel
        assertFalse(ops.list(root.path, showHidden = true).any { it.name == LocalTrashManager.TRASH_DIR_NAME })
        assertEquals(2, ops.restore(items.map { it.id }).getOrThrow())
        assertEquals("x", File(a, "x.txt").readText()); assertEquals("y", File(a, "dir/y.txt").readText())
        assertTrue(ops.trashItems().isEmpty())
    }

    @Test fun trashHardDeleteIsOnlyPurgeExpired() {
        val names = LocalTrashManager::class.java.declaredMethods.map { it.name }
        assertFalse(names.any { it.startsWith("permanentlyDelete") || it.startsWith("emptyTrash") })
        assertTrue(names.any { it.startsWith("purgeExpired") })
        assertFalse(FileOps::class.java.declaredMethods.any { it.name.startsWith("delete") })
        // Read the value from tools/trash_period.json.
        var d = java.io.File(".").absoluteFile
        while (!java.io.File(d, "tools/trash_period.json").exists() && d.parentFile != null) d = d.parentFile
        val def = Regex("\"default_days\"\\s*:\\s*(\\d+)").find(java.io.File(d, "tools/trash_period.json").readText())!!.groupValues[1].toInt()
        assertEquals(def, LocalTrashManager.DEFAULT_TTL_DAYS); assertEquals(def, FileOps.TRASH_DAYS)
    }

    /** Check expiry and retention bounds. Reject zero and 3651 days. Preserve recent items. */
    @Test fun purgeExpired_removesOld_keepsFresh_bounds() = runBlocking {
        file(a, "old.txt", "o"); file(a, "new.txt", "n")
        ops.toTrash(listOf(File(a, "old.txt").path)).getOrThrow()
        val info = File(trashDir(), "info").listFiles()!!.single()
        val old = System.currentTimeMillis() - 22L * 86_400_000
        info.writeText(info.readText().replace(Regex("deletedAt=\\d+"), "deletedAt=$old"))
        ops.toTrash(listOf(File(a, "new.txt").path)).getOrThrow()
        val tm = LocalTrashManager()
        assertTrue(tm.purgeExpired(listOf(root.path), 0).isFailure)
        assertTrue(tm.purgeExpired(listOf(root.path), 3651).isFailure)
        assertEquals(Triple(0, 2, 0), tm.purgeExpired(listOf(root.path), 3650).getOrThrow())
        assertEquals(Triple(1, 1, 0), ops.purgeExpired(21).getOrThrow())
        val left = ops.trashItems(); assertEquals(listOf("new.txt"), left.map { it.name })
        assertTrue(File(left.single().trashedPath).exists())
        assertEquals(Triple(1, 0, 0), tm.purgeExpired(listOf(root.path), 1, System.currentTimeMillis() + 86_400_000L + 1000).getOrThrow())
        assertTrue(ops.trashItems().isEmpty())
    }

    @Test fun cancel_beforeStart_nothingCopied() = runBlocking {
        file(a, "x.txt", "x")
        val t = FileOps.CancelToken().apply { cancel() }
        val o = ops.copy(listOf(File(a, "x.txt").path), b.path, FileOps.Conflict.SKIP, t)
        assertTrue(o.cancelled); assertFalse(File(b, "x.txt").exists())
    }

    @Test fun cancel_midFolder_rollsBackPartial_keepsFinished_sourcesIntact() = runBlocking {
        file(a, "first.txt", "1")
        (1..5).forEach { file(a, "big/f$it.txt", "data $it") }
        val t = FileOps.CancelToken()
        var seen = 0
        // the first source finishes; inside the folder cancel after the 2nd file
        val o = ops.move(listOf(File(a, "first.txt").path, File(a, "big").path), b.path, FileOps.Conflict.SKIP, t) { p ->
            if (p.name.startsWith("f")) { seen++; if (seen == 2) t.cancel() }
        }
        assertTrue(o.cancelled); assertEquals(1, o.done)
        assertEquals("1", File(b, "first.txt").readText())
        assertFalse("partial folder rolled back", File(b, "big").exists())
        (1..5).forEach { assertEquals("data $it", File(a, "big/f$it.txt").readText()) }
        noStaging(b)
        assertTrue(o.ru("Moved").startsWith("Cancelled"))
    }

    // Cancelling must not imply that completed moves have been reversed.
    @Test fun a6_cancelText_afterFinishedMove_doesNotClaimSourcesInPlace() {
        val o = FileOps.Outcome(done = 1, cancelled = true)
        val line = o.ru("Moved")
        assertFalse(line, line.contains("originals remain in place"))
        assertTrue(line, line.contains("remain in the destination folder"))
        assertTrue(FileOps.Outcome(done = 0, cancelled = true).ru("Moved").contains("Originals remain in place"))
    }

    // The message shown to the user includes the recovery conflict.
    @Test fun a1_recoveryConflictIsShown() {
        val line = FileOps.Outcome(error = "x", conflicts = listOf("Both kept")).ru("Moved")
        assertTrue(line, line.contains("Restore conflict") && line.contains("Both kept"))
    }
}
