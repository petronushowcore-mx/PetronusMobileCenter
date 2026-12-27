package mcc.core.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

// A theme is a data file in mcc-theme-1 format with light and dark palettes. Use the same strict parser for built-in and custom themes.

/** Light, dark or system default. */
enum class ThemeMode(val code: String, val ru: String) {
    LIGHT("light", "Light"), DARK("dark", "Dark"), SYSTEM("system", "System default");

    fun dark(systemDark: Boolean): Boolean = when (this) { LIGHT -> false; DARK -> true; SYSTEM -> systemDark }

    companion object { fun parse(code: String?): ThemeMode = entries.firstOrNull { it.code == code } ?: SYSTEM }
}

/** one palette of a theme: every colour by its name in the file, as 0xAARRGGBB. Always complete ([complete]). */
data class ThemePalette(val colors: Map<String, Long>) {
    operator fun get(name: String): Long = colors.getValue(name)

    companion object {
        /** the colours every palette gives: the page and its steps, the steel accent, borders, text, the eight muted hues */
        val REQUIRED = listOf("graphite", "graphite_low", "graphite_card", "graphite_high", "graphite_highest",
            "steel", "steel_bright", "steel_dim", "border", "border_strong", "text_main", "text_dim",
            "sage", "steel_blue", "amber", "rose", "lavender", "teal", "sand", "neutral")
        /** the colours a palette may give; one that is left out is worked out from the required ones */
        val OPTIONAL = listOf("primary_container", "secondary_container", "on_secondary_container", "tertiary_container",
            "on_tertiary_container", "lowest", "on_error", "steel_dark")

        /** [given] holds every required colour; the optional ones it lacks are mixed from them */
        fun complete(given: Map<String, Long>): ThemePalette {
            val c = LinkedHashMap(given)
            fun fill(name: String, make: () -> Long) { if (name !in c) c[name] = make() }
            val page = given.getValue("graphite")
            fill("primary_container") { ThemeColors.mix(page, given.getValue("steel"), 0.16) }
            fill("secondary_container") { ThemeColors.mix(page, given.getValue("steel_blue"), 0.16) }
            fill("on_secondary_container") { given.getValue("steel_bright") }
            fill("tertiary_container") { ThemeColors.mix(page, given.getValue("sage"), 0.16) }
            fill("on_tertiary_container") { ThemeColors.mix(given.getValue("sage"), given.getValue("text_main"), 0.6) }
            fill("lowest") { page }
            fill("on_error") { page }
            fill("steel_dark") { ThemeColors.mix(given.getValue("steel_dim"), page, 0.4) }
            return ThemePalette(c)
        }
    }
}

/** the echo waves in one mode: the page under them, the two ends of the line colour and of its strength, the glows (with their alpha) */
data class ThemeWaves(val base: Long, val lineFrom: Long, val lineTo: Long, val alphaFrom: Double, val alphaTo: Double, val glows: List<Long>)

/** the living background: [kind] none (no waves, [dark] and [light] are null) or echo */
data class ThemeBackground(val kind: String, val speed: Double, val cell: Int, val dark: ThemeWaves?, val light: ThemeWaves?) {
    val echo: Boolean get() = kind == ThemeFiles.KIND_ECHO
}

data class ThemeSpec(val id: String, val name: String, val description: String, val swatch: List<Long>,
                     val dark: ThemePalette, val light: ThemePalette, val background: ThemeBackground,
                     /** how dense the fill of a panel over the background is, 1 = solid */
                     val panelDark: Double, val panelLight: Double)

sealed class ThemeParse {
    data class Ok(val theme: ThemeSpec) : ThemeParse()
    /** [reason]: what is wrong with the file, in the user's words */
    data class Bad(val reason: String) : ThemeParse()
}

object ThemeColors {
    private fun channel(v: Long): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
    /** WCAG relative luminance, 0 (black) .. 1 (white); the alpha is not counted */
    fun luminance(argb: Long): Double =
        0.2126 * channel(argb shr 16 and 0xFF) + 0.7152 * channel(argb shr 8 and 0xFF) + 0.0722 * channel(argb and 0xFF)
    /** WCAG contrast of two colours, 1 (the same) .. 21 (black on white) */
    fun contrast(a: Long, b: Long): Double { val la = luminance(a); val lb = luminance(b); return (max(la, lb) + 0.05) / (min(la, lb) + 0.05) }
    /** [a] moved the share [t] of the way to [b], solid */
    fun mix(a: Long, b: Long, t: Double): Long {
        fun ch(shift: Int): Long { val x = a shr shift and 0xFF; val y = b shr shift and 0xFF; return (x + (y - x) * t).roundToLong().coerceIn(0, 255) shl shift }
        return 0xFF000000L or ch(16) or ch(8) or ch(0)
    }
}

