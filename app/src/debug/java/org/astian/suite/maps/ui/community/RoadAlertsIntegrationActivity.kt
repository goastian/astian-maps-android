package org.astian.suite.maps.ui.community

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import dagger.hilt.android.AndroidEntryPoint
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.ui.map.MapUiState
import org.astian.suite.maps.ui.map.MapViewModel
import org.astian.suite.maps.ui.theme.AstianTheme

/** Controlled Davis fixture; never reads the phone's actual position. Debug only. */
@AndroidEntryPoint
class RoadAlertsIntegrationActivity : ComponentActivity() {
    val vm: MapViewModel by viewModels()
    val mapState = mutableStateOf(MapUiState(myLocation=LatLng(38.5449,-121.7405),
        myLocationStale=true, myBearing=0f, mySpeed=12f))
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AstianTheme(darkTheme=false) {
            Box(Modifier.fillMaxSize()) { CommunityHost(mapState.value,vm) }
        } }
    }
}
