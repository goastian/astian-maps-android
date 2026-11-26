package org.astian.suite.maps.ui.map

import android.os.Bundle
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.astian.suite.maps.core.location.LocationProvider
import org.astian.suite.maps.core.model.*
import org.astian.suite.maps.core.nav.NavSession
import org.astian.suite.maps.ui.community.CommunityReports
import org.astian.suite.maps.ui.theme.AstianTheme

@AndroidEntryPoint
class NavigationUiTestActivity : ComponentActivity() {
    private val vm: MapViewModel by viewModels()
    @Inject lateinit var navigation: NavSession
    @Inject lateinit var location: LocationProvider

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = if (intent.getBooleanExtra("landscape", false))
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        enableEdgeToEdge()
        val start = LatLng(4.8615, -74.0350)
        val turn = LatLng(4.8633, -74.0350)
        val then = LatLng(4.8633, -74.0340)
        val end = LatLng(4.8700, -74.0340)
        val maneuvers = listOf(
            Maneuver(ManeuverType.DEPART, "Head north on Calle 16", start, 200.0, 20.0, road = "Calle 16"),
            Maneuver(ManeuverType.ROUNDABOUT, "At the roundabout, take the 1st exit onto Carrera 19", turn,
                110.0, 12.0, road = "Carrera 19", roundaboutExit = 1),
            Maneuver(ManeuverType.SLIGHT_LEFT, "Turn slight left onto Transversal 18B", then,
                750.0, 75.0, road = "Transversal 18B"),
            Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", end, 0.0, 0.0),
        )
        val route = Route(listOf(start, turn, then, end), listOf(RouteLeg(1060.0, 107.0, null, maneuvers)),
            1060.0, 107.0, null)
        location.pinned = start
        org.astian.suite.maps.ui.SimLocation.set(this, start)
        vm.startLocation()
        navigation.replayMode = true
        navigation.liveRechecks = false
        navigation.start(route, end, "Chía")
        navigation.onLocation(start, false, 12.0)
        CommunityReports.enabled.value = true
        CommunityReports.liveEnabled.value = false
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, intent.getFloatExtra("font_scale", 1f))) {
                AstianTheme(darkTheme = true) { MapScreen(vm, onOpenSettings = {}) }
            }
        }
    }

    override fun onDestroy() {
        navigation.stop()
        navigation.replayMode = false
        navigation.liveRechecks = true
        location.pinned = null
        org.astian.suite.maps.ui.SimLocation.set(this, null)
        super.onDestroy()
    }
}
