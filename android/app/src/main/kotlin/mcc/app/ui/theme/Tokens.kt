package mcc.app.ui.theme

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import mcc.core.ui.ThemeFiles
import androidx.compose.material.icons.filled.Link
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import mcc.core.mcc.SvcState
import mcc.core.mcc.TaskStatus

/** one icon + one muted hue; every coloured thing in the app takes its pair from [Tokens] */
data class Tone(val icon: ImageVector, val color: Color)

/**
 * design tokens: the ONLY place for palette, radii, motion and the icon/colour of every section, status,
 * quadrant, idea type, horizon and vocabulary section. Icons only from material-icons-extended.
 */
object Tokens {
    // ---- palette: the page and its steps, the steel accent, muted hues (no dynamic colour) ----------------------
    // the colours are the current theme's. Every name below reads the palette of the moment from
    // Compose state, so a theme or a mode repaints the screens while the code goes on saying T.Graphite, T.TextMain.
    // The names keep their roles in a light palette too: Graphite is the page, SteelBright the strongest accent.
    /** the palette of the moment (theme, dark or light, background on or off); [Look] writes it */
    var palette: Palette by mutableStateOf(Palette.of(ThemeFiles.default, dark = true, live = true))
        internal set

    val Graphite: Color get() = palette.graphite
    val GraphiteLow: Color get() = palette.graphiteLow
    val GraphiteCard: Color get() = palette.graphiteCard
    val GraphiteHigh: Color get() = palette.graphiteHigh
    val GraphiteHighest: Color get() = palette.graphiteHighest
    val Steel: Color get() = palette.steel
    val SteelBright: Color get() = palette.steelBright
    val SteelDim: Color get() = palette.steelDim
    val Border: Color get() = palette.border
    val BorderStrong: Color get() = palette.borderStrong
    val TextMain: Color get() = palette.textMain
    val TextDim: Color get() = palette.textDim

    val Sage: Color get() = palette.sage
    val SteelBlue: Color get() = palette.steelBlue
    val Amber: Color get() = palette.amber
    val Rose: Color get() = palette.rose
    val Lavender: Color get() = palette.lavender
    val Teal: Color get() = palette.teal
    val Sand: Color get() = palette.sand
    val Neutral: Color get() = palette.neutral

    // ---- frosted panels over a theme's living background ---------------------------------------------------
    // No blur of what lies under a panel (the platform has no ready means for it): the fill is see-through, the thin
    // border stays. Dialogs, menus and sheets take their colours from the Material scheme and stay solid.
    /** true while the theme's background is drawn under the screens */
    val Frosted: Boolean get() = palette.backdrop != null
    /** the page behind a screen and its top bar: nothing while the background shows through, the page colour otherwise */
    val Page: Color get() = if (Frosted) Color.Transparent else palette.graphite
    private fun veil(c: Color, more: Float): Color =
        palette.let { p -> if (p.backdrop == null) c else c.copy(alpha = (p.frost + more).coerceAtMost(1f)) }
    /** the fill of a shared card or panel: as dense as the theme says over its background, the colour itself without one */
    fun panel(c: Color): Color = veil(c, 0f)
    /** the bottom bar keeps a little more of its colour than a panel */
    fun bar(c: Color): Color = veil(c, 0.06f)
    /** a row inside a window of the board: denser than the window around it */
    fun row(c: Color): Color = veil(c, 0.1f)

    // ---- shape and motion -----------------------------------------------------------------------------------
    val CardRadius = 18.dp
    val CardBorder = 1.dp
    val ButtonRadius = 14.dp
    const val MOTION_MS = 220

    /** true when the system setting "remove animations" is on (Animator duration scale 0) */
    val LocalReduceMotion = compositionLocalOf { false }
    fun <T> anim(reduce: Boolean): AnimationSpec<T> = if (reduce) snap() else tween(MOTION_MS)

    /** the "Start all" card */
    val StackUp get() = Tone(Icons.Filled.RocketLaunch, Steel)
    /** Use the microphone for recognition and rings for Home. */
    val Speech get() = Tone(Icons.Filled.Mic, Steel)

    /** Use the product rings with the same tint behavior as other icons. */
    val Rings: ImageVector by lazy {
        ImageVector.Builder("McRings", 24.dp, 24.dp, 24f, 24f).apply {
            for (r in listOf(10.8f, 8.5f, 6.2f, 3.9f, 1.6f)) path(fill = null, stroke = SolidColor(Color.White), strokeLineWidth = 1.1f) {
                moveTo(12f - r, 12f)
                arcToRelative(r, r, 0f, true, false, 2 * r, 0f)
                arcToRelative(r, r, 0f, true, false, -2 * r, 0f)
            }
        }.build()
    }

