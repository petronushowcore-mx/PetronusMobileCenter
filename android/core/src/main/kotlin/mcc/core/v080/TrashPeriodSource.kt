package mcc.core.v080

/** Retention settings shared by the app and file manager. Keep both copies in sync with android/tools/trash_period.json. */
object TrashPeriodSource {
    const val DEFAULT = 21
    const val MIN = 1
    const val MAX = 3650
    const val MAX_YEARS = 10
    /** Default cleanup switch and supported trash categories. */
    const val AUTO_DEFAULT = false
    val AUTO_KINDS_SERVER = listOf("mcc", "exec", "task", "app")
    val AUTO_KINDS_APP = listOf("ideas", "files")
}
