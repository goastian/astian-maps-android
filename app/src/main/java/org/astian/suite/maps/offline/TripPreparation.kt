package org.astian.suite.maps.offline

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.astian.suite.maps.core.config.AstianLinks
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.core.model.distanceTo

enum class TripCoverage { FULL, PARTIAL, NONE }

data class TripComponent(
    val part: OfflinePart,
    val coverage: TripCoverage,
    val regionsToDownload: List<String> = emptyList(),
    val hasUncoveredSegments: Boolean = false,
)

class TripPlan internal constructor(
    val components: List<TripComponent>,
    internal val routing: List<RoutingRegion>,
    internal val maps: List<PmtilesRegionStore.Region>,
    internal val glyphs: Boolean,
    val requiredBytes: Long?,
    val hasSpace: Boolean,
) {
    val coverage: TripCoverage get() = when {
        components.all { it.coverage == TripCoverage.FULL } -> TripCoverage.FULL
        components.any { it.part != OfflinePart.GLYPHS && it.coverage != TripCoverage.NONE } -> TripCoverage.PARTIAL
        else -> TripCoverage.NONE
    }
    val hasDownloads: Boolean get() = routing.isNotEmpty() || maps.isNotEmpty() || glyphs
}

@Singleton
class TripPreparation @Inject constructor(
    @ApplicationContext private val context: Context,
    private val catalog: RegionCatalog,
    private val routing: ObfStore,
    private val maps: BasemapTileStore,
    private val http: OkHttpClient,
) {
    private val downloads = Mutex()

    suspend fun check(route: Route): TripPlan = withContext(Dispatchers.IO) {
        RegionPolys.ensureLoaded(context)
        val routingPoints = route.polyline
        val mapPoints = route.drawPolyline?.takeIf { it.size > 1 } ?: routingPoints
        val installedRouting = routing.installedRegions().map { (id, box) ->
            RoutingRegion(id, id, "", 0, box[0], box[1], box[2], box[3])
        }
        val installedMaps = maps.installed()
        val mapIndex = maps.installedRegions()
        val unindexedMaps = installedMaps.keys - mapIndex.keys - BasemapTileStore.WORLD_ID
        val localMaps = mapIndex.map { (id, box) ->
            PmtilesRegionStore.Region(id, id, "", 0.0, box[0], box[1], box[2], box[3])
        }
        val routingVerified = mutableMapOf<String, Boolean>()
        val mapVerified = mutableMapOf<String, Boolean>()
        val mapProbes = mutableMapOf<String, RoadCoverage>()
        fun mapHasRoads(id: String, point: LatLng): Boolean =
            installedMaps[id]?.let { file ->
                mapVerified.getOrPut(id) { maps.verified(id) } &&
                    mapProbes.getOrPut(id) { RoadCoverage(file) }.covers(point)
            } == true

        fun RoutingRegion.contains(point: LatLng) =
            point.lat in s..n && point.lng in w..e && covers(point.lat, point.lng)

        fun PmtilesRegionStore.Region.contains(point: LatLng) =
            point.lat in s..n && point.lng in w..e && covers(point)

        val routingGaps = findTripGaps(routingPoints) { point ->
            installedRouting.any { it.contains(point) && routingVerified.getOrPut(it.id) { routing.verified(it.id) } }
        }
        val mapGaps = findTripGaps(mapPoints) { point ->
            localMaps.any { it.id != BasemapTileStore.WORLD_ID && it.contains(point) && mapHasRoads(it.id, point) } ||
                unindexedMaps.any { mapHasRoads(it, point) }
        }
        val (routingCatalog, mapCatalog) = coroutineScope {
            val obfs = async { if (routingGaps.points.isEmpty()) emptyList() else catalog.manifest(AstianLinks.obfManifest()) }
            val archives = async { if (mapGaps.points.isEmpty()) emptyList() else maps.manifest(AstianLinks.basemapManifest()) }
            obfs.await() to archives.await()
        }

        val routingOptions = routingCatalog.sortedBy { it.boxArea() }
        val mapOptions = mapCatalog.filter { it.id != BasemapTileStore.WORLD_ID }.sortedBy { it.area() }
        val routingNeeded = routingGaps.resolve(OfflinePart.ROUTING, RoutingRegion::id, RoutingRegion::name) { point ->
            routingOptions.firstOrNull { it.contains(point) && routingVerified[it.id] != true }
        }
        val mapsNeeded = mapGaps.resolve(OfflinePart.MAP, PmtilesRegionStore.Region::id, PmtilesRegionStore.Region::name) { point ->
            mapOptions.firstOrNull { it.contains(point) && mapVerified[it.id] != true }
        }

        val glyphDownload = !GlyphPackStore.installed(context)
        val spritesNeeded = !GlyphPackStore.spritesInstalled(context)
        val glyphsNeeded = glyphDownload || spritesNeeded
        val glyphs = TripComponent(OfflinePart.GLYPHS, if (glyphsNeeded) TripCoverage.NONE else TripCoverage.FULL)
        val (bytes, fits) = space(routingNeeded.second, mapsNeeded.second, glyphDownload, spritesNeeded)
        TripPlan(listOf(mapsNeeded.first, routingNeeded.first, glyphs), routingNeeded.second, mapsNeeded.second, glyphsNeeded, bytes, fits)
    }

    suspend fun download(plan: TripPlan): Boolean = downloads.withLock {
        if (!plan.hasDownloads || !plan.hasSpace) return@withLock false
        val job = currentCoroutineContext()
        val active = { job.isActive }
        var success = true
        if (plan.glyphs) {
            success = withContext(Dispatchers.IO) {
                GlyphPackStore.ensureSprite(context)
                GlyphPackStore.ensureInstalled(context, http, active = active) && GlyphPackStore.spritesInstalled(context)
            }
        }
        for (region in plan.routing) {
            job.ensureActive()
            val ok = routing.downloadMissing(region, active)
            success = success && ok
        }
        for (region in plan.maps) {
            job.ensureActive()
            val ok = maps.download(region, active = active) {}
            success = success && ok
        }
        success
    }

    private fun space(
        routing: List<RoutingRegion>,
        maps: List<PmtilesRegionStore.Region>,
        glyphs: Boolean,
        sprites: Boolean,
    ): Pair<Long?, Boolean> {
        val sizes = routing.map { maxOf(it.sizeMb, it.installedMb).toDouble() } + maps.map { it.sizeMb }
        val regionBytes = sizes.filter { it.isFinite() && it > 0 }.sumOf { ceil(it * MB).toLong() }
        val glyphBytes = if (glyphs) GLYPH_INSTALLED_BYTES else 0
        val tempBytes = if (glyphs) GLYPH_TMP_BYTES else 0
        val spriteBytes = if (sprites) SPRITE_BYTES else 0
        val archiveBytes = regionBytes + glyphBytes
        val internalBytes = spriteBytes + tempBytes
        val root = StorageLocation.root(context)
        val onCard = root != context.filesDir
        val total = if (onCard) archiveBytes + internalBytes
        else maxOf(archiveBytes + spriteBytes, glyphBytes + internalBytes)
        val fits = if (onCard) root.usableSpace >= archiveBytes && context.cacheDir.usableSpace >= internalBytes
        else root.usableSpace >= total
        return total.takeIf { sizes.all { it.isFinite() && it > 0 } } to fits
    }

    private class RoadCoverage(private val file: File) {
        private val zoom = PmtilesReader.header(file)?.let { 12.coerceIn(it.minZoom, it.maxZoom) }
        private val probes = mutableMapOf<Pair<Int, Int>, Boolean>()

        fun covers(point: LatLng): Boolean {
            val z = zoom ?: return false
            val tile = PmtilesReader.tileOf(point.lat, point.lng, z)
            return probes.getOrPut(tile) { PmtilesReader.hasRoads(file, z, tile.first, tile.second) == true }
        }
    }

    private companion object {
        const val MB = 1_000_000L
        const val GLYPH_INSTALLED_BYTES = 200 * MB
        const val GLYPH_TMP_BYTES = 200 * MB
        const val SPRITE_BYTES = 2 * MB
    }
}

