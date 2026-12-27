package mcc.core.ideas

import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Generate a key pair on setup. The public key permits capture while locked. Encrypt the private key using
 * AES-256-GCM and a password-derived key without persisting the password. The vg4 record uses
 * vg4:a2id:19:m:t:p:salt:public:iv:encrypted_private with a header bound as AAD. Legacy vg3 uses iterations and
 * can be upgraded with [VaultKeys.upgrade]. Validate the key pair after unlock and bind the public key digest in
 * AAD since vg3. For locked writes require a Keystore trust marker established after unlock. Enrolled vaults
 * refuse capture if the public key is untrusted. Only first setup permits an inner-layer-only write.
 */
object VaultKeys {
    /** Use Argon2id for new vg4 records. Open older PBKDF2 records only for migration. */
    const val PREFIX = "vg4"
    const val PREFIX_V3 = "vg3"
    const val PREFIX_V2 = "vg2"
    /** Reject counts below the historical PBKDF2 minimum. */
    const val ITERATIONS = 210_000
    /** Reject excessive legacy iteration counts to bound resource use. */
    const val MAX_LEGACY_ITERATIONS = 1_000_000
    const val RSA_BITS = 3072
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private val AAD = "mcc-vault-key-v2".toByteArray()
    private val AAD_V4 = "mcc-vault-key-v4".toByteArray()

    class Enrolled(val record: String, val pub: PublicKey, val priv: PrivateKey)

    /**
     * Insufficient memory prevented key derivation. No password check occurred, so issue no incorrect-password
     * alert or additional delay.
     */
    class KdfOutOfMemory : IllegalStateException("Insufficient memory to verify the vault password")

    /** Test-only observer for verifying the cleanup of temporary key material. */
    @Volatile internal var secretProbe: ((Any) -> Unit)? = null
    private fun <T : Any> probe(x: T): T = x.also { secretProbe?.invoke(it) }

    /** Wipe the app's key buffer after cipher initialisation. The provider may retain its own internal schedule. */
    internal class WipeKey(bytes: ByteArray) : javax.crypto.SecretKey, javax.security.auth.Destroyable {
        private val k = bytes.copyOf()
        @Volatile private var gone = false
        override fun getAlgorithm() = "AES"
        override fun getFormat() = "RAW"
        override fun getEncoded(): ByteArray { check(!gone) { "Key erased" }; return k.copyOf() }
        override fun destroy() { k.fill(0); gone = true }
        override fun isDestroyed() = gone
        internal fun raw(): ByteArray = k
    }

