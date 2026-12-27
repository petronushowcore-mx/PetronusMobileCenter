package mcc.app.vault

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import mcc.core.ideas.LineCipher
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypt journal records with AES-256-GCM using Android Keystore and a 128-bit tag. */
class KeystoreLineCipher(private val alias: String = ALIAS) : LineCipher, mcc.core.ideas.BlobCipher {
    // Reload the key in all instances after Keystore deletion.
    @Volatile private var cached: Pair<Int, SecretKey>? = null
    private val key: SecretKey get() {
        val g = generation.get()
        cached?.let { if (it.first == g) return it.second }
        synchronized(this) { cached?.let { if (it.first == g) return it.second }; return (load() ?: create()).also { cached = g to it } }
    }

    private fun load(): SecretKey? = KeyStore.getInstance(STORE).apply { load(null) }.getKey(alias, null) as? SecretKey

    private fun spec(strongBox: Boolean) = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256).setRandomizedEncryptionRequired(true)
        .apply { if (strongBox && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true) }.build()

    private fun create(): SecretKey {
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        return runCatching { g.init(spec(true)); g.generateKey() }.getOrElse { g.init(spec(false)); g.generateKey() }
    }

    override fun seal(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return LineCipher.PREFIX + Base64.encodeToString(out, Base64.NO_WRAP)
    }

    override fun open(sealed: String): String? = runCatching {
        val b = Base64.decode(sealed.removePrefix(LineCipher.PREFIX), Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
    }.getOrNull()

    /** Opus recording format combines a 12-byte IV with ciphertext and tag under the same key. */
    override fun sealBytes(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
        return c.iv + c.doFinal(plain)
    }

    override fun openBytes(sealed: ByteArray): ByteArray? = runCatching {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12)) }
        c.doFinal(sealed, 12, sealed.size - 12)
    }.getOrNull()

    companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "mcc_ideas_vault_v1"
        const val TRANSFORM = "AES/GCM/NoPadding"
        private val generation = java.util.concurrent.atomic.AtomicInteger()
        /** Delete the vault key from Android Keystore. */
        fun deleteKey(alias: String = ALIAS) {
            generation.incrementAndGet()
            KeyStore.getInstance(STORE).apply { load(null) }.let { if (it.containsAlias(alias)) it.deleteEntry(alias) }
        }
    }
}
