package org.astian.suite.maps.ui.map

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.astian.suite.maps.R
import org.astian.suite.maps.core.model.TravelMode
import org.astian.suite.maps.core.nav.NavigationRouteChoices
import org.astian.suite.maps.ui.formatDistance
import org.astian.suite.maps.ui.formatDuration
import org.astian.suite.maps.ui.icons.Sym

enum class NavRoutesMessage { NONE, UNAVAILABLE, STALE }

/** Measured by the existing ETA bar; keeps the controls above it at any font size. */
internal object NavRouteBounds { val barTopPx = mutableIntStateOf(0) }

/** Map controls only: guidance keeps running while choices are drawn. */
@Composable
internal fun BoxScope.NavRouteControls(state: MapUiState, vm: MapViewModel) {
    if (!state.navigating || state.arrived || state.travelMode != TravelMode.DRIVE ||
        (state.replaying && !state.demoDriving) || state.showSteps || state.editingStops ||
        state.results.isNotEmpty() || org.astian.suite.maps.ui.PipMode.active.value) return
    val foreground by org.astian.suite.maps.ui.AppVisibility.foreground.collectAsState()
    val current by rememberUpdatedState(state)
    LaunchedEffect(state.navRoutesOpen, foreground, state.activeRoute?.polyline) {
        if (!state.navRoutesOpen || !foreground) return@LaunchedEffect
        if (current.navRouteChoices.isEmpty()) vm.refreshNavRoutes(automatic = true)
        while (true) {
            delay(NavigationRouteChoices.REFRESH_MS)
            if (!current.navPaused) vm.refreshNavRoutes(automatic = true)
        }
    }
    BackHandler(enabled = state.navRoutesOpen) { vm.toggleNavRoutes() }
    val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val height = LocalView.current.height
    val barClearance = with(LocalDensity.current) {
        if (NavRouteBounds.barTopPx.intValue>0) (height-NavRouteBounds.barTopPx.intValue).coerceAtLeast(0).toDp() else 100.dp
    }
    val label = stringResource(R.string.nav_routes_button)
    val active = stringResource(if (state.navRoutesOpen) R.string.nav_routes_shown else R.string.nav_routes_hidden)
    val alternateCount = state.navRouteChoices.size - if (state.navCurrentChoice>=0) 1 else 0
    val detail = when {
        state.navRoutesLoading -> stringResource(R.string.nav_routes_searching)
        state.navRoutesMessage == NavRoutesMessage.UNAVAILABLE -> stringResource(R.string.nav_routes_unavailable)
        state.navRoutesMessage == NavRoutesMessage.STALE -> stringResource(R.string.nav_routes_stale)
        state.navRoutesOpen && state.navRoutesCheckedAtMs>0 && alternateCount == 0 -> stringResource(R.string.nav_routes_no_alternatives)
        state.navRoutesOpen -> stringResource(R.string.nav_routes_choose_on_map)
        else -> null
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.align(if (landscape) Alignment.BottomEnd else Alignment.BottomCenter)
            .padding(start = 16.dp, end = 88.dp,
                bottom = if (landscape) 20.dp else barClearance+124.dp)
            .widthIn(max = 340.dp),
    ) {
        if (detail!=null) Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer,
            shadowElevation = 2.dp) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(detail, style = MaterialTheme.typography.labelMedium)
                if (state.navRoutesOpen && state.navRoutesCheckedAtMs>0 && !state.navRoutesLoading) {
                    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
                    Text(stringResource(R.string.road_alerts_checked, ((now-state.navRoutesCheckedAtMs)/1_000).coerceAtLeast(0).toInt()),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = vm::toggleNavRoutes, enabled = !state.navPaused,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = if (state.navRoutesOpen)
                    MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
                contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 48.dp).semantics { stateDescription = active }) {
                Icon(if (state.navRoutesOpen) Sym.Close else Sym.AltRoute, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp)); Text(label)
            }
            FilledTonalButton(onClick = vm::findOptimalNavRoute, enabled = !state.navRoutesLoading && !state.navPaused,
                contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                if (state.navRoutesLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Sym.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.nav_routes_optimal), style = MaterialTheme.typography.labelLarge, maxLines = 2)
            }
        }
    }
}

/** Indices stay aligned with the immutable batch used by NavSession for a validated handoff. */
internal fun navRouteAlternates(state: MapUiState) = if (!state.navRoutesOpen) emptyList() else
    state.navRouteChoices.mapIndexedNotNull { i, r -> if (i == state.navCurrentChoice) null else i to r.polyline }

@Composable
internal fun navRouteBubbles(state: MapUiState): List<RouteBubble> {
    if (!state.navRoutesOpen) return emptyList()
    val traffic = stringResource(R.string.nav_routes_with_traffic)
    val estimate = stringResource(R.string.nav_routes_without_traffic)
    return remember(state.navRouteChoices, state.navCurrentChoice, traffic, estimate) {
        val points = RouteBubblePoints.of(state.navRouteChoices.map { it.polyline })
        state.navRouteChoices.mapIndexedNotNull { i, route ->
            if (i == state.navCurrentChoice) return@mapIndexedNotNull null
            val at = points[i] ?: return@mapIndexedNotNull null
            RouteBubble(index = i, at = at, label = formatDuration(route.durationInTrafficSeconds ?: route.durationSeconds),
                selected = false, sub = "${formatDistance(route.distanceMeters)} · ${if (route.hasLiveTraffic) traffic else estimate}")
        }
    }
}
