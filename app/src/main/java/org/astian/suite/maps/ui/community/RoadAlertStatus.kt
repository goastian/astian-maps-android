package org.astian.suite.maps.ui.community

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.astian.suite.maps.R
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.distanceTo
import org.astian.suite.maps.ui.formatDistance
import org.astian.suite.maps.ui.map.MapUiState

/** A persistent drive control and an honest first result, including when the car is stopped. */
@Composable
internal fun RoadAlertStatus(state: MapUiState) {
    var expanded by remember(state.navigating) { mutableStateOf(false) }
    if (state.navigating) {
        Surface(onClick = { expanded = true }, shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(org.astian.suite.maps.ui.icons.Sym.NotificationsActive, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.road_alerts_title), style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(org.astian.suite.maps.ui.icons.Sym.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        if (expanded) org.astian.suite.maps.ui.map.BottomPanel(onDismiss = { expanded = false }) {
            Box(Modifier.padding(16.dp)) { RoadAlertDetails(state, onSelected = { expanded = false }) }
        }
    } else RoadAlertDetails(state)
}

@Composable
private fun RoadAlertDetails(state: MapUiState, onSelected: () -> Unit = {}) {
    val context = LocalContext.current
    val enabled = CommunityReports.liveEnabled.value
    val status = CommunityReports.liveStatus.value
    val items = CommunityReports.liveItems.value
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(enabled) { while(enabled) { kotlinx.coroutines.delay(1_000);now=System.currentTimeMillis() } }
    val nearest = remember(items, state.myLocation, now / 30_000) {
        state.myLocation?.let { here -> items.filterNot { it.expired(now) }.minByOrNull { here.distanceTo(LatLng(it.lat,it.lng)) } }
    }
    val title = stringResource(R.string.road_alerts_title)
    val retrySeconds = ((CommunityReports.liveRetryAtMs.value-now+999)/1_000).coerceAtLeast(0).toInt()
    val detail = when {
        !enabled -> stringResource(R.string.road_alerts_disabled)
        items.isNotEmpty() && (status==CommunityReports.LiveStatus.UNAVAILABLE || status==CommunityReports.LiveStatus.CACHED) -> stringResource(R.string.road_alerts_cached)
        items.isNotEmpty() -> pluralStringResource(R.plurals.road_alerts_count, items.size, items.size)
        status == CommunityReports.LiveStatus.LOADING -> stringResource(R.string.road_alerts_loading)
        status == CommunityReports.LiveStatus.UNAVAILABLE -> stringResource(R.string.road_alerts_unavailable)
        else -> stringResource(R.string.road_alerts_empty)
    }
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.6f)), shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Column {
            Row(Modifier.padding(start=16.dp,end=8.dp,top=4.dp,bottom=4.dp), verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(enabled=enabled && status==CommunityReports.LiveStatus.UNAVAILABLE) { CommunityReports.liveRefresh.value++ }) {
                    Text(title,style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.SemiBold)
                    if (enabled && CommunityReports.liveCheckedAtMs.value>0) Text(
                        stringResource(R.string.road_alerts_checked,((now-CommunityReports.liveCheckedAtMs.value)/1_000).coerceAtLeast(0).toInt()),
                        style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(detail,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if (enabled && retrySeconds>0) Text(stringResource(R.string.road_alerts_retry_wait,retrySeconds),
                        style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (enabled && CommunityReports.liveUpdating.value) {
                    CircularProgressIndicator(Modifier.padding(horizontal=8.dp).size(16.dp),strokeWidth=2.dp)
                }
                Switch(checked=enabled,onCheckedChange={ CommunityReports.setLiveEnabled(context,it) },
                    modifier=Modifier.semantics { contentDescription=title })
            }
            if (enabled && nearest!=null && CommunityReports.alert.value==null) {
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.45f))
                Row(Modifier.fillMaxWidth().clickable { CommunityReports.selected.value=nearest; onSelected() }.padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    IncidentBadge(nearest.type,nearest.subtype,40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(CommunityReports.typeLabel(nearest.type)),style=MaterialTheme.typography.titleSmall)
                        TrafficFacts(nearest)
                        Text(nearest.roadName ?: stringResource(R.string.road_alerts_nearby),style=MaterialTheme.typography.bodySmall,
                            color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    state.myLocation?.let { here ->
                        Text(formatDistance(here.distanceTo(LatLng(nearest.lat,nearest.lng))),style=MaterialTheme.typography.labelLarge,
                            modifier=Modifier.padding(start=8.dp))
                    }
                }
            }
        }
    }
}
