package mcc.app.debug.cardcolor

// Shared Agenda and task card palette with contrast calculations for text and badges.

/** Eight colors plus the uncolored theme backdrop. */
enum class CardColor(val id: String, val ru: String, val argb: Long?) {
    NONE("none", "no color", null),
    RED("red", "red", 0xFFC62828),
    ORANGE("orange", "orange", 0xFFF9A825),
    YELLOW("yellow", "yellow", 0xFFFFF176),
    GREEN("green", "green", 0xFF2E7D32),
    TEAL("teal", "turquoise", 0xFF00727D),
    BLUE("blue", "blue", 0xFF1565C0),
    PURPLE("purple", "purple", 0xFF9C4DCC),
    GRAY("gray", "gray", 0xFF9E9E9E);

    companion object {
        /** Store stable string identifiers independently of enum order. */
        val IDS: List<String> get() = entries.map { it.id }
        /** Return null for unknown identifiers. */
        fun byIdOrNull(id: String?): CardColor? = entries.firstOrNull { it.id == id }
        /** Fall back to NONE for missing or unknown identifiers. */
        fun byId(id: String?): CardColor = byIdOrNull(id) ?: NONE
    }
}

/** Question or blocker badge background and foreground. */
data class BadgeColors(val bg: Long, val text: Long)

object CardContrast {
    const val MIN_TEXT = 4.5
    const val MIN_NON_TEXT = 3.0
    /** Uncolored cards use the MCC surface variant. */
    const val NONE_BACKDROP = 0xFF232429
    const val TEXT_DARK = 0xFF1A1B1E
    const val TEXT_LIGHT = 0xFFFFFFFF
    /** Use lighter red on dark backgrounds and darker red on light backgrounds. */
    val BADGE_DARK = BadgeColors(0xFF8C1D18, 0xFFFFFFFF)
    val BADGE_LIGHT = BadgeColors(0xFFFFDAD6, 0xFF410002)

    private fun channel(c: Int): Double { val s = c / 255.0; return if (s <= 0.04045) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }

    /** WCAG relative luminance for the opaque palette. */
    fun luminance(argb: Long): Double {
        val r = ((argb shr 16) and 0xFF).toInt(); val g = ((argb shr 8) and 0xFF).toInt(); val b = (argb and 0xFF).toInt()
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    fun ratio(a: Long, b: Long): Double {
        val la = luminance(a); val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    fun backdrop(c: CardColor): Long = c.argb ?: NONE_BACKDROP

    /** Choose the foreground with greater contrast. */
    fun textOn(bg: Long): Long = if (ratio(bg, TEXT_DARK) >= ratio(bg, TEXT_LIGHT)) TEXT_DARK else TEXT_LIGHT

    /** Choose badge shade opposite to backdrop brightness. */
    fun badgeOn(bg: Long): BadgeColors = if (textOn(bg) == TEXT_DARK) BADGE_DARK else BADGE_LIGHT

    // WCAG 1.4.11 non-text contrast target of 3 to 1. Derive labels from measured contrast.
    /** Picker background. */
    const val SCREEN_BG = 0xFF111214
    const val THEME_TEXT_MAIN = 0xFFE4E5E8
    /** Text on an uncolored card. */
    const val THEME_TEXT_DIM = 0xFFA9ACB3
    /** Unselected border must reach 3 to 1 against the picker background. */
    const val TILE_OUTLINE = 0xFF8A8E96
    /** Selected tile border. */
    const val TILE_SELECTED = THEME_TEXT_MAIN
    /** Uncolored status chip outline and text. */
    const val NONE_CHIP = THEME_TEXT_DIM
    const val NON_TEXT_MIN = 3.0

    /** Card foreground for titles, rows and chip outlines. */
    fun cardTextColor(c: CardColor): Long = c.argb?.let { textOn(it) } ?: THEME_TEXT_DIM
    /** Measured text contrast against the card. */
    fun cardTextRatio(c: CardColor): Double = ratio(backdrop(c), cardTextColor(c))
    /** Compute tile labels from actual contrast. */
    fun textLabel(c: CardColor): String = "text %.1f:1".format(java.util.Locale.ROOT, cardTextRatio(c))
}

/** Use the common palette and disable muting if contrast would fall below 4.5 to 1. */
object CardMuted {
    const val MUTED_ALPHA = 0.8f
    /** Composite [fg] over [bg] at [alpha]. */
    fun blend(fg: Long, alpha: Float, bg: Long): Long {
        fun mix(sh: Int) = ((((fg shr sh) and 0xFF) * alpha + ((bg shr sh) and 0xFF) * (1 - alpha)) + 0.5).toLong().coerceIn(0, 255)
        return 0xFF000000 or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
    /** Use MUTED_ALPHA only when the resulting contrast reaches 4.5 to 1. */
    fun alphaOn(bg: Long): Float = if (CardContrast.ratio(blend(CardContrast.textOn(bg), MUTED_ALPHA, bg), bg) >= CardContrast.MIN_TEXT) MUTED_ALPHA else 1f
}
