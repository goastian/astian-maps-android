package org.astian.suite.maps.ui.map

import android.os.Bundle
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.astian.suite.maps.ui.AppLocale
import org.astian.suite.maps.ui.DrivingMode
import org.maplibre.android.maps.MapView
import org.astian.suite.maps.core.model.*
import org.astian.suite.maps.core.nav.NavSession
import org.astian.suite.maps.core.i18n.NavStringsRegistry
import org.astian.suite.maps.ui.community.CommunityReports
import org.astian.suite.maps.ui.theme.AppTheme
import org.astian.suite.maps.ui.theme.AstianTheme
import org.astian.suite.maps.ui.theme.MapThemeMode
import org.astian.suite.maps.ui.theme.ThemeMode

@AndroidEntryPoint
class NavigationUiTestActivity : ComponentActivity() {
    private val vm: MapViewModel by viewModels()
    @Inject lateinit var navigation: NavSession

    private var fixes: Job? = null
    private lateinit var locationManager: LocationManager
    private var speedMps = 0f
    private val previousTheme = AppTheme.mode.value
    private val previousMapTheme = AppTheme.mapMode.value
    private lateinit var start: LatLng
    lateinit var turn: LatLng
        private set
    private lateinit var end: LatLng

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = if (intent.getBooleanExtra("landscape", false))
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        enableEdgeToEdge()
        val dark = intent.getBooleanExtra("dark", true)
        AppTheme.mode.value = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        AppTheme.mapMode.value = if (dark) MapThemeMode.DARK else MapThemeMode.LIGHT
        val latitude = if (intent.getBooleanExtra("outside", false)) 44.10 else 43.7384
        start = LatLng(latitude, 7.4246)
        turn = LatLng(latitude + 0.0012, start.lng)
        val then = LatLng(turn.lat, turn.lng + 0.0007)
        end = LatLng(then.lat + 0.004, then.lng)
        val lanes = listOf(Lane(listOf("straight"), false), Lane(listOf("right"), true))
        val strings = NavStringsRegistry.forLanguage(NavStringsRegistry.tagOf(AppLocale.effective()))
        val depart = strings.phrase("depart", "straight", "Avenue des Spélugues", null, null, null)
        val turnRight = strings.phrase("turn", "right", "Boulevard Louis II", null, null, null)
        val maneuvers = listOf(
            Maneuver(ManeuverType.DEPART, depart, start, 133.0, 13.0, road = "Avenue des Spélugues", lanes = lanes),
            Maneuver(ManeuverType.TURN_RIGHT, turnRight, turn,
                56.0, 6.0, road = "Boulevard Louis II", lanes = lanes),
            Maneuver(ManeuverType.SLIGHT_LEFT, "Avenue Princesse Grace", then,
                440.0, 44.0, road = "Avenue Princesse Grace"),
            Maneuver(ManeuverType.ARRIVE, "Monaco", end, 0.0, 0.0),
        )
        val route = Route(listOf(start, turn, then, end), listOf(RouteLeg(629.0, 63.0, null, maneuvers)),
            629.0, 63.0, null)
        val free = intent.getBooleanExtra("free", false)
        locationManager = getSystemService(LocationManager::class.java)
        val gps = LocationManager.GPS_PROVIDER
        @Suppress("DEPRECATION")
        locationManager.addTestProvider(gps, false, true, false, false, true, true, true, 1, 1)
        locationManager.setTestProviderEnabled(gps, true)
        speedMps = intent.getFloatExtra("speed_mps", 0f)
        vm.startLocation()
        if (free) {
            vm.enterDrivingMode()
        } else {
            navigation.replayMode = true
            navigation.liveRechecks = false
            navigation.start(route, end, "Monaco")
            navigation.onLocation(start, false, 0.0)
        }
        fixes = lifecycleScope.launch {
            while (true) {
                locationManager.setTestProviderLocation(gps, Location(gps).apply {
                    this.latitude = start.lat
                    this.longitude = start.lng
                    accuracy = 5f
                    speed = speedMps
                    bearing = 0f
                    time = System.currentTimeMillis()
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                })
                delay(500)
            }
        }
        CommunityReports.enabled.value = true
        CommunityReports.liveEnabled.value = false
        setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, intent.getFloatExtra("font_scale", 1f))) {
                AstianTheme(darkTheme = dark) { MapScreen(vm, onOpenSettings = {}) }
            }
        }
    }

    fun setSpeed(speed: Float) { speedMps = speed }

    fun openReport() { CommunityReports.pickerOpen.value = true }

    fun camera(callback: (org.maplibre.android.maps.MapLibreMap) -> Unit) {
        fun find(view: android.view.View): MapView? {
            if (view is MapView) return view
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        find(window.decorView)?.getMapAsync(callback)
    }

    override fun onDestroy() {
        navigation.stop()
        navigation.replayMode = false
        navigation.liveRechecks = true
        fixes?.cancel()
        if (::locationManager.isInitialized) locationManager.removeTestProvider(LocationManager.GPS_PROVIDER)
        CommunityReports.items.value = emptyList()
        CommunityReports.pickerOpen.value = false
        CommunityReports.selected.value = null
        DrivingMode.on.value = false
        AppTheme.mode.value = previousTheme
        AppTheme.mapMode.value = previousMapTheme
        super.onDestroy()
    }
}
