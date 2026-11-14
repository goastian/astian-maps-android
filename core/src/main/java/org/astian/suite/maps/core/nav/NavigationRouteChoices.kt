package org.astian.suite.maps.core.nav

import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.core.model.distanceTo

/** Policies shared by explicit in-drive route searches and their map preview. */
object NavigationRouteChoices {
    const val REFRESH_MS = 60_000L
    const val MAX_AGE_MS = 90_000L
    const val REQUEST_TIMEOUT_MS = 30_000L

    fun ranked(routes: List<Route>, destination: LatLng, stops: List<LatLng>, avoid: Boolean): List<Route> =
        routes.filter { r ->
            val eta = r.durationInTrafficSeconds ?: r.durationSeconds
            !r.draft && r.polyline.size >= 2 && eta.isFinite() && eta > 0 &&
                r.distanceMeters.isFinite() && r.distanceMeters > 0 &&
                r.polyline.last().distanceTo(destination) <= NavSession.REACH_TOLERANCE_M &&
                (!avoid || !r.avoidNotHonored) && NavEngine.stopMarks(r, stops).all { it != null }
        }.distinctBy { it.polyline }.sortedWith(compareByDescending<Route> { it.hasLiveTraffic }
            .thenBy { it.durationInTrafficSeconds ?: it.durationSeconds }).take(3)

    /** Do not hand off to a fork already passed, or to a stale route behind the vehicle. */
    fun selectable(route: Route, here: LatLng, ageMs: Long): Boolean = ageMs in 0..MAX_AGE_MS &&
        RouteProjection.alongMeters(route.polyline, RouteProjection.cumulative(route.polyline), here, 50.0) != null

    /** Sample the candidate against route segments, independent of their vertex spacing. */
    fun sameCourse(current: Route, candidate: Route): Boolean {
        if (current.polyline.size < 2 || candidate.polyline.size < 2) return false
        val cumulative = RouteProjection.cumulative(current.polyline)
        return (1..24).all { n ->
            val p = candidate.polyline[((candidate.polyline.lastIndex * n) / 24)]
            RouteProjection.alongMeters(current.polyline, cumulative, p, 45.0) != null
        }
    }
}
