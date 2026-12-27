package mcc.app.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import mcc.core.time.MccTime
import java.time.Instant
import java.time.ZoneId

/** the zone every time on screen is shown in (Settings “Time zone”; storage stays UTC) */
val LocalZone = compositionLocalOf<ZoneId> { ZoneId.of(MccTime.DEFAULT_ZONE) }

/** tests pin "now" (no ticking, stable previews); the app leaves it null */
object UiClock {
    @Volatile var fixed: Instant? = null
    fun now(): Instant = fixed ?: Instant.now()
}

/** Robolectric drives the frame clock forward on its own: a ticking loop there would never let the UI idle */
private val UNDER_TEST = android.os.Build.FINGERPRINT == "robolectric"

/** "now" that moves every 30 s ONLY while the calling screen is on screen (no service, no timer outside the UI) */
@Composable
fun rememberNow(): Instant {
    var now by remember { mutableStateOf(UiClock.now()) }
    if (UiClock.fixed == null && !UNDER_TEST) LaunchedEffect(Unit) { while (true) { delay(30_000); now = UiClock.now() } }
    return now
}

/** "26.10 10:03" in the chosen zone, or 'time unknown' */
@Composable
fun timeText(at: String?): String = MccTime.display(at, LocalZone.current, UiClock.now())

@Composable
fun createdText(at: String?): String = "created " + timeText(at)
