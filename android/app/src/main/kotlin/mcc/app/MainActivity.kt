package mcc.app

import android.Manifest
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import mcc.app.ui.components.RingsLogo
import mcc.app.ui.screens.AgendaWaitOpen
import mcc.app.ui.screens.IdeaDetailScreen
import mcc.app.ui.screens.TaskDetailScreen
import mcc.core.agenda.OurAgendaDecisions
import mcc.core.ui.ModuleRegistry
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import mcc.app.programs.stringResource
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import mcc.app.termux.TermuxIntentRunner
import mcc.app.ui.features.Screens
import mcc.app.ui.screens.CaptureResultScreen
import mcc.app.ui.theme.MccTheme

/** What screens may ask the activity for (permissions live here). */
interface AppActions {
    fun record()
    fun requestRunCommandPermission()
    fun requestNotifications()
}

val LocalApp = staticCompositionLocalOf<MccApp> { error("no app") }
val LocalActions = staticCompositionLocalOf<AppActions> { error("no actions") }

class MainActivity : ComponentActivity(), AppActions {
    private val app get() = application as MccApp
    private val openResult = mutableStateOf(0)
    private val openVoice = mutableStateOf(0)
    /** a waiting_user notification was tapped: open that task */
    private val openAgendaDecisions = mutableStateOf<AgendaWaitOpen?>(null)
    private var receivedAgendaTap = false
    private val openTask = mutableStateOf<String?>(null)

