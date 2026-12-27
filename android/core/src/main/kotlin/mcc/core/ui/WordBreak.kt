package mcc.core.ui

/** Detect line breaks between letters or digits. Use exclusive end offsets from TextLayoutResult.getLineEnd. */
object WordBreak {
    fun midWord(text: String, lineEnds: List<Int>): Boolean = lineEnds.dropLast(1).any { e ->
        e in 1 until text.length && text[e - 1].isLetterOrDigit() && text[e].isLetterOrDigit()
    }

    /** Reduce label scale one step at a time until words fit or the minimum is reached. */
    const val STEP = 0.05f
    const val MIN_SCALE = 0.75f
    fun next(scale: Float): Float? = (scale - STEP).takeIf { it >= MIN_SCALE - 1e-4f }
}