    /** PBKDF2 for legacy vg3 and vg2 records only. */
    private fun kekPbkdf2(pw: CharArray, salt: ByteArray, iter: Int): WipeKey {
        val spec = PBEKeySpec(pw, salt, iter, 256)
        try {
            val sk = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec)
            val k = probe(sk.encoded)
            try { return probe(WipeKey(k)) } finally { k.fill(0); runCatching { sk.destroy() } }
        } finally { spec.clearPassword() }   // Clear the password copy held by the spec.
    }

    /**
     * Bouncy Castle Argon2id (RFC 9106). Parameters have passed [VaultKdf.accept]. Clear temporary password
     * buffers and report allocation failures through [KdfOutOfMemory].
     */
    private fun kekArgon2(pw: CharArray, salt: ByteArray, k: VaultKdf.Params): WipeKey {
        val params = org.bouncycastle.crypto.params.Argon2Parameters.Builder(org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_id)
            .withVersion(k.version).withMemoryAsKB(k.memoryKiB).withIterations(k.iterations).withParallelism(k.parallelism)
            .withSalt(salt).build()
        var pwb: ByteArray? = null
        val out = ByteArray(32)
        try {
            val bytes = params.charToByteConverter.convert(pw).also { pwb = it }
            probe(bytes); probe(out)
            val g = org.bouncycastle.crypto.generators.Argon2BytesGenerator()
            g.init(params)
            g.generateBytes(bytes, out)
            return probe(WipeKey(out))
        } catch (e: OutOfMemoryError) {
            throw KdfOutOfMemory()
        } finally { pwb?.fill(0); out.fill(0) }
    }

    /** AAD binds the version label and public key digest. Version 4 also binds the KDF header. */
    private fun aad(prefix: String, pubEnc: ByteArray, kdfHeader: String = ""): ByteArray {
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(pubEnc)
        return when (prefix) {
            PREFIX_V2 -> AAD
            PREFIX_V3 -> AAD + h
            else -> AAD_V4 + kdfHeader.toByteArray(Charsets.US_ASCII) + h
        }
    }

    /** Verify the private and public keys form a pair. */
    fun isPair(pub: PublicKey, priv: PrivateKey): Boolean {
        val a = pub as? java.security.interfaces.RSAPublicKey ?: return false
        // Compare the modulus when the provider lacks CRT support.
        val b = priv as? java.security.interfaces.RSAPrivateCrtKey ?: return (priv as? java.security.interfaces.RSAKey)?.modulus == a.modulus
        return a.modulus == b.modulus && a.publicExponent == b.publicExponent
    }

    /** Enroll with Argon2id and [VaultKdf.PRODUCTION]. Reject parameters below the floor. */
    fun enroll(pw: CharArray, bits: Int = RSA_BITS, rnd: SecureRandom = SecureRandom(), kdf: VaultKdf.Params = VaultKdf.PRODUCTION): Enrolled {
        require(VaultKdf.accept(kdf)) { "Vault key derivation settings fall below the minimum" }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(bits, rnd) }.generateKeyPair()
        return Enrolled(seal(pw, kp.public, kp.private, kdf, rnd), kp.public, kp.private)
    }

    /** Test fixture for records with parameters that [unlock] must reject. */
    internal fun sealUnchecked(pw: CharArray, pub: PublicKey, priv: PrivateKey, kdf: VaultKdf.Params, rnd: SecureRandom = SecureRandom()): String =
        seal(pw, pub, priv, kdf, rnd)

    private fun seal(pw: CharArray, pub: PublicKey, priv: PrivateKey, kdf: VaultKdf.Params, rnd: SecureRandom, aadHeader: String? = null): String {
        val salt = ByteArray(SALT_LEN).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { rnd.nextBytes(it) }
        val hdr = VaultKdf.header(kdf)
        val kek = kekArgon2(pw, salt, kdf)
        val raw = probe(priv.encoded)
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, kek, GCMParameterSpec(128, iv)); updateAAD(aad(PREFIX, pub.encoded, aadHeader ?: hdr)) }
            val encPriv = c.doFinal(raw)
            val e = Base64.getEncoder()
            return listOf(PREFIX, hdr, e.encodeToString(salt), e.encodeToString(pub.encoded), e.encodeToString(iv), e.encodeToString(encPriv)).joinToString(":")
        } catch (e: OutOfMemoryError) {
            throw KdfOutOfMemory()   // Report insufficient memory for key derivation.
        } finally { raw.fill(0); kek.destroy() }
    }

    /** Test fixture for a mismatched authenticated header using the same key. */
    internal fun sealWithAadHeader(pw: CharArray, pub: PublicKey, priv: PrivateKey, aadHeader: String, rnd: SecureRandom = SecureRandom()): String =
        seal(pw, pub, priv, VaultKdf.PRODUCTION, rnd, aadHeader)

    /** Parsed prefix, KDF header or iterations, salt, public key, IV and ciphertext. */
    private class Rec(val prefix: String, val kdf: VaultKdf.Params?, val iter: Int, val salt: String, val pub: String, val iv: String, val enc: String, val hdr: String)

    /**
     * Reject malformed records. Require [VaultKdf.accept] for vg4 and bounded PBKDF2 iterations for legacy
     * records.
     */
    private fun parse(record: String?): Rec? {
        val t = record?.trim() ?: return null
        val p = t.split(':')
        return when {
            p.size == 6 + VaultKdf.HEADER_FIELDS - 1 && p[0] == PREFIX -> {
                val hdr = p.subList(1, 1 + VaultKdf.HEADER_FIELDS).joinToString(":")
                val k = VaultKdf.parse(hdr) ?: return null
                if (!VaultKdf.accept(k)) return null
                val o = VaultKdf.HEADER_FIELDS
                Rec(p[0], k, 0, p[1 + o], p[2 + o], p[3 + o], p[4 + o], hdr)
            }
            p.size == 6 && (p[0] == PREFIX_V3 || p[0] == PREFIX_V2) -> {
                // Reject noncanonical or out-of-range counts.
                val it = p[1].takeIf { s -> s.isNotEmpty() && s.length <= 9 && s.all { c -> c in '0'..'9' } && s[0] != '0' }?.toInt() ?: return null
                if (it < ITERATIONS || it > MAX_LEGACY_ITERATIONS) return null
                Rec(p[0], null, it, p[2], p[3], p[4], p[5], "")
            }
            else -> null
        }?.takeIf { wellFormed(it) }
    }

    /**
     * Check the structure without a password. Detect obvious truncation here and rely on authenticated
     * decryption for remaining corruption.
     */
    private fun wellFormed(r: Rec): Boolean = runCatching {
        val d = Base64.getDecoder(); val e = Base64.getEncoder()
        fun canon(s: String) = d.decode(s).takeIf { e.encodeToString(it) == s }
        val salt = canon(r.salt) ?: return false
        val iv = canon(r.iv) ?: return false
        val pub = canon(r.pub) ?: return false
        val enc = canon(r.enc) ?: return false
        val n = (KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pub)) as java.security.interfaces.RSAPublicKey).modulus
        salt.size == SALT_LEN && iv.size == IV_LEN && enc.size >= 2 * ((n.bitLength() + 7) / 8) + 16
    }.getOrDefault(false)

    /** Return the KDF type or null for a missing or invalid record. */
    fun kdfOf(record: String?): VaultKdf.Params? = parse(record)?.kdf
    fun isLegacy(record: String?): Boolean = parse(record)?.let { it.kdf == null } == true

    /** Return the public key for writing or null for a missing or invalid record. */
    fun publicKey(record: String?): PublicKey? = parse(record)?.let { r ->
        runCatching { KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(r.pub))) }.getOrNull()
    }

    /**
     * Unlock only with valid credentials and parameters. Return null on rejection. Report allocation failures
     * through [KdfOutOfMemory].
     */
    fun unlock(pw: CharArray, record: String?): PrivateKey? {
        val r = parse(record) ?: return null
        var kek: WipeKey? = null
        var raw: ByteArray? = null
        try {
            val d = Base64.getDecoder()
            val pubEnc = d.decode(r.pub)
            val salt = d.decode(r.salt)
            kek = if (r.kdf != null) kekArgon2(pw, salt, r.kdf) else kekPbkdf2(pw, salt, r.iter)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(128, d.decode(r.iv))); updateAAD(aad(r.prefix, pubEnc, r.hdr)) }
            kek.destroy()
            raw = probe(c.doFinal(d.decode(r.enc)))
            val k = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(raw))
            val pub = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pubEnc))
            if (isPair(pub, k)) return k   // Reject a substituted public key.
            destroy(k); return null
        } catch (e: KdfOutOfMemory) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw KdfOutOfMemory()
        } catch (e: Exception) {
            return null
        } finally { kek?.destroy(); raw?.fill(0) }
    }

    private fun destroy(k: PrivateKey) { runCatching { (k as? javax.security.auth.Destroyable)?.destroy() } }

    /**
     * After successful unlock, upgrade legacy records to vg4 while retaining the same key pair. Keep the legacy
     * record until unlock.
     */
    fun upgrade(pw: CharArray, record: String?, rnd: SecureRandom = SecureRandom()): String? {
        if (!isLegacy(record)) return null
        val priv = unlock(pw, record) ?: return null
        try { return upgrade(pw, record, priv, rnd) } finally { destroy(priv) }   // Destroy this copy of the private key.
    }

    /**
     * Upgrade with an unlocked [priv] that matches the stored public key. Verify the replacement record with the
     * password and check that the pair is unchanged.
     */
    fun upgrade(pw: CharArray, record: String?, priv: PrivateKey, rnd: SecureRandom = SecureRandom()): String? {
        if (!isLegacy(record)) return null
        val pub = publicKey(record) ?: return null
        if (!isPair(pub, priv)) return null
        val next = seal(pw, pub, priv, VaultKdf.PRODUCTION, rnd)
        val check = unlock(pw, next) ?: return null
        val same = isPair(pub, check) && publicKey(next) == pub
        destroy(check)
        return next.takeIf { same }
    }

    fun isValid(record: String?): Boolean = publicKey(record) != null

    /** Reject legacy records after the vg4-only marker is written. This relies on the marker remaining intact. */
    fun acceptRecord(record: String?, v4Only: Boolean): String? = record?.takeIf { !v4Only || !isLegacy(it) }

    /** Sync a temporary file, verify its contents by reading them back, then rename it atomically. */
    fun writeAtomic(f: File, record: String) = writeAtomic(f, record.toByteArray(Charsets.UTF_8))

    fun writeAtomic(f: File, bytes: ByteArray) {
        val dir = f.absoluteFile.parentFile
        dir.mkdirs()
        val tmp = File(dir, f.name + ".part")
        try {
            java.io.FileOutputStream(tmp).use { o -> o.write(bytes); o.flush(); o.fd.sync() }
            if (!tmp.readBytes().contentEquals(bytes)) throw IllegalStateException("Could not verify the saved vault record")
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete()
            throw e as? IllegalStateException ?: IllegalStateException("Could not save the vault record", e)
        }
        syncDir(dir)
    }

    /** Sync the parent directory where supported. */
    private fun syncDir(dir: File) {
        runCatching { java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) } }
    }
}

