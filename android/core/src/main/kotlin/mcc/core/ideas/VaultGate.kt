package mcc.core.ideas

import java.io.File
import java.security.PrivateKey
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Store only [VaultKeys] records containing a salt, public key and encrypted private key. GCM authentication
 * verifies the password. There is no password recovery. [Session] keeps the unlocked private key in memory and
 * clears it on exit or app stop. [VaultKdf] supplies Argon2id.
 */
object VaultGate {
    /** Production Argon2id parameters in [VaultKdf.PRODUCTION] use m=64 MiB, t=10 and p=4. */
    val KDF = VaultKdf.PRODUCTION

    const val WARNING = "Write down your password and store it separately. It cannot be recovered. If you forget it, you must reset the vault and lose every idea inside."

    /**
     * Validate new passwords against [MIN_PASSWORD] with unrestricted characters and no upper length limit.
     * Existing vaults remain readable. Null indicates success.
     */
    const val MIN_PASSWORD = 4
    const val TOO_SHORT = "Use at least four characters. Letters, digits and other characters are allowed."
    fun passwordLength(pw: CharArray): Int = Character.codePointCount(pw, 0, pw.size)
    fun checkNew(pw: CharArray, repeat: CharArray, wroteDown: Boolean): String? = when {
        passwordLength(pw) < MIN_PASSWORD -> TOO_SHORT
        !pw.contentEquals(repeat) -> "The passwords do not match. Enter the same password twice."
        !wroteDown -> "Confirm you have written down the password. You need it to open the vault."
        else -> null
    }

    fun enroll(pw: CharArray, bits: Int = VaultKeys.RSA_BITS, rnd: SecureRandom = SecureRandom()): String =
        VaultKeys.enroll(pw, bits, rnd).record

    fun verify(pw: CharArray, record: String?): Boolean = VaultKeys.unlock(pw, record) != null

    fun isEnrolled(record: String?): Boolean = VaultKeys.isValid(record)

    /** Initial vault screen. */
    enum class State { FIRST_SETUP, LOCKED, RESET_ONLY }

    /**
     * Allow first setup only when no vault record or idea data exists. A missing or corrupt record with existing
     * data requires a reset, including older Keystore-only data.
     */
    fun state(record: String?, recordFileExists: Boolean, hasPasswordData: Boolean, hasAnyData: Boolean): State = when {
        isEnrolled(record) -> State.LOCKED
        hasPasswordData || hasAnyData || recordFileExists -> State.RESET_ONLY
        else -> State.FIRST_SETUP
    }

    /** Allow setup only on a clean FIRST_SETUP. */
    fun allowEnroll(state: State): Boolean = state == State.FIRST_SETUP

    const val RESET_TEXT = "The vault record is missing or damaged. Your saved ideas are inaccessible. The only option is to reset the vault, which deletes all ideas and vault keys."

    /** Overwrite the in-memory password array. */
    fun wipe(vararg a: CharArray) { a.forEach { it.fill('\u0000') } }

    /**
     * Keep the session key in memory. Increment the generation on close to discard late unlocks. Perform slow
     * decryption outside the lock and destroy the key on close where supported. Propagate
     * [VaultKeys.KdfOutOfMemory] separately.
     */
    class Session(private val onClose: () -> Unit = {}, private val unlock: (CharArray, String?) -> PrivateKey? = VaultKeys::unlock) {
        private val lock = Any()
        private var gen = 0L
        private val epoch = MutableStateFlow(0L)
        val accessEpoch = epoch.asStateFlow()
        @Volatile var key: PrivateKey? = null; private set
        val isOpen: Boolean get() = key != null
        /** Performs a short local vault operation before a concurrent close can retire the key. */
        fun <T : Any> withOpenKey(block: (PrivateKey) -> T): T? = synchronized(lock) { key?.let(block) }
        fun tryOpen(pw: CharArray, record: String?): Boolean {
            val g = synchronized(lock) { gen }
            val k = unlock(pw, record)
            val ok = synchronized(lock) {
                if (k != null && g == gen) {
                    key = k
                    epoch.value += 1
                    true
                } else false
            }
            if (!ok) { if (k != null) destroy(k); onClose() }
            return ok
        }
        fun close() {
            val old = synchronized(lock) {
                gen++
                val previous = key
                key = null
                if (previous != null) epoch.value += 1
                previous
            }
            old?.let { destroy(it) }
            onClose()
        }
        /** Lock the vault on leaving its routes. */
        fun onRoute(route: String?) { if (!isVaultRoute(route)) close() }
        private fun destroy(k: PrivateKey) { runCatching { (k as? javax.security.auth.Destroyable)?.destroy() } }
    }

