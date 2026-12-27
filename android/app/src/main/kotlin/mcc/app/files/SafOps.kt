package mcc.app.files

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import mcc.fm.FileOps
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/** Use SAF for Termux home and other selected folders. Permanent deletion is unavailable. */
object SafOps {
    data class Doc(val docId: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long)

    fun docUri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
    fun rootDocId(tree: Uri): String = DocumentsContract.getTreeDocumentId(tree)

    /**
     * The children of [docId]; null when the provider gives no listing. [whole] (for a copy): a listing the provider marks
     * as failed (EXTRA_ERROR) or as still loading (EXTRA_LOADING) is not the whole folder either, so it is null too.
     */
    fun list(ctx: Context, tree: Uri, docId: String, whole: Boolean = false): List<Doc>? = runCatching {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val out = mutableListOf<Doc>()
        ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            val x = c.extras
            if (whole && x != null && (x.getString(DocumentsContract.EXTRA_ERROR) != null || x.getBoolean(DocumentsContract.EXTRA_LOADING))) return@runCatching null
            while (c.moveToNext()) out += Doc(c.getString(0), c.getString(1) ?: "?", c.getString(2) == Document.MIME_TYPE_DIR,
                if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
        } ?: return@runCatching null
        out.sortedWith(compareBy<Doc>({ !it.isDir }, { it.name.lowercase() }))
    }.getOrNull()

    fun rename(ctx: Context, tree: Uri, docId: String, newName: String): Result<Unit> = runCatching {
        FileOps.badName(newName.trim())?.let { throw IllegalArgumentException(it) }
        DocumentsContract.renameDocument(ctx.contentResolver, docUri(tree, docId), newName.trim()) ?: error("folder does not allow renaming")
        Unit
    }

    fun mkdir(ctx: Context, tree: Uri, parentDocId: String, name: String): Result<Unit> = runCatching {
        FileOps.badName(name.trim())?.let { throw IllegalArgumentException(it) }
        // Without a listing the name cannot be checked. Return an error instead of assuming the folder is empty.
        val have = list(ctx, tree, parentDocId) ?: error("could not read folder")
        if (have.any { it.name == name.trim() }) error("“${name.trim()}” already exists in this folder")
        DocumentsContract.createDocument(ctx.contentResolver, docUri(tree, parentDocId), Document.MIME_TYPE_DIR, name.trim()) ?: error("folder does not allow creation")
        Unit
    }

    /**
     * SAF -> local folder. REPLACE copies into a fresh sibling first; only a complete copy sends the old local
     * item to the MCC trash and takes its name, so a copy that fails or is cancelled leaves the old item where it was.
     * A folder the provider does not list whole makes the copy an error, not an empty folder. A name met twice (in [docs]
     * or inside one folder) is no conflict with the user's item: the later document arrives under “ (1)”, like KEEP_BOTH.
     */
    suspend fun copyToLocal(ctx: Context, tree: Uri, docs: List<Doc>, dest: File, conflict: FileOps.Conflict, cancel: FileOps.CancelToken,
                            ops: FileOps): FileOps.Outcome {
        var done = 0; var skipped = 0; var trashed = 0
        val made = mutableListOf<File>()   // what this call has already put into [dest]
        for (d in docs) {
            if (cancel.cancelled) return FileOps.Outcome(done, skipped, trashed, cancelled = true)
            val named = runCatching { childOf(dest, d.name) }.getOrElse { return FileOps.Outcome(done, skipped, trashed, error = it.message) }
            val there = named.exists()
            // an item this call made is not the user's: a second document of that name arrives under “ (1)” in any mode
            val users = there && made.none { same(it, named) }
            if (users && conflict == FileOps.Conflict.SKIP) { skipped++; continue }
            val old = named.takeIf { users && conflict == FileOps.Conflict.REPLACE }
            val target = if (!there) named
                else runCatching { childOf(dest, free(named).name) }.getOrElse { return FileOps.Outcome(done, skipped, trashed, error = it.message) }
            // Without trash, delete only files this invocation can prove it created.
            var created = false
            val r = runCatching { pull(ctx, tree, d, target, cancel) { created = true } }
            val stopped = cancel.cancelled
            // REPLACE: only a complete copy sends the old item to the trash; if it does not go there, it stays and the copy is removed
            val oldStays = r.isSuccess && !stopped && old != null && ops.toTrash(listOf(old.path)).isFailure
            if (r.isFailure || stopped || oldStays) {
                // the new item (half-written, or whole but not placed) is ours (just created), not the user's: remove it so nothing broken stays;
                // Keep any item that appeared after the check and was not created by this pull.
                if (created) deleteOwn(target)
                return when {
                    stopped -> FileOps.Outcome(done, skipped, trashed, cancelled = true)
                    oldStays -> FileOps.Outcome(done, skipped, trashed, error = "could not move the old “${d.name}” to Trash")
                    else -> FileOps.Outcome(done, skipped, trashed, error = r.exceptionOrNull()?.message ?: "read error")
                }
            }
            if (old != null) {
                trashed++
                // own move without REPLACE_EXISTING: whatever took the name meanwhile is not overwritten
                runCatching { java.nio.file.Files.move(target.toPath(), old.toPath()) }.getOrElse {
                    return FileOps.Outcome(done, skipped, trashed, error = "Moved the old “${d.name}” to Trash. The new file remains under “${target.name}”")
                }
            }
            made += old ?: target
            done++
        }
        return FileOps.Outcome(done, skipped, trashed)
    }

