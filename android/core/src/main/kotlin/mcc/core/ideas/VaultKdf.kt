package mcc.core.ideas

/**
 * Argon2id v1.3 parameters for vg4 target a two to three second unlock on a typical phone. Store a canonical
 * parameter header, a 16-byte salt and a 32-byte derived key. Match the memory and parallelism of the second RFC
 * 9106 profile and use ten passes. Enforce minimum and maximum parameters before deriving. [VaultGate.checkNew]
 * handles password length.
 */
object VaultKdf {
    const val ALG = "a2id"
    const val VERSION = 0x13
    const val HEADER_FIELDS = 5   // a2id:19:m:t:p

    data class Params(val memoryKiB: Int, val iterations: Int, val parallelism: Int, val version: Int = VERSION)

    /** Production values and lower bounds are 64 MiB, ten passes and four lanes. */
    val PRODUCTION = Params(memoryKiB = 65_536, iterations = 10, parallelism = 4)
    val FLOOR = PRODUCTION

    /** Limit untrusted headers to 128 MiB, twenty passes and eight lanes. */
    const val MAX_MEMORY_KIB = 131_072
    const val MAX_ITERATIONS = 20
    const val MAX_PARALLELISM = 8

    /** Check each parameter independently against both bounds. */
    fun accept(k: Params): Boolean =
        k.version == VERSION &&
        k.memoryKiB >= FLOOR.memoryKiB && k.iterations >= FLOOR.iterations && k.parallelism >= FLOOR.parallelism &&
        k.memoryKiB <= MAX_MEMORY_KIB && k.iterations <= MAX_ITERATIONS && k.parallelism <= MAX_PARALLELISM &&
        k.memoryKiB >= 8 * k.parallelism

    fun header(k: Params): String = listOf(ALG, k.version, k.memoryKiB, k.iterations, k.parallelism).joinToString(":")

    fun parse(h: String): Params? {
        val p = h.split(':')
        if (p.size != HEADER_FIELDS || p[0] != ALG) return null
        // Accept only canonical numeric fields. Reject leading zeros and signs.
        val n = p.drop(1).map { s -> if (s.isEmpty() || s.length > 9 || !s.all { it in '0'..'9' } || (s.length > 1 && s[0] == '0')) return null else s.toInt() }
        return Params(memoryKiB = n[1], iterations = n[2], parallelism = n[3], version = n[0])
    }
}
