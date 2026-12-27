package mcc.core.ui

/**
 * Each entry in the registry identifies one app section and its screen.
 * Visible sections follow the order of the registry.
 */
data class AppModule(val id: String, val title: String, val route: String, val enabled: Boolean = true,
                     /** 0.8.0: false = reachable as a tab of a hub (and by its route), not a separate menu item */
                     val drawer: Boolean = true)

/** Independent product displayed below the menu divider. */
data class DrawerProduct(val id: String, val title: String, val route: String)

object ModuleRegistry {
    // Preserve the user's order in both navigation bars. Ideas live inside Vault.
    val DEFAULT: List<AppModule> = listOf(
        AppModule("voice", "Create", "voice"),
        /** Agenda combines the board, task list and handoffs as tabs. */
        AppModule("agenda", "Agenda", "agenda"),
        /** Vault holds several sections, including Ideas. */
        AppModule("safe", "Vault", "safe"),
        AppModule("vocab", "Vocabulary", "vocab"),
        /**
         * Two-pane file manager based on FileExplorer by SysAdminDoc (MIT). Tabs cover storage and file
         * organisation.
         */
        // Show File manager as a product below the divider.
        AppModule("files", "File manager", "files", drawer = false),
        /** 0.8.0: one numbered model list, search, helper slot, licenses */
        AppModule("models", "Models", "models"),
        AppModule("settings", "Settings", "settings"),
        /** Connected services have their own section including GitHub. */
        AppModule("connectors", "Connectors", "connectors"),
        /** Unified trash for tasks, execution and files. Retention defaults come from trash_period.json. */
        AppModule("trash", "Trash", "trash"),
        /** Wiki, context, about and help map. */
        AppModule("help", "Help", "help"),
        // These routes open tabs in a shared screen. Use RouteTab for a route with a tab selector.
        // Tasks and handoffs remain accessible as Agenda tabs.
        AppModule("tasks", "Tasks", "tasks", drawer = false),
        AppModule("handoffs", "Transfers", "handoffs", drawer = false),
        /** Open Ideas from Vault or a record link. */
        AppModule("ideas", "Ideas", "ideas", drawer = false),
        // Open detail screens from the Agenda board rather than the menu.
        AppModule("board_decisions", "Awaiting a decision", BoardRoutes.DECISIONS, drawer = false),
        // 0.8.25: the commands and the actions the chats wait for from the user himself
        AppModule("board_hands", "Run manually", BoardRoutes.HANDS, drawer = false),
        AppModule("board_autoanswer", "Auto-reply", BoardRoutes.AUTOANSWER, drawer = false),
        AppModule("board_batch", "Split in bulk", BoardRoutes.BATCH, drawer = false),
        AppModule("board_edit", "Edit task", BoardRoutes.EDIT, drawer = false),
        AppModule("board_requests", "Agenda requests", BoardRoutes.REQUESTS, drawer = false),
        AppModule("board_task", "Task", BoardRoutes.TASK, drawer = false),
        // 0.8.25: a step of a task's plan, opened from the plan of its task
        AppModule("board_step", "Subtask", BoardRoutes.STEP, drawer = false),
        AppModule("board_automation", "Automation", BoardRoutes.AUTOMATION, drawer = false),
    )

    /** Show enabled entries marked for the navigation drawer, in registry order. */
    fun drawer(modules: List<AppModule> = DEFAULT) = modules.filter { it.enabled && it.drawer }
    /** Products appear below the divider. DoT opens focus mode. */
    val CORE_PROJECTS = listOf(
        DrawerProduct("news", "News digest", "project/news"),
        DrawerProduct("sport", "Sport", "project/sport"),
        DrawerProduct("navigation", "Navigation", "project/navigation"),
        DrawerProduct("money", "Finance", "project/money"),
        DrawerProduct("goals", "Goals", "project/goals"),
        DrawerProduct("household_radar", "Documents", "project/household_radar"),
        DrawerProduct("learning", "Learning", "project/learning"),
        DrawerProduct("digital_household", "Digital Assets", "project/digital_household"),
    )
    val PRODUCTS = listOf(
        DrawerProduct("dot", "DoT", "dot"),
        DrawerProduct("files", "File manager", "files"),
        DrawerProduct("digital_plate", "Digital Plate", "digital-plate"),
        DrawerProduct("tarelka", "Plate", "project/tarelka"),
        DrawerProduct("tarelka_core", "Plate Core", "project/tarelka_core"),
        DrawerProduct("klavish", "Keys", "project/klavish"),
    ) + CORE_PROJECTS
    /** Resolve the owning hub for tab highlighting. Board screens belong to Agenda. */
    val HUB = mapOf("tasks" to "agenda", "handoffs" to "agenda", "ideas" to "safe") + BoardRoutes.ALL.associateWith { "agenda" }

    /** Persistent bottom bar. Vocabulary remains in the side menu. */
    val BOTTOM = listOf("voice", "agenda", "safe", "connectors", "settings")
    fun bottom(modules: List<AppModule> = DEFAULT) = BOTTOM.mapNotNull { id -> modules.firstOrNull { it.id == id && it.enabled } }
    /** the bottom-bar tab that owns [route] (detail screens light up their list tab) */
    fun tabFor(route: String?): String? = when {
        route == null -> null
        route.startsWith("idea/") -> "safe"
        route.startsWith("task/") || route.startsWith("card/") -> "agenda"
        route == "result" -> "voice"
        else -> (HUB[route] ?: DEFAULT.firstOrNull { it.route == route }?.id)?.takeIf { it in BOTTOM }
    }

    /** 0.8.4: the top bar shows Back (not Menu) on a screen opened by a move: not a module, or a non-menu module
     *  that is not an Agenda tab (task_trash from Agenda, exec_trash, storage, ...) */
    fun showBack(route: String?, hasPrev: Boolean, hubTabs: Collection<String> = emptyList(), modules: List<AppModule> = DEFAULT,
                 prevRoute: String? = null, moved: Boolean = false): Boolean {
        if (!hasPrev) return false
        // Show Back for openRoute transitions even for destinations that also appear in the menu. goTo from the menu or bottom bar clears moved.
        if (moved) return true
        val m = byRoute(route, modules) ?: return true
        // Show Back when an Agenda tab was opened from outside Agenda.
        if (route in hubTabs && prevRoute != null && prevRoute !in hubTabs) return !m.drawer
        return !m.drawer && route !in hubTabs
    }

    fun visible(modules: List<AppModule> = DEFAULT) = modules.filter { it.enabled }
    fun byRoute(route: String?, modules: List<AppModule> = DEFAULT) = modules.firstOrNull { it.route == route }

    /** registry sanity: unique ids and routes, non-empty titles */
    fun validate(modules: List<AppModule>): List<String> = buildList {
        if (modules.map { it.id }.toSet().size != modules.size) add("duplicate ID")
        if (modules.map { it.route }.toSet().size != modules.size) add("duplicate route")
        modules.filter { it.title.isBlank() }.forEach { add("missing title for ${it.id}") }
    }
}