    /**
     * the child [name] of the local folder [dir]; the name comes from the folder provider, that is from another
     * app. Refused (IllegalArgumentException with the English reason) when it is not one plain name
     * (mcc.fm.FileOps.badName: “/”, “..”, empty), when a symlink already sits under that name (writing would follow
     * it, even a dangling one, which the canonical path does not resolve), or when its canonical path is not directly
     * inside [dir]. Checked on every level of a folder copy.
     */
    fun childOf(dir: File, name: String): File {
        FileOps.badName(name)?.let { throw IllegalArgumentException("folder returned invalid name “${name.take(80)}” · $it") }
        val c = File(dir, name)
        if (java.nio.file.Files.isSymbolicLink(c.toPath())) throw IllegalArgumentException("“${name.take(80)}” is a link. Writing here would follow it")
        if (c.canonicalFile.parentFile != dir.canonicalFile) throw IllegalArgumentException("“${name.take(80)}” leads outside the folder “${dir.name}”")
        return c
    }

    /** [onCreated] runs once [target] itself has been created by this pull (the cleanup removes only that) */
    private fun pull(ctx: Context, tree: Uri, d: Doc, target: File, cancel: FileOps.CancelToken, onCreated: () -> Unit = {}) {
        if (cancel.cancelled) error("cancelled")
        if (d.isDir) {
            newFolder(target); onCreated()
            // Fail the copy if the provider cannot supply the entire folder listing.
            val kids = list(ctx, tree, d.docId, whole = true) ?: error("could not read folder “${d.name.take(80)}”")
            for (k in kids) {
                // [target] is new: a name already taken in it is a document of this same folder, the later one gets “ (1)”
                val c = childOf(target, k.name)
                pull(ctx, tree, k, if (c.exists()) childOf(target, free(c).name) else c, cancel)
            }
        } else {
            ctx.contentResolver.openInputStream(docUri(tree, d.docId))?.use { i -> newFile(target).also { onCreated() }.use { o -> i.copyTo(o) } }
                ?: error("could not read ${d.name}")
        }
    }

    /**
     * [target] as a NEW folder (Files.createDirectory). A folder or a link that appeared under the name after
     * the check is not entered: mkdirs used to accept an existing one and the copy went into it.
     */
    internal fun newFolder(target: File) {
        runCatching { Files.createDirectory(target.toPath()) }.getOrElse { taken(target, it) }
    }

