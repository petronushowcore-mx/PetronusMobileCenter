package mcc.app.debug.i18n

import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.util.Log
import mcc.app.R
import java.util.Locale

// Android debug glyph probe. Paint.hasGlyph uses system font fallback.
/** Probe a code point with Paint.hasGlyph or a test font. */
fun interface CodePointGlyphs { fun hasGlyph(s: String): Boolean }

class PaintGlyphProbe(private val paint: CodePointGlyphs) : GlyphProbe {
    constructor(typeface: Typeface = Typeface.DEFAULT) : this(Paint().apply { this.typeface = typeface }.let { p -> CodePointGlyphs { p.hasGlyph(it) } })
    /** Multi-code-point graphemes can render as separate glyphs. Skip invisible joiners when testing individual glyphs. */
    override fun hasGlyph(s: String): Boolean = s.codePoints().allMatch { it == 0x200D || it == 0x200C || paint.hasGlyph(String(Character.toChars(it))) }
}

object GlyphDiagAndroid {
    /** Load i18n strings from the app resources for [lang]. */
    fun strings(ctx: Context, lang: UiLang): Map<String, String> {
        val cfg = Configuration(ctx.resources.configuration).apply { setLocale(Locale.forLanguageTag(lang.code)) }
        val res = ctx.createConfigurationContext(cfg).resources
        return R.string::class.java.fields.filter { it.name.startsWith("i18n_") && !it.name.startsWith("i18n_lang_name_") }
            .sortedBy { it.name }.associate { it.name to res.getString(it.getInt(null)) }
    }

    /** Mirror diagnostic output to the MccGlyph log tag. */
    fun run(ctx: Context, probe: GlyphProbe = PaintGlyphProbe()): List<String> =
        GlyphDiag.LANGS.flatMap { GlyphDiag.render(GlyphDiag.scan(it.code, strings(ctx, it), probe)) }.onEach { Log.i("MccGlyph", it) }
}
