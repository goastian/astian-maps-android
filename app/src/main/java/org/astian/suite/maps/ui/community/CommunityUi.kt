package org.astian.suite.maps.ui.community

import kotlinx.coroutines.ensureActive
import androidx.compose.animation.animateContentSize

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.astian.suite.maps.R
import org.astian.suite.maps.core.community.Incident
import org.astian.suite.maps.core.community.IncidentBox
import org.astian.suite.maps.core.community.IncidentType
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.distanceTo
import org.astian.suite.maps.ui.AstianDialog
import org.astian.suite.maps.ui.dpadClickable
import org.astian.suite.maps.ui.dpadHighlight
import org.astian.suite.maps.ui.formatDistance
import org.astian.suite.maps.ui.icons.Sym
import org.astian.suite.maps.ui.map.BottomPanel
import org.astian.suite.maps.ui.map.MapUiState
import org.astian.suite.maps.ui.map.MapViewModel
import org.astian.suite.maps.ui.map.NavChromeEdges
import org.astian.suite.maps.ui.nav.NavFab
import org.astian.suite.maps.ui.rememberDpadAutoFocus
import org.astian.suite.maps.ui.theme.isAppInDarkTheme

/**
 * Everything community reports put over the map, composed once from `MapFloaters`: the fetch and
 * the live stream for the area in view, the consent note, the type picker, a report's card, the
 * Undo after sending, and the heads-up and "Still there?" question while driving.
 */
@Composable
internal fun BoxScope.CommunityHost(state: MapUiState, vm: MapViewModel) {
    val driving = org.astian.suite.maps.ui.DrivingMode.on.value ||
        (state.navigating && state.travelMode == org.astian.suite.maps.core.model.TravelMode.DRIVE)
    androidx.compose.runtime.SideEffect { CommunityReports.driving.value = driving }
    androidx.compose.runtime.DisposableEffect(driving) {
        if (!driving) {
            CommunityReports.leaveDriving()
        }
        onDispose { CommunityReports.leaveDriving() }
    }
    if (!CommunityReports.enabled.value) return
    if (org.astian.suite.maps.ui.PipMode.active.value) return
    ReportsFeed(state, vm)
    if (driving) {
        if (CommunityReports.liveEnabled.value) LiveAlertsFeed(state, vm)
        AheadFeed(state, vm)
    }
    val context = LocalContext.current
    if (CommunityReports.consentAsk.value) {
        AstianDialog(
            onDismissRequest = { CommunityReports.consentAsk.value = false },
            title = stringResource(R.string.community_consent_title),
            confirmText = stringResource(R.string.community_consent_ok),
            onConfirm = { CommunityReports.consent(context) },
            dismissText = stringResource(android.R.string.cancel),
            onDismiss = { CommunityReports.consentAsk.value = false },
            dismissLowEmphasis = true,
            text = { Text(stringResource(R.string.community_consent_body)) },
        )
    }
    if (CommunityReports.pickerOpen.value) ReportPicker(state, vm)
    CommunityReports.selected.value?.let { IncidentCard(it, state, vm) }
    TopSlot(state, vm)
}

/** The area's reports while the app is in front: a list on arrival and after a move, and the
 *  stream for changes in between, reopened when the view leaves the area it covers. Reports
 *  that run out leave on their own, with or without the network. */
