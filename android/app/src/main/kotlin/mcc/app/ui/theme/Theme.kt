package mcc.app.ui.theme

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import mcc.app.R
import mcc.app.ui.theme.Tokens as T
import mcc.core.ui.ThemeFiles

/** Resolve graphite and silver accents from the active theme when each token is read. */
val Ink: Color get() = T.Graphite
val Silver: Color get() = T.SteelBright
val SilverDim: Color get() = T.SteelDim
val SilverDark: Color get() = T.palette.steelDark
/** the bright end of the rings: white on a dark page; on a light page white would vanish, so the dim steel */
val SilverShine: Color get() = if (T.palette.dark) Color.White else T.SteelDim

/** Map Material color roles to the palette using the appropriate light or dark baseline. */
internal fun scheme(p: Palette): ColorScheme = (if (p.dark) darkColorScheme() else lightColorScheme()).copy(
    primary = p.steel, onPrimary = p.graphite,
    primaryContainer = p.primaryContainer, onPrimaryContainer = p.steelBright,
    secondary = p.steelBlue, onSecondary = p.graphite,
    secondaryContainer = p.secondaryContainer, onSecondaryContainer = p.onSecondaryContainer,
    tertiary = p.sage, onTertiary = p.graphite,
    tertiaryContainer = p.tertiaryContainer, onTertiaryContainer = p.onTertiaryContainer,
    background = p.graphite, onBackground = p.textMain,
    surface = p.graphite, onSurface = p.textMain,
    surfaceVariant = p.graphiteHigh, onSurfaceVariant = p.textDim,
    surfaceTint = p.steel,
    surfaceContainerLowest = p.lowest, surfaceContainerLow = p.graphiteLow,
    surfaceContainer = p.graphiteCard, surfaceContainerHigh = p.graphiteHigh, surfaceContainerHighest = p.graphiteHighest,
    error = p.rose, onError = p.onError,
    outline = p.borderStrong, outlineVariant = p.border,
)

/** chips are pills (small), cards 18dp (medium/large), dialogs 24dp */
private val MccShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(50),
    medium = RoundedCornerShape(T.CardRadius),
    large = RoundedCornerShape(T.CardRadius + 2.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

val Ok: Color get() = T.Sage
val Bad: Color get() = T.Rose
val Unknown: Color get() = T.Neutral

@Composable
fun MccTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val reduce = remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    // Resolve system appearance before reading the theme colors.
    Look.system(isSystemInDarkTheme())
    val palette = T.palette
    val colors = remember(palette) { scheme(palette) }
    SystemBars(palette)
    CompositionLocalProvider(T.LocalReduceMotion provides reduce) {
        MaterialTheme(colorScheme = colors, shapes = MccShapes, content = content)
    }
}

/**
 * Apply the Graphite color scheme to part of a screen, preserving the app’s shapes and typography.
 * The dark card preview uses this scheme even when the rest of the app uses a light theme.
 */
@Composable
fun GraphiteDark(content: @Composable () -> Unit) {
    val dark = remember { scheme(Palette.of(ThemeFiles.builtin.first { it.id == "graphite" }, dark = true, live = false)) }
    MaterialTheme(colorScheme = dark, content = content)
}

/**
 * the system bars and the window behind the screens follow the mode. A dark palette keeps the near-black
 * bars the app always had (the theme of the window sets them); a light one gets the page's colours and dark icons
 * in the bars, or the clock and the battery would be white on a light page. Android 15 and later draw the app under
 * transparent bars, so only the colour of the icons is set there.
 */
@Suppress("DEPRECATION")   // the colours of the system bars: the only way before Android 15, ignored from it on
@Composable
private fun SystemBars(p: Palette) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        // a window that cannot be reached or tinted (a preview, a test host) is not a reason to fail the screen
        runCatching {
            val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()?.window
                ?: return@runCatching
            val night = view.context.getColor(R.color.mcc_dark)
            window.setBackgroundDrawable(ColorDrawable(if (p.dark) night else p.graphite.toArgb()))
            if (Build.VERSION.SDK_INT < 35) {
                window.statusBarColor = if (p.dark) night else p.graphite.toArgb()
                window.navigationBarColor = if (p.dark) night else p.graphiteLow.toArgb()
            }
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !p.dark
                isAppearanceLightNavigationBars = !p.dark
            }
        }
    }
}
