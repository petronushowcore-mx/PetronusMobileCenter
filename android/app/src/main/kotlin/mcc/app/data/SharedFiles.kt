package mcc.app.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import mcc.core.exec.ExecCommand
import java.io.File

/**
 * files between the app and MCC (Termux) go through the shared Download/MCC folder.
 * - load: the user picks a file (system picker); the app copies it to Download/MCC/<prefix>-<time>.json and hands
 *   MCC that path. Nothing else is read.
 * - share: the passport text (read by Termux, the app cannot read Termux's files) goes to cache/share and to the share sheet.
 */
object SharedFiles {
    const val MAX_BYTES = 2_000_000

    /** copy a picked document to Download/MCC; returns the path MCC will read */
    fun importToShared(ctx: Context, uri: Uri, prefix: String): String {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("could not open file")
        if (bytes.isEmpty()) error("empty file")
        if (bytes.size > MAX_BYTES) error("file larger than 2 MB")
        val name = prefix + "-" + System.currentTimeMillis() + ".json"
        if (Build.VERSION.SDK_INT < 29) error("Android 10 or later required")
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/MCC")
        }
        val out = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: error("Download/MCC unavailable")
        ctx.contentResolver.openOutputStream(out)?.use { it.write(bytes) } ?: error("could not write to Download/MCC")
        val real = ctx.contentResolver.query(out, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null } ?: name
        return ExecCommand.SHARED_DIR + "/" + real
    }

    /** the share sheet for a text file (the passport); returns the chooser intent that was started */
    fun shareText(ctx: Context, name: String, text: String): Intent {
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, name.substringAfterLast('/').ifBlank { "mcc-passport.json" })
        f.writeText(text)
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".share", f)
        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "MCC vocabulary manifest").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, "Share manifest").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(chooser)
        return chooser
    }
}