    /** Navigating between vault sections, including Ideas, keeps the vault open. */
    fun isVaultRoute(route: String?): Boolean = route == "safe" || route == "ideas" || route?.startsWith("idea/") == true
}

/** Use a monotonic clock for lockout. */
interface VaultClock {
    /** Elapsed milliseconds since boot. */
    fun elapsedMs(): Long
    /** BOOT_COUNT or null if unknown. Unknown counts force a fresh interval. */
    fun bootCount(): Long?
}

/**
 * Double delays from one second to fifteen minutes after failed attempts. Measure with elapsedRealtime and
 * restart the interval for changed or unknown boots. Persist va2:fails:elapsedMs:boot:floorMs atomically.
 * Missing or corrupt counters after enrollment force the maximum delay. Notify on every failure without deleting
 * data.
 */
class VaultAttempts(private val file: File, private val clock: VaultClock, private val enrolled: () -> Boolean = { false }) {
    var fails: Int = 0; private set
    private var anchor: Long = 0          // Start of delay in elapsed milliseconds.
    private var boot: Long? = null        // Boot associated with the delay.
    private var floor: Long = 0           // Minimum delay after counter damage.

    init { load() }

    private fun load() {
        val txt = runCatching { if (file.isFile) file.readText().trim() else null }.getOrElse { "" }
        val p = txt?.split(':')
        val parsed = p != null && p.size == 5 && p[0] == FORMAT && runCatching {
            fails = p[1].toInt().also { require(it >= 0) }; anchor = p[2].toLong(); boot = p[3].toLongOrNull(); floor = p[4].toLong().also { require(it >= 0) }
        }.isSuccess
        when {
            parsed -> {}
            txt == null && !enrolled() -> { fails = 0; floor = 0; anchor = 0; boot = null }   // No password enrolled yet.
            else -> { fails = maxOf(fails, 1); floor = MAX_DELAY_MS; restart() }               // Missing or damaged counter. Apply maximum delay.
        }
    }

    private fun restart() { anchor = clock.elapsedMs(); boot = clock.bootCount(); save() }
    private fun save() { runCatching { VaultKeys.writeAtomic(file, "$FORMAT:$fails:$anchor:${boot ?: "-"}:$floor") } }

    private fun pause(): Long = maxOf(delayMs(fails), floor)

    /** Milliseconds until the next attempt. */
    fun waitLeftMs(): Long {
        val d = pause(); if (d == 0L) return 0
        val b = clock.bootCount(); val t = clock.elapsedMs()
        if (b == null || boot == null || b != boot || t < anchor) { restart(); return d }   // Restart the full delay after an unknown or changed boot.
        val left = (anchor + d - t).coerceAtLeast(0)
        if (left == 0L && floor > 0) { floor = 0; save() }
        return left
    }

    fun onFail() { fails++; floor = 0; anchor = clock.elapsedMs(); boot = clock.bootCount(); save() }

    /** Snapshot before an attempt for [refund]. */
    class Charge internal constructor(internal val fails: Int, internal val anchor: Long, internal val boot: Long?, internal val floor: Long)

    /**
     * Charge the attempt and sync the record before key derivation so process death cannot discard an attempt.
     * [onSuccess] clears the counter.
     */
    fun charge(): Charge = Charge(fails, anchor, boot, floor).also { onFail() }

    /** Restore the previous counter after insufficient memory prevented a check. */
    fun refund(c: Charge) { fails = c.fails; anchor = c.anchor; boot = c.boot; floor = c.floor; save() }

    /** Reset the count on success and retain the file so deletion remains detectable. */
    fun onSuccess() { fails = 0; floor = 0; anchor = clock.elapsedMs(); boot = clock.bootCount(); save() }

    /** Remove the file only during a complete vault reset. */
    fun forget() { fails = 0; floor = 0; anchor = 0; boot = null; runCatching { file.delete() } }

    companion object {
        const val FORMAT = "va2"
        const val NOTICE = mcc.core.vaultfail.VaultFailEvent.TEXT
        const val MAX_DELAY_MS = 15 * 60_000L
        fun delayMs(fails: Int): Long = if (fails <= 0) 0 else minOf(1000L shl (fails - 1).coerceAtMost(20), MAX_DELAY_MS)
        fun waitText(ms: Long) = "Wait ${(ms + 999) / 1000} s before trying again."
    }
}
