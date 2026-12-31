package mcc.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import mcc.app.data.personalObservationVault
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import mcc.app.MccApp
import mcc.app.data.LocalVoiceThoughtJournal
import mcc.app.data.PlateJournalDetail
import mcc.app.data.PlateJournalRecord
import mcc.app.data.PersonalCalendarRepository
import mcc.app.data.PersonalObservationVault
import mcc.app.vault.IdeaPlayer
import mcc.core.ideas.VaultGate
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal data class VaultProfileEntry(
    val id: String,
    val title: String,
    val source: String,
    val observedAt: Instant,
    val localTime: String,
    val summary: String,
)

internal fun readVaultProfile(app: MccApp): List<VaultProfileEntry> {
    if (!app.vault.isOpen) return emptyList()
    val paired = PersonalCalendarRepository(app)
    val profile = paired.profile() ?: return emptyList()
    val identity = profile.cacheIdentity
    val vault = personalObservationVault(app, paired)
    val entries = readVaultProfileEntries(emptyList(), vault.readJournal(identity)) { id ->
        vault.readback(identity, id)
    }
    return if (paired.profile()?.cacheIdentity == identity && app.vault.isOpen) entries else emptyList()
}

internal fun readVaultProfileEntries(
    approvedIds: List<String>,
    readObservation: (String) -> ByteArray?,
): List<VaultProfileEntry> = readVaultProfileEntries(approvedIds, emptyList(), readObservation)

internal fun readVaultProfileEntries(
    approvedIds: List<String>,
    journal: List<PersonalObservationVault.JournalRef>,
    readObservation: (String) -> ByteArray?,
): List<VaultProfileEntry> {
    val journalSources = journal.associate { it.observationId to it.source }
    return (approvedIds + journalSources.keys).distinct().mapNotNull { id ->
        val bytes = readObservation(id) ?: return@mapNotNull null
        try {
            runCatching { profileEntry(id, JSONObject(bytes.toString(Charsets.UTF_8)), journalSources[id]) }.getOrNull()
        } finally {
            bytes.fill(0)
        }
    }.sortedByDescending { it.observedAt }
}

private fun profileEntry(id: String, row: JSONObject, journalSource: String?): VaultProfileEntry? {
    if (row.optString("schema") != "operator.observation.v1" || row.optString("id") != id) return null
    if (journalSource != null || PlateJournalRecord.supports(row.optString("kind"))) {
        return PlateJournalRecord.parse(row, id, journalSource ?: PlateJournalRecord.SOURCE)?.let { journalProfileEntry(id, it) }
    }
    val format = when (row.optString("kind")) {
        "typing.attempt" -> Triple("Typing practice", "takt..", "pace")
        "nutrition.meal" -> Triple("Food", "Digital Plate", "kcal")
        "nutrition.water" -> Triple("Water", "Digital Plate", "volume")
        else -> return null
    }
    val source = row.getString("source")
    if (format.second == "takt.." && source != "takt:mcc-synthetic-pc") return null
    if (format.second == "Digital Plate" && source != "digital-plate:mcc-synthetic-pc") return null
    val time = row.getJSONObject("time")
    val instant = Instant.parse(time.getString("startUtc"))
    val offset = ZoneOffset.ofTotalSeconds(Math.multiplyExact(time.getInt("startOffsetMinutes"), 60))
    val localTime = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm").withZone(offset).format(instant)
    val value = row.getJSONObject("measures").getJSONObject(format.third).getDouble("value")
    if (!value.isFinite()) return null
    val unit = when (format.third) {
        "pace" -> "wpm"
        "kcal" -> "kcal"
        else -> "ml"
    }
    val number = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-US")).apply { isGroupingUsed = false }
    val summary = number.format(value) + " " + unit
    return VaultProfileEntry(id, format.first, format.second, instant, localTime, summary)
}

private fun journalProfileEntry(id: String, record: PlateJournalRecord): VaultProfileEntry {
    val clock = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm xxx", Locale.ROOT)
    fun decimal(value: java.math.BigDecimal) = value.stripTrailingZeros().toPlainString()
    fun durationText(seconds: java.math.BigDecimal): String {
        val minute = java.math.BigDecimal(60)
        val hour = java.math.BigDecimal(3600)
        val hours = seconds.divideToIntegralValue(hour)
        val minutes = seconds.remainder(hour).divideToIntegralValue(minute)
        val rest = seconds.remainder(minute)
        return listOfNotNull(
            if (hours.signum() > 0) decimal(hours) + " h" else null,
            if (minutes.signum() > 0) decimal(minutes) + " min" else null,
            if (rest.signum() > 0 || seconds.signum() == 0) decimal(rest) + " s" else null,
        ).joinToString(" ")
    }
    val (title, summary) = when (val detail = record.detail) {
        is PlateJournalDetail.Appetite -> "How you feel" to when (detail.signal) {
            "hunger" -> "Hungry again"
            "thirst" -> "Thirsty"
            "craving" -> "Craving a snack"
            else -> "Unsure"
        }
        is PlateJournalDetail.Fast -> "Fasting interval" to
            ("Ended " + clock.format(detail.end) + " · " + durationText(detail.seconds))
        is PlateJournalDetail.Measurement -> "Measurements" to detail.values.entries.joinToString(" · ") { (key, value) ->
            val (name, unit) = when (key) {
                "weight" -> "Weight" to "kg"
                "waist" -> "Waist" to "cm"
                "bodyFat" -> "Body fat" to "%"
                else -> "Height" to "cm"
            }
            name + " " + decimal(value) + " " + unit
        }
    }
    return VaultProfileEntry(id, title, "Digital Plate", record.start.toInstant(), clock.format(record.start), summary)
}

