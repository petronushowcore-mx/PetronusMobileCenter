package mcc.app.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import mcc.core.accept.UiSig
import mcc.core.accept.UiSigner
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * The key of the owner's “yes”. An EC P-256 key pair generated INSIDE the Android Keystore (purpose SIGN,
 * SHA-256): the private key is non-exportable and never leaves the Keystore; the app signs each UI record (app_action) with it.
 * Only the public point goes to Termux (accept-ui-pair --pub-stdin), where the bridge and MCC can verify but never sign.
 * No file with a secret exists anywhere (the old noBackupFilesDir/app-accept-ui.key HMAC key is deleted on first use).
 */
class KeystoreUiSigner(private val alias: String = ALIAS) : UiSigner {
    private fun store() = KeyStore.getInstance(STORE).apply { load(null) }

    @Synchronized private fun entry(): Pair<PrivateKey, ECPublicKey> {
        val ks = store()
        val k = ks.getKey(alias, null) as? PrivateKey
        val c = ks.getCertificate(alias)
        if (k != null && c != null) return k to (c.publicKey as ECPublicKey)
        val g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE)
        g.initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build())
        val kp = g.generateKeyPair()
        return kp.private to (kp.public as ECPublicKey)
    }

    override fun publicPoint(): ByteArray = UiSig.point(entry().second)

    override fun signDer(msg: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(entry().first); update(msg); sign() }

    companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "mcc_ui_accept_sign_v2"
    }
}
