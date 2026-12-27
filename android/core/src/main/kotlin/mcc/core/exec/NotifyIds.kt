package mcc.core.exec

/**
 * All application notification IDs. Recording failures and successes need distinct IDs. Execution notifications
 * start at EXEC_BASE.
 */
object NotifyIds {
    const val RECORDING = 1
    const val SAVED = 2
    const val ANSWER = 3
    const val FAILED = 5
    /** Incorrect vault password. */
    const val VAULT_FAIL = 6
    const val SERVICE = 4080
    const val EXEC_BASE = 0x4000
    val FIXED = listOf(RECORDING, SAVED, ANSWER, FAILED, VAULT_FAIL, SERVICE)

    /** an exec notification id from its key (EXEC_BASE and above, never one of [FIXED]) */
    fun execId(key: String): Int = EXEC_BASE + (key.hashCode() and 0x3fffffff) % 0x3fff0000
    /** push buttons: one Android id per task's plan question, so a new wording or a new plan replaces the old one in the shade */
    fun question(captureId: String): Int = execId("pq:$captureId")
}