@Composable
internal fun VaultProfileScreen(
    session: VaultGate.Session,
    onBack: () -> Unit,
    onImportPlate: (() -> Unit)? = null,
    pairingControls: @Composable () -> Unit = {},
    loadVoice: (suspend (Long) -> List<LocalVoiceThoughtJournal.Entry>)? = null,
    playVoice: ((String, Long) -> String)? = null,
    load: suspend () -> List<VaultProfileEntry>,
) {
    val epoch = session.accessEpoch.collectAsState().value
    if (!session.isOpen) return
    var result by remember(session, epoch) { mutableStateOf<Result<List<VaultProfileEntry>>?>(null) }
    LaunchedEffect(session, epoch) {
        val loaded = try {
            Result.success(load())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        if (session.isOpen && session.accessEpoch.value == epoch) result = loaded
    }
    var voiceResult by remember(session, epoch) { mutableStateOf<Result<List<LocalVoiceThoughtJournal.Entry>>?>(null) }
    if (loadVoice != null) {
        LaunchedEffect(session, epoch) {
            val loaded = try {
                Result.success(loadVoice(epoch))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            if (session.isOpen && session.accessEpoch.value == epoch) voiceResult = loaded
        }
    }
    val voiceEntries = voiceResult?.getOrNull().orEmpty()
    BackHandler(onBack = onBack)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("vault_profile"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TextButton(onClick = onBack) { Text(mcc.app.programs.Language.text("Back to vault")) }
        Text(mcc.app.programs.Language.text("Profile"), style = MaterialTheme.typography.headlineSmall)
        pairingControls()
        onImportPlate?.let { action ->
            TextButton(onClick = action) { Text(mcc.app.programs.Language.text("Import Digital Plate journal")) }
        }
        if (voiceResult?.isFailure == true) Text(mcc.app.programs.Language.text("Could not read voice thought links"))
        if (voiceEntries.isNotEmpty() && playVoice != null) {
            VaultProfileVoiceLinks(session, epoch, voiceEntries, playVoice)
        }
        val current = result
        val entries = current?.getOrNull().orEmpty()
        when {
            current == null || (loadVoice != null && voiceResult == null && entries.isEmpty()) -> Text(mcc.app.programs.Language.text("Loading…"))
            current.isFailure -> Text(mcc.app.programs.Language.text("Could not read profile"))
            entries.isEmpty() && voiceEntries.isEmpty() && voiceResult?.isFailure != true -> Text(mcc.app.programs.Language.text("No incoming data yet"))
            else -> entries.forEach { row ->
                Surface(
                    Modifier.fillMaxWidth().testTag("vault_profile_observation"),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(row.title, style = MaterialTheme.typography.titleMedium)
                        Text(row.source + " · " + row.localTime, style = MaterialTheme.typography.bodySmall)
                        Text(row.summary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}


@Composable
private fun VaultProfileVoiceLinks(
    session: VaultGate.Session,
    epoch: Long,
    entries: List<LocalVoiceThoughtJournal.Entry>,
    play: (String, Long) -> String,
) {
    var playback by remember(session, epoch) { mutableStateOf<Pair<String, String>?>(null) }
    Text(mcc.app.programs.Language.text("Voice thoughts"), style = MaterialTheme.typography.titleMedium)
    entries.forEach { entry ->
        Surface(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(entry.title?.takeIf { it.isNotBlank() } ?: "Voice thought", style = MaterialTheme.typography.titleMedium)
                Text(timeText(entry.capturedAt.toString()), style = MaterialTheme.typography.bodySmall)
                TextButton(
                    modifier = Modifier.testTag("profile_voice_play"),
                    onClick = {
                        if (session.isOpen && session.accessEpoch.value == epoch) {
                            val message = play(entry.ideaId, epoch)
                            if (session.isOpen && session.accessEpoch.value == epoch) playback = entry.ideaId to message
                        }
                    },
                ) { Text(mcc.app.programs.Language.text("Listen to original")) }
                playback?.takeIf { it.first == entry.ideaId }?.let { (_, message) ->
                    TextButton(onClick = {
                        if (session.isOpen && session.accessEpoch.value == epoch) {
                            IdeaPlayer.stop()
                            playback = entry.ideaId to "Stopped"
                        }
                    }) { Text(mcc.app.programs.Language.text("Stop")) }
                    Text(message, Modifier.testTag("profile_voice_play_result"), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