object ThemeFiles {
    const val FORMAT = "mcc-theme-1"
    /** a theme file is small: a bigger one is not read at all */
    const val MAX_BYTES = 64 * 1024
    const val DEFAULT_ID = "nc25"
    /** Built-in themes in display order. */
    val BUILTIN_IDS = listOf(DEFAULT_ID, "graphite")
    const val KIND_NONE = "none"
    const val KIND_ECHO = "echo"

    // the limits of the numbers; a refusal names the one that is broken
    val SPEED = 0.25..3.0
    val CELL = 8..32
    val LINE_ALPHA = 0.0..0.6
    val PANEL = 0.4..1.0
    const val MAX_GLOWS = 4
    const val MAX_SWATCH = 3
    const val MAX_NAME = 40
    const val MAX_DESCRIPTION = 120
    /** the main text against the page and against a card */
    const val TEXT_CONTRAST = 4.5
    /** the dim text and the accent against the same two */
    const val DIM_CONTRAST = 3.0
    private const val DEFAULT_CELL = 12

    private val ID = Regex("^[a-z0-9][a-z0-9_-]{1,31}$")
    private val COLOR = Regex("^#(?:[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")
    private val TOP = setOf("format", "id", "name", "description", "swatch", "dark", "light", "background", "panels")
    private val json = Json

    private class Refuse(val reason: String) : RuntimeException(reason)
    private fun refuse(reason: String): Nothing = throw Refuse(reason)

    val builtin: List<ThemeSpec> by lazy {
        BUILTIN_IDS.map { id ->
            val text = (ThemeFiles::class.java.getResourceAsStream("/mcc/themes/$id.json") ?: error("built-in theme $id is missing from this build"))
                .use { it.readBytes().toString(Charsets.UTF_8) }
            when (val r = parse(text)) {
                is ThemeParse.Ok -> r.theme.also { check(it.id == id) { "built-in theme $id is named ${it.id}" } }
                is ThemeParse.Bad -> error("built-in theme $id - ${r.reason}")
            }
        }
    }
    val default: ThemeSpec get() = builtin.first { it.id == DEFAULT_ID }

    /** an id as a theme file may carry it; it is also the name of the file the app keeps, so nothing else is let in */
    fun idOk(id: String): Boolean = ID.matches(id)

