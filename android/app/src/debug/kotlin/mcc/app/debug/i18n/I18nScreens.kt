package mcc.app.debug.i18n

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import mcc.app.R
import java.util.Locale

// Debug screens use synthetic data and string resources.

@Composable
fun I18nLocale(lang: UiLang, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val cfg = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag(lang.code)) }
    val ctx = remember(lang) { base.createConfigurationContext(cfg) }
    CompositionLocalProvider(LocalContext provides ctx, LocalConfiguration provides cfg) { content() }
}

@Composable
fun I18nMockScreen(mock: I18nSynthetic.Mock, lang: UiLang, section: I18nSection, glyphs: List<String> = emptyList()) {
    var tick by remember { mutableIntStateOf(0) }
    val bump: () -> Unit = { tick++ }
    I18nLocale(lang) {
        // Provide both theme background and foreground to maintain contrast.
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.i18n_mock_banner))
            key(tick) {
                when (section) {
                    I18nSection.CHAT -> ChatPane(mock, lang, bump)
                    I18nSection.JOURNAL -> JournalPane(mock, bump)
                    I18nSection.SETTINGS -> SettingsPane(mock, lang)
                    I18nSection.GLYPHS -> GlyphPane(glyphs)
                    I18nSection.HOME -> { HomePane(mock); mock.desk.all.filter { it.answerable }.forEach { QuestionWindow(mock, it, lang, bump) } }
                }
            }
        }
        }
    }
}

@Composable private fun key(k: Int, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

@Composable
fun HomePane(mock: I18nSynthetic.Mock) {
    Text(stringResource(R.string.i18n_home_title))
    Text(stringResource(R.string.i18n_home_postponed, mock.desk.postponedCount()))
    val blocked = mock.desk.blocked(I18nSynthetic.TASKS)
    if (blocked.isNotEmpty()) Text(stringResource(R.string.i18n_blocked_note, blocked.sorted().joinToString(", ")))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuestionWindow(mock: I18nSynthetic.Mock, q: Question, lang: UiLang, changed: () -> Unit) {
    val now = I18nSynthetic.NOW
    var postponeOpen by remember(q.qid) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().semantics { contentDescription = "question-window" }) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.i18n_question_title))
            Text(stringResource(R.string.i18n_original_label)); Text(q.task.title)
            q.rephrased?.let { r ->
                Text(stringResource(R.string.i18n_rephrased_mark))
                Text(stringResource(R.string.i18n_explanation_label, r.modelSource)); Text(r.text)
            }
            Text(when (q.state) {
                QState.POSTPONED -> stringResource(R.string.i18n_status_postponed, q.until?.let { localTimeText(it, lang) } ?: "")
                QState.WAIT_REPHRASE -> stringResource(R.string.i18n_status_wait_rephrase)
                else -> stringResource(R.string.i18n_status_open)
            })
            if (q.reminders > 0) Text(stringResource(R.string.i18n_reminders, q.reminders))
            // Exactly four choices. Yes, No, Postpone and Rephrase.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { mock.desk.yes(q.qid, q.task.sha, now); changed() }) { Text(stringResource(R.string.i18n_btn_yes)) }
                Button(onClick = { mock.desk.no(q.qid, q.task.sha, now); changed() }) { Text(stringResource(R.string.i18n_btn_no)) }
                OutlinedButton(onClick = { postponeOpen = !postponeOpen }) { Text(stringResource(R.string.i18n_btn_postpone)) }
                OutlinedButton(onClick = { mock.desk.rephrase(q.qid, q.task.sha, now); changed() }) { Text(stringResource(R.string.i18n_btn_rephrase)) }
            }
            if (postponeOpen) PostponePanel { opt -> mock.desk.postpone(q.qid, q.task.sha, opt, now); postponeOpen = false; changed() }
            // Start voice input only on a user tap.
            if (mock.voice.available(lang.code)) TextButton(onClick = { mock.voice.onMicPressed(q.qid, lang.code, now); changed() }) { Text(stringResource(R.string.i18n_mic_yes_no)) }
            else Text(stringResource(R.string.i18n_voice_buttons_only))
            Text(stringResource(R.string.i18n_voice_hold))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PostponePanel(onPick: (PostponeOption) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { onPick(PostponeOption.Hour) }) { Text(stringResource(R.string.i18n_postpone_hour)) }
        TextButton(onClick = { onPick(PostponeOption.Evening) }) { Text(stringResource(R.string.i18n_postpone_evening)) }
        TextButton(onClick = { onPick(PostponeOption.Tomorrow) }) { Text(stringResource(R.string.i18n_postpone_tomorrow)) }
        TextButton(onClick = { onPick(PostponeOption.Custom(I18nSynthetic.NOW.plusSeconds(3 * 86400))) }) { Text(stringResource(R.string.i18n_postpone_custom)) }
        TextButton(onClick = { onPick(PostponeOption.Default) }) { Text(stringResource(R.string.i18n_postpone_default)) }
    }
}

