package org.astian.suite.maps.core.community

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.astian.suite.maps.core.data.naming.RoadNameTiles
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.core.model.distanceTo
import org.astian.suite.maps.core.nav.RouteProjection

/** Only the short affected road piece is shared, never the planned trip. */
data class IncidentRoad(val name: String?, val line: List<LatLng>)

object IncidentRoadMatcher {
    suspend fun resolve(at: LatLng, heading: Double?, type: IncidentType, route: Route?): IncidentRoad? =
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(1_800) {
                val roads = RoadNameTiles.roadsAlong(listOf(at), maxTiles=4).orEmpty()
                val candidates = roads.mapNotNull { road ->
                    val cum=RouteProjection.cumulative(road.points)
                    val along=RouteProjection.alongMeters(road.points,cum,at,35.0) ?: return@mapNotNull null
                    val brg=RouteProjection.bearingAt(road.points,cum,along)
                    val gap=heading?.let { minOf(angle(it,brg),angle(it,(brg+180)%360)) } ?: 0.0
                    if (gap>45) return@mapNotNull null
                    road.points to at.distanceTo(RouteProjection.pointAt(road.points,cum,along))
                }.sortedBy { it.second }
                val best=candidates.firstOrNull()
                // Equally near parallel roads are ambiguous. A pin is safer than a guessed street.
                val unambiguous=best!=null && candidates.drop(1).none { other ->
                    other.second-best.second<3 && other.first!=best.first &&
                        other.first.first().distanceTo(best.first.first())>5
                }
                val line=if (unambiguous) best!!.first else route?.let { it.drawPolyline ?: it.polyline }
                val half=if (type in setOf(IncidentType.CONGESTION,IncidentType.CLOSURE,IncidentType.ROADWORKS)) 250.0 else 40.0
                val clipped=line?.let { clip(it,at,heading,half) } ?: return@withTimeoutOrNull null
                val names=RoadNameTiles.linesAlong(listOf(at),fetchMissing=false).orEmpty()
                val name=names.firstOrNull { named ->
                    RouteProjection.alongMeters(named.points,RouteProjection.cumulative(named.points),at,25.0)!=null
                }?.name?.take(160)
                IncidentRoad(name,clipped)
            }
        }

    /** Resamples a verified road within 35 m, oriented in the reporter's direction. */
    fun clip(line: List<LatLng>, at: LatLng, heading: Double?, halfM: Double): List<LatLng>? {
        if (line.size<2) return null
        val cum=RouteProjection.cumulative(line)
        val along=RouteProjection.alongMeters(line,cum,at,35.0) ?: return null
        val brg=RouteProjection.bearingAt(line,cum,along)
        if (heading!=null && minOf(angle(heading,brg),angle(heading,(brg+180)%360))>45) return null
        val radius=halfM.coerceIn(10.0,250.0)
        val lo=(along-radius).coerceAtLeast(0.0)
        val hi=(along+radius).coerceAtMost(cum.last())
        if (hi-lo<8) return null
        val steps=kotlin.math.ceil((hi-lo)/10).toInt().coerceIn(1,63)
        val points=(0..steps).map { RouteProjection.pointAt(line,cum,lo+(hi-lo)*it/steps) }
        return if (heading!=null && angle(heading,brg)>90) points.reversed() else points
    }

    private fun angle(a: Double,b: Double)=kotlin.math.abs(((a-b+540)%360)-180)
}