@Composable
private fun ReportsFeed(state: MapUiState, vm: MapViewModel) {
    var center by remember { mutableStateOf<LatLng?>(null) }
    val live by androidx.compose.runtime.rememberUpdatedState(state)
    LaunchedEffect(Unit) {
        while (true) {
            org.astian.suite.maps.ui.AppVisibility.foreground.first { it }
            CommunityReports.pruneExpired()
            val s = live
            val here = if (s.navigating || org.astian.suite.maps.ui.DrivingMode.on.value) s.myLocation ?: vm.viewCenter() else vm.viewCenter()
            if (here != null) {
                center = here
                CommunityReports.refresh(vm, here)
            }
            delay(5_000)
        }
    }
    var followBox by remember { mutableStateOf<IncidentBox?>(null) }
    val now = center
    if (now != null) {
        val inner = IncidentBox.around(now.lat, now.lng, CommunityReports.FETCH_HALF_DEG)
        if (followBox?.contains(inner) != true) followBox = IncidentBox.around(now.lat, now.lng, CommunityReports.FETCH_HALF_DEG * 2)
    }
    val box = followBox ?: return
    val foreground by org.astian.suite.maps.ui.AppVisibility.foreground.collectAsState()
    if (!foreground) return
    LaunchedEffect(box) {
        while (true) {
            try {
                if (!vm.incidents.supportsStream) {
                    vm.incidentFeed.follow(box).collect { event ->
                        when (event) {
                            org.astian.suite.maps.core.community.SupabaseIncidentFeed.Event.Connected -> {
                                CommunityReports.realtimeConnected.value = true
                                vm.viewCenter()?.let { CommunityReports.refresh(vm,it,force=true) }
                            }
                            is org.astian.suite.maps.core.community.SupabaseIncidentFeed.Event.Changed -> {
                                if (event.removed) CommunityReports.remove(event.incident.id) else CommunityReports.upsert(event.incident)
                            }
                            is org.astian.suite.maps.core.community.SupabaseIncidentFeed.Event.Removed -> CommunityReports.remove(event.id)
                        }
                    }
                } else {
                    vm.incidents.follow(box).collect { change ->
                        if (change.removed) CommunityReports.remove(change.incident.id) else CommunityReports.upsert(change.incident)
                    }
                }
            } catch (cancelled:kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_:Exception) {
                CommunityReports.realtimeConnected.value = false
            } finally {
                CommunityReports.realtimeConnected.value = false
            }
            delay(5_000)
        }
    }
}

/** Reuses the active drive's page; failures retry with bounded backoff. */
@Composable
private fun LiveAlertsFeed(state: MapUiState, vm: MapViewModel) {
    val foreground by org.astian.suite.maps.ui.AppVisibility.foreground.collectAsState()
    val allowed = foreground && !org.astian.suite.maps.ui.GoogleFree.on.value
    val live by androidx.compose.runtime.rememberUpdatedState(state)
    val refresh by androidx.compose.runtime.rememberUpdatedState(CommunityReports.liveRefresh.value)
    LaunchedEffect(allowed) {
        try {
            android.util.Log.d("AstianWeb","road-alerts: allowed=$allowed foreground=$foreground privacyMode=${org.astian.suite.maps.ui.GoogleFree.on.value}")
            if (!allowed) {
                CommunityReports.liveStatus.value = CommunityReports.LiveStatus.UNAVAILABLE
                return@LaunchedEffect
            }
            var lastAttempt = 0L
            var lastRefresh = refresh
            var failures = 0
            var lastCenter: LatLng? = null
            var restored = false
            while (true) {
                val here = live.myLocation ?: vm.viewCenter()
                if (!restored && here != null) {
                    restored = true
                    val saved = vm.roadAlerts.cached(IncidentBox.around(here.lat, here.lng, 0.04))
                    if (saved != null) {
                        CommunityReports.liveItems.value = saved.items
                        CommunityReports.liveCheckedAtMs.value = saved.checkedAtMs
                        CommunityReports.liveStatus.value = CommunityReports.LiveStatus.CACHED
                    } else CommunityReports.liveCheckedAtMs.value = 0L
                }
                val retryAt = vm.roadAlerts.retryAtMs
                CommunityReports.liveRetryAtMs.value = retryAt
                val waiting = System.currentTimeMillis() < retryAt
                if (waiting) CommunityReports.liveStatus.value = CommunityReports.LiveStatus.UNAVAILABLE
                val now = android.os.SystemClock.elapsedRealtime()
                val previous = lastCenter
                val moved = if (here != null && previous != null) previous.distanceTo(here) else Double.MAX_VALUE
                val interval = org.astian.suite.maps.core.traffic.RoadAlertTiming.intervalMs(failures)
                if (!waiting && here != null && (lastAttempt == 0L || refresh != lastRefresh || now-lastAttempt >= interval ||
                        (failures == 0 && moved > 1_000 && now-lastAttempt >= 10_000))) {
                    lastAttempt = now
                    lastRefresh = refresh
                    lastCenter = here
                    if (CommunityReports.liveItems.value.isEmpty()) CommunityReports.liveStatus.value = CommunityReports.LiveStatus.LOADING
                    CommunityReports.liveUpdating.value = true
                    val result = vm.roadAlerts.fetch(IncidentBox.around(here.lat, here.lng, 0.04))
                    CommunityReports.liveRetryAtMs.value = vm.roadAlerts.retryAtMs
                    lastAttempt = android.os.SystemClock.elapsedRealtime()
                    CommunityReports.liveUpdating.value = false
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    failures = if (result == null) (failures + 1).coerceAtMost(4) else 0
                    if (result != null && CommunityReports.driving.value && CommunityReports.enabled.value) {
                        CommunityReports.liveItems.value = result
                        CommunityReports.liveCheckedAtMs.value = System.currentTimeMillis()
                    }
                    CommunityReports.liveStatus.value = when {
                        result == null -> CommunityReports.LiveStatus.UNAVAILABLE
                        result.isEmpty() -> CommunityReports.LiveStatus.EMPTY
                        else -> CommunityReports.LiveStatus.LIVE
                    }
                }
                delay(250)
            }
        } finally {
            CommunityReports.liveUpdating.value = false
            CommunityReports.liveItems.value = emptyList()
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { vm.roadAlerts.stop() }
        }
    }
}

