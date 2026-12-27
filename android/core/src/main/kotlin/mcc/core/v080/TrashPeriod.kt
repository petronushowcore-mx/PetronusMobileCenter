package mcc.core.v080

/** Retention periods use the user setting and the shared bounds and default in trash_period.json. */
object TrashPeriod {
    // Use the shared defaults and limits from TrashPeriodSource.
    const val DEFAULT = TrashPeriodSource.DEFAULT
    const val MIN = TrashPeriodSource.MIN
    const val MAX = TrashPeriodSource.MAX

    /** Explain retention and local storage beside the retention field. */
    val WARNING = "A short retention period limits your ability to check a task and its outcome against the original request once the recording is deleted. The default is ${label(DEFAULT)}. Choose $MIN to $MAX days (${TrashPeriodSource.MAX_YEARS} years). Trash, tasks and results stay on your phone in the app and ~/mcc in Termux unless you enable external transfers in settings."

    /** Initialise from settings at startup and update on save. */
    @Volatile var days: Int = DEFAULT
        private set

    /** Reject out-of-range values including zero without silently clamping. */
    fun set(d: Int): Int { require(d in MIN..MAX) { "Trash retention of $d days is outside $MIN..$MAX" }; days = d; return days }

    /** At launch prefer the saved file-specific period and fall back to the general setting. */
    fun filesDaysAtStart(general: Int?, files: Int?): Int {
        val g = general?.takeIf { it in MIN..MAX } ?: DEFAULT
        return files?.takeIf { it in MIN..MAX } ?: g
    }

    /** Local categories can override the general period. The service manages its own category settings. */
    val APP_KINDS: Map<String, String> = linkedMapOf(
        "ideas" to "App idea and task trash (idea log, trashed event)",
        "files" to "File trash .MCC-Trash (Files, /storage/emulated/0/.MCC-Trash)",
    )
    private val perKind = java.util.concurrent.ConcurrentHashMap<String, Int>()
    fun daysOf(kind: String): Int { require(kind in APP_KINDS) { "unknown trash category $kind" }; return perKind[kind] ?: days }
    fun setKind(kind: String, d: Int): Int {
        require(kind in APP_KINDS) { "unknown trash category $kind" }
        require(d in MIN..MAX) { "Trash retention of $d days is outside $MIN..$MAX" }
        perKind[kind] = d; return d
    }
    /** Each category controls cleanup independently. Use TrashPeriodSource for supported categories and defaults. */
    val AUTO_KINDS: List<String> = TrashPeriodSource.AUTO_KINDS_SERVER + TrashPeriodSource.AUTO_KINDS_APP
    private val autoKind = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    fun autoOf(kind: String): Boolean { require(kind in AUTO_KINDS) { "automatic cleanup unavailable for $kind" }; return autoKind[kind] ?: TrashPeriodSource.AUTO_DEFAULT }
    fun setAuto(kind: String, on: Boolean): Boolean { require(kind in AUTO_KINDS) { "automatic cleanup unavailable for $kind" }; autoKind[kind] = on; return on }
    fun clearAuto(kind: String) { autoKind.remove(kind) }
    /** Use the service as the authority for server categories and app preferences for local ones. */
    fun ownerOf(kind: String): String { require(kind in AUTO_KINDS) { "automatic cleanup unavailable for $kind" }
        return if (kind in TrashPeriodSource.AUTO_KINDS_SERVER) "server" else "app" }
    /** Cache cleanup flags from mcc-trash-kinds-1 and return the number applied. */
    fun applyServerAuto(overview: kotlinx.serialization.json.JsonObject): Int {
        var n = 0
        val rows = overview["kinds"] as? kotlinx.serialization.json.JsonArray ?: return 0
        for (r in rows) { val o = r as? kotlinx.serialization.json.JsonObject ?: continue
            val k = (o["kind"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: continue
            val a = (o["auto"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            if (k in TrashPeriodSource.AUTO_KINDS_SERVER && (a == "true" || a == "false")) { setAuto(k, a == "true"); n++ } }
        return n
    }

    /** Restore the shared period for settings reset or tests. */
    fun clearKind(kind: String) { perKind.remove(kind) }

    /** Parse whole days within MIN..MAX. Return null and an explanation on failure. */
    fun parse(s: String): Pair<Int?, String?> {
        val t = s.trim()
        if (t.isEmpty()) return null to "Enter days ($MIN..$MAX), default $DEFAULT"
        if (!t.all { it.isDigit() } || t.length > 5) return null to "Enter a whole number of days in $MIN..$MAX"
        val n = t.toInt()
        if (n !in MIN..MAX) return null to "Trash retention of $n days is outside $MIN..$MAX"
        return n to null
    }

    /** Format a day count in English. */
    fun label(d: Int = days): String {
        val w = if (d == 1) "day" else "days"
        return "$d $w"
    }

    /** Reject cleanup intervals longer than retention and explain how to fix them. Return null when valid. */
    fun kindWithinStorage(kindDays: Int, storageDays: Int, kindRu: String): String? =
        if (kindDays <= storageDays) null
        else "Cleanup period for $kindRu (${label(kindDays)}) exceeds retention (${label(storageDays)}). The cleanup period must be " +
            "at most the retention period. Increase trash retention first."

    /** the storage period may not go below the period a basket already has of its own; [own] maps the basket's name to
     *  its own period (baskets without one follow the storage period and never conflict). Null when allowed. */
    fun storageCoversKinds(storageDays: Int, own: Map<String, Int>): String? {
        val over = own.filterValues { it > storageDays }
        return if (over.isEmpty()) null
        else "Retention of ${label(storageDays)} is shorter than the cleanup periods for " +
            over.entries.joinToString(", ") { "${it.key} - ${label(it.value)}" } +
            ". Cleanup must happen within the retention period. Shorten these periods first."
    }

    /** Short description of the current retention setting and its default. */
    fun phrase(d: Int = days): String = "user setting (Settings > Modes), now ${label(d)}, default $DEFAULT"
}
