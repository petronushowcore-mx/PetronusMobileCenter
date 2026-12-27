package mcc.app.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import mcc.app.data.Settings
import mcc.core.ui.ThemeFiles
import mcc.core.ui.ThemeMode
import mcc.core.ui.ThemeShelf
import mcc.core.ui.ThemeSpec

/**
 * what the app looks like now. One state for the whole process, because MccTheme stands
 * outside LocalApp: the themes to choose from, the chosen one, the mode, the two switches of the background and
 * what the system says about dark. Every change lands in [Tokens.palette] at once, and the screens repaint.
 * Nothing is stored here: [LookStore] keeps the choice between launches.
 */
object Look {
    /** every theme the user can choose: the built-in ones first, then his own by name */
    var themes: List<ThemeSpec> by mutableStateOf(ThemeFiles.builtin)
        private set
    var themeId: String by mutableStateOf(ThemeFiles.DEFAULT_ID)
        private set
    var mode: ThemeMode by mutableStateOf(ThemeMode.SYSTEM)
        private set
    /** “Live background”; off = the theme without its background */
    var live: Boolean by mutableStateOf(true)
        private set
    /** “Reduce motion”: the background stands on one frame */
    var calm: Boolean by mutableStateOf(false)
        private set
    /** what the system says; dark (the look the app always had) until MccTheme has asked it */
    private var systemDark by mutableStateOf(true)

    val theme: ThemeSpec get() = themes.firstOrNull { it.id == themeId } ?: ThemeFiles.default

    /** the new look; what is not named stays as it is. A chosen theme that is not in the list (deleted, or never
     *  loaded) gives way to the default one. */
    fun show(themes: List<ThemeSpec> = this.themes, themeId: String = this.themeId, mode: ThemeMode = this.mode,
             live: Boolean = this.live, calm: Boolean = this.calm) {
        this.themes = themes
        this.themeId = if (themes.any { it.id == themeId }) themeId else ThemeFiles.DEFAULT_ID
        this.mode = mode
        this.live = live
        this.calm = calm
        apply()
    }

    /** MccTheme says whether the system is dark, while it composes; nothing is written while the system says the same */
    fun system(dark: Boolean) {
        if (Snapshot.withoutReadObservation { systemDark } == dark) return
        systemDark = dark
        apply()
    }

    private fun apply() { Tokens.palette = Palette.of(theme, mode.dark(systemDark), live) }
}

/** keeps the look between launches: the choice lives in [Settings], the user's own themes are files of the app ([ThemeShelf]) */
class LookStore(private val settings: Settings, private val shelf: ThemeShelf) {
    private fun themes(): List<ThemeSpec> = ThemeFiles.builtin + shelf.list()

    /** at the start of the app: the look chosen last time */
    fun load() = Look.show(themes(), settings.themeId, settings.themeMode, settings.liveBackground, settings.lessMotion)

    fun pick(id: String) {
        if (Look.themes.none { it.id == id }) return
        settings.themeId = id
        Look.show(themeId = id)
    }

    fun mode(mode: ThemeMode) { settings.themeMode = mode; Look.show(mode = mode) }
    fun live(on: Boolean) { settings.liveBackground = on; Look.show(live = on) }
    fun calm(on: Boolean) { settings.lessMotion = on; Look.show(calm = on) }

    /** true for a theme the user opened himself: only such a theme can be deleted */
    fun own(id: String): Boolean = id !in ThemeFiles.BUILTIN_IDS

    /** the bytes of the file picked with “Custom theme”: checked and kept, and the theme joins the list (it is not chosen by this) */
    fun add(bytes: ByteArray): ThemeShelf.Added = shelf.add(bytes).also { if (it is ThemeShelf.Added.Ok) Look.show(themes = themes()) }

    /** the user's own theme leaves the list; when it was the chosen one, the default theme takes its place */
    fun remove(id: String) {
        if (!shelf.remove(id)) return
        if (settings.themeId == id) settings.themeId = ThemeFiles.DEFAULT_ID
        Look.show(themes = themes(), themeId = settings.themeId)
    }
}
