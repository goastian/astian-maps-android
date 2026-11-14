package org.astian.suite.maps.ui.map

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import org.astian.suite.maps.core.community.Incident
import org.astian.suite.maps.core.community.IncidentType
import org.astian.suite.maps.ui.AppVisibility
import org.astian.suite.maps.ui.community.CommunityReports
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import java.lang.ref.WeakReference

internal const val INCIDENT_MOTION_LAYER="astian-incident-motion"

/** Paint-only direction texture. No geometry updates, camera changes or per-frame composition. */
internal object IncidentMotion {
    private var map=WeakReference<MapLibreMap>(null)
    internal var paintChanges=0
        private set
    internal fun attach(value: MapLibreMap) { map=WeakReference(value) }
    internal fun currentMap(): MapLibreMap?=map.get()

    internal fun install(style: Style) {
        for (frame in 0..7) if (style.getImage("astian-traffic-flow-$frame")==null) {
            val bitmap=Bitmap.createBitmap(32,8,Bitmap.Config.ARGB_8888)
            val canvas=Canvas(bitmap)
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=0xA6FFFFFF.toInt();this.style=Paint.Style.STROKE;strokeWidth=1.6f;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND }
            val shift=frame*4f
            for (repeat in -2..2) {
                val x=repeat*32f+shift
                canvas.drawPath(Path().apply { moveTo(x-3,1.5f);lineTo(x+0.5f,4f);lineTo(x-3,6.5f) },paint)
            }
            style.addImage("astian-traffic-flow-$frame",bitmap)
        }
    }

    internal fun paint(style: Style,frame: Int) {
        (style.getLayer(INCIDENT_MOTION_LAYER) as? LineLayer)?.let {
            it.setProperties(PropertyFactory.linePattern("astian-traffic-flow-$frame"))
            paintChanges++
        }
    }

    internal fun hasVisibleJam(items: List<Incident>): Boolean {
        val m=map.get() ?: return false
        if (m.cameraPosition.zoom<11) return false
        val box=m.projection.visibleRegion.latLngBounds
        return items.any { incident ->
            incident.type==IncidentType.CONGESTION && (incident.source==org.astian.suite.maps.core.traffic.LiveRoadAlerts.SOURCE || incident.direction!=null) && !incident.expired() && incident.line?.let { line ->
                line.size>=2 && line.minOf { it.first }<=box.latitudeNorth && line.maxOf { it.first }>=box.latitudeSouth &&
                    line.minOf { it.second }<=box.longitudeEast && line.maxOf { it.second }>=box.longitudeWest
            }==true
        }
    }
}

@Composable
internal fun IncidentFlowAnimation(style: Style?,items: List<Incident>) {
    val foreground by AppVisibility.foreground.collectAsState()
    val driving=CommunityReports.driving.value
    val hasJams=items.any { it.type==IncidentType.CONGESTION && (it.source==org.astian.suite.maps.core.traffic.LiveRoadAlerts.SOURCE || it.direction!=null) && (it.line?.size ?: 0)>=2 }
    val current by rememberUpdatedState(items)
    LaunchedEffect(style,foreground,driving,hasJams) {
        val s=style ?: return@LaunchedEffect
        if (!foreground || !driving || !hasJams) return@LaunchedEffect
        var frame=0
        while (true) {
            val visible=ValueAnimator.areAnimatorsEnabled() && runCatching { IncidentMotion.hasVisibleJam(current) }.getOrDefault(false)
            if (!visible) { delay(1_000);continue }
            // One viewport read each second; eight cached texture frames between reads.
            repeat(8) {
                runCatching { IncidentMotion.paint(s,frame) }
                frame=(frame+1)%8
                delay(125)
            }
        }
    }
}
