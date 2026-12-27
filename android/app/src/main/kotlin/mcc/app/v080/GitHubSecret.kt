package mcc.app.v080

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keep GitHub settings and the encrypted token on the phone. Exclude credentials from log archives. */
class GitHubSecret(ctx: Context) {
    private val sp = ctx.getSharedPreferences("mcc-github-logs", Context.MODE_PRIVATE)
    private val alias = "mcc-github-logs"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return g.generateKey()
    }

    var repo: String
        get() = sp.getString("repo", "") ?: ""
        set(v) { sp.edit().putString("repo", v.trim()).apply() }
    /** Allow uploads to the user’s GitHub only through the explicit switch. */
    var uploadOn: Boolean
        get() = sp.getBoolean("upload_on", false)
        set(v) { sp.edit().putBoolean("upload_on", v).apply() }
    val hasToken: Boolean get() = sp.contains("tok")

    fun saveToken(t: String) {
        if (t.isBlank()) return
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val enc = c.doFinal(t.trim().toByteArray())
        sp.edit().putString("iv", Base64.encodeToString(c.iv, Base64.NO_WRAP)).putString("tok", Base64.encodeToString(enc, Base64.NO_WRAP)).apply()
    }
    fun forget() { sp.edit().remove("iv").remove("tok").apply() }

    /** Use only for transmission. Never expose through UI or logs. */
    internal fun token(): String? = runCatching {
        val iv = Base64.decode(sp.getString("iv", null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        String(c.doFinal(Base64.decode(sp.getString("tok", null) ?: return null, Base64.NO_WRAP)))
    }.getOrNull()
}
