package mcc.app.notify

import android.content.SharedPreferences
import mcc.app.data.AgendaWaitSnapshot

/** Unavailable or unconfirmed source states keep previously posted questions until a verified resolution. */
internal class AgendaWaitAlerts(
    private val preferences: SharedPreferences,
    private val post: (singleQid: String?) -> Boolean,
    private val clear: () -> Unit,
    private val focusExisting: (String) -> Boolean = { false },
) {
    suspend fun poll(appVisible: suspend () -> Boolean, read: suspend () -> AgendaWaitSnapshot?) {
        if (appVisible()) return
        val snapshot = read() ?: return
        if (appVisible()) return

        val shown = preferences.getStringSet("shown_qids", emptySet()).orEmpty()
        val remaining = shown.intersect(snapshot.waiting + snapshot.unconfirmed)
        val candidates = remaining + snapshot.waiting
        val posted = (snapshot.waiting - shown).isNotEmpty() && post(candidates.singleOrNull())
        val next = if (posted) candidates else remaining
        // A failed post must not keep an old, resolved question on screen or mark the new one shown.
        if (next.isEmpty() && shown.isNotEmpty()) clear()

        // Unknown rows survive a poll. Wait for fresh confirmation of the last row before focusing it.
        val previous = preferences.getString("focused_qid", null)
        val single = next.singleOrNull()?.takeIf { snapshot.waiting == setOf(it) }
        val focused = when {
            next.isEmpty() || posted -> single
            single != null && previous != single -> {
                single.takeIf { focusExisting(it) }
            }
            else -> previous?.takeIf { it in next }
        }
        if (next != shown || focused != previous) {
            preferences.edit().putStringSet("shown_qids", next).putString("focused_qid", focused).commit()
        }
    }
}