/** Encrypt each message with a fresh AES-256-GCM key wrapped by the vault public key using RSA-OAEP. */
object PwBox {
    private val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)

    fun seal(pub: PublicKey, plain: ByteArray, rnd: SecureRandom = SecureRandom()): ByteArray {
        val k = KeyGenerator.getInstance("AES").apply { init(256, rnd) }.generateKey()
        val wrapped = Cipher.getInstance("RSA/ECB/OAEPPadding").apply { init(Cipher.ENCRYPT_MODE, pub, OAEP) }.doFinal(k.encoded)
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val ct = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv)) }.doFinal(plain)
        return byteArrayOf((wrapped.size shr 8).toByte(), wrapped.size.toByte()) + wrapped + iv + ct
    }

    fun open(priv: PrivateKey, sealed: ByteArray): ByteArray? = runCatching {
        val n = ((sealed[0].toInt() and 0xFF) shl 8) or (sealed[1].toInt() and 0xFF)
        val wrapped = sealed.copyOfRange(2, 2 + n)
        val iv = sealed.copyOfRange(2 + n, 14 + n)
        val k = Cipher.getInstance("RSA/ECB/OAEPPadding").apply { init(Cipher.DECRYPT_MODE, priv, OAEP) }.doFinal(wrapped)
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv)) }
            .doFinal(sealed.copyOfRange(14 + n, sealed.size)).also { k.fill(0) }
    }.getOrNull()
}