@Composable
fun ChatPane(mock: I18nSynthetic.Mock, lang: UiLang, changed: () -> Unit) {
    Text(stringResource(R.string.i18n_chat_title)); Text(stringResource(R.string.i18n_translate_note))
    for (m in mock.chat.msgs) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(8.dp)) {
                Text(m.author); Text(m.text)
                if (m.isTranslation) Text(stringResource(R.string.i18n_translated_mark))
                val r = mock.chat.shown[m.id]
                if (r is TranslateResult.Ok && mock.chat.showsTranslation(m.id)) Text(r.text)
                if (r is TranslateResult.NeedPack) { Text(stringResource(R.string.i18n_need_pack, r.lang)); Text(stringResource(R.string.i18n_wifi_required)) }
                Row {
                    TextButton(onClick = { mock.chat.translateMessage(m.id); changed() }) { Text(stringResource(R.string.i18n_translate)) }
                    if (r is TranslateResult.Ok) TextButton(onClick = { mock.chat.toggle(m.id); changed() }) {
                        Text(stringResource(if (mock.chat.showsTranslation(m.id)) R.string.i18n_show_original else R.string.i18n_show_translation))
                    }
                }
            }
        }
    }
    Text(stringResource(R.string.i18n_input_hint)); Text(mock.chat.draft)
    Row {
        if (mock.dictation.available(lang.code)) TextButton(onClick = { mock.dictation.onMicPressed(lang.code); changed() }) { Text(stringResource(R.string.i18n_dictate)) }
        else Text(stringResource(R.string.i18n_dictate_hold))
        TextButton(onClick = { mock.chat.sendOriginal(lang.code); changed() }) { Text(stringResource(R.string.i18n_send)) }
    }
}

@Composable
fun JournalPane(mock: I18nSynthetic.Mock, changed: () -> Unit) {
    var help by remember { mutableStateOf(false) }
    Row {
        Text(stringResource(R.string.i18n_journal_title))
        // Show help inline without opening a browser.
        TextButton(onClick = { help = !help }, modifier = Modifier.semantics { contentDescription = "journal-help" }) { Text(stringResource(R.string.i18n_help_title)) }
    }
    if (help) {
        Text(stringResource(R.string.i18n_help_journal))
        Text(stringResource(R.string.i18n_help_retention))
    }
    for (e in mock.journal.visible(I18nSynthetic.NOW)) {
        Text(stringResource(if (e.kind == JournalKind.STALE) R.string.i18n_journal_stale else R.string.i18n_journal_expired)); Text(e.taskId)
        val cur = I18nSynthetic.TASKS.firstOrNull { it.id == e.taskId }
        if (cur != null) TextButton(onClick = { mock.desk.raise(e, cur, I18nSynthetic.NOW); changed() }) { Text(stringResource(R.string.i18n_raise_to_card)) }
    }
}

@Composable
fun SettingsPane(mock: I18nSynthetic.Mock, lang: UiLang) {
    Text(stringResource(R.string.i18n_settings_title)); Text(stringResource(R.string.i18n_settings_ui_lang)); Text(stringResource(R.string.i18n_settings_lang_default))
    Text(langName(lang)); Text(stringResource(R.string.i18n_settings_translate_pair))
    val d = mock.journal.retentionDays
    Text(stringResource(R.string.i18n_journal_retention, if (d == null) stringResource(R.string.i18n_retention_forever) else stringResource(R.string.i18n_retention_days, d)))
    Text(stringResource(R.string.i18n_retention_min))
}

@Composable
fun langName(l: UiLang): String = stringResource(when (l) {
    UiLang.EN -> R.string.i18n_lang_name_en
})

/** Render glyph diagnostics from GlyphDiag. */
@Composable
fun GlyphPane(lines: List<String>) { for (l in lines) Text(l) }