internal data class TripGaps(val coverage: TripCoverage, val points: List<LatLng>) {
    suspend fun <T> resolve(
        part: OfflinePart,
        id: (T) -> String,
        name: (T) -> String,
        find: (LatLng) -> T?,
    ): Pair<TripComponent, List<T>> {
        val job = currentCoroutineContext()
        val regions = linkedMapOf<String, T>()
        var uncovered = coverage == TripCoverage.NONE && points.isEmpty()
        for (point in points) {
            job.ensureActive()
            val region = find(point)
            if (region == null) uncovered = true else regions.putIfAbsent(id(region), region)
        }
        val packages = regions.values.toList()
        return TripComponent(part, coverage, packages.map(name).distinct(), uncovered) to packages
    }
}

internal suspend fun findTripGaps(polyline: List<LatLng>, covered: (LatLng) -> Boolean): TripGaps {
    val job = currentCoroutineContext()
    val gaps = mutableListOf<LatLng>()
    var anyCovered = false
    for (point in tripSamples(polyline)) {
        job.ensureActive()
        if (covered(point)) anyCovered = true else gaps += point
    }
    val coverage = when {
        !anyCovered -> TripCoverage.NONE
        gaps.isEmpty() -> TripCoverage.FULL
        else -> TripCoverage.PARTIAL
    }
    return TripGaps(coverage, gaps)
}

internal fun tripSamples(polyline: List<LatLng>): Sequence<LatLng> = sequence {
    if (polyline.size < 2) return@sequence
    yield(polyline.first())
    for (i in 1 until polyline.size) {
        val a = polyline[i - 1]
        val b = polyline[i]
        val divisions = ceil(a.distanceTo(b) / 250.0).toInt().coerceAtLeast(1)
        val longitudeDelta = (b.lng - a.lng + 540) % 360 - 180
        for (step in 1 until divisions) {
            val fraction = step.toDouble() / divisions
            val longitude = (a.lng + longitudeDelta * fraction + 540) % 360 - 180
            yield(LatLng(a.lat + (b.lat - a.lat) * fraction, longitude))
        }
        yield(b)
    }
}