/**
 * Wrap the original Keystore layer under the vault password layer (enc1:pw1:). After enrollment read older
 * records only while unlocked and migrate them.
 */
class PasswordLayer(
    private val inner: LineCipher,
    private val innerBlob: BlobCipher?,
    private val pub: () -> PublicKey?,
    private val priv: () -> PrivateKey?,
    private val trust: PubSealTrust? = null,
) : LineCipher, BlobCipher {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private data class TextRecipient(val pub: PublicKey?)
    private val textRecipient = ThreadLocal<TextRecipient>()

    /**
     * Use a single verified recipient for synchronous IdeaStore writes. Only clean first setup permits an inner
     * layer alone. Exclude unfinished voice recordings.
     */
    fun <T> withTextRecipient(required: Boolean, write: () -> T): T {
        check(textRecipient.get() == null) { "Text recording has already started" }
        val p = runCatching { trustedPub() }.getOrNull()
        if (required && p == null) throw CaptureRefused()
        // A supplied unverified public key must never trigger a fallback.
        if (p == null && pub() != null) throw CaptureRefused()
        textRecipient.set(TextRecipient(p))
        return try { write() } finally { textRecipient.remove() }
    }

    class CaptureRefused : IllegalStateException(OPEN_FOR_CAPTURE)
    fun clearCache() = cache.clear()

    /** While unlocked require the stored key to match the private session key. */
    private fun trustedPub(): PublicKey? {
        val p = pub() ?: return null
        val k = priv()
        if (k != null) return if (VaultKeys.isPair(p, k)) p else null
        // While locked require a trust marker from a previous successful unlock.
        return if (trust?.accepts(p) == true) p else null
    }

    /** Remember the verified public key after unlocking and report success. */
    fun rememberIfOpen(): Boolean {
        val t = trust ?: return false
        val p = pub() ?: return false
        val k = priv() ?: return false
        if (!VaultKeys.isPair(p, k)) return false
        return runCatching { t.remember(p); t.accepts(p) }.getOrDefault(false)
    }

    /** Check before accepting input and still enforce the atomic storage check. */
    fun captureRefusal(): String? = runCatching {
        if (pub() != null && trustedPub() == null) OPEN_FOR_CAPTURE else null
    }.getOrDefault(OPEN_FOR_CAPTURE)

    override fun seal(plain: String): String {
        val context = textRecipient.get()
        // Keep the verified recipient and protection level throughout the write.
        val p = if (context != null) context.pub else trustedPub()
        // Refuse untrusted keys after enrollment. First setup permits the inner layer alone.
        if (p == null) {
            if (context == null && pub() != null) throw CaptureRefused()
            return inner.seal(plain)
        }
        val inn = inner.seal(plain)
        return LINE_PREFIX + Base64.getEncoder().encodeToString(PwBox.seal(p, inn.toByteArray(Charsets.UTF_8)))
    }

    override fun open(sealed: String): String? {
        if (sealed.startsWith(LINE_PREFIX)) {
            val k = priv() ?: return null
            cache[sealed]?.let { return it }
            val inn = runCatching { Base64.getDecoder().decode(sealed.removePrefix(LINE_PREFIX)) }.getOrNull()?.let { PwBox.open(k, it) } ?: return null
            return inner.open(String(inn, Charsets.UTF_8))?.also { cache[sealed] = it }
        }
        // After enrollment, read inner-only data only with an open vault.
        if (pub() != null && priv() == null) return null
        return inner.open(sealed)
    }

    override fun needsRewrap(sealed: String): Boolean = pub() != null && priv() != null && !sealed.startsWith(LINE_PREFIX)

    override fun sealBytes(plain: ByteArray): ByteArray {
        val ib = innerBlob ?: error("No byte cipher available")
        // Apply the same protection requirements to raw audio and text.
        val p = trustedPub()
        if (p == null) {
            if (pub() != null) throw CaptureRefused()
            return ib.sealBytes(plain)
        }
        val inn = ib.sealBytes(plain)
        return BLOB_MAGIC + PwBox.seal(p, inn)
    }

    override fun openBytes(sealed: ByteArray): ByteArray? {
        val ib = innerBlob ?: return null
        if (isPwBlob(sealed)) {
            val k = priv() ?: return null
            return PwBox.open(k, sealed.copyOfRange(BLOB_MAGIC.size, sealed.size))?.let { ib.openBytes(it) }
        }
        if (pub() != null && priv() == null) return null
        return ib.openBytes(sealed)
    }

    override fun needsRewrapBytes(sealed: ByteArray): Boolean = pub() != null && priv() != null && !isPwBlob(sealed)

    companion object {
        const val OPEN_FOR_CAPTURE = "Idea not saved. Unlock the vault with your password and try again. Your text remains on screen."
        const val LINE_PREFIX = LineCipher.PREFIX + "pw1:"
        val BLOB_MAGIC = "PW1".toByteArray()
        fun isPwBlob(b: ByteArray) = b.size > BLOB_MAGIC.size && b.copyOfRange(0, BLOB_MAGIC.size).contentEquals(BLOB_MAGIC)
    }
}

/** Remember the verified public key on unlock. While locked accept only a matching marker, rejecting on any error. */
interface PubSealTrust {
    fun remember(pub: PublicKey)
    fun accepts(pub: PublicKey): Boolean
    fun clear()
}

/** Store an HMAC-SHA256 marker over the mcc-vault-pub-v1 domain and the public key digest. */
class HmacPubSealTrust(private val mac: (ByteArray) -> ByteArray, private val load: () -> ByteArray?, private val save: (ByteArray?) -> Unit) : PubSealTrust {
    private fun tag(pub: PublicKey) = mac(LABEL + java.security.MessageDigest.getInstance("SHA-256").digest(pub.encoded))
    override fun remember(pub: PublicKey) = save(tag(pub))
    override fun accepts(pub: PublicKey): Boolean = runCatching {
        val t = load() ?: return false
        java.security.MessageDigest.isEqual(t, tag(pub))
    }.getOrDefault(false)
    override fun clear() = save(null)
    companion object { val LABEL = "mcc-vault-pub-v1".toByteArray() }
}
