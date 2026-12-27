package mcc.app.debug

import mcc.app.debug.cardcolor.CardColor

// Debug task card backgrounds use the shared Agenda palette. Persistence is optional.
/** Pure Kotlin selection state per taskId, with optional [persist]. */
object TaskPreviewBackdrop {
    private val chosen = HashMap<String, CardColor>()
    @Volatile var persist: ((String, CardColor) -> Unit)? = null
    fun of(taskId: String): CardColor = chosen[taskId] ?: CardColor.NONE
    /** Restore without writing back. */
    fun preload(taskId: String, c: CardColor) { if (c == CardColor.NONE) chosen.remove(taskId) else chosen[taskId] = c }
    fun pick(taskId: String, c: CardColor) { preload(taskId, c); persist?.invoke(taskId, c) }
    fun clear() = chosen.clear()
}
