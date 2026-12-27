package mcc.app.ui.theme

import androidx.compose.ui.graphics.Color
import mcc.core.ui.ThemeSpec

/** a theme's living background in one mode, as the screen draws it (the lines come from mcc.core.ui.EchoField) */
data class Backdrop(
    /** the page under the waves */
    val base: Color,
    /** the two ends of the line: its colour and its strength run from the weakest isoline to the strongest */
    val lineFrom: Color, val lineTo: Color, val alphaFrom: Float, val alphaTo: Float,
    /** the slow glows under the lines, each with its own alpha */
    val glows: List<Color>,
    /** the step of the grid, dp, and how fast the field drifts */
    val cell: Float, val speed: Float,
)

/**
 * the colours of the moment: one theme in one mode (dark or light), with its background or
 * without. [Tokens] hands them to the screens under the names the code has always used (T.Graphite, T.TextMain ...).
 */
data class Palette(
    val dark: Boolean,
    val graphite: Color, val graphiteLow: Color, val graphiteCard: Color, val graphiteHigh: Color, val graphiteHighest: Color,
    val steel: Color, val steelBright: Color, val steelDim: Color, val steelDark: Color,
    val border: Color, val borderStrong: Color, val textMain: Color, val textDim: Color,
    val sage: Color, val steelBlue: Color, val amber: Color, val rose: Color, val lavender: Color, val teal: Color,
    val sand: Color, val neutral: Color,
    val primaryContainer: Color, val secondaryContainer: Color, val onSecondaryContainer: Color,
    val tertiaryContainer: Color, val onTertiaryContainer: Color, val lowest: Color, val onError: Color,
    /** the theme's background under the screens, or null: a plain page */
    val backdrop: Backdrop?,
    /** how dense the fill of a shared panel is over the background, 1 = solid */
    val frost: Float,
) {
    companion object {
        /** [theme] in its dark or its light mode. [live] false: the user switched the background off, so the page is plain. */
        fun of(theme: ThemeSpec, dark: Boolean, live: Boolean): Palette {
            val p = if (dark) theme.dark else theme.light
            fun c(name: String) = Color(p[name])
            val waves = (if (dark) theme.background.dark else theme.background.light).takeIf { live && theme.background.echo }
            return Palette(dark,
                c("graphite"), c("graphite_low"), c("graphite_card"), c("graphite_high"), c("graphite_highest"),
                c("steel"), c("steel_bright"), c("steel_dim"), c("steel_dark"),
                c("border"), c("border_strong"), c("text_main"), c("text_dim"),
                c("sage"), c("steel_blue"), c("amber"), c("rose"), c("lavender"), c("teal"), c("sand"), c("neutral"),
                c("primary_container"), c("secondary_container"), c("on_secondary_container"),
                c("tertiary_container"), c("on_tertiary_container"), c("lowest"), c("on_error"),
                backdrop = waves?.let { w ->
                    Backdrop(Color(w.base), Color(w.lineFrom), Color(w.lineTo), w.alphaFrom.toFloat(), w.alphaTo.toFloat(),
                        w.glows.map { Color(it) }, theme.background.cell.toFloat(), theme.background.speed.toFloat())
                },
                frost = if (waves == null) 1f else (if (dark) theme.panelDark else theme.panelLight).toFloat())
        }
    }
}
