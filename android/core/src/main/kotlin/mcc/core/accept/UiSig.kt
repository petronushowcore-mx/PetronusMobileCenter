package mcc.core.accept

import java.math.BigInteger
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.text.Normalizer

/**
 * A UI approval uses ECDSA P-256 with SHA-256 and a non-exportable Android Keystore key. Only the public
 * key goes to Termux through accept-ui-pair --pub-stdin. Both bridge and server verify a low-s signature (r||s,
 * 32+32 bytes) with a 65-byte uncompressed public key.
 */
interface UiSigner {
    /** 65-byte uncompressed P-256 point 04||X||Y of the signing key */
    fun publicPoint(): ByteArray
    /** an ECDSA P-256 signature of [msg] with SHA-256, DER (as java.security.Signature "SHA256withECDSA" returns it) */
    fun signDer(msg: ByteArray): ByteArray
}

object UiSig {
    val N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
    private val HALF_N: BigInteger = N.shiftRight(1)

    private fun be32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        require(b.size <= 33 && v.signum() > 0) { "Invalid signature integer" }
        val s = if (b.size == 33) { require(b[0] == 0.toByte()); b.copyOfRange(1, 33) } else b
        return ByteArray(32 - s.size) + s
    }

    /** DER SEQUENCE{INTEGER r, INTEGER s} -> r||s with s in the low half (n - s otherwise: the same valid signature) */
    fun rawLowS(der: ByteArray): ByteArray = try { rawLowS0(der) } catch (_: IndexOutOfBoundsException) { throw IllegalArgumentException("Truncated DER") }

    private fun rawLowS0(der: ByteArray): ByteArray {
        var i = 0
        fun len(): Int { val l = der[i++].toInt() and 0xff; return if (l < 0x80) l else { require(l == 0x81); der[i++].toInt() and 0xff } }
        require(der[i++] == 0x30.toByte()) { "DER" }
        val total = len(); require(total == der.size - i) { "Invalid DER length" }
        fun int(): BigInteger { require(der[i++] == 0x02.toByte()) { "DER int" }; val l = len(); val v = BigInteger(1, der.copyOfRange(i, i + l)); i += l; return v }
        val r = int(); var s = int()
        require(i == der.size && r.signum() > 0 && r < N && s.signum() > 0 && s < N) { "Invalid DER signature" }
        if (s > HALF_N) s = N.subtract(s)
        return be32(r) + be32(s)
    }

    /** r||s (low-s) -> DER, for java.security.Signature verify (tests) */
    fun der(raw: ByteArray): ByteArray {
        require(raw.size == 64)
        fun int(b: ByteArray): ByteArray { val v = BigInteger(1, b).toByteArray(); return byteArrayOf(0x02, v.size.toByte()) + v }
        val body = int(raw.copyOfRange(0, 32)) + int(raw.copyOfRange(32, 64))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    fun point(pub: ECPublicKey): ByteArray {
        val x = pub.w.affineX; val y = pub.w.affineY
        return byteArrayOf(4) + be32(x) + be32(y)
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Show the same short pairing code as mcc_agenda.ui_pub_code in both the app and Termux (xxxx-xxxx-xxxx). */
    fun code(pub: ByteArray): String {
        val h = hex(MessageDigest.getInstance("SHA-256").digest("mcc-app-accept-2 pub\n".toByteArray(Charsets.US_ASCII) + pub)).take(12)
        return h.substring(0, 4) + "-" + h.substring(4, 8) + "-" + h.substring(8, 12)
    }

    fun sign(signer: UiSigner, msg: ByteArray): String = hex(rawLowS(signer.signDer(msg)))
}

/**
 * Match the phrase filter in TeamInput.isFilteredCodePoint for Unicode categories
 * Cf/Cc/Zl/Zp and the filler list. Consent phrases occupy one line, so reject LF even though multiline bodies allow it.
 */
object UiPhraseFilter {
    fun isFilteredCodePoint(cp: Int): Boolean {
        val t = Character.getType(cp)
        if (t == Character.FORMAT.toInt() || t == Character.CONTROL.toInt()
            || t == Character.LINE_SEPARATOR.toInt() || t == Character.PARAGRAPH_SEPARATOR.toInt()) return true
        return when (cp) {
            0x3164, 0xFFA0, 0x115F, 0x1160, 0x2800, 0x034F, 0x17B4, 0x17B5 -> true
            in 0x180B..0x180F, in 0xFE00..0xFE0F, in 0xE0000..0xE007F -> true
            else -> false
        }
    }

    /** = TeamInput.filterText(nfc(s)): NFC, then the filtered code points are dropped */
    fun clean(s: String): String {
        val n = Normalizer.normalize(s, Normalizer.Form.NFC)
        val out = StringBuilder(n.length)
        var i = 0
        while (i < n.length) {
            val cp = n.codePointAt(i)
            if (!isFilteredCodePoint(cp)) out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }
}