/** Feeds the car's position to [AheadWatch] on every fix and once a second, and speaks a new
 *  heads-up once. Composed whatever the top slot shows, so the watch never loses its place. */
@Composable
private fun AheadFeed(state: MapUiState, vm: MapViewModel) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            tick++
        }
    }
    val items = CommunityReports.visibleItems
    val route = state.activeRoute?.polyline
    val cumulative = remember(route) { route?.let(org.astian.suite.maps.core.nav.RouteProjection::cumulative) }
    val talking = state.navigating || org.astian.suite.maps.ui.DrivingMode.on.value
    val driving = CommunityReports.driving.value
    LaunchedEffect(state.myLocation, state.myBearing, state.mySpeed, items, tick, driving, route) {
        CommunityReports.noteCourse(state.myBearing, state.mySpeed)
        val relevant = if (state.navigating && route != null && cumulative != null && state.myLocation != null) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                org.astian.suite.maps.core.traffic.LiveRoadAlerts.onRoute(items,route,cumulative,state.myLocation)
            }
        } else items
        val alert = if (!driving) null else CommunityReports.watch.update(
            relevant, state.myLocation, state.myBearing?.toDouble(), state.mySpeed, CommunityReports.mine,
        )
        CommunityReports.alert.value = alert
        if (alert is AheadWatch.Heads && talking && CommunityReports.watch.firstAnnouncement(alert.incident.id)) {
            val label = context.getString(CommunityReports.typeLabel(alert.incident.type))
            val shown = formatDistance(kotlin.math.round(alert.distanceM / 50.0) * 50.0)
            vm.speakIncident(context.getString(R.string.community_ahead_spoken, label, shown))
        }
    }
}

/** The report button: the drive's own round button, with the report glyph in a warm color so
 *  it reads apart from locate and voice. */
