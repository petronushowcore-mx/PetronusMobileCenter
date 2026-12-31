package mcc.app.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import mcc.app.ui.theme.Tokens
import mcc.core.ui.AppModule

/** The navigation bar uses the section icon and color for each tab and a pill for the selected tab. */
@Composable
fun MccBottomBar(tabs: List<AppModule>, selectedId: String?, onPick: (AppModule) -> Unit) {
    // over a theme's living background the bar is frosted like the panels (Tokens.bar)
    NavigationBar(containerColor = Tokens.bar(Tokens.GraphiteLow), contentColor = Tokens.TextMain, tonalElevation = 0.dp,
        modifier = Modifier.testTag("bottom_bar")) {
        tabs.forEach { m ->
            val tone = Tokens.module(m.id)
            val sel = selectedId == m.id
            NavigationBarItem(
                selected = sel,
                onClick = { onPick(m) },
                icon = { Icon(tone.icon, contentDescription = null, modifier = Modifier.size(24.dp)) },
                // Use the registry’s Home title in both bars.
                label = { Text(mcc.app.programs.Language.text(m.title), maxLines = 1, softWrap = false) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = tone.color, unselectedIconColor = tone.color.copy(alpha = 0.62f),
                    selectedTextColor = Tokens.SteelBright, unselectedTextColor = Tokens.TextDim,
                    indicatorColor = Tokens.GraphiteHighest),
                modifier = Modifier.testTag("tab_" + m.id),
            )
        }
    }
}
