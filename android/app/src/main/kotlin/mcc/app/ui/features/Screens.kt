package mcc.app.ui.features

import androidx.compose.material.icons.Icons
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavHostController
import mcc.app.ui.screens.HomeScreen
import mcc.app.ui.screens.IdeasScreen
import mcc.app.ui.screens.ProfileScreen
import mcc.app.ui.screens.StorageScreen
import mcc.app.ui.screens.TasksScreen
import mcc.app.ui.screens.VocabScreen
import mcc.core.ui.AppModule

/**
 * Screens for the modules of mcc.core.ui.ModuleRegistry (the navigation drawer). A new section = one registry
 * entry + one branch here. Anything that needs delivery, signing or completion goes through mcc.core.ports
 * (Coura / Meta-Coura / Ledger), never through a screen.
 */
object Screens {
    const val RESULT_ROUTE = "result"
    /** Shared board route for navigation, help and Back. */
    const val OUR_AGENDA_ROUTE = "our-agenda"
    /** DoT focus screen. */
    const val DOT_ROUTE = "dot"
    internal const val DIGITAL_PLATE_ROUTE = "digital-plate"
    /** Vault includes Ideas and has its own bottom tab. */
    const val SAFE_ROUTE = "safe"
    const val IDEA_ROUTE = "idea/{id}"
    fun idea(id: String) = "idea/" + android.net.Uri.encode(id)
    const val TASK_ROUTE = "task/{id}"
    fun task(id: String) = "task/" + android.net.Uri.encode(id)
    /** the meaning card of one record (MCC 3.1.9 mcc-card-1) */
    const val CARD_ROUTE = "card/{id}"
    fun card(id: String) = "card/" + android.net.Uri.encode(id)

    /** icon and muted colour come from the single tokens file */
    fun icon(m: AppModule): ImageVector = mcc.app.ui.theme.Tokens.module(m.id).icon
    fun tint(m: AppModule): androidx.compose.ui.graphics.Color = mcc.app.ui.theme.Tokens.module(m.id).color

    @Composable
    fun Content(m: AppModule, nav: NavHostController) = when (m.id) {
        "voice" -> HomeScreen(nav)
        // “Agenda” = Agenda / Task list / Handoffs (tabs in the top bar switch routes)
        "tasks" -> TasksScreen(nav)
        "agenda" -> mcc.app.ui.screens.AgendaScreen(nav)
        "ideas" -> mcc.app.ui.screens.VaultGateScreen { IdeasScreen(nav) }
        // one vault - its password opens “Vault”, and “Ideas” inside it does not ask again
        "safe" -> mcc.app.ui.screens.SafeScreen(nav)
        "vocab" -> VocabScreen()
        "files" -> mcc.app.ui.screens.FilesHub()
        "trash" -> mcc.app.ui.screens.TrashHub()
        "models" -> mcc.app.ui.screens.ModelsScreen()
        "help" -> mcc.app.ui.screens.HelpHub()
        "settings" -> mcc.app.ui.screens.SettingsHub(nav)
        "connectors" -> mcc.app.ui.screens.ConnectorsScreen()
        "handoffs" -> mcc.app.ui.screens.HandoffsScreen(nav)
        // the screens the board “Agenda” leads to (mcc.core.ui.BoardRoutes), each in its own file
        "board_decisions" -> mcc.app.ui.screens.BoardDecisionsScreen(nav)
        "board_hands" -> mcc.app.ui.screens.BoardHandsScreen(nav)
        "board_autoanswer" -> mcc.app.ui.screens.BoardAutoAnswerScreen(nav)
        "board_batch" -> mcc.app.ui.screens.BoardBatchScreen(nav)
        "board_edit" -> mcc.app.ui.screens.BoardEditScreen(nav)
        "board_requests" -> mcc.app.ui.screens.BoardRequestsScreen(nav)
        "board_task" -> mcc.app.ui.screens.BoardTaskScreen(nav)
        "board_step" -> mcc.app.ui.screens.BoardStepScreen(nav)
        "board_automation" -> mcc.app.ui.screens.BoardAutomationScreen(nav)
        else -> mcc.app.ui.screens.ErrorText("“${m.title}” is unavailable")
    }
}
