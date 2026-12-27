package mcc.app.debug.i18n

import java.time.Duration
import java.time.Instant

// Store stale and expired questions in a debug journal. Reopening creates a new question.

enum class JournalKind { STALE, EXPIRED }

data class JournalEntry(val qid: String, val taskId: String, val sha: String, val kind: JournalKind, val at: Instant)

class QuestionJournal {
    companion object {
        const val MIN_RETENTION_DAYS = 7
    }
    private val list = mutableListOf<JournalEntry>()
    val entries: List<JournalEntry> get() = list.toList()
    /** Null retains entries indefinitely. */
    var retentionDays: Int? = null; private set

    fun record(q: Question, kind: JournalKind, at: Instant) { list += JournalEntry(q.qid, q.task.id, q.task.sha, kind, at) }

    /** Reject retention shorter than seven days. */
    fun setRetention(days: Int?): Boolean { if (days != null && days < MIN_RETENTION_DAYS) return false; retentionDays = days; return true }

    /** Filter the display and retain all entries. */
    fun visible(now: Instant): List<JournalEntry> { val d = retentionDays ?: return entries; return list.filter { !it.at.plus(Duration.ofDays(d.toLong())).isBefore(now) } }
}
