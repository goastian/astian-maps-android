package org.astian.suite.maps.ui.community

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import dagger.hilt.android.AndroidEntryPoint
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.ui.map.MapUiState
import org.astian.suite.maps.ui.map.MapViewModel
import org.astian.suite.maps.ui.map.NavChromeEdges
import org.astian.suite.maps.ui.nav.ManeuverBanner
import org.astian.suite.maps.ui.theme.AstianTheme
import kotlin.math.roundToInt

@AndroidEntryPoint
class CommunityIntegrationActivity : ComponentActivity() {
    val vm: MapViewModel by viewModels()
    val mapState = mutableStateOf(MapUiState(
        navigating = true,
        myLocation = LatLng(4.65, -74.06),
        myLocationStale = false,
        myAccuracyM = 5f,
        myBearing = 0f,
        mySpeed = 0f,
    ))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val turnBottom = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
            AstianTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize()) {
                    ManeuverBanner(
                        text = "Continúa por Avenida H15",
                        distanceMeters = 300.0,
                        modifier = Modifier.fillMaxWidth().statusBarsPadding().onGloballyPositioned {
                            turnBottom.intValue = (it.positionInWindow().y + it.size.height).roundToInt()
                            NavChromeEdges.bannerBottomPx = turnBottom.intValue
                        },
                    )
                    CommunityHost(mapState.value, vm, navBannerBottomPx = turnBottom.intValue)
                    ReportFab(Modifier.align(Alignment.BottomEnd).padding(16.dp))
                }
            }
        }
    }
}
