package org.astian.suite.maps.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.astian.suite.maps.R
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.offline.TripCoverage
import org.astian.suite.maps.offline.TripPlan
import org.astian.suite.maps.offline.TripPreparation
import org.astian.suite.maps.offline.detail
import org.astian.suite.maps.offline.label
import org.astian.suite.maps.offline.spaceLabel
import org.astian.suite.maps.offline.title
import org.astian.suite.maps.ui.AstianDialog

@Composable
internal fun prepareTripBeforeStart(
    route: Route?,
    preparation: TripPreparation,
    onDownloaded: () -> Unit,
    onStart: () -> Unit,
): () -> Unit {
    var open by remember(route?.polyline) { mutableStateOf(false) }
    if (open && route != null) {
        key(route.drawPolyline) {
            TripPreparationDialog(
                route, preparation, onDownloaded,
                onClose = { open = false },
                onStart = { open = false; onStart() },
            )
        }
    }
    return { if (route == null) onStart() else open = true }
}

@Composable
internal fun TripPreparationDialog(
    route: Route,
    preparation: TripPreparation,
    onDownloaded: () -> Unit,
    onClose: () -> Unit,
    onStart: () -> Unit,
) {
    val context = LocalContext.current
    var plan by remember { mutableStateOf<TripPlan?>(null) }
    var download by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(preparation, route.polyline, route.drawPolyline) {
        plan = preparation.check(route)
    }
    LaunchedEffect(download) {
        if (download) {
            failed = !preparation.download(checkNotNull(plan))
            onDownloaded()
            plan = preparation.check(route)
            download = false
        }
    }

    val current = plan
    val canDownload = current?.hasDownloads == true && current.hasSpace && !download
    val startLabel = if (current?.coverage == TripCoverage.FULL || route.offline) R.string.car_go
    else R.string.offline_trip_continue_online
    AstianDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.offline_trip_title),
        confirmText = stringResource(if (canDownload) R.string.offline_trip_download else startLabel),
        onConfirm = if (canDownload) ({ download = true }) else onStart,
        dismissText = stringResource(if (canDownload) startLabel else R.string.offline_trip_close),
        onDismiss = if (canDownload) onStart else onClose,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (current == null) {
                Text(stringResource(R.string.offline_trip_checking))
            } else {
                Text(stringResource(current.coverage.label()), style = MaterialTheme.typography.titleMedium)
                current.components.forEach {
                    Text(stringResource(R.string.offline_trip_component, stringResource(it.title()), it.detail(context)))
                }
                Text(current.spaceLabel(context))
                if (current.components.any { it.hasUncoveredSegments }) Text(stringResource(R.string.offline_trip_uncovered))
                if (!current.hasSpace && current.hasDownloads) Text(stringResource(R.string.offline_trip_storage_low))
            }
            if (download || current == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (download) Text(stringResource(R.string.offline_trip_downloading))
            else if (failed) Text(stringResource(R.string.offline_trip_download_failed))
        }
    }
}
