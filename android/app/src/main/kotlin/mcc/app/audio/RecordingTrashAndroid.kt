package mcc.app.audio

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import java.io.File
import mcc.core.audio.RecordingFormat
import mcc.core.audio.RecordingStorage
import mcc.core.audio.RecordingTrash
import mcc.core.v080.TrashPeriod

/** Move eligible shared Opus recordings to app trash. Exclude the idea vault. */
object RecordingTrashAndroid {
    const val KIND = "files"
    fun dir(ctx: Context) = File(ctx.filesDir, "rec-trash")
    fun trash(ctx: Context) = RecordingTrash(dir(ctx))
    fun days() = TrashPeriod.daysOf(KIND)
    fun dialogText() = "Opus recordings older than a day in Download/MCC will move to Recording trash for ${TrashPeriod.label(days())} " +
        " (the File trash retention period). You can find them there. Expired recordings are only removed automatically if you enable " +
        " automatic cleanup in File trash. Otherwise use Delete permanently."

    private val coll get() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** Return the move count or -1 before Android 10. */
    fun moveOld(ctx: Context, olderThanMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
        if (android.os.Build.VERSION.SDK_INT < 29) return -1
        val cr = ctx.contentResolver; val t = trash(ctx); val d = days()
        val sel = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.DATE_ADDED}<?"
        val args = arrayOf(RecordingStorage.REL_DIR, RecordingFormat.NAME_PREFIX + "%." + RecordingFormat.EXT, ((nowMs - olderThanMs) / 1000).toString())
        val rows = mutableListOf<Triple<Long, String, Long>>()
        cr.query(coll, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), sel, args, null)?.use { c ->
            while (c.moveToNext()) { val nm = c.getString(1); if (RecordingFormat.isOwnRecording(nm)) rows += Triple(c.getLong(0), nm!!, c.getLong(2)) }  // Apply the exact filename check after the case-insensitive LIKE match.
        }
        var n = 0
        for ((id, name, size) in rows) {
            val u = ContentUris.withAppendedId(coll, id)
            if (t.moveIn(name, size, { cr.openInputStream(u) ?: throw java.io.IOException("no stream") }, { cr.delete(u, null, null) > 0 }, nowMs, d)) n++
        }
        return n
    }

    private fun taken(ctx: Context, name: String): Boolean =
        ctx.contentResolver.query(coll, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(RecordingStorage.REL_DIR, name), null)?.use { it.count > 0 } ?: true

    /** Restore without overwriting. Return the final name or null if still in trash. */
    fun restore(ctx: Context, name: String): String? {
        val cr = ctx.contentResolver
        return trash(ctx).restore(name, { taken(ctx, it) }) { target, input ->
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, target); put(MediaStore.MediaColumns.MIME_TYPE, RecordingFormat.MIME)
                put(MediaStore.MediaColumns.RELATIVE_PATH, RecordingStorage.REL_DIR); put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val u = cr.insert(coll, v) ?: return@restore false
            val ok = runCatching { cr.openOutputStream(u)!!.use { input.copyTo(it) }
                cr.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) > 0 }.getOrDefault(false)
            if (!ok) runCatching { cr.delete(u, null, null) }
            ok
        }
    }

    /** At startup, remove expired entries only when automatic cleanup is enabled. */
    fun purgeAtStart(ctx: Context, nowMs: Long = System.currentTimeMillis()): Int = trash(ctx).purgeAgedRecordings(nowMs, TrashPeriod.autoOf(KIND))

    data class SysTrashed(val name: String, val size: Long, val expiresSec: Long)
    /** Read-only inventory of legacy recordings in Android 11+ system trash. */
    fun listSystemTrashed(ctx: Context): List<SysTrashed> {
        if (android.os.Build.VERSION.SDK_INT < 30) return emptyList()
        val q = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(RecordingStorage.REL_DIR, RecordingFormat.NAME_PREFIX + "%"))
        }
        val r = mutableListOf<SysTrashed>()
        ctx.contentResolver.query(coll, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_EXPIRES), q, null)?.use { c ->
            while (c.moveToNext()) if (RecordingFormat.isOwnRecording(c.getString(0))) r += SysTrashed(c.getString(0) ?: "", c.getLong(1), c.getLong(2))
        }
        return r
    }
}