    /** the bytes of a file the user picked, but never more than one byte over the limit: a bigger file is refused by
     *  its size ([parse]), so it is not read to its end */
    fun readCapped(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() <= MAX_BYTES) {
            val n = input.read(buf, 0, minOf(buf.size, MAX_BYTES + 1 - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** strict: anything the format does not name, a colour that is not #RRGGBB or #AARRGGBB, a number outside its
     *  limits, a text that could not be read on its page - the file is refused with the reason, nothing is guessed */
    fun parse(text: String): ThemeParse = try { ThemeParse.Ok(read(text)) } catch (e: Refuse) { ThemeParse.Bad(e.reason) }

    private fun read(text: String): ThemeSpec {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) refuse("Theme file exceeds ${MAX_BYTES / 1024} KiB")
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: refuse("Theme file must contain a JSON object")
        val format = (root["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (format == null) refuse("Theme file must specify the $FORMAT format")
        if (format != FORMAT) refuse("Unsupported theme format “${format.take(40)}”. Expected $FORMAT")
        only(root, "theme", TOP)
        val id = str(root, "id", "theme", 64)
        if (!ID.matches(id)) refuse("Theme ID “$id” must contain 2 to 32 lowercase Latin letters, digits, hyphens or underscores")
        val swatch = root["swatch"] as? JsonArray ?: refuse("Theme swatch missing. Supply 1 to $MAX_SWATCH colours")
        if (swatch.size !in 1..MAX_SWATCH) refuse("Swatch contains ${swatch.size} colours. Expected 1 to $MAX_SWATCH")
        val panels = obj(root, "panels", "theme")
        only(panels, "panel fill", setOf("dark", "light"))
        return ThemeSpec(id, str(root, "name", "theme", MAX_NAME), str(root, "description", "theme", MAX_DESCRIPTION, min = 0),
            swatch.mapIndexed { i, c -> color(c, "Swatch colour ${i + 1}", opaque = true) },
            palette(obj(root, "dark", "theme"), "dark palette"), palette(obj(root, "light", "theme"), "light palette"),
            background(obj(root, "background", "theme")),
            number(panels["dark"], "Panel fill (panels, dark)", PANEL), number(panels["light"], "Panel fill (panels, light)", PANEL))
    }

    private fun only(o: JsonObject, where: String, known: Set<String>) {
        (o.keys - known).firstOrNull()?.let { refuse("Unexpected field “${it.take(40)}” ($where)") }
    }

    private fun obj(o: JsonObject, key: String, where: String): JsonObject = o[key] as? JsonObject
        ?: refuse(if (key in o) "Field “$key” ($where) must be an object in braces" else "Missing field “$key” ($where)")

    private fun str(o: JsonObject, key: String, where: String, max: Int, min: Int = 1): String {
        val e = o[key] ?: refuse("Missing field “$key” ($where)")
        val s = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: refuse("Field “$key” ($where) must be a string")
        if (s.length !in min..max || s.any { it.isISOControl() }) refuse("Field “$key” ($where) must contain $min to $max characters without line breaks")
        return s
    }

    private fun color(e: JsonElement?, what: String, opaque: Boolean): Long {
        if (e == null) refuse("No colour specified for $what")
        val s = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: refuse("Use #RRGGBB or #AARRGGBB as a string for $what")
        if (!COLOR.matches(s)) refuse("Invalid colour “${s.take(20)}” for $what. Use #RRGGBB or #AARRGGBB")
        val v = s.substring(1).toLong(16)
        val argb = if (s.length == 7) 0xFF000000L or v else v
        if (opaque && argb ushr 24 != 0xFFL) refuse("Use an opaque colour in #RRGGBB format for $what")
        return argb
    }

    private fun number(e: JsonElement?, what: String, range: ClosedFloatingPointRange<Double>): Double {
        val v = (e as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: refuse("A number is required for $what")
        if (v.isNaN() || v !in range) refuse("Value $v for $what is outside ${range.start} to ${range.endInclusive}")
        return v
    }

    private fun whole(e: JsonElement?, what: String, range: IntRange): Int {
        val v = (e as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: refuse("An integer is required for $what")
        if (v !in range) refuse("Value $v for $what is outside ${range.first} to ${range.last}")
        return v
    }

    private fun palette(o: JsonObject, where: String): ThemePalette {
        only(o, where, ThemePalette.REQUIRED.toSet() + ThemePalette.OPTIONAL)
        val given = LinkedHashMap<String, Long>()
        for (k in ThemePalette.REQUIRED) given[k] = color(o[k], "Colour “$k” ($where)", opaque = true)
        for (k in ThemePalette.OPTIONAL) o[k]?.let { given[k] = color(it, "Colour “$k” ($where)", opaque = true) }
        return ThemePalette.complete(given).also { readable(it, where) }
    }

    /** a theme whose text cannot be read on its own page would leave the user with a blind screen: it is not taken */
    private fun readable(p: ThemePalette, where: String) {
        for ((text, need) in listOf("text_main" to TEXT_CONTRAST, "text_dim" to DIM_CONTRAST, "steel" to DIM_CONTRAST))
            for (page in listOf("graphite", "graphite_card")) {
                val c = ThemeColors.contrast(p[text], p[page])
                if (c < need) refuse("Text is hard to read ($where). Contrast between “$text” and “$page” is " +
                    "%.1f".format(Locale.ROOT, c) + ", minimum $need")
            }
    }

    private fun background(o: JsonObject): ThemeBackground = when (val kind = str(o, "kind", "background", 16)) {
        KIND_NONE -> { only(o, "background without waves", setOf("kind")); ThemeBackground(KIND_NONE, 1.0, DEFAULT_CELL, null, null) }
        KIND_ECHO -> {
            only(o, "background", setOf("kind", "speed", "cell", "dark", "light"))
            ThemeBackground(KIND_ECHO, number(o["speed"], "Background speed (speed)", SPEED), whole(o["cell"], "Background grid spacing (cell)", CELL),
                waves(obj(o, "dark", "background"), "dark background"), waves(obj(o, "light", "background"), "light background"))
        }
        else -> refuse("Unknown background type “${kind.take(20)}”. Expected $KIND_NONE or $KIND_ECHO")
    }

    private fun waves(o: JsonObject, where: String): ThemeWaves {
        only(o, where, setOf("base", "line_from", "line_to", "line_alpha", "glows"))
        val alpha = (o["line_alpha"] as? JsonArray)?.takeIf { it.size == 2 }
            ?: refuse("Line opacity (line_alpha, $where) requires two numbers in ascending order")
        val glows = o["glows"] as? JsonArray ?: refuse("Missing glows list ($where). Use an empty list for no glows")
        if (glows.size > MAX_GLOWS) refuse("Found ${glows.size} glows ($where). Maximum $MAX_GLOWS")
        return ThemeWaves(color(o["base"], "Page colour behind the waves (base, $where)", opaque = true),
            color(o["line_from"], "Faint line colour (line_from, $where)", opaque = true),
            color(o["line_to"], "Strong line colour (line_to, $where)", opaque = true),
            number(alpha[0], "Line opacity (line_alpha, $where)", LINE_ALPHA), number(alpha[1], "Line opacity (line_alpha, $where)", LINE_ALPHA),
            glows.mapIndexed { i, g -> color(g, "Glow ${i + 1} ($where)", opaque = false) })
    }
}
