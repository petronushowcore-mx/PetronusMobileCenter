package mcc.app.vault

import android.content.Context
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.ECPublicKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mcc.core.accept.UiSig
import mcc.core.accept.UiSigner
import mcc.core.agenda.OurAgendaTransport
import mcc.core.agenda.SignedReviewKeyPossession
import mcc.core.agenda.SignedStepVerdict

data class SignedVerdictEnrollment(val audience: String, val keyId: String)

/** Local configuration for the app's verdict key. The computer authorizes the pair independently. */
class AgendaVerdictEnrollment(
    context: Context,
    private val existingSigner: () -> UiSigner? = { existingAgendaSigner(VERDICT_ALIAS) },
    private val provisionSigner: () -> UiSigner = { KeystoreUiSigner(VERDICT_ALIAS) },
) {
    data class PublicDetails(val sec1Hex: String, val keyId: String)

    private val file = AtomicFile(File(context.noBackupFilesDir, "agenda-verdict-enrollment-v1.json"))
    private val lock = Any()

    /** Reading Settings or refreshing the board never creates a key. */
    fun confirmed(): SignedVerdictEnrollment? = synchronized(lock) {
        runCatching {
            val pair = readPair() ?: return@synchronized null
            val signer = existingSigner() ?: return@synchronized null
            pair.takeIf { details(signer).keyId == pair.keyId }
        }.getOrNull()
    }

    /** Invoked only after the user asks to show the app's public key. */
    fun publicDetails(): PublicDetails = synchronized(lock) {
        details(existingSigner() ?: provisionSigner())
    }

    fun confirm(audience: String, keyId: String): SignedVerdictEnrollment = synchronized(lock) {
        require(SignedStepVerdict.validAudience(audience)) { "Enter a lowercase computer UUID" }
        require(SignedStepVerdict.validKeyId(keyId)) { "Enter the full 64-character lowercase fingerprint" }
        val signer = requireNotNull(existingSigner()) { "Open the public app key first" }
        require(details(signer).keyId == keyId) { "Verified fingerprint differs from app key" }
        val pair = SignedVerdictEnrollment(audience, keyId)
        val bytes = buildJsonObject {
            put("audience", pair.audience)
            put("key_id", pair.keyId)
        }.toString().encodeToByteArray()
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (error: Throwable) {
            file.failWrite(out)
            throw error
        }
        check(readBytes()?.contentEquals(bytes) == true) { "Could not save pairing" }
        pair
    }

    /** Only the originally confirmed pair may sign this typed request. No lazy key generation. */
    fun sign(request: JsonObject, expectedEnrollment: SignedVerdictEnrollment): JsonObject = synchronized(lock) {
        check(readPair() == expectedEnrollment) { "Signing pair changed" }
        val signer = checkNotNull(existingSigner()) { "Signing key unavailable" }
        check(details(signer).keyId == expectedEnrollment.keyId) { "Signing key changed" }
        SignedStepVerdict.sign(request, expectedEnrollment.audience, signer).also {
            check(it.getValue("proof").jsonObject["key_id"] == JsonPrimitive(expectedEnrollment.keyId)) {
                "Signing key changed"
            }
        }
    }

    /** Answer one typed challenge using the already confirmed local pair and key. */
    fun answerKeyChallenge(challengeJson: String): String = synchronized(lock) {
        require(challengeJson.length in 1..1024) { "Check request size" }
        val challenge = Json.parseToJsonElement(challengeJson) as? JsonObject
            ?: throw IllegalArgumentException("Paste the request JSON from your computer")
        val pair = requireNotNull(readPair()) { "Save the verified pairing first" }
        val signer = requireNotNull(existingSigner()) { "Verification key unavailable" }
        SignedReviewKeyPossession.sign(challenge, pair.audience, pair.keyId, signer).toString()
    }

    private fun readPair(): SignedVerdictEnrollment? {
        val bytes = readBytes() ?: return null
        val record = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        require(record.keys == setOf("audience", "key_id"))
        val audience = record.string("audience")
        val keyId = record.string("key_id")
        require(SignedStepVerdict.validAudience(audience) && SignedStepVerdict.validKeyId(keyId))
        return SignedVerdictEnrollment(audience, keyId)
    }

    private fun readBytes(): ByteArray? {
        val stream = try {
            file.openRead()
        } catch (_: FileNotFoundException) {
            return null
        }
        return stream.use {
            val length = it.channel.size()
            require(length in 1L..256L) { "Invalid pairing record size" }
            val bytes = ByteArray(length.toInt())
            DataInputStream(it).readFully(bytes)
            check(it.read() == -1) { "Pairing record changed while reading" }
            bytes
        }
    }

    private fun details(signer: UiSigner): PublicDetails {
        val point = signer.publicPoint()
        require(point.size == 65 && point[0] == 4.toByte()) { "Invalid app key format" }
        return PublicDetails(UiSig.hex(point), OurAgendaTransport.digest(point))
    }

    private fun JsonObject.string(field: String): String {
        val value = get(field) as? JsonPrimitive
        require(value != null && value.isString)
        return value.content
    }
}

private const val VERDICT_ALIAS = "mcc_agenda_step_verdict_authority_v1"

/** Bind the public point and signing handle to the same already-present Keystore entry. */
internal fun existingAgendaSigner(alias: String): UiSigner? {
    val store = KeyStore.getInstance(KeystoreUiSigner.STORE).apply { load(null) }
    val entry = store.getEntry(alias, null) as? KeyStore.PrivateKeyEntry ?: return null
    val publicKey = entry.certificate.publicKey as? ECPublicKey ?: return null
    return object : UiSigner {
        override fun publicPoint(): ByteArray = UiSig.point(publicKey)

        override fun signDer(msg: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
            initSign(entry.privateKey)
            update(msg)
            sign()
        }
    }
}
