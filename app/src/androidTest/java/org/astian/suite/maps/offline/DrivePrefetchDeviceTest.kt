package org.astian.suite.maps.offline

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.astian.suite.maps.core.data.MapDataSource
import org.astian.suite.maps.core.data.MockMapDataSource
import org.astian.suite.maps.core.diag.DiagLog
import org.astian.suite.maps.core.feedback.Haptics
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.core.model.TravelMode
import org.astian.suite.maps.core.model.distanceTo
import org.astian.suite.maps.core.nav.NavSession
import org.astian.suite.maps.core.voice.VoiceGuide
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DrivePrefetchDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun corridorIsForwardAndBoundedEvenAcrossTheAntimeridian() {
        val start = LatLng(0.0, 179.96)
        val end = LatLng(0.0, -179.4)
        val tiles = corridorTiles(listOf(start, end), 0)
        assertTrue(tiles.any { it.point.lng < -179.0 })
        assertTrue(tiles.any { it.point.lng > 179.0 })
        assertTrue(tiles.size in 1..16)
        assertTrue(tiles.all { start.distanceTo(it.point) in 1_999.0..12_001.0 })
        assertEquals(tiles.size, tiles.distinctBy { Triple(it.z, it.x, it.y) }.size)
        assertTrue(corridorTiles(listOf(start, LatLng(0.0, 179.961)), 0).isEmpty())
        val budget = CorridorBudget()
        repeat(32) { assertTrue(budget.reserve(CORRIDOR_TILE_BYTES)) }
        assertFalse(budget.reserve(1))
        assertEquals(CORRIDOR_TRIP_BYTES, budget.spent)
    }

    @Test fun foregroundPreemptsOnePendingRequestAndCacheRemainsBounded(): Unit = runBlocking {
        CorridorTiles.clear()
        val started = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val slow = OkHttpClient.Builder().addInterceptor { chain ->
            attempts.incrementAndGet()
            started.complete(Unit)
            while (!chain.call().isCanceled()) Thread.sleep(15)
            throw IOException("Canceled")
        }.build()
        val call = slow.newCall(request(1))
        awaitQuiet()
        val preload = launch { CorridorTiles.fetch(call) }
        withTimeout(3_000) { started.await() }
        CorridorTiles.fetch(slow.newCall(request(2)))
        assertEquals(1, attempts.get())
        CorridorTiles.beginVisible(request(3).url)
        try {
            assertTrue(call.isCanceled())
            withTimeout(3_000) { preload.join() }
            assertFalse(CorridorTiles.quiet())
            assertNull(CorridorTiles.tile(call.request().url))
        } finally {
            CorridorTiles.endVisible()
        }
        val client = OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ByteArray(CORRIDOR_TILE_BYTES).toResponseBody()).build()
        }.build()
        try {
            repeat(20) { i ->
                awaitQuiet()
                CorridorTiles.fetch(client.newCall(request(i)))
            }
            assertNull(CorridorTiles.tile(request(0).url))
            assertNotNull(CorridorTiles.tile(request(19).url))
            val cached = (0 until 20).sumOf { CorridorTiles.tile(request(it).url)?.size ?: 0 }
            assertEquals(CORRIDOR_CACHE_BYTES, cached)
        } finally {
            CorridorTiles.clear()
        }
    }

    @Test fun rerouteCancelsAnObsoleteRequestBeforeTheNewRouteArrives(): Unit = runBlocking {
        val requestEntered = CompletableDeferred<Unit>()
        val source = object : MapDataSource by MockMapDataSource() {
            override suspend fun directions(
                origin: LatLng, destination: LatLng, mode: TravelMode, waypoints: List<LatLng>,
                avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean,
                urgent: Boolean, departBearingDeg: Double?, budgetMs: Long?,
            ): List<Route> {
                requestEntered.complete(Unit)
                awaitCancellation()
            }
        }
        val nav = NavSession(source, VoiceGuide(context).apply { muted = true }, Haptics(context), DiagLog(context))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = OkHttpClient()
        DriveTilePrefetch(context, nav, BasemapTileStore(context, http)).start(scope)
        val line = listOf(LatLng(0.0, 0.0), LatLng(0.0, 0.18))
        val started = CompletableDeferred<Unit>()
        val slow = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(Unit)
            while (!chain.call().isCanceled()) Thread.sleep(15)
            throw IOException("Canceled on replan")
        }.build()
        try {
            nav.start(Route(line, emptyList(), 20_000.0, 900.0, null), line.last(), "H13")
            delay(500)
            awaitQuiet()
            val oldCall = slow.newCall(request(40))
            val preload = launch { CorridorTiles.fetch(oldCall) }
            withTimeout(3_000) { started.await() }
            nav.setStops(listOf(NavSession.NavStop(LatLng(0.02, 0.05), "H13")), line.first(), "H13 test")
            withTimeout(3_000) {
                requestEntered.await()
                preload.join()
            }
            assertTrue(nav.recalculating.value)
            assertTrue(oldCall.isCanceled())
            assertEquals(line, nav.state.value.route?.polyline)
            assertNull(CorridorTiles.tile(oldCall.request().url))
            android.util.Log.i("H13", "REROUTE_CANCEL_OK: speculative call canceled while replacement route was pending")
        } finally {
            nav.stop()
            scope.cancel()
            CorridorTiles.clear()
        }
    }

    private fun request(index: Int) = Request.Builder().url("https://example.invalid/tiles/$index").build()

    private suspend fun awaitQuiet() = withTimeout(4_000) {
        while (!CorridorTiles.quiet()) delay(45)
    }
}
