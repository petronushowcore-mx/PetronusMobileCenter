package mcc.core.mcc

/**
 * Central version requirements. Check the bridge baseline and each command's feature threshold separately, using
 * the release field from the reply.
 */
object MccMin {
    const val BRIDGE_BASELINE = "3.1.6"
    const val EXEC_3111 = "3.1.11"
    const val EXEC_3182 = "3.1.8.2"
    const val EXEC_3181 = "3.1.8.1"
    /**
     * Minimum release for rejecting, postponing and rephrasing a plan in notifications. Approval predates this
     * threshold.
     */
    const val EXEC_QUESTION = "3.1.19"
    /** Minimum service release supporting every app control. */
    const val APP_MIN = EXEC_QUESTION

    /**
     * Compare numeric components from left to right with absent components treated as zero. Treat missing or
     * malformed versions as outdated.
     */
    fun atLeast(release: String?, min: String): Boolean {
        val a = parts(release) ?: return false
        val b = parts(min) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return true
    }

    private val RELEASE_RX = Regex("""\d{1,9}(\.\d{1,9})*""")

    private fun parts(v: String?): List<Int>? = v?.takeIf { RELEASE_RX.matches(it) }?.split('.')?.map { it.toInt() }
}
