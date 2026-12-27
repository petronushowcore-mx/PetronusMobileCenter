package mcc.core.audio

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keep a temporary private copy after a failed move to Download/MCC. It may contain a private voice note, so
 * discard copies older than [MAX_AGE_MS] or dated in the future.
 */
object RecKeep {
    const val DIR = "rec-keep"
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    private const val FUTURE_SKEW_MS = 5L * 60 * 1000

    fun expired(mtime: Long, now: Long): Boolean = mtime <= 0L || now - mtime > MAX_AGE_MS || mtime - now > FUTURE_SKEW_MS

    /** Delete expired files and return their names. */
    fun purge(dir: File, now: Long = System.currentTimeMillis()): List<String> {
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { it.isFile && expired(it.lastModified(), now) && it.delete() }.map { it.name }.sorted()
    }

    /**
     * Sweep at startup and periodically. Maximum lifetime is MAX_AGE_MS plus SWEEP_EVERY_MS, even when no new
     * recordings arrive.
     */
    const val SWEEP_EVERY_MS = 30L * 60 * 1000

    fun sweepLoop(scope: CoroutineScope, dir: File, everyMs: Long = SWEEP_EVERY_MS, now: () -> Long = System::currentTimeMillis): Job =
        scope.launch {
            while (isActive) {
                runCatching { purge(dir, now()) }
                delay(everyMs)
            }
        }
}