@Composable
internal fun ReportFab(modifier: Modifier = Modifier) {
    if (!CommunityReports.enabled.value) return
    val sending = CommunityReports.operations.value["report"]?.phase == CommunityReports.Phase.SENDING
    val label = stringResource(if (sending) R.string.community_sending else R.string.community_report)
    NavFab(
        onClick = { CommunityReports.openPicker() },
        modifier = modifier.dpadHighlight(CircleShape).semantics {
            contentDescription = label
            if (sending) disabled()
        },
    ) {
        if (sending) {
            CircularProgressIndicator(Modifier.size(26.dp), color = REPORT_ACCENT, strokeWidth = 2.dp)
        } else {
            Icon(
                painterResource(R.drawable.ic_incident_report),
                contentDescription = null,
                tint = REPORT_ACCENT,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

private val REPORT_ACCENT = Color(0xFFE8590C)

/** A type's badge: a flat circle in its color with the glyph, the same as its pin on the map. */
@Composable
internal fun IncidentBadge(type: IncidentType, subtype: String?, size: Dp) {
    val accent = CommunityReports.color(type, subtype)
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(accent, androidx.compose.ui.graphics.lerp(accent, Color.Black, 0.22f)))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            drawCircle(Color.White.copy(alpha = 0.28f), radius = this.size.minDimension / 2 - 1.dp.toPx(), style = Stroke(1.dp.toPx()))
            // Fine diagonal relief stays behind the glyph and uses no bitmap resources.
            for (i in -2..5) {
                val x = i * this.size.width / 4
                drawLine(Color.White.copy(alpha = 0.07f), Offset(x, 0f), Offset(x + this.size.width, this.size.height), 1.dp.toPx())
            }
        }
        Icon(
            painterResource(CommunityReports.glyph(type)),
            contentDescription = null,
            tint = CommunityReports.glyphInk(type),
            modifier = Modifier.size(size * 0.56f),
        )
    }
}

/**
 * The picker. The spot and direction are taken when it opens, so a report made while moving
 * lands where the driver saw the thing; stopped in a jam, the course held before stopping is
 * sent. Every type requires an explicit Send after optional detail selection.
 */
@Composable
private fun ReportPicker(state: MapUiState, vm: MapViewModel) {
    val context = LocalContext.current
    var at by remember { mutableStateOf(state.myLocation) }
    val simulatedAtOpen = remember { state.replaying }
    LaunchedEffect(state.myLocation) { if (at == null) at = state.myLocation }
    val locationPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> if (result.values.any { it }) vm.startLocation() }
    val heading = remember { CommunityReports.reportHeading(state.myBearing, state.mySpeed) }
    var chosen by remember { mutableStateOf<IncidentType?>(null) }
    val first = rememberDpadAutoFocus(chosen)
    fun send(type: IncidentType, subtype: String?) {
        if (simulatedAtOpen || state.replaying) return
        val spot = at ?: return
        CommunityReports.report(vm, context, type, subtype, spot, heading)
    }
    BottomPanel(onDismiss = { CommunityReports.pickerOpen.value = false }) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp)) {
            val type = chosen
            Text(
                if (type == null) stringResource(R.string.community_what) else stringResource(CommunityReports.typeLabel(type)),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(if (at == null) R.string.community_no_fix else R.string.community_where_now),
                style = MaterialTheme.typography.bodyMedium,
                color = if (at == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
            )
            if (state.replaying) Text(stringResource(R.string.community_simulation_read_only), style=MaterialTheme.typography.bodyMedium,
                color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(bottom=12.dp))
            if (at == null) {
                Button(onClick = {
                    val granted = androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                        androidx.core.content.ContextCompat.checkSelfPermission(context,android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (granted) vm.startLocation() else locationPermission.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { Text(stringResource(R.string.community_get_location)) }
            }
            if (type == null) {
                IncidentType.entries.chunked(3).forEachIndexed { row, types ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        types.forEachIndexed { i, t ->
                            val shape = RoundedCornerShape(12.dp)
                            Column(
                                Modifier
                                    .weight(1f)
                                    .then(if (row == 0 && i == 0) Modifier.focusRequester(first) else Modifier)
                                    .clip(shape)
                                    .dpadHighlight(shape)
                                    .dpadClickable(enabled = at != null) {
                                        chosen = t
                                    }
                                    .padding(vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                IncidentBadge(t, null, 56.dp)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    stringResource(CommunityReports.typeLabel(t)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            } else {
                DetailStep(type, first, onPick = { send(type, it) }, onBack = { chosen = null }, canSend = !simulatedAtOpen && !state.replaying)
            }
        }
    }
}

/** Optional detail selection, followed by an explicit Send. */
@Composable
private fun DetailStep(type: IncidentType, first: FocusRequester, onPick: (String?) -> Unit, onBack: () -> Unit, canSend: Boolean) {
    var selectedSubtype by remember(type) { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
        IncidentBadge(type, null, 40.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(R.string.community_detail_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
    type.subtypes.forEachIndexed { i, sub ->
        val shape = RoundedCornerShape(12.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .then(if (i == 0) Modifier.focusRequester(first) else Modifier)
                .clip(shape)
                .background(if (selectedSubtype == sub) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                .dpadHighlight(shape)
                .dpadClickable { selectedSubtype = sub }
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (type == IncidentType.CONGESTION) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(CommunityReports.jamColor(sub)))
                Spacer(Modifier.width(12.dp))
            }
            Text(
                CommunityReports.subtypeLabel(sub)?.let { stringResource(it) } ?: sub,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack, modifier = Modifier.dpadHighlight(CircleShape)) {
            Text(stringResource(R.string.community_back))
        }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = { onPick(selectedSubtype) },
            enabled = canSend,
            contentPadding = PaddingValues(start = 12.dp, end = 20.dp),
            modifier = Modifier.height(48.dp).dpadHighlight(CircleShape),
        ) {
            Icon(painterResource(R.drawable.ic_incident_report),contentDescription=null,modifier=Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.community_send), style = MaterialTheme.typography.titleSmall)
        }
    }
}

/** Answers are only offered this close to a report: a vote is someone who saw the spot. */
private const val VOTE_NEAR_M = 1_500.0

/** A report's card: what, where, when, how sure, and the two answers when the driver is near. */
@Composable
private fun IncidentCard(incident: Incident, state: MapUiState, vm: MapViewModel) {
    val context = LocalContext.current
    val first = rememberDpadAutoFocus(incident.id)
    val me = state.myLocation
    val external = incident.source == org.astian.suite.maps.core.traffic.LiveRoadAlerts.SOURCE
    val near = !state.replaying && !external && me != null && me.distanceTo(LatLng(incident.lat, incident.lng)) <= VOTE_NEAR_M &&
        incident.id !in CommunityReports.mine
    BottomPanel(onDismiss = { CommunityReports.selected.value = null }) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IncidentBadge(incident.type, incident.subtype, 48.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(title(incident), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    TrafficFacts(incident)
                    incident.roadName?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(details(incident, me), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(16.dp))
            if (near || CommunityReports.voting(incident.id) != null) {
                AnswerRow(incident, vm, first) { present ->
                    CommunityReports.vote(vm, context, incident, present)
                }
            } else if (!external) {
                Text(
                    stringResource(R.string.community_vote_near),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** "Not there" and "Still there" as the theme's own outlined and filled buttons, wide and tall
 *  enough to hit at a glance. A jam asks whether traffic is still slow. */
@Composable
private fun AnswerRow(incident: Incident, vm: MapViewModel, first: FocusRequester? = null, onAnswer: (Boolean) -> Unit) {
    if (vm.state.value.replaying) {
        Text(stringResource(R.string.community_simulation_read_only),style=MaterialTheme.typography.bodyMedium)
        return
    }
    val operation = CommunityReports.voting(incident.id)
    if (operation != null) {
        OperationFeedback(operation, vm)
        return
    }
    val jam = incident.type == IncidentType.CONGESTION
    val shape = RoundedCornerShape(14.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { onAnswer(false) },
            shape = shape,
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.weight(1f).height(52.dp).dpadHighlight(shape),
        ) {
            Icon(Sym.Close, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (jam) R.string.community_jam_no else R.string.community_gone), maxLines = 1)
        }
        Button(
            onClick = { onAnswer(true) },
            shape = shape,
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                .then(if (first != null) Modifier.focusRequester(first) else Modifier)
                .dpadHighlight(shape),
        ) {
            Icon(Sym.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (jam) R.string.community_jam_yes else R.string.community_still_there), maxLines = 1)
        }
    }
}

@Composable
private fun title(incident: Incident): String {
    val type = stringResource(CommunityReports.typeLabel(incident.type))
    val sub = incident.subtype?.let { CommunityReports.subtypeLabel(it) }?.let { stringResource(it) }
    return if (sub != null) "$type · $sub" else type
}

@Composable
private fun ago(atMs: Long): String {
    val minutes = ((System.currentTimeMillis() - atMs) / 60_000L).coerceAtLeast(0)
    return when {
        minutes < 1 -> stringResource(R.string.community_ago_now)
        minutes < 60 -> stringResource(R.string.community_ago_min, minutes.toInt())
        else -> stringResource(R.string.community_ago_hours, (minutes / 60).toInt())
    }
}

@Composable
private fun details(incident: Incident, me: LatLng?): String {
    val confirmed = incident.lastConfirmedAtMs?.let {
        stringResource(R.string.community_confirmed_ago, ago(it).replaceFirstChar { c -> c.lowercase() })
    } ?: if (incident.confirmations == 0) stringResource(R.string.community_unconfirmed)
    else pluralStringResource(R.plurals.community_confirmations, incident.confirmations, incident.confirmations)
    val away = me?.let { formatDistance(it.distanceTo(LatLng(incident.lat, incident.lng))) }
    return listOfNotNull(ago(incident.createdAtMs), confirmed, away).joinToString(" · ")
}

/**
 * The slot under the search bar, or under the turn card in a drive: the Undo after a report, else
 * the report ahead while driving, which turns into "Still there?" 200 m before it.
 */
@Composable
private fun BoxScope.TopSlot(state: MapUiState, vm: MapViewModel) {
    if (state.navigating && (state.showSteps || state.editingStops || state.results.isNotEmpty())) return
    val context = LocalContext.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val landscape = state.navigating && configuration.screenWidthDp > configuration.screenHeightDp
    val top = if (state.navigating && NavChromeEdges.bannerBottomPx > 0) {
        with(density) { NavChromeEdges.bannerBottomPx.toDp() } + 8.dp
    } else null
    val modifier = Modifier
        .align(if (landscape) Alignment.TopStart else Alignment.TopCenter)
        .then(if (landscape) Modifier.width(org.astian.suite.maps.ui.map.sidePanelWidth())
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start)) else Modifier)
        .then(if (top != null) Modifier.offset { IntOffset(0, top.roundToPx()) } else Modifier.statusBarsPadding().padding(top = 72.dp))
        .padding(horizontal = 12.dp)
        .widthIn(max = 480.dp)
        .fillMaxWidth()

    val sent = CommunityReports.lastSent.value
    val withdrawal = sent?.let { CommunityReports.withdrawing(it.incident.id) }
    LaunchedEffect(sent, withdrawal) {
        if (sent != null && withdrawal == null) {
            delay((UNDO_MS - (System.currentTimeMillis() - sent.atMs)).coerceAtLeast(0))
            if (CommunityReports.lastSent.value === sent) CommunityReports.lastSent.value = null
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (CommunityReports.driving.value && !state.navRoutesOpen && CommunityReports.alert.value == null &&
            sent == null && CommunityReports.operations.value.values.none { it.visible }) {
            RoadAlertStatus(state)
        }
        CommunityReports.operations.value.values.filter { operation ->
            operation.visible && when (val action = operation.action) {
                is CommunityReports.Action.Report -> operation.phase != CommunityReports.Phase.CONFIRMED || sent?.withdrawToken == null
                is CommunityReports.Action.Vote -> CommunityReports.selected.value?.id != action.incident.id &&
                    CommunityReports.alert.value?.incident?.id != action.incident.id
                is CommunityReports.Action.Withdraw -> true
            }
        }.forEach { operation ->
            SlotCard(Modifier.fillMaxWidth()) {
                Box(Modifier.padding(12.dp)) { OperationFeedback(operation, vm) }
            }
        }
        if (sent != null && sent.withdrawToken != null && withdrawal == null) {
            SlotCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    IncidentBadge(sent.incident.type, sent.incident.subtype, 36.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(R.string.community_reported, stringResource(CommunityReports.typeLabel(sent.incident.type))),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { CommunityReports.undo(vm, context) }, modifier = Modifier.dpadHighlight(CircleShape)) {
                        Text(stringResource(R.string.community_undo), fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        when (val alert = CommunityReports.alert.value) {
            is AheadWatch.Heads -> HeadsCard(alert, Modifier.fillMaxWidth())
            is AheadWatch.Ask -> if (alert.incident.source == org.astian.suite.maps.core.traffic.LiveRoadAlerts.SOURCE) {
                HeadsCard(AheadWatch.Heads(alert.incident, alert.distanceM), Modifier.fillMaxWidth())
            } else AskCard(alert, vm, Modifier.fillMaxWidth())
            null -> Unit
        }
    }
}

@Composable
private fun OperationFeedback(operation: CommunityReports.Operation, vm: MapViewModel) {
    val context = LocalContext.current
    var now by remember(operation) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(operation) {
        if (operation.phase == CommunityReports.Phase.CONFIRMED) {
            delay(4_500)
            CommunityReports.dismissOperation(operation.action.key)
        }
        while (now < operation.retryAtMs) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    val message = when (operation.phase) {
        CommunityReports.Phase.SENDING -> when (operation.action) {
            is CommunityReports.Action.Report -> R.string.community_sending
            is CommunityReports.Action.Vote -> R.string.community_voting
            is CommunityReports.Action.Withdraw -> R.string.community_withdrawing
        }
        CommunityReports.Phase.CONFIRMED -> when (operation.action) {
            is CommunityReports.Action.Report -> R.string.community_sent
            is CommunityReports.Action.Vote -> R.string.community_thanks
            is CommunityReports.Action.Withdraw -> R.string.community_withdrawn
        }
        CommunityReports.Phase.ERROR -> operation.failure?.message ?: R.string.community_failed
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (operation.phase == CommunityReports.Phase.SENDING) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        Text(
            stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = if (operation.phase == CommunityReports.Phase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (operation.phase == CommunityReports.Phase.ERROR) {
            if (operation.failure?.retryable == true) {
                TextButton(
                    onClick = { CommunityReports.retry(vm, context, operation.action.key) },
                    enabled = now >= operation.retryAtMs,
                    modifier = Modifier.dpadHighlight(CircleShape),
                ) { Text(stringResource(R.string.community_retry)) }
            } else {
                TextButton(onClick = {
                    CommunityReports.dismissOperation(operation.action.key)
                    val vote = operation.action as? CommunityReports.Action.Vote
                    if (vote != null) {
                        CommunityReports.watch.dismiss(vote.incident.id)
                        if (CommunityReports.selected.value?.id == vote.incident.id) CommunityReports.selected.value = null
                        if (CommunityReports.alert.value?.incident?.id == vote.incident.id) CommunityReports.alert.value = null
                    }
                }) { Text(stringResource(android.R.string.ok)) }
            }
        }
    }
}

private const val UNDO_MS = 8_000L

@Composable
private fun SlotCard(modifier: Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isAppInDarkTheme()) MaterialTheme.colorScheme.surfaceContainerHigh else Color.White,
        shadowElevation = 6.dp,
        modifier = modifier,
    ) { content() }
}

/** A report on the way, 700 to 200 m out: what, how far, and on which road. */
@Composable
private fun HeadsCard(alert: AheadWatch.Heads, modifier: Modifier) {
    val incident = alert.incident
    val label = stringResource(CommunityReports.typeLabel(incident.type))
    val shown = formatDistance(kotlin.math.round(alert.distanceM / 50.0) * 50.0)
    val accent = CommunityReports.color(incident.type, incident.subtype)
    Surface(
        modifier = modifier.animateContentSize(), shape = RoundedCornerShape(20.dp),
        color = androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.surface, accent, if (isAppInDarkTheme()) 0.12f else 0.05f),
        border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.3f)), shadowElevation = 4.dp,
    ) {
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(accent))
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                IncidentBadge(incident.type, incident.subtype, 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    TrafficFacts(incident)
                    Text(incident.roadName ?: stringResource(R.string.road_alerts_on_your_way),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Surface(shape = RoundedCornerShape(12.dp), color = accent.copy(alpha = 0.12f)) {
                    Text(shown, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** From 200 m before a report until a few seconds after passing it: is it still there? The bar
 *  along the bottom runs down with the time left to answer. */
@Composable
private fun AskCard(alert: AheadWatch.Ask, vm: MapViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val incident = alert.incident
    val label = stringResource(CommunityReports.typeLabel(incident.type))
    val shown = formatDistance(kotlin.math.round(alert.distanceM / 10.0) * 10.0)
    val jam = incident.type == IncidentType.CONGESTION
    SlotCard(modifier) {
        Column {
            Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IncidentBadge(incident.type, incident.subtype, 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (alert.passed) label else stringResource(R.string.community_ahead, label, shown),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(if (jam) R.string.community_jam_still_q else R.string.community_still_there_q),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Box(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                AnswerRow(incident, vm) { present ->
                    CommunityReports.vote(vm, context, incident, present)
                }
            }
            TimeLeft(alert.shareLeft)
        }
    }
}

@Composable
private fun TimeLeft(share: Float) {
    Box(Modifier.fillMaxWidth().height(3.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
        Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
    }
}
