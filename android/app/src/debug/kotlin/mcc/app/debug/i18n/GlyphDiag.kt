package mcc.app.debug.i18n

// Debug glyph diagnostics for localized resource strings, reported on screen and in the log.

fun interface GlyphProbe { fun hasGlyph(s: String): Boolean }

data class MissingGlyph(val cluster: String, val codePoints: String, val keys: List<String>)

data class GlyphReport(val lang: String, val strings: Int, val checked: Int, val missing: List<MissingGlyph>) {
    val ok get() = missing.isEmpty()
}

object GlyphDiag {
    /** Locales checked by this build. */
    val LANGS = listOf(UiLang.EN)
    private val PLACEHOLDER = Regex("""%\d\$[sd]""")

    /** Remove placeholders and spaces. Group combining marks, joiners and post-virama consonants with adjacent code points. */
    fun units(text: String): List<String> {
        val t = PLACEHOLDER.replace(text, " "); val out = mutableListOf<StringBuilder>(); var prev = -1
        for (cp in t.codePoints().toArray()) {
            val ty = Character.getType(cp).toByte()
            val join = out.isNotEmpty() && (ty == Character.NON_SPACING_MARK || ty == Character.COMBINING_SPACING_MARK || ty == Character.ENCLOSING_MARK || cp == 0x200D || cp == 0x200C || ((prev == VIRAMA || prev == 0x200D) && Character.isLetter(cp)))
            if (join) out.last().appendCodePoint(cp) else out += StringBuilder().appendCodePoint(cp)
            prev = cp
        }
        return out.map { it.toString() }.filter { it.isNotBlank() }
    }
    private const val VIRAMA = 0x094D

    fun codePoints(s: String): String = s.codePoints().toArray().joinToString(" ") { "U+%04X".format(it) }

    /** Check each distinct grapheme once. */
    fun scan(lang: String, strings: Map<String, String>, probe: GlyphProbe): GlyphReport {
        val where = linkedMapOf<String, MutableList<String>>()
        for ((k, v) in strings) for (u in units(v)) where.getOrPut(u) { mutableListOf() }.let { if (k !in it) it += k }
        val missing = where.filter { (u, _) -> !probe.hasGlyph(u) }.map { (u, ks) -> MissingGlyph(u, codePoints(u), ks) }
        return GlyphReport(lang, strings.size, where.size, missing)
    }

    fun render(r: GlyphReport): List<String> =
        listOf("glyphs ${r.lang}: strings=${r.strings} clusters=${r.checked} missing=${r.missing.size}") +
            r.missing.map { "missing ${r.lang} '${it.cluster}' ${it.codePoints} in ${it.keys.joinToString(",")}" }
}

/** Parse Android string resources and unescape their values for JVM checks. */
object I18nXml {
    private val RE = Regex("""<string name="(i18n_[a-z_]+)"(?: translatable="false")?>(.*?)</string>""")
    fun parse(xml: String): Map<String, String> = RE.findAll(xml).associate { it.groupValues[1] to unescape(it.groupValues[2]) }
    fun unescape(s: String): String = s.replace("\\'", "'").replace("\\\"", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}
