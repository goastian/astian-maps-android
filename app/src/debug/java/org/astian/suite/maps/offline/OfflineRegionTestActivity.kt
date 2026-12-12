package org.astian.suite.maps.offline

import android.content.Context
import android.content.ContextWrapper
import android.graphics.RectF
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.astian.suite.maps.R
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.ui.map.TripPreparationDialog
import org.astian.suite.maps.ui.theme.AstianTheme
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.io.File

class OfflineRegionTestActivity : ComponentActivity() {
    private var mapView: MapView? = null
    private var map: MapLibreMap? = null

    override fun attachBaseContext(newBase: Context) {
        val config = android.content.res.Configuration(newBase.resources.configuration)
        config.setLocale(java.util.Locale.forLanguageTag("es"))
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        trip?.let { (preparation, route, start) ->
            setContent {
                AstianTheme(darkTheme = false) {
                    TripPreparationDialog(route, preparation, {}, ::finish) {
                        start()
                        finish()
                    }
                }
            }
            return
        }
        MapLibre.getInstance(this)
        val mapView = MapView(this)
        this.mapView = mapView
        mapView.onCreate(savedInstanceState)
        val root = File(intent.getStringExtra("offline_root")!!)
        val files = object : ContextWrapper(this) { override fun getFilesDir() = root }
        val archive = File(root, "basemap/e03.pmtiles")
        val json = JSONObject("""{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"#e9efee"}}]}""")
        if (archive.isFile) {
            json.getJSONObject("sources").put("offline", JSONObject().put("type", "vector").put("url", "pmtiles://file://${archive.path}"))
            json.getJSONArray("layers").put(JSONObject("""{"id":"roads","type":"line","source":"offline","source-layer":"transportation","paint":{"line-color":"#42685c","line-width":3}}"""))
            GlyphPackStore.glyphUrl(files)?.let { json.put("glyphs", it) }
            json.put("sprite", GlyphPackStore.spriteUrl(files))
            json.getJSONArray("layers").put(JSONObject("""{"id":"labels","type":"symbol","source":"offline","source-layer":"transportation","layout":{"text-field":"E03 Mónaco","text-font":["Noto Sans Regular"],"text-size":14},"paint":{"text-color":"#172e26","text-halo-color":"#ffffff","text-halo-width":2}}"""))
        }
        mapView.getMapAsync { ready ->
            map = ready
            ready.cameraPosition = CameraPosition.Builder().target(LatLng(43.7384, 7.4246)).zoom(14.0).build()
            ready.setStyle(Style.Builder().fromJson(json.toString()))
        }
        setContent {
            AstianTheme(darkTheme = false) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    Text("E03 · Región sin conexión", Modifier.padding(vertical = 12.dp))
                    AndroidView(factory = { mapView }, modifier = Modifier.weight(1f).fillMaxWidth())
                    report?.let { result ->
                        Text(regionDownloadDescription(this@OfflineRegionTestActivity, result), Modifier.padding(vertical = 12.dp))
                    }
                }
            }
        }
    }

    fun renderedRoads(): Int = if (map?.style?.isFullyLoaded == true) {
        val view = checkNotNull(mapView)
        map!!.queryRenderedFeatures(RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()), "roads").size
    } else 0

    override fun onStart() { super.onStart(); mapView?.onStart() }
    override fun onResume() { super.onResume(); mapView?.onResume() }
    override fun onPause() { mapView?.onPause(); super.onPause() }
    override fun onStop() { mapView?.onStop(); super.onStop() }
    override fun onDestroy() { mapView?.onDestroy(); super.onDestroy() }
    override fun onLowMemory() { super.onLowMemory(); mapView?.onLowMemory() }

    companion object {
        @Volatile var report: RegionDownloadReport? = null
        @Volatile var trip: Triple<TripPreparation, Route, () -> Unit>? = null
    }
}
