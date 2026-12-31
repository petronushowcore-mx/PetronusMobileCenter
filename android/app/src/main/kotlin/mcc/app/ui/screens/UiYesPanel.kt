package mcc.app.ui.screens

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import mcc.app.LocalApp
import mcc.core.accept.MicPress
import mcc.core.accept.UiYes
import mcc.core.mcc.CaptureItem

@Composable
private fun YesLine(text: String, muted: Boolean = true) = Text(mcc.core.mcc.RuText.clean(text), style = MaterialTheme.typography.bodySmall,
    color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)

private val SHA64 = Regex("[0-9a-f]{64}")

/**
 * the speech recogniser the “yes” panel may trust - an activity of a system app (FLAG_SYSTEM) that handles
 * ACTION_RECOGNIZE_SPEECH, the default one first. Any installed app can declare that action and answer “yes” with
 * confidence 1.0, so the panel pins its intent to this component. null = the phone has no system recogniser.
 */
fun systemRecognizer(pm: android.content.pm.PackageManager): android.content.ComponentName? {
    val probe = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    fun system(r: android.content.pm.ResolveInfo?) = r?.activityInfo?.applicationInfo?.let { it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 } == true
    val all = runCatching { pm.queryIntentActivities(probe, 0) }.getOrDefault(emptyList()).filter { system(it) }
    val def = runCatching { pm.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull()
        ?.takeIf { d -> system(d) && all.any { it.activityInfo.packageName == d.activityInfo.packageName && it.activityInfo.name == d.activityInfo.name } }
    return (def ?: all.firstOrNull())?.activityInfo?.let { android.content.ComponentName(it.packageName, it.name) }
}

/**
 * what a recogniser's answer may do. Only the pinned system recogniser ([pinned]) answers by its own confidence,
 * as before. Any other recogniser never approves by itself: an exact closed-list word goes to the confirm card (the
 * owner's tap), anything else is asked again (confidence 0) - whatever confidence that app claims.
 * -> the confirm card to show (or null) and the confidence to pass to the chat path
 */
fun voiceAnswer(said: String, conf: Float?, pinned: Boolean): Pair<mcc.core.accept.UiConsent.Kind?, Float> =
    if (pinned) mcc.core.accept.UiConsent.confirmCard(said, conf) to (conf ?: 0f)
    else mcc.core.accept.UiConsent.confirmCard(said, null) to 0f

/** Require a proposal revision and digest for approval. */
fun uiYesProposals(items: List<CaptureItem>): List<UiYes.Proposal> = items.mapNotNull { i ->
    val t = i.taskId; val r = i.proposalRevisionId; val s = i.proposalSha
    if (t == null || r == null || s == null || !SHA64.matches(s) || i.taskStatus != null) null
    else UiYes.Proposal(t, r, s, mcc.core.mcc.RuText.clean(i.summary ?: i.text).take(80))
}

/** Bind approval to the card action or verified MCC chat input. Wait for the bridge result. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UiYesPanel(taskId: String?, applied: Boolean) {
    val app = LocalApp.current
    val svc = app.uiYes
    val items by app.repo.items.collectAsState()
    val current = uiYesProposals(items.value?.items.orEmpty())
    val p = current.firstOrNull { it.taskId == taskId }
    val asked by svc.asked.collectAsState()
    val local by svc.local.collectAsState()
    val msg by svc.message.collectAsState()
    val cands by svc.candidates.collectAsState()
    val busy by svc.busy.collectAsState()          // Block further actions until the pending answer is delivered.
    val pairing by svc.pairing.collectAsState()
    var confirm by androidx.compose.runtime.saveable.rememberSaveable(taskId) { mutableStateOf<String?>(null) }   // Preserve the pending confirmation for this task.
    val scope = rememberCoroutineScope()
    var text by androidx.compose.runtime.saveable.rememberSaveable(taskId) { mutableStateOf("") }
    val mic = remember { MicPress() }
    var listening by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // true only while the launched intent was pinned to the system recogniser (a recreated screen forgets it: the safe side)
    var pinned by remember { mutableStateOf(false) }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        mic.done(); listening = false
        val said = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        val conf = r.data?.getFloatArrayExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES)?.firstOrNull()?.takeIf { it >= 0f }
        if (r.resultCode == Activity.RESULT_OK && !said.isNullOrBlank()) {
            // When recognition confidence is unavailable, request confirmation of an exact match.
            // a recogniser that is not the pinned system one never approves by itself (voiceAnswer)
            val (k, c) = voiceAnswer(said, conf, pinned)
            if (k != null) confirm = k.name
            else scope.launch { svc.chat(said, UiYes.Input.VOICE, c, current, explicitId = null) }
        }
    }
    if (taskId == null) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (p == null && local[taskId] == null) {
            YesLine("To say yes in the app, update the bridge in Stack. The proposal lacks a revision from bridge 0.7.8.")
            return@Column
        }
        YesLine("“yes” · " + svc.status(taskId, applied).ru, muted = false)
        val open = asked.any { it.taskId == taskId }
        if (p != null && !applied && !open) OutlinedButton(onClick = { svc.ask(p) }, Modifier.testTag("uiyes_ask_$taskId")) { Text(mcc.app.programs.Language.text("Accept?")) }
        if (p != null && open) {
            Text("Accept ${p.title}?", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { scope.launch { svc.button(p, current) } }, Modifier.testTag("uiyes_yes_$taskId"), enabled = !busy) { Text(mcc.app.programs.Language.text("Yes")) }
                OutlinedButton(onClick = { scope.launch { svc.button(p, current, yes = false) } }, Modifier.testTag("uiyes_no_$taskId"), enabled = !busy) { Text(mcc.app.programs.Language.text("No")) }
                TextButton(onClick = { svc.close(taskId) }) { Text(mcc.app.programs.Language.text("Close question")) }
            }
            // Keyboard and voice replies must both match a complete short consent phrase.
            confirm?.let { k ->
                val yes = k == mcc.core.accept.UiConsent.Kind.YES.name
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { confirm = null; scope.launch { svc.button(p, current, yes = yes) } }, Modifier.testTag("uiyes_confirm_$taskId"),
                        enabled = !busy) { Text(if (yes) "Confirm “yes”?" else "Confirm “no”?") }
                    TextButton(onClick = { confirm = null }) { Text(mcc.app.programs.Language.text("Wrong one")) }
                }
            }
            OutlinedTextField(text, { text = it.take(200) }, Modifier.fillMaxWidth().testTag("uiyes_chat_$taskId"), singleLine = true, enabled = !busy,
                label = { FieldLabel("Reply in MCC chat with yes or no") })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { val t = text; text = ""; scope.launch { svc.chat(t, UiYes.Input.KEYBOARD, null, current, explicitId = null) } },
                    enabled = text.isNotBlank() && !busy) { Text(mcc.app.programs.Language.text("Reply")) }
                // Listen for a single phrase only after a tap.
                TextButton(onClick = {
                    if (mic.press()) {
                        listening = true
                        runCatching {
                            val sys = systemRecognizer(ctx.packageManager)
                            pinned = sys != null
                            listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                sys?.let { component = it }
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US"); putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "Accept ${p.title}? Say “yes” or “no”")
                            })
                        }.onFailure { mic.done(); listening = false }
                    }
                }, enabled = !listening && !busy) { Text(if (listening) "Listening…" else "Speak") }
            }
        }
        val l = local[taskId]
        if (l != null && mcc.core.accept.UiYesStatus.canRevoke(svc.status(taskId, applied)) && l.record.action == UiYes.Action.APPROVE)
            TextButton(onClick = { scope.launch { svc.revoke(taskId, applied) } }, Modifier.testTag("uiyes_revoke_$taskId"), enabled = !busy) { Text(mcc.app.programs.Language.text("Withdraw “yes”")) }
        // Check the app key’s short code in Termux and confirm manually there.
        pairing?.takeIf { it.state == "pending" }?.let { YesLine("“Yes” pairing code · ${it.code}. Check and confirm in Termux", muted = false) }
        msg?.let { YesLine(it, muted = false) }
        if (cands.isNotEmpty()) YesLine("Which proposal? " + cands.joinToString(" · ") { "“${it.title}”" } + " · reply on its card", muted = false)
    }
}
