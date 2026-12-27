package mcc.core.v080

/**
 * Run expiry cleanup only for enabled app trash categories. A failure in one category leaves the others
 * independent.
 */
object AppTrashAuto {
    /** Keep even expired items when automatic cleanup is disabled. */
    const val SKIPPED = "automatic cleanup is off"
    /** Skip file cleanup without storage permission. Use the same explanation in settings, logs and help. */
    const val NO_ACCESS = "no storage access. File trash cleanup skipped"
    /** Trash categories requiring all-files access. */
    val NEEDS_STORAGE = setOf("files")
    /**
     * Only schedule categories enabled by their own switches. Use TrashPeriod.daysOf and log missing permissions
     * without modifying files.
     */
    fun steps(log: AutomationLog, purge: Map<String, suspend (Int) -> String>, access: (String) -> Boolean): List<AutomationRunner.Step> =
        TrashPeriod.APP_KINDS.keys.mapNotNull { k ->
            val f = purge[k]
            if (!TrashPeriod.autoOf(k)) { log.decision("skipping $k trash ($SKIPPED)"); null }
            else if (!access(k)) { log.decision("$k trash - $NO_ACCESS"); null }
            else if (f == null) null
            else AutomationRunner.Step("cleaning $k trash") { f(TrashPeriod.daysOf(k)) }
        }
    /** Suspend function for cleaning one category. */
    fun job(f: suspend (Int) -> String): suspend (Int) -> String = f
    /** Report each result including failed and missing cleanup handlers. */
    suspend fun run(purge: Map<String, suspend (Int) -> String>, access: (String) -> Boolean, log: AutomationLog? = null): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (k in TrashPeriod.APP_KINDS.keys) {
            val f = purge[k]
            if (TrashPeriod.autoOf(k) && !access(k)) { out[k] = NO_ACCESS; log?.decision("$k trash - $NO_ACCESS"); continue }
            out[k] = if (!TrashPeriod.autoOf(k)) SKIPPED else if (f == null) "no cleanup" else
                runCatching { f(TrashPeriod.daysOf(k)) }.getOrElse { "error - " + (it.message ?: it.javaClass.simpleName) }
        }
        return out
    }
}
