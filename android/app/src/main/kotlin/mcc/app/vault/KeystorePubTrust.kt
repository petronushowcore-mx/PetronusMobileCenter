package mcc.app.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import mcc.core.ideas.HmacPubSealTrust
import mcc.core.ideas.PubSealTrust
import java.io.File
import java.security.KeyStore
import java.security.PublicKey
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** Authenticate the vault public key with a non-exportable Keystore HMAC-SHA256 key. */
class KeystorePubTrust(private val file: File, private val alias: String = ALIAS) : PubSealTrust {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(STORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, STORE)
        g.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
        return g.generateKey()
    }
    private val impl = HmacPubSealTrust(
        { Mac.getInstance("HmacSHA256").apply { init(key()) }.doFinal(it) },
        { file.takeIf { it.isFile }?.readBytes() },
        { b -> if (b == null) file.delete() else { val t = File(file.parentFile, file.name + ".part"); t.writeBytes(b); if (!t.renameTo(file)) { t.delete(); throw java.io.IOException("vault marker not saved") } } })
    @Volatile private var ok: Pair<ByteArray, Boolean>? = null   // Cache the verdict by encoded public key.
    override fun remember(pub: PublicKey) { impl.remember(pub); ok = null }
    override fun accepts(pub: PublicKey): Boolean {
        val e = pub.encoded
        ok?.let { if (it.first.contentEquals(e) && it.second) return true }
        return impl.accepts(pub).also { if (it) ok = e to true }
    }
    override fun clear() { ok = null; impl.clear() }

    companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "mcc_vault_pub_mac_v1"
        const val FILE = "vault-pub-mac.v1"
        fun deleteKey(alias: String = ALIAS) {
            KeyStore.getInstance(STORE).apply { load(null) }.let { if (it.containsAlias(alias)) it.deleteEntry(alias) }
        }
    }
}
