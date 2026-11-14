package org.astian.suite.maps.core.traffic

import org.astian.suite.maps.core.community.Incident
import org.astian.suite.maps.core.community.IncidentType
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.distanceTo
import org.astian.suite.maps.core.nav.RouteProjection
import org.json.JSONObject

/** Converts the live GeoRSS feed to the app's native, read-only road incidents. */
object LiveRoadAlerts {
    const val SOURCE = "live"

    /** Navigation warnings stay on the route and ahead of the vehicle. */
    fun onRoute(items: List<Incident>, line: List<LatLng>, cumulative: DoubleArray, here: LatLng): List<Incident> {
        if (line.size < 2) return items
        val me = RouteProjection.alongMeters(line,cumulative,here,60.0) ?: return emptyList()
        // Project incident points only against the nearby route window. A long trip should
        // not scan every distant vertex for each point of every traffic geometry.
        val first=(RouteProjection.segmentEnd(cumulative,(me-60).coerceAtLeast(0.0))-1).coerceAtLeast(0)
        val last=(RouteProjection.segmentEnd(cumulative,me+1_100)+1).coerceAtMost(line.lastIndex)
        val local=line.subList(first,last+1)
        val offset=cumulative[first]
        val distances=DoubleArray(local.size) { cumulative[first+it]-offset }
        return items.filter { incident ->
            val points = incident.line?.map { LatLng(it.first,it.second) } ?: listOf(LatLng(incident.lat,incident.lng))
            points.any { p ->
                if (here.distanceTo(p) > 1_000) false else {
                    val localAt = RouteProjection.alongMeters(local,distances,p,40.0) ?: return@any false
                    val at=localAt+offset
                    at >= me - 30 && at <= me + 1_000 &&
                        (incident.direction == null || angleGap(incident.direction,RouteProjection.bearingAt(local,distances,localAt)) <= 60)
                }
            }
        }
    }

    private fun angleGap(a: Double,b: Double): Double = kotlin.math.abs(((a-b+540)%360)-180)

    fun parse(raw: String, now: Long = System.currentTimeMillis()): List<Incident> {
        val root = JSONObject(raw)
        require(root.has("alerts") || root.has("jams")) { "Missing incident feed" }
        val result = mutableListOf<Incident>()
        val alerts = root.optJSONArray("alerts")
        for (i in 0 until (alerts?.length() ?: 0)) {
            val a = alerts!!.optJSONObject(i) ?: continue
            val sub = a.optString("subtype")
            val type = when (a.optString("type")) {
                "POLICE" -> IncidentType.POLICE
                "ACCIDENT" -> IncidentType.COLLISION
                "ROAD_CLOSED" -> IncidentType.CLOSURE
                "JAM" -> IncidentType.CONGESTION
                "HAZARD" -> when {
                    "POT_HOLE" in sub || "POTHOLE" in sub -> IncidentType.POTHOLE
                    "CONSTRUCTION" in sub -> IncidentType.ROADWORKS
                    "WEATHER" in sub -> IncidentType.WEATHER
                    else -> IncidentType.HAZARD
                }
                else -> continue
            }
            val detail = when {
                "HIDDEN" in sub -> "hidden"
                "VISIBLE" in sub -> "visible"
                "MINOR" in sub -> "minor"
                "MAJOR" in sub -> "major"
                "VEHICLE" in sub -> "stopped_vehicle"
                "OBJECT" in sub -> "object"
                "ANIMAL" in sub -> "animal"
                "FLOOD" in sub -> "flood"
                "FOG" in sub -> "fog"
                "RAIN" in sub -> "rain"
                else -> null
            }?.takeIf { it in type.subtypes }
            val point = a.optJSONObject("location") ?: continue
            incident(a, type, detail, point.optDouble("y"), point.optDouble("x"), now)?.let(result::add)
        }
        val jams = root.optJSONArray("jams")
        for (i in 0 until (jams?.length() ?: 0)) {
            val j = jams!!.optJSONObject(i) ?: continue
            val level = j.optInt("level", -1)
            if (level !in 1..5) continue // Free-flow is not a congestion report.
            val points = j.optJSONArray("line") ?: continue
            val line = (0 until points.length()).mapNotNull { n ->
                val p = points.optJSONObject(n) ?: return@mapNotNull null
                val lat = p.optDouble("y")
                val lng = p.optDouble("x")
                if (valid(lat, lng)) lat to lng else null
            }.take(600)
            val at = line.getOrNull(line.size / 2) ?: continue
            val sub = when (j.optInt("level")) { 4, 5 -> "standstill"; 3 -> "heavy"; else -> "moderate" }
            val type = if (level==5) IncidentType.CLOSURE else IncidentType.CONGESTION
            incident(j, type, if (type==IncidentType.CLOSURE) null else sub, at.first, at.second, now, liveTraffic=true)?.let {
                val kmh = j.optDouble("speedKMH").takeIf { v -> v.isFinite() && v>=0 }
                    ?: j.optDouble("speed").takeIf { v -> v.isFinite() && v>=0 }?.times(3.6)
                result.add(it.copy(line = line.takeIf { l -> l.size >= 2 }, speedKmh=kmh?.coerceAtMost(300.0),
                    delaySeconds=j.optInt("delay",-1).takeIf { v -> v>=0 },
                    lengthMeters=j.optDouble("length").takeIf { v -> v.isFinite() && v>=0 }))
            }
        }
        return result.distinctBy { it.id }.take(500)
    }

    private fun valid(lat: Double, lng: Double) = lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    private fun incident(a: JSONObject, type: IncidentType, subtype: String?, lat: Double, lng: Double, now: Long, liveTraffic: Boolean = false): Incident? {
        if (!valid(lat, lng)) return null
        val id = a.optString("uuid").ifBlank { a.optString("id") }
        if (id.isBlank() || id.length > 180) return null
        // Missing timestamps must not revive stale or malformed upstream reports.
        val created = a.optLong("updateMillis").takeIf { it > 0 } ?: a.optLong("pubMillis")
        if (created <= 0 || created > now + 60_000) return null
        val confirmations = a.optInt("nThumbsUp").coerceAtLeast(0)
        val minutes = when (type) {
            IncidentType.POLICE -> if (confirmations > 0) 40 else 25
            IncidentType.COLLISION -> if (confirmations > 0) 60 else 40
            IncidentType.CLOSURE -> if (confirmations > 0) 180 else 90
            IncidentType.CONGESTION -> 20
            else -> if (confirmations > 0) 90 else 45
        }
        // A jam still present in a fresh snapshot may have started hours ago. Its publication
        // time is not an expiry. Only the cached copy expires after the last successful read.
        val expires = (if (liveTraffic) now else created) + minutes * 60_000L
        if (expires <= now) return null
        val direction = a.optDouble("magvar").takeIf { it.isFinite() && it >= 0 && it < 360 }
        return Incident("live_$id", type, subtype, lat, lng, direction, created, expires,
            (a.optDouble("confidence", 5.0) / 10).coerceIn(0.0, 1.0), confirmations, 0, SOURCE,
            roadName = a.optString("street").takeIf { it.isNotBlank() && it != "null" }?.take(160),
            updatedAtMs=created)
    }
}
