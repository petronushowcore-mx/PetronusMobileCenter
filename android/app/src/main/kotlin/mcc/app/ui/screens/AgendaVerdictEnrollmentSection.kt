package mcc.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.vault.AgendaCloseEnrollment
import mcc.app.vault.AgendaVerdictEnrollment
import mcc.app.vault.SignedVerdictEnrollment
import mcc.core.agenda.SignedPlannedClose
import mcc.core.agenda.SignedStepVerdict

@Composable
internal fun AgendaVerdictEnrollmentSection(
    enrollment: AgendaVerdictEnrollment,
    onConfirmed: (SignedVerdictEnrollment) -> Unit = {},
) = AgendaKeyEnrollmentSection(
    enrollment, "Sign Agenda verdicts", enrollment::confirmed, enrollment::publicDetails,
    enrollment::confirm, { it.audience + "\n" + it.keyId }, { it.sec1Hex to it.keyId },
    { audience, key -> SignedStepVerdict.validAudience(audience) && SignedStepVerdict.validKeyId(key) },
    answerChallenge = enrollment::answerKeyChallenge, onConfirmed = onConfirmed,
)

@Composable
internal fun AgendaCloseEnrollmentSection(enrollment: AgendaCloseEnrollment, onConfirmed: () -> Unit) =
    AgendaKeyEnrollmentSection(
        enrollment, "Sign completion after acceptance", enrollment::confirmed, enrollment::publicDetails,
        enrollment::confirm, { it.audience + "\n" + it.keyId }, { it.sec1Hex to it.keyId },
        { audience, key -> SignedPlannedClose.validAudience(audience) && SignedPlannedClose.validKeyId(key) },
        onConfirmed = { onConfirmed() },
    )

@Composable
private fun <T, K> AgendaKeyEnrollmentSection(
    enrollment: Any, title: String, confirmed: () -> T?, publicDetails: () -> K,
    confirmPair: (String, String) -> T, pairText: (T) -> String, keyText: (K) -> Pair<String, String>,
    validPair: (String, String) -> Boolean, answerChallenge: ((String) -> String)? = null,
    onConfirmed: (T) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var current by remember(enrollment) { mutableStateOf<T?>(null) }
    var publicKey by remember(enrollment) { mutableStateOf<K?>(null) }
    var audience by remember(enrollment) { mutableStateOf("") }
    var fingerprint by remember(enrollment) { mutableStateOf("") }
    var error by remember(enrollment) { mutableStateOf<String?>(null) }
    var busy by remember(enrollment) { mutableStateOf(false) }
    var challenge by remember(enrollment) { mutableStateOf("") }
    var keyProof by remember(enrollment) { mutableStateOf<String?>(null) }

    LaunchedEffect(enrollment) {
        current = withContext(Dispatchers.IO) { confirmed() }
    }

    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (invalid: IllegalArgumentException) {
                error = invalid.message ?: "Check the pairing details"
            } catch (_: Exception) {
                error = "Unable to verify or save this pairing"
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        current?.let { pair ->
            Text(mcc.app.programs.Language.text("Verified pairing on this phone"), style = MaterialTheme.typography.bodySmall)
            SelectionContainer {
                Text(
                    pairText(pair),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
        OutlinedButton(
            enabled = !busy,
            onClick = {
                perform {
                    val (key, pair) = withContext(Dispatchers.IO) {
                        publicDetails() to confirmed()
                    }
                    publicKey = key
                    current = pair
                }
            },
        ) { Text(mcc.app.programs.Language.text("Show public key")) }
        publicKey?.let { details ->
            val (point, fingerprintText) = keyText(details)
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(mcc.app.programs.Language.text("Public key (SEC1)"), style = MaterialTheme.typography.bodySmall)
                    Text(point, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    Text(mcc.app.programs.Language.text("SHA-256 fingerprint"), style = MaterialTheme.typography.bodySmall)
                    Text(fingerprintText, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
        Text(mcc.app.programs.Language.text("Enter the computer UUID and the complete fingerprint verified on the computer."),
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            audience, { audience = it }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(mcc.app.programs.Language.text("Computer UUID")) },
        )
        OutlinedTextField(
            fingerprint, { fingerprint = it }, Modifier.fillMaxWidth(),
            enabled = !busy, singleLine = true, label = { Text(mcc.app.programs.Language.text("Verified SHA-256 fingerprint")) },
        )
        OutlinedButton(
            enabled = !busy && validPair(audience, fingerprint),
            onClick = {
                val enteredAudience = audience
                val enteredFingerprint = fingerprint
                perform {
                    val pair = withContext(Dispatchers.IO) { confirmPair(enteredAudience, enteredFingerprint) }
                    current = pair
                    audience = ""
                    fingerprint = ""
                    challenge = ""
                    keyProof = null
                    onConfirmed(pair)
                }
            },
        ) { Text(mcc.app.programs.Language.text("Save pairing")) }
        if (current != null && answerChallenge != null) {
            OutlinedTextField(
                challenge,
                { if (it.length <= 1024) { challenge = it; keyProof = null } },
                Modifier.fillMaxWidth(),
                enabled = !busy,
                label = { Text(mcc.app.programs.Language.text("One-time key challenge")) },
            )
            OutlinedButton(
                enabled = !busy && challenge.isNotBlank(),
                onClick = {
                    val input = challenge
                    perform {
                        keyProof = null
                        keyProof = withContext(Dispatchers.IO) { answerChallenge(input) }
                    }
                },
            ) { Text(mcc.app.programs.Language.text("Sign key challenge")) }
            keyProof?.let { proof ->
                Text(mcc.app.programs.Language.text("Copy the response to verify it on the computer."), style = MaterialTheme.typography.bodySmall)
                SelectionContainer {
                    Text(proof, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}
