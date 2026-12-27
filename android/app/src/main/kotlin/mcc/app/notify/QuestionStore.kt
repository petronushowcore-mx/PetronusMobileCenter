package mcc.app.notify

import java.io.File
import mcc.core.exec.Notice
import mcc.core.exec.QState
import mcc.core.exec.QuestionBook
import mcc.core.exec.QuestionRecord
import mcc.core.exec.QuestionRules

/** Persist this phone’s plan questions outside backups using QuestionBook. */
class QuestionStore(private val file: File) {
    private var book = runCatching { if (file.isFile) QuestionBook.fromJson(file.readText()) else QuestionBook() }
        .getOrElse { QuestionBook() }

    @Synchronized fun get(qid: String): QuestionRecord? = book.get(qid)
    @Synchronized fun current(capture: String): QuestionRecord? = book.current(capture)
    @Synchronized fun all(): List<QuestionRecord> = book.all
    @Synchronized fun postponed(): List<QuestionRecord> = book.postponed()

    /** Publish the new in-memory book only once its atomic disk write succeeds. */
    @Synchronized private fun <T> change(failure: T, update: (QuestionBook) -> T): T {
        val candidate = QuestionBook(book.all)
        val result = update(candidate)
        if (candidate.all == book.all) return result
        try {
            mcc.core.ideas.VaultKeys.writeAtomic(file, candidate.toJson())
        } catch (e: Exception) {
            android.util.Log.w("MCC", "Question state could not be saved", e)
            return failure
        }
        book = candidate
        return result
    }

    fun record(n: Notice, nowMs: Long): QuestionBook.Recorded? =
        change(null) { it.record(n, nowMs) }

    fun claim(qid: String, act: QuestionRules.Act, until: Long? = null): QuestionRules.Claim =
        change(QuestionRules.Claim.STORAGE_FAILED) { it.claim(qid, act, System.currentTimeMillis(), until) }

    fun unknown(qid: String): QuestionRecord? = change(null) { it.unknown(qid) }
    fun settle(qid: String, state: QState, until: Long? = null, postponementN: Int? = null): QuestionRecord? =
        change(null) { it.settle(qid, state, until, postponementN) }
    fun reworded(qid: String, wording: Int, text: String): QuestionRecord? = change(null) { it.reworded(qid, wording, text) }
    fun reminded(qid: String): QuestionRecord? = change(null) { it.reminded(qid) }
    fun closeFor(capture: String, state: QState): QuestionRecord? = change(null) { it.closeFor(capture, state) }

    companion object {
        const val FILE = "exec-questions.v1.json"
    }
}
