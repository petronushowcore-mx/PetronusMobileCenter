package mcc.app.debug.cardcolor

import androidx.compose.runtime.mutableStateMapOf

/** Debug selection cache with optional local persistence. Without it, choices last for this process only. */
object CardColorStore {
    private val map = mutableStateMapOf<String, CardColor>()
    private var repo: CardColorRepo? = null
    /** Reset the screen cache when attaching or detaching storage. */
    fun bind(r: CardColorRepo?) { repo = r; map.clear() }
    fun get(taskId: String): CardColor = map[taskId] ?: repo?.color(taskId) ?: CardColor.NONE
    fun set(taskId: String, c: CardColor) { if (c == CardColor.NONE) map.remove(taskId) else map[taskId] = c; repo?.set(taskId, c) }
    fun clear() = map.clear()
}