    private val micLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) app.capture.toggleRecording()
        else app.capture.messages.tryEmit("Recording requires microphone access. You can choose Enter text instead.")
    }
    private val runCmdLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        app.capture.messages.tryEmit(if (ok) "Termux permission granted. Checking the connection" else "Grant Termux permission in App settings → Permissions → Run commands in Termux environment")
        if (ok) {
            app.repo.probeTermux()
            if (visibleRoute == mcc.app.ui.screens.OUR_AGENDA_ROUTE) app.board.refresh()
        } else app.repo.termux.value = mcc.core.termux.TermuxSetup.status(mcc.core.termux.TermuxSetup.State.NO_PERMISSION)
    }
    private var askedRunCmd = false
    private var visibleRoute: String? = null
    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        mcc.app.programs.Language.restore(applicationContext)
        setTaskDescription(taskDescription())
        // A recreated Activity still carries the original launch Intent. The navigation
        // entry owns delivered taps. Only a tap still waiting for that handoff belongs here.
        if (savedInstanceState?.containsKey(PENDING_AGENDA_TAP) == true) {
            receivedAgendaTap = true
            openAgendaDecisions.value = savedInstanceState.getBundle(PENDING_AGENDA_TAP)?.let { AgendaWaitOpen.fromBundle(it) }
        } else {
            handleIntent(intent)
        }
        setContent {
            MccTheme {
                CompositionLocalProvider(LocalApp provides app, LocalActions provides this) {
                    Root(openResult.value, openTask = openTask.value, openVoiceTick = openVoice.value,
                        openAgendaDecisions = openAgendaDecisions.value,
                        onAgendaDelivered = { tap ->
                            if (openAgendaDecisions.value == tap) openAgendaDecisions.value = null
                        },
                        onRouteChanged = ::onVisibleRoute)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val pending = openAgendaDecisions.value
        if (receivedAgendaTap) {
            // A present key with a null value marks a consumed launch tap.
            outState.putBundle(PENDING_AGENDA_TAP, pending?.toBundle())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Navigation only. Route Done and recording through the private ActionTrampoline. */
    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            ACTION_SHOW -> openVoice.value += 1
            ACTION_SHOW_RESULT -> openResult.value += 1
            ACTION_OPEN_AGENDA_DECISIONS -> {
                // A warm tap supersedes the original launch as well, even after it was consumed.
                receivedAgendaTap = true
                openAgendaDecisions.value = agendaWaitOpen(i)
            }
            ACTION_OPEN_TASK -> i.getStringExtra(EXTRA_TASK)?.let { openTask.value = it + "#" + System.nanoTime() }
        }
    }

    override fun onResume() {
        super.onResume()
        app.repo.refreshStatus()
        app.capture.refreshRecognizer()
        // Termux self-check on every return (echo probe; doctor follows when it answers). Silent unless it fails.
        if (app.runner.termuxInstalled() && app.runner.permissionGranted()) app.repo.probeTermux()
        else app.repo.termux.value = mcc.core.termux.TermuxSetup.status(
            if (!app.runner.termuxInstalled()) mcc.core.termux.TermuxSetup.State.NOT_INSTALLED else mcc.core.termux.TermuxSetup.State.NO_PERMISSION)
        askRunPermissionOnLocalRoute()
        app.exec.checkNotifications()   // waiting_user items (mcc-notify-1), one notification each, no service
        if (app.recordRequest.getAndSet(false)) { openVoice.value += 1; record() }   // widget tap (via ActionTrampoline): start only once we are visible
    }

    private fun onVisibleRoute(route: String?) {
        visibleRoute = route
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) askRunPermissionOnLocalRoute()
    }

    private fun askRunPermissionOnLocalRoute() {
        if (visibleRoute == null || visibleRoute == mcc.app.ui.screens.OUR_AGENDA_ROUTE || askedRunCmd) return
        if (app.runner.termuxInstalled() && !app.runner.permissionGranted()) requestRunCommandPermission()
    }

    override fun record() {
        val need = buildList {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Manifest.permission.RECORD_AUDIO in need) micLauncher.launch(need.toTypedArray())
        else app.capture.toggleRecording()
    }

    override fun requestRunCommandPermission() {
        if (!app.runner.termuxInstalled()) { app.capture.messages.tryEmit("Install Termux first from F-Droid or GitHub"); return }
        askedRunCmd = true
        runCmdLauncher.launch(TermuxIntentRunner.PERMISSION)
    }

    override fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Show the rings icon on a near-black background in Recents. */
    private fun taskDescription(): ActivityManager.TaskDescription {
        val color = 0xFF0B0C0E.toInt()
        val name = getString(R.string.app_name)
        return if (Build.VERSION.SDK_INT >= 33)
            ActivityManager.TaskDescription.Builder().setLabel(name).setIcon(R.mipmap.ic_launcher).setPrimaryColor(color)
                .setBackgroundColor(color).build()
        else @Suppress("DEPRECATION") ActivityManager.TaskDescription(name, R.mipmap.ic_launcher, color)
    }

    companion object {
        private const val PENDING_AGENDA_TAP = "mcc.pending_agenda_tap"
        const val ACTION_SHOW = "mcc.app.SHOW"
        const val ACTION_SHOW_RESULT = "mcc.app.SHOW_RESULT"
        internal fun agendaWaitOpen(intent: Intent): AgendaWaitOpen {
            require(intent.action == ACTION_OPEN_AGENDA_DECISIONS)
            val qid = intent.getStringExtra(EXTRA_AGENDA_DECISION_QID)?.takeIf(OurAgendaDecisions.qid::matches)
            return AgendaWaitOpen(System.nanoTime(), qid)
        }

        const val ACTION_OPEN_AGENDA_DECISIONS = "mcc.open_agenda_decisions"
        const val EXTRA_AGENDA_DECISION_QID = "mcc.agenda_decision_qid"
        const val ACTION_OPEN_TASK = "mcc.app.OPEN_TASK"
        const val EXTRA_TASK = "task"
    }
}

/** Pop to the start screen instead of restoring the stack being left. */
internal fun goTo(nav: androidx.navigation.NavHostController, route: String) {
    val start = nav.graph.findStartDestination()
    if (start.route == route) {
        if (!nav.popBackStack(start.id, inclusive = false)) nav.navigate(route) { launchSingleTop = true }
        return
    }
    // Return to a section already present below its child screen.
    if (nav.currentDestination?.route != route && nav.popBackStack(route, inclusive = false)) return
    nav.navigate(route) {
        popUpTo(start.id) { saveState = true }
        launchSingleTop = true; restoreState = true
    }
}