    /**
     * [target] as a NEW file (CREATE_NEW: O_CREAT|O_EXCL, a link under the name is not followed). A file or a
     * link that appeared under the name after the check is neither truncated nor written through: outputStream() did both.
     */
    internal fun newFile(target: File): OutputStream =
        runCatching { Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE) }
            .getOrElse { taken(target, it) }

    private fun taken(target: File, e: Throwable): Nothing =
        if (e is java.nio.file.FileAlreadyExistsException) error("“${target.name.take(80)}” appeared during copying. No changes were made there")
        else error("could not create ${target.name.take(80)}")

    /**
     * removes [f], an item this call created, with what is inside it, never following a link: a link met
     * inside is removed itself. File.deleteRecursively walks into a link to a folder and empties that folder.
     */
    private fun deleteOwn(f: File) {
        runCatching {
            Files.walkFileTree(f.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(p: Path, a: BasicFileAttributes): FileVisitResult {
                    runCatching { Files.deleteIfExists(p) }; return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(p: Path, e: IOException): FileVisitResult {
                    runCatching { Files.deleteIfExists(p) }; return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(p: Path, e: IOException?): FileVisitResult {
                    runCatching { Files.deleteIfExists(p) }; return FileVisitResult.CONTINUE
                }
            })
        }
    }

    /** local -> SAF folder. SAF has no trash, so REPLACE is not offered here: SKIP or KEEP_BOTH only. */
    suspend fun copyFromLocal(ctx: Context, tree: Uri, parentDocId: String, files: List<File>, conflict: FileOps.Conflict,
                              cancel: FileOps.CancelToken): FileOps.Outcome {
        var done = 0; var skipped = 0
        // Return an error when the listing is unavailable and names cannot be checked.
        val existing = (list(ctx, tree, parentDocId) ?: return FileOps.Outcome(error = "could not read destination folder")).map { it.name }.toSet()
        for (f in files) {
            if (cancel.cancelled) return FileOps.Outcome(done, skipped, cancelled = true)
            var name = f.name
            if (name in existing) {
                if (conflict != FileOps.Conflict.KEEP_BOTH) { skipped++; continue }
                name = freeName(name, existing)
            }
            val r = runCatching { push(ctx, tree, parentDocId, f, name, cancel) }
            if (r.isFailure) return if (cancel.cancelled) FileOps.Outcome(done, skipped, cancelled = true)
                else FileOps.Outcome(done, skipped, error = r.exceptionOrNull()?.message ?: "write error")
            done++
        }
        return FileOps.Outcome(done, skipped)
    }

    private fun push(ctx: Context, tree: Uri, parentDocId: String, f: File, name: String, cancel: FileOps.CancelToken) {
        if (cancel.cancelled) error("cancelled")
        val parent = docUri(tree, parentDocId)
        if (f.isDirectory) {
            // List the local folder first. A failed listing must leave no empty folder in SAF.
            val kids = f.listFiles() ?: error("could not read folder “${f.name}”")
            val u = DocumentsContract.createDocument(ctx.contentResolver, parent, Document.MIME_TYPE_DIR, name) ?: error("could not create folder $name")
            val id = DocumentsContract.getDocumentId(u)
            kids.forEach { push(ctx, tree, id, it, it.name, cancel) }
        } else {
            val u = DocumentsContract.createDocument(ctx.contentResolver, parent, FmEnv.mimeOf(name), name) ?: error("could not create $name")
            ctx.contentResolver.openOutputStream(u)?.use { o -> f.inputStream().use { it.copyTo(o) } } ?: error("could not write $name")
        }
    }

    fun free(target: File): File {
        var n = 1
        val (base, ext) = split(target.name)
        var c: File
        do { c = File(target.parentFile, "$base ($n)$ext"); n++ } while (c.exists())
        return c
    }
    /** one item on disk under both names (shared storage ignores case: “A.txt” and “a.txt” are one file there) */
    private fun same(a: File, b: File): Boolean = runCatching { java.nio.file.Files.isSameFile(a.toPath(), b.toPath()) }.getOrDefault(false)
    private fun freeName(name: String, taken: Set<String>): String {
        val (base, ext) = split(name); var n = 1
        while ("$base ($n)$ext" in taken) n++
        return "$base ($n)$ext"
    }
    private fun split(name: String): Pair<String, String> { val dot = name.lastIndexOf('.'); return if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to "" }
}
