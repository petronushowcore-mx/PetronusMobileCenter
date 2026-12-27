package mcc.core.ui

/** Resolve route#tab addresses and direct block links to their owning tabs. */
object RouteTab {
    /** The first tab in each hub is its default. */
    val HUB_TABS: Map<String, List<String>> = mapOf(
        "trash" to listOf("tasks", "exec", "files"),
        "files" to listOf("files", "sort", "storage"),
        "help" to listOf("wiki", "context", "about", "map"),
        "settings" to listOf("main", "service", "cloud", "modes", "errors", "profile"),
    )
    /** Blocks embedded in hub tabs. */
    val BLOCK_TAB: Map<String, String> = mapOf(
        "settings#nocall_tone" to "modes", "settings#context_mode" to "modes", "settings#append_mode" to "modes",
        "settings#language" to "modes", "settings#ledger_key" to "modes", "settings#trash_days" to "modes",
        "settings#cloud_consent" to "cloud", "settings#termux_autostart" to "service",
        // Help targets for cloud cards.
        "settings#cloud_card" to "cloud", "settings#cloud_files" to "cloud", "settings#cloud_vision" to "cloud",
        "settings#cloud_help" to "cloud", "settings#cloud_test" to "cloud",
        "files#sort_confirm" to "sort", "help#context_pending" to "context", "help#context_pinned" to "context",
        "help#context_sliding" to "context", "settings#suggest" to "main",
    )

    /** Agenda tabs have their own routes. For example, agenda#tasks resolves to tasks. */
    val ROUTE_TABS: Map<String, List<String>> = mapOf("agenda" to listOf("agenda", "tasks", "handoffs"))

    data class Target(val route: String, val hub: String?, val tab: String?)

    /** Resolve a tab or block to a target. Unbound route placeholders return null. */
    fun resolve(address: String): Target? {
        if ("{" in address) return null
        val base = address.substringBefore('#')
        val frag = address.substringAfter('#', "")
        ROUTE_TABS[base]?.let { if (frag in it) return Target(frag, null, null) }
        val tabs = HUB_TABS[base] ?: return Target(base, null, null)
        val tab = when {
            frag.isEmpty() -> null
            frag in tabs -> frag
            else -> BLOCK_TAB[address] ?: tabs.first()
        }
        return Target(base, base, tab)
    }
}