/** the whole app UI; [startRoute] lets the UI tests open any screen (null = the normal start) */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Root(openResultTick: Int, startRoute: String? = null, openTask: String? = null, openVoiceTick: Int = 0,
                  openAgendaDecisions: AgendaWaitOpen? = null, onAgendaDelivered: (AgendaWaitOpen) -> Unit = {},
                  onRouteChanged: (String?) -> Unit = {}) {
    val app = LocalApp.current
    val nav = rememberNavController()
    val snack = remember { SnackbarHostState() }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val modules = remember { ModuleRegistry.visible() }
    val sharedAgenda = remember { modules.single { it.id == "agenda" }.copy(title = "Agenda", route = mcc.app.ui.screens.OUR_AGENDA_ROUTE) }
    val bottomTabs = remember { ModuleRegistry.bottom(modules).map { if (it.id == "agenda") sharedAgenda.copy(title = "Agenda") else it } }
    val drawerItems = remember { ModuleRegistry.drawer().map { if (it.id == "agenda") sharedAgenda else it } }
    LaunchedEffect(Unit) {
        // one feed for the three sources, the latest line wins (mcc.app.ui.showLatest)
        launch {
            mcc.app.ui.showLatest(kotlinx.coroutines.flow.merge(app.capture.messages, app.exec.messages, app.repo.notices)) {
                snack.currentSnackbarData?.dismiss(); snack.showSnackbar(it)
            }
        }
        // The latest undo snackbar replaces any earlier one.
        launch {
            mcc.app.ui.showLatest(kotlinx.coroutines.flow.merge(app.exec.undo, app.capture.undoMessages)) { u ->
                snack.currentSnackbarData?.dismiss()
                val r = snack.showSnackbar(u.text, actionLabel = u.actionLabel, duration = SnackbarDuration.Long)
                if (r == SnackbarResult.ActionPerformed) mcc.app.ui.RestoreGate.request(u.text, u.action)
            }
        }
    }
    mcc.app.ui.RestoreGateDialog()   // Confirmation dialog for restoring items.
    // a cold start from a notification sets the route before NavHost has its graph; wait for the first entry
    LaunchedEffect(startRoute) { if (startRoute != null) { nav.currentBackStackEntryFlow.first(); if (!mcc.app.ui.screens.openRoute(nav, startRoute)) mcc.app.ui.screens.push(nav, startRoute) } }
    LaunchedEffect(openVoiceTick) { if (openVoiceTick > 0) { nav.currentBackStackEntryFlow.first(); goTo(nav, "voice") } }
    LaunchedEffect(openTask) { openTask?.substringBefore('#')?.let { nav.currentBackStackEntryFlow.first(); mcc.app.ui.screens.push(nav, Screens.task(it), single = true) } }
    LaunchedEffect(openAgendaDecisions) {
        if (openAgendaDecisions != null) {
            nav.currentBackStackEntryFlow.first()
            val route = mcc.core.ui.BoardRoutes.DECISIONS
            if (nav.currentDestination?.route != route) mcc.app.ui.screens.push(nav, route, single = true)
            val entry = nav.currentBackStackEntry ?: return@LaunchedEffect
            if (entry.destination.route != route) return@LaunchedEffect
            entry.savedStateHandle[AgendaWaitOpen.STATE_KEY] = openAgendaDecisions.toBundle()
            onAgendaDelivered(openAgendaDecisions)
        }
    }
    LaunchedEffect(openResultTick) { if (openResultTick > 0) { nav.currentBackStackEntryFlow.first(); mcc.app.ui.screens.push(nav, Screens.RESULT_ROUTE, single = true) } }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    mcc.app.programs.ProgramMenu.Host(route)
    LaunchedEffect(route) { app.vault.onRoute(route); onRouteChanged(route) }   // Lock outside idea screens.
    // Hide both bars in full-screen DoT.
    val fullBleed = mcc.core.dot.DotChrome.fullBleed(route) || route in setOf(Screens.DIGITAL_PLATE_ROUTE, "project/tarelka", "project/tarelka_core")
    val current = if (route == sharedAgenda.route) sharedAgenda else ModuleRegistry.byRoute(route, modules)
    val title = current?.title ?: ModuleRegistry.PRODUCTS.firstOrNull { it.route == route }?.title ?: when {
        route == Screens.RESULT_ROUTE -> "Last recording"
        route == Screens.SAFE_ROUTE -> "Vault"
        route?.startsWith("idea/") == true -> "Idea"
        route?.startsWith("task/") == true -> "Task"
        route?.startsWith("card/") == true -> "Meaning card"
        else -> stringResource(R.string.app_name)
    }
    // the theme's living background lies under the whole app, the screens over it; the focus
    // screen paints the whole window itself, so nothing is drawn or moved under it
    mcc.app.ui.theme.LivingBackdrop(covered = fullBleed) {
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = route != sharedAgenda.route || drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surface) {
                Row(Modifier.padding(start = 20.dp, top = 20.dp, bottom = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RingsLogo(Modifier.size(44.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.app_role), style = MaterialTheme.typography.bodyMedium)
                        Text(mcc.app.programs.Language.text("by Navigational Cybernetics"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Allow the user to collapse the panel using the button or Back.
                    androidx.compose.material3.FilledTonalIconButton(onClick = { scope.launch { drawer.close() } },
                                                                     modifier = Modifier.testTag("drawer_close")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, mcc.app.programs.Language.text("Collapse menu"))
                    }
                }
                // Respect screen-specific Back handlers before exiting the app.
                androidx.activity.compose.BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                // the menu scrolls; with the products under the divider it no longer fits a small screen
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    drawerItems.forEach { m ->
                        NavigationDrawerItem(
                            label = { Text(mcc.app.programs.Language.text(m.title)) },
                            icon = { Icon(Screens.icon(m), contentDescription = null, tint = Screens.tint(m)) },
                            selected = route == m.route || ModuleRegistry.HUB[route] == m.id,
                            onClick = {
                                scope.launch { drawer.close() }
                                goTo(nav, m.route)
                            },
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    }
                    // Installed programs and built-in tools appear below the picker.
                    HorizontalDivider(Modifier.padding(vertical = 8.dp).testTag("drawer_products"))
                    NavigationDrawerItem(
                        label = { Text(mcc.app.programs.Language.text("Choose programs")) },
                        icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        selected = false,
                        onClick = {
                            scope.launch {
                                drawer.close()
                                mcc.app.programs.ProgramMenu.visible = true
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp).testTag("program_picker")
                    )
                    ModuleRegistry.PRODUCTS.forEach { p ->
                        if (p.id == "files" || p.id == "dot" || mcc.app.programs.ProgramMenu.installed(p.id)) NavigationDrawerItem(
                            label = { Text(mcc.app.programs.Language.text(p.title)) },
                            // Use the section icon for integrated products such as the file manager.
                            icon = {
                                val module = ModuleRegistry.DEFAULT.firstOrNull { it.id == p.id }
                                Icon(when { module != null -> Screens.icon(module); p.id == "vault" -> Icons.Filled.Lock; else -> Icons.Filled.CenterFocusStrong },
                                     contentDescription = null)
                            },
                            selected = route == p.route,
                            onClick = {
                                scope.launch { drawer.close() }
                                if (p.route == Screens.DOT_ROUTE) mcc.app.ui.screens.push(nav, Screens.DOT_ROUTE)
                                else if (p.route == Screens.DIGITAL_PLATE_ROUTE)
                                    mcc.app.ui.screens.push(nav, Screens.DIGITAL_PLATE_ROUTE)
                                else if (p.route.startsWith("project/")) mcc.app.ui.screens.push(nav, p.route, single = true)
                                else if (ModuleRegistry.DEFAULT.any { it.route == p.route }) goTo(nav, p.route)
                                else mcc.app.ui.screens.openRoute(nav, p.route)
                            },
                            modifier = Modifier.padding(horizontal = 12.dp).testTag("drawer_" + p.id),
                        )
                    }
                }
            }
        },
    ) {
        Scaffold(
            // while the background shows through, the page itself and the top bar are not painted (Tokens.Page)
            containerColor = mcc.app.ui.theme.Tokens.Page, contentColor = MaterialTheme.colorScheme.onBackground,
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                if (!fullBleed) mcc.app.ui.components.MccBottomBar(bottomTabs, if (route == sharedAgenda.route) sharedAgenda.id else ModuleRegistry.tabFor(route)) { m ->
                    goTo(nav, m.route)
                }
            },
            topBar = {
                if (!fullBleed) TopAppBar(
                    title = { if (route in mcc.app.ui.screens.AGENDA_TABS) mcc.app.ui.screens.AgendaTabs(route!!, nav) else Text(mcc.app.programs.Language.text(title)) },
                    navigationIcon = {
                        if (ModuleRegistry.showBack(route, nav.previousBackStackEntry != null, mcc.app.ui.screens.AGENDA_TABS,
                                prevRoute = nav.previousBackStackEntry?.destination?.route,
                                moved = entry?.savedStateHandle?.get<Boolean>(mcc.app.ui.screens.MOVED_KEY) == true))
                            IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, mcc.app.programs.Language.text("Back")) }
                        else IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Filled.Menu, mcc.app.programs.Language.text("Menu")) }
                    },
                    actions = {
                        // the shared Agenda has its own card (our-agenda) now, so its “?” is shown like on every screen
                        val hid = mcc.app.ui.screens.helpIdFor(app, route)
                        IconButton(onClick = { app.v080.openHelp(hid) }) {
                            Icon(Icons.Filled.Info, mcc.app.programs.Language.text("Help") + " · " + mcc.app.programs.Language.text(app.v080.help.byId(hid)?.title ?: title))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = mcc.app.ui.theme.Tokens.Page),
                )
            },
        ) { pad ->
            val rev by app.settings.rev.collectAsState()
            val zone = remember(rev) { mcc.core.time.MccTime.zone(app.settings.timezone) }
            CompositionLocalProvider(mcc.app.ui.screens.LocalZone provides zone) {
            val launchRoute = remember { if (startRoute != null || openTask != null || openResultTick > 0 || openVoiceTick > 0) "voice" else sharedAgenda.route }
            NavHost(nav, startDestination = launchRoute, modifier = Modifier.padding(if (fullBleed) androidx.compose.foundation.layout.PaddingValues(0.dp) else pad)) {
                composable(Screens.OUR_AGENDA_ROUTE) { mcc.app.ui.screens.OurAgendaScreen(nav) }
                modules.forEach { m -> composable(m.route) { Screens.Content(m, nav) } }
                composable(Screens.RESULT_ROUTE) { CaptureResultScreen(nav) }
                composable(Screens.DOT_ROUTE) { mcc.app.ui.screens.DotScreen(nav) }
                composable(Screens.DIGITAL_PLATE_ROUTE) {
                    mcc.app.programs.ProgramMenu.Require("digital_plate") { mcc.app.ui.screens.DigitalPlateScreen(onBack = { nav.popBackStack() }) }
                }
                composable("project/tarelka") {
                    mcc.app.programs.ProgramMenu.Require("tarelka") { mcc.app.ui.screens.DigitalPlateScreen(mcc.app.ui.screens.PlateEdition.PLATE) { nav.popBackStack() } }
                }
                composable("project/tarelka_core") {
                    mcc.app.programs.ProgramMenu.Require("tarelka_core") { mcc.app.ui.screens.DigitalPlateScreen(mcc.app.ui.screens.PlateEdition.CORE) { nav.popBackStack() } }
                }
                composable("project/klavish") { mcc.app.programs.ProgramMenu.Require("klavish") { mcc.app.ui.screens.TypingProjectScreen() } }
                ModuleRegistry.CORE_PROJECTS.forEach { project ->
                    composable(project.route) { mcc.app.programs.ProgramMenu.Require(project.id) { mcc.app.ui.screens.CoreProjectScreen(project.id) } }
                }
                composable(Screens.IDEA_ROUTE) { e -> mcc.app.ui.screens.VaultGateScreen { IdeaDetailScreen(e.arguments?.getString("id").orEmpty(), nav) } }
                composable(Screens.TASK_ROUTE) { e -> TaskDetailScreen(e.arguments?.getString("id").orEmpty(), nav) }
                composable(Screens.CARD_ROUTE) { e -> mcc.app.ui.screens.CardScreen(e.arguments?.getString("id").orEmpty(), nav) }
            }
            mcc.app.ui.screens.HelpDialog(nav)
            }
        }
    }
    }
}
