package org.astian.suite.maps.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.distanceTo
import org.astian.suite.maps.core.nav.NavSession

internal const val CORRIDOR_TILE_BYTES = 128 * 1024
internal const val CORRIDOR_TRIP_BYTES = 4 * 1024 * 1024
internal const val CORRIDOR_CACHE_BYTES = 2 * 1024 * 1024
internal const val CORRIDOR_START_M = 2_000
internal const val CORRIDOR_END_M = 12_000
private const val PROGRESS_STEP_M = 1_000
private const val QUIET_MS = 180L

internal data class CorridorTile(val z: Int, val x: Int, val y: Int, val point: LatLng)

internal fun corridorTiles(line: List<LatLng>, traveledM: Int): List<CorridorTile> {
    if (line.size < 2) return emptyList()
    val end = traveledM + CORRIDOR_END_M
    var sample = traveledM + CORRIDOR_START_M
    var along = 0.0
    val seen = hashSetOf<Triple<Int, Int, Int>>()
    return buildList {
        for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            val length = a.distanceTo(b)
            if (length <= 0.0) continue
            val segmentEnd = along + length
            if (sample <= segmentEnd) {
                val deltaLng = (b.lng - a.lng + 540) % 360 - 180
                while (sample <= segmentEnd && sample <= end) {
                    val fraction = (sample - along) / length
                    val point = LatLng(a.lat + (b.lat - a.lat) * fraction, (a.lng + deltaLng * fraction + 540) % 360 - 180)
                    for (z in 14 downTo 13) {
                        val (x, y) = PmtilesReader.tileOf(point.lat, point.lng, z)
                        if (seen.add(Triple(z, x, y))) add(CorridorTile(z, x, y, point))
                        if (size == 16) return@buildList
                    }
                    sample += 550
                }
            }
            along = segmentEnd
            if (sample > end) break
        }
    }
}

internal class CorridorBudget(private val limit: Int = CORRIDOR_TRIP_BYTES) {
    var spent = 0
        private set

    fun reserve(bytes: Int): Boolean {
        if (bytes < 0 || bytes > limit - spent) return false
        spent += bytes
        return true
    }
}

/** Basemap requests have their own dispatcher and never wait for speculative work. */
internal object CorridorTiles {
    private val cache = LinkedHashMap<HttpUrl, ByteArray>(16, 0.75f, true)
    private var cachedBytes = 0
    private var visible = 0
    private var quietAfter = 0L
    private var pending: Call? = null
    private var generation = 0
    private var template: HttpUrl? = null

    @Synchronized fun beginVisible(url: HttpUrl) {
        visible++
        if (url.host == "tiles.openfreemap.org" && url.pathSegments.let {
                it.size == 5 && it[0] == "planet" && it[2].toIntOrNull() != null &&
                    it[3].toIntOrNull() != null && it[4].removeSuffix(".pbf").toIntOrNull() != null
            }) template = url
        visibleWork()
    }

    @Synchronized fun endVisible() {
        visible--
        quietAfter = SystemClock.elapsedRealtime() + QUIET_MS
    }

    @Synchronized fun visibleWork() {
        quietAfter = SystemClock.elapsedRealtime() + QUIET_MS
        pending?.cancel()
    }

    @Synchronized fun quiet() = visible == 0 && pending == null && SystemClock.elapsedRealtime() >= quietAfter

    @Synchronized fun url(tile: CorridorTile): HttpUrl? = template?.newBuilder()
        ?.setPathSegment(2, tile.z.toString())?.setPathSegment(3, tile.x.toString())
        ?.setPathSegment(4, "${tile.y}.pbf")?.build()

    @Synchronized fun tile(url: HttpUrl): ByteArray? = cache[url]

    @Synchronized fun clear() {
        generation++
        pending?.cancel()
        cache.clear()
        cachedBytes = 0
    }

    @Synchronized private fun start(call: Call): Int? {
        if (!quiet()) return null
        pending = call
        return generation
    }

    @Synchronized private fun complete(call: Call, token: Int, bytes: ByteArray?) {
        if (pending !== call) return
        pending = null
        if (bytes == null || generation != token || call.isCanceled()) return
        val url = call.request().url
        cachedBytes -= cache.remove(url)?.size ?: 0
        while (cachedBytes + bytes.size > CORRIDOR_CACHE_BYTES) {
            val oldest = cache.entries.iterator()
            cachedBytes -= oldest.next().value.size
            oldest.remove()
        }
        cache[url] = bytes
        cachedBytes += bytes.size
    }