    // Drawer sections use ModuleRegistry identifiers.
    fun module(id: String): Tone = when (id) {
        "voice" -> Tone(Rings, Steel)
        "connectors" -> Tone(Icons.Filled.Link, SteelBlue)
        "tasks" -> Tone(Icons.Filled.TaskAlt, SteelBlue)
        "ideas" -> Tone(Icons.Filled.Lightbulb, Amber)
        "safe" -> Tone(Icons.Filled.Lock, Amber)
        "agenda" -> Tone(Icons.Filled.Timeline, Teal)
        "vocab" -> Tone(Icons.Filled.Spellcheck, Teal)
        "settings" -> Tone(Icons.Filled.Tune, Neutral)
        "handoffs" -> Tone(Icons.Filled.SwapHoriz, SteelBlue)
        "files" -> Tone(Icons.Filled.Folder, SteelBlue)
        "trash" -> Tone(Icons.Filled.DeleteOutline, Sand)
        "models" -> Tone(Icons.Filled.Memory, Lavender)
        "help" -> Tone(Icons.Filled.Info, Sand)
        else -> Tone(Icons.Filled.Widgets, Neutral)
    }
    val MODULES = listOf("voice", "tasks", "agenda", "safe", "ideas", "vocab", "handoffs", "files", "settings", "trash", "models", "help")

    // Task status colors and icons.
    fun status(s: TaskStatus?): Tone = when (s) {
        TaskStatus.PLANNED -> Tone(Icons.Filled.Schedule, SteelBlue)
        TaskStatus.WORKING -> Tone(Icons.Filled.PlayCircle, Teal)
        TaskStatus.PAUSED -> Tone(Icons.Filled.PauseCircle, Sand)
        TaskStatus.BLOCKED -> Tone(Icons.Filled.Block, Rose)
        TaskStatus.WAITING_USER -> Tone(Icons.Filled.HourglassTop, Amber)
        TaskStatus.REVIEW -> Tone(Icons.Filled.RateReview, Lavender)
        TaskStatus.REWORK -> Tone(Icons.Filled.Build, Amber)
        TaskStatus.DONE_CLAIMED -> Tone(Icons.Filled.TaskAlt, Sage)
        TaskStatus.CONFIRMED -> Tone(Icons.Filled.Verified, Sage)
        TaskStatus.CANCELLED -> Tone(Icons.Filled.Cancel, Neutral)
        TaskStatus.UNKNOWN, null -> Tone(Icons.Filled.QuestionMark, Neutral)
    }

    // ---- Eisenhower quadrants (mcc.core.mcc.Eisenhower.ORDER) ---------------------------------------------------
    fun quadrant(code: String?): Tone = when (code) {
        "q1" -> Tone(Icons.Filled.LocalFireDepartment, Rose)
        "q2" -> Tone(Icons.Filled.Event, SteelBlue)
        "q3" -> Tone(Icons.AutoMirrored.Filled.Send, Amber)
        "q4" -> Tone(Icons.Filled.Archive, Neutral)
        else -> Tone(Icons.Filled.Inbox, Sand)
    }

    // ---- ideas: types (defaults + custom) and horizons ------------------------------------------------------------
    fun ideaType(code: String?): Tone = when (code) {
        "strategic" -> Tone(Icons.Filled.Explore, Lavender)
        "tactical" -> Tone(Icons.Filled.Bolt, Teal)
        "product" -> Tone(Icons.Filled.Widgets, Amber)
        else -> Tone(Icons.AutoMirrored.Filled.Label, Neutral)
    }

    fun horizon(code: String?): Tone = when (code) {
        "quick" -> Tone(Icons.Filled.Speed, Teal)
        "long" -> Tone(Icons.Filled.HourglassBottom, Lavender)
        else -> Tone(Icons.Filled.QuestionMark, Neutral)
    }

    // ---- vocabulary sections (mcc.core.vocab.VocabRules.SECTIONS) ---------------------------------------------------
    fun vocab(section: String?): Tone = when (section) {
        "bots" -> Tone(Icons.Filled.SmartToy, SteelBlue)
        "products" -> Tone(Icons.Filled.Category, Amber)
        "people" -> Tone(Icons.Filled.Groups, Lavender)
        "projects" -> Tone(Icons.Filled.Folder, Teal)
        else -> Tone(Icons.AutoMirrored.Filled.Notes, Neutral)
    }

    // ---- services (8080 model, 8765 tool server, Termux, recognizer) ----------------------------------------------
    /** [optional]: an off optional service (8765) is a neutral grey dot, not an error */
    fun svc(s: SvcState?, optional: Boolean = false): Tone = when (s) {
        SvcState.UP -> Tone(Icons.Filled.CheckCircle, Sage)
        SvcState.TOKEN -> Tone(Icons.Filled.Lock, SteelBlue)
        SvcState.BUSY -> Tone(Icons.Filled.Sync, Amber)
        SvcState.OTHER -> Tone(Icons.Filled.Warning, Amber)
        SvcState.DOWN -> if (optional) Tone(Icons.Filled.RadioButtonUnchecked, Neutral) else Tone(Icons.Filled.ErrorOutline, Rose)
        else -> Tone(Icons.Filled.QuestionMark, Neutral)
    }

    fun ok(v: Boolean?): Tone = when (v) {
        true -> Tone(Icons.Filled.CheckCircle, Sage)
        false -> Tone(Icons.Filled.ErrorOutline, Rose)
        null -> Tone(Icons.Filled.QuestionMark, Neutral)
    }
}
