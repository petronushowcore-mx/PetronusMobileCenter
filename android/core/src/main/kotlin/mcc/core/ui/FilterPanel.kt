package mcc.core.ui

/**
 * State for slide-down filters. The list uses applied values while the panel edits a draft. Apply commits the
 * draft. Reset clears both without toggling the panel.
 */
data class FilterPanel<F>(val applied: F, val draft: F, val open: Boolean = false, val empty: F) {
    fun toggle(): FilterPanel<F> = if (open) cancel() else copy(open = true, draft = applied)
    fun edit(f: (F) -> F): FilterPanel<F> = if (open) copy(draft = f(draft)) else this
    fun apply(): FilterPanel<F> = copy(applied = draft, open = false)
    fun cancel(): FilterPanel<F> = copy(draft = applied, open = false)
    fun reset(): FilterPanel<F> = copy(applied = empty, draft = empty)
    /** Enable Apply when the draft differs from the list. */
    val dirty: Boolean get() = open && draft != applied

    companion object {
        fun <F> of(empty: F) = FilterPanel(empty, empty, false, empty)
    }
}
