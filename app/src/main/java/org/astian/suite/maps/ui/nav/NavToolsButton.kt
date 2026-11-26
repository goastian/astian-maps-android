package org.astian.suite.maps.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.astian.suite.maps.R
import org.astian.suite.maps.ui.AstianMenu
import org.astian.suite.maps.ui.dpadHighlight
import org.astian.suite.maps.ui.icons.Sym
import org.astian.suite.maps.ui.item

@Composable
internal fun NavToolsButton(
    inOverview: Boolean,
    onOverview: () -> Unit,
    onSearch: () -> Unit,
    onRoutes: (() -> Unit)?,
    onReport: (() -> Unit)?,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        NavFab(onClick = { open = !open }, modifier = Modifier.dpadHighlight(CircleShape)) {
            Icon(Sym.MoreVert, contentDescription = stringResource(R.string.place_more_options))
        }
        AstianMenu(expanded = open, onDismissRequest = { open = false }) {
            if (onRoutes != null) item(stringResource(R.string.nav_routes_button), Sym.AltRoute) {
                open = false; onRoutes()
            }
            item(stringResource(if (inOverview) R.string.mapscreen_recenter else R.string.nav_overview),
                if (inOverview) Sym.ZoomInMap else Sym.ZoomOutMap) { open = false; onOverview() }
            item(stringResource(R.string.place_search_along_route), Sym.Search) { open = false; onSearch() }
            if (onReport != null) item(stringResource(R.string.community_report), Sym.NotificationsActive) {
                open = false; onReport()
            }
        }
    }
}