    suspend fun fetch(call: Call): Unit = suspendCancellableCoroutine { continuation ->
        val token = start(call)
        if (token == null) {
            continuation.resume(Unit)
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                complete(call, token, null)
                continuation.resume(Unit)
            }

            override fun onResponse(call: Call, response: Response) {
                val bytes = runCatching { response.use(::readTile) }.getOrNull()
                complete(call, token, bytes)
                continuation.resume(Unit)
            }
        })
    }

    private fun readTile(response: Response): ByteArray? {
        if (!response.isSuccessful || response.cacheControl.noStore) return null
        val body = response.body ?: return null
        val size = body.contentLength()
        if (size > CORRIDOR_TILE_BYTES) return null
        val buffer = ByteArray(8 * 1024)
        val out = ByteArrayOutputStream()
        val input = body.byteStream()
        while (out.size() < CORRIDOR_TILE_BYTES) {
            val n = input.read(buffer, 0, minOf(buffer.size, CORRIDOR_TILE_BYTES - out.size()))
            if (n == -1) return out.toByteArray().takeIf { it.isNotEmpty() }
            out.write(buffer, 0, n)
        }
        return out.toByteArray().takeIf { size == CORRIDOR_TILE_BYTES.toLong() }
    }
}

@Singleton
class DriveTilePrefetch @Inject constructor(
    @ApplicationContext context: Context,
    private val navSession: NavSession,
    private val basemap: BasemapTileStore,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val network = MutableStateFlow<Network?>(null)
    private val client = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()

    private data class Window(val line: List<LatLng>, val traveledM: Int, val paused: Boolean)

    fun start(scope: CoroutineScope) {
        val callback = connectivity?.let { manager ->
            fun refresh() {
                val active = manager.activeNetwork
                val caps = active?.let(manager::getNetworkCapabilities)
                network.value = active?.takeIf { caps?.allowsCorridorData() == true }
            }
            val observer = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
                override fun onLost(network: Network) = refresh()
            }
            refresh()
            runCatching { manager.registerDefaultNetworkCallback(observer); observer }.getOrNull()
        }
        scope.launch(Dispatchers.IO) {
            var localBudget = CorridorBudget()
            var dataBudget = CorridorBudget()
            var lastLine: List<LatLng>? = null
            val warmed = linkedSetOf<Triple<Int, Int, Int>>()
            val requested = mutableSetOf<HttpUrl>()
            combine(navSession.state, navSession.recalculating, network) { state, recalculating, connection ->
                val window = state.route?.polyline?.takeIf { state.navigating && !state.arrived }?.let { line ->
                    Window(line, state.nav.traveledM.toInt() / PROGRESS_STEP_M * PROGRESS_STEP_M,
                        state.paused || state.nav.offRoute || recalculating || navSession.replayMode)
                }
                window to connection
            }.distinctUntilChanged().collectLatest { (window, connection) ->
                if (window == null) {
                    localBudget = CorridorBudget()
                    dataBudget = CorridorBudget()
                    lastLine = null
                    warmed.clear()
                    requested.clear()
                    CorridorTiles.clear()
                    return@collectLatest
                }
                if (lastLine != window.line || window.paused) CorridorTiles.clear()
                if (lastLine != window.line) {
                    warmed.clear()
                    requested.clear()
                    lastLine = window.line
                }
                if (window.paused) return@collectLatest
                delay(350)
                val archives = basemap.installedAlong(window.line)
                val bounds = basemap.installedRegions()
                val networkClient = connection?.let { active ->
                    client.newBuilder().socketFactory(active.socketFactory).dns(object : Dns {
                        override fun lookup(hostname: String) = active.getAllByName(hostname).toList()
                    }).build()
                }
                val job = currentCoroutineContext()
                for (tile in corridorTiles(window.line, window.traveledM)) {
                    if (localBudget.spent >= CORRIDOR_TRIP_BYTES && dataBudget.spent > CORRIDOR_TRIP_BYTES - CORRIDOR_TILE_BYTES) break
                    if (withTimeoutOrNull(2_500) { while (!CorridorTiles.quiet()) delay(60); true } != true) break
                    val key = Triple(tile.z, tile.x, tile.y)
                    if (key in warmed) continue
                    val available = archives.firstOrNull { file ->
                        val box = bounds[file.nameWithoutExtension] ?: return@firstOrNull false
                        RegionPolys.boxCovers(box[0], box[1], box[2], box[3], tile.point.lat, tile.point.lng) &&
                            PmtilesReader.warmTile(file, tile.z, tile.x, tile.y) { bytes ->
                                job.isActive && CorridorTiles.quiet() && localBudget.reserve(bytes)
                            }
                    }
                    if (available != null) {
                        if (warmed.size == 128) warmed.remove(warmed.first())
                        warmed += key
                        continue
                    }
                    val url = CorridorTiles.url(tile) ?: continue
                    if (networkClient != null && connection == network.value && CorridorTiles.quiet() &&
                        CorridorTiles.tile(url) == null && url !in requested && dataBudget.reserve(CORRIDOR_TILE_BYTES)
                    ) {
                        requested += url
                        CorridorTiles.fetch(networkClient.newCall(Request.Builder().url(url).build()))
                    }
                }
            }
        }.invokeOnCompletion {
            callback?.let { runCatching { connectivity?.unregisterNetworkCallback(it) } }
        }
    }
}

internal fun NetworkCapabilities.allowsCorridorData(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
