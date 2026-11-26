package org.astian.suite.maps.car

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.core.nav.NavSession
import org.astian.suite.maps.core.nav.NavState
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CarAutoDriveTest {
    private fun route(label: String = "first") = Route(
        polyline = listOf(LatLng(4.60, -74.08), LatLng(4.61, -74.08)),
        legs = emptyList(), distanceMeters = 1110.0, durationSeconds = 90.0,
        durationInTrafficSeconds = null, summary = label,
    )

    @Test fun `host can enable test drive before choosing a destination`() = runTest {
        val state = MutableStateFlow(NavSession.State())
        val started = mutableListOf<Route>()
        val modes = mutableListOf<Boolean>()
        val drive = CarAutoDrive(backgroundScope, state, { route, _ ->
            started += route
            awaitCancellation()
        }, modes::add)
        drive.enable()
        runCurrent()
        assertTrue(started.isEmpty())
        val selected = route()
        state.value = NavSession.State(navigating = true, route = selected)
        runCurrent()
        assertEquals(listOf(selected), started)
        assertTrue(drive.simulating)
        state.value = state.value.copy(arrived = true)
        runCurrent()
        assertFalse(drive.simulating)
        assertEquals(listOf(true, false), modes)
        assertTrue(drive.enabled)
    }

    @Test fun `normal navigation stays on real GPS until host requests auto drive`() = runTest {
        val state = MutableStateFlow(NavSession.State(navigating = true, route = route(), nav = NavState(traveledM = 240.0)))
        var from = -1.0
        val drive = CarAutoDrive(backgroundScope, state, { _, progress -> from = progress; awaitCancellation() }, {})
        runCurrent()
        assertFalse(drive.simulating)
        assertEquals(-1.0, from, 0.0)
        drive.enable()
        runCurrent()
        assertEquals(240.0, from, 0.0)
        drive.close()
    }

    @Test fun `repeated callbacks and progress ticks do not restart a route`() = runTest {
        val state = MutableStateFlow(NavSession.State(navigating = true, route = route()))
        var starts = 0
        val drive = CarAutoDrive(backgroundScope, state, { _, _ -> starts++; awaitCancellation() }, {})
        drive.enable()
        runCurrent()
        drive.enable()
        state.value = state.value.copy(remainingDistance = 900.0, paused = true)
        runCurrent()
        assertEquals(1, starts)
        drive.close()
    }

    @Test fun `replacing a route cancels its simulation before starting the new one`() = runTest {
        val first = route()
        val second = route("second")
        val state = MutableStateFlow(NavSession.State(navigating = true, route = first))
        val events = mutableListOf<String>()
        val drive = CarAutoDrive(backgroundScope, state, { route, _ ->
            events += "start ${route.summary}"
            try { awaitCancellation() } finally { events += "stop ${route.summary}" }
        }, {})
        drive.enable()
        runCurrent()
        state.value = state.value.copy(route = second)
        runCurrent()
        assertEquals(listOf("start first", "stop first", "start second"), events)
        state.value = NavSession.State()
        runCurrent()
        assertFalse(drive.simulating)
        state.value = NavSession.State(navigating = true, route = first)
        runCurrent()
        assertTrue(drive.simulating)
        drive.close()
        runCurrent()
        assertFalse(drive.simulating)
        assertFalse(drive.enabled)
        assertEquals("stop first", events.last())
    }
}
