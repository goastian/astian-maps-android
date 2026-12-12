package org.astian.suite.maps.offline

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import android.database.sqlite.SQLiteDatabase
import android.provider.Settings
import android.util.Log
import androidx.car.app.OnDoneCallback
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.astian.suite.maps.R
import org.astian.suite.maps.car.offlineCarMapStyle
import org.astian.suite.maps.car.screen.tripPreparationTemplate
import org.astian.suite.maps.core.config.AstianLinks
import org.astian.suite.maps.core.data.ObfRouteEngine
import org.astian.suite.maps.core.data.OfflinePacks
import org.astian.suite.maps.core.data.OfflinePoiStore
import org.astian.suite.maps.core.model.LatLng
import org.astian.suite.maps.core.model.Route
import org.astian.suite.maps.core.model.TravelMode
import org.astian.suite.maps.core.nav.NavEngine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng as MapLatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter

@RunWith(AndroidJUnit4::class)
class RegionDownloadDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var context: Context
    private lateinit var root: File
    private lateinit var server: FixtureServer
    private lateinit var routing: ObfStore
    private lateinit var search: PoiPackStore
    private lateinit var places: PlacesTileStore
    private lateinit var maps: BasemapTileStore
    private lateinit var downloader: RegionDownloader
    private lateinit var http: OkHttpClient
    private var previousLinks = emptyMap<String, String>()
    private val region get() = RoutingRegion("e03", "Región E03", server.url("/routing.obf"), 1, 43.724, 7.409, 43.755, 7.44, rev = 20261128)

    @Before fun setup() {
        root = File(instrumentation.targetContext.cacheDir, "e03-${System.nanoTime()}").apply { mkdirs() }
        context = object : ContextWrapper(instrumentation.targetContext) {
            override fun getFilesDir() = root
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        }
        StorageLocation.mode.value = StorageLocation.INTERNAL
        http = OkHttpClient.Builder().callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
        server = FixtureServer()
        previousLinks = AstianLinks.overrides
        AstianLinks.overrides = previousLinks + mapOf(
            AstianLinks.POI_PACK_MANIFEST to server.url("/search.json"),
            AstianLinks.PLACES_MANIFEST to server.url("/places.json"),
            AstianLinks.BASEMAP_MANIFEST to server.url("/map.json"),
            AstianLinks.OBF_MANIFEST to server.url("/routing.json"),
            AstianLinks.MAP_FONTS_PACK to server.url("/glyphs.zip"),
        )
        fun asset(name: String) = instrumentation.context.assets.open("e03/$name").use { it.readBytes() }
        server.put("/routing.obf", asset("monaco.obf"))
        server.put("/map.pmtiles", asset("monaco.pmtiles"))
        server.put("/places.pmtiles", asset("monaco.pmtiles"))
        server.put("/glyphs.zip", asset("glyphs.zip"))
        server.put("/search.zip", placePack())
        server.put("/search.json", catalog("/search.zip"))
        server.put("/places.json", catalog("/places.pmtiles"))
        server.put("/map.json", catalog("/map.pmtiles"))
        server.put("/routing.json", catalog("/routing.obf"))
        routing = ObfStore(context, http)
        search = PoiPackStore(context, http)
        places = PlacesTileStore(context, http)
        maps = BasemapTileStore(context, http)
        downloader = newDownloader()
    }

    @After fun cleanup() {
        AstianLinks.overrides = previousLinks
        OfflineRegionTestActivity.trip = null
        OfflinePacks.reload(emptyList())
        server.close()
        root.deleteRecursively()
    }

    @Test fun e18PhoneShowsPartialCoverageAndOffersOnlineContinuation(): Unit = runBlocking {
        assertTrue(routing.downloadMissing(region, active = { true }))
        val trip = TripPreparation(context, RegionCatalog(http, context), routing, maps, http)
        val continued = AtomicBoolean(false)
        OfflineRegionTestActivity.trip = Triple(trip, e18Route()) { continued.set(true) }
        val intent = Intent(instrumentation.targetContext, OfflineRegionTestActivity::class.java)
        ActivityScenario.launch<OfflineRegionTestActivity>(intent).use {
            val device = UiDevice.getInstance(instrumentation)
            assertTrue(device.wait(Until.hasObject(By.text("Cobertura parcial")), 10_000))
            assertTrue(device.hasObject(By.textContains("Mapa vial")))
            assertTrue(device.hasObject(By.textContains("Región E03")))
            assertTrue(device.hasObject(By.textContains("Se necesitan aprox.")))
            assertTrue(device.hasObject(By.text("Descargar faltantes")))
            device.findObject(By.text("Continuar con conexión")).click()
            instrumentation.waitForIdleSync()
            assertTrue(continued.get())
            assertEquals(0, server.count("/map.pmtiles"))
        }
    }

    @Test fun e18CompletesOnlyMissingPartsAndRendersAndRoutesInAirplaneMode(): Unit = runBlocking {
        server.put("/glyphs.zip", glyphsWithPunctuation())
        val trip = TripPreparation(context, RegionCatalog(http, context), routing, maps, http)
        val route = e18Route()
        assertTrue(routing.downloadMissing(region, active = { true }))
        val plan = trip.check(route)
        assertEquals(TripCoverage.PARTIAL, plan.coverage)
        assertTrue(plan.hasSpace)
        assertTrue(plan.requiredBytes!! > 1_000_000)
        assertEquals(listOf(region.name), plan.components.first().regionsToDownload)

        val carStart = AtomicBoolean(false)
        instrumentation.runOnMainSync {
            val car = tripPreparationTemplate(context, plan, null, offlineRoute = false, {}, { carStart.set(true) })
            assertEquals(4, car.pane.rows.size)
            val actions = car.pane.actions
            assertEquals(context.getString(R.string.offline_trip_continue_online), actions[0].title?.toCharSequence().toString())
            assertFalse(actions[0].onClickDelegate!!.isParkedOnly)
            assertTrue(actions[1].onClickDelegate!!.isParkedOnly)
            actions[0].onClickDelegate!!.sendClick(object : OnDoneCallback {})
        }
        instrumentation.waitForIdleSync()
        assertTrue(carStart.get())
        assertTrue(trip.download(plan))
        assertEquals(1, server.count("/routing.obf"))
        assertEquals(1, server.count("/map.pmtiles"))
        assertEquals(1, server.count("/glyphs.zip"))
        assertEquals(0, server.count("/search.zip"))
        val drive = ObfRouteEngine(File(root, "obf"))
        val device = UiDevice.getInstance(instrumentation)
        val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
        val wifi = Settings.Global.getInt(context.contentResolver, "wifi_on", 0)
        val bluetooth = Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0)
        try {
            device.executeShellCommand("cmd connectivity airplane-mode enable")
            device.executeShellCommand("svc wifi disable")
            assertEquals(1, Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0))
            server.close()
            val prepared = trip.check(route)
            assertEquals(TripCoverage.FULL, prepared.coverage)
            assertEquals(0L, prepared.requiredBytes)
            assertFalse(prepared.hasDownloads)
            val offline = drive.route(route.polyline.first(), route.polyline.last(), TravelMode.DRIVE, maxMs = 20_000).first()
            assertTrue(NavEngine.startPrompts(offline, imperial = false).isNotEmpty())
            assertEquals(TripCoverage.FULL, trip.check(offline).coverage)
            captureScreen(RegionDownloadReport(region.id, region.name), "e18-phone-airplane.png", renderMap = true)
            assertOfflineCarSnapshot()
            Log.i("E18", "AIRPLANE_OK: route with ${offline.polyline.size} points, offline guidance and both map surfaces")
        } finally {
            if (airplane == 0) device.executeShellCommand("cmd connectivity airplane-mode disable")
            if (wifi > 0) device.executeShellCommand("svc wifi enable")
            if (bluetooth == 1 && Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0) == 0) {
                device.executeShellCommand("cmd bluetooth_manager enable")
            }
        }
    }

    @Test fun e18ChecksBetweenVerticesAndReportsUnpublishedSections(): Unit = runBlocking {
        assertTrue(routing.downloadMissing(region, active = { true }))
        val route = Route(
            listOf(LatLng(43.7384, 7.4246), LatLng(43.780, 7.490), LatLng(43.740, 7.426)),
            emptyList(), 10_000.0, 600.0, null,
        )
        server.put("/map.json", catalog("/map.pmtiles", BasemapTileStore.WORLD_ID))
        val trip = TripPreparation(context, RegionCatalog(http, context), routing, maps, http)
        val plan = trip.check(route)
        assertEquals(TripCoverage.NONE, plan.components.first().coverage)
        assertTrue(plan.components[0].hasUncoveredSegments)
        assertEquals(TripCoverage.PARTIAL, plan.components[1].coverage)
        assertTrue(plan.components[1].hasUncoveredSegments)
        assertTrue(plan.maps.isEmpty())
        assertTrue(plan.routing.isEmpty())
        val sameEnds = listOf(LatLng(0.0, -0.02), LatLng(0.0, 0.02))
        assertEquals(TripCoverage.PARTIAL, findTripGaps(sameEnds) { kotlin.math.abs(it.lng) > 0.003 }.coverage)
    }

    private fun e18Route() =
        Route(listOf(LatLng(43.73687, 7.42147), LatLng(43.73976, 7.42675)), emptyList(), 650.0, 80.0, null)

    private fun glyphsWithPunctuation(): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for (asset in listOf("e03/glyphs.zip", "e18/glyphs-punctuation.zip")) {
                ZipInputStream(instrumentation.context.assets.open(asset)).use { input ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        zip.putNextEntry(ZipEntry(entry.name))
                        input.copyTo(zip)
                        zip.closeEntry()
                    }
                }
            }
        }
    }.toByteArray()

    private fun assertOfflineCarSnapshot() {
        val archive = checkNotNull(maps.installedFor(LatLng(43.7384, 7.4246), keepMounted = true))
        val completed = CompletableFuture<org.maplibre.android.snapshotter.MapSnapshot>()
        var renderer: MapSnapshotter? = null
        instrumentation.runOnMainSync {
            MapLibre.getInstance(context)
            LocalBasemapTiles.installIntoMapLibre()
            val style = checkNotNull(offlineCarMapStyle(context, false, archive))
            val options = MapSnapshotter.Options(640, 400)
                .withStyleBuilder(Style.Builder().fromJson(style))
                .withCameraPosition(CameraPosition.Builder().target(MapLatLng(43.7384, 7.4246)).zoom(15.0).build())
                .withLogo(false)
            renderer = MapSnapshotter(context, options)
            renderer!!.start({ completed.complete(it) }, { completed.completeExceptionally(AssertionError(it)) })
        }
        try {
            val snapshot = completed.get(30, TimeUnit.SECONDS)
            val colors = mutableSetOf<Int>()
            for (x in 80..560 step 4) for (y in 30..340 step 4) colors += snapshot.bitmap.getPixel(x, y)
            assertTrue("Android Auto's map style must render local vector detail, colors=${colors.size}", colors.size > 30)
        } finally {
            instrumentation.runOnMainSync { renderer?.cancel() }
        }
    }

    @Test fun inaccessibleCatalogNeverReportsReady(): Unit = runBlocking {
        server.fail("/map.json")
        val result = download()
        assertFalse(result.complete)
        assertTrue(result.parts.getValue(OfflinePart.MAP).catalogFailed)
        assertEquals(OfflineDownloadState.FAILED, result.parts.getValue(OfflinePart.MAP).state)
        assertTrue(result.routingAvailable)
        assertTrue(result.searchAvailable)
        captureScreen(result, "e03-catalog-unavailable.png", renderMap = false)
        assertTrue(regionDownloadDescription(context, result).contains(context.getString(R.string.offline_status_catalog_failed)))
        assertFalse(regionDownloadDescription(context, result).contains(context.getString(R.string.mapvm_region_ready, region.name)))
    }

    @Test fun malformedCatalogIsAnErrorRatherThanUnpublished(): Unit = runBlocking {
        server.put("/map.json", "{broken".toByteArray())
        val result = downloader.fetchRegionArchives(region, maps, server.url("/map.json"))
        assertTrue(result.catalogFailed)
        assertEquals(OfflineDownloadState.FAILED, result.state)
    }

    @Test fun anEmptyPublishedCatalogExplicitlySaysNoMapIsPublished(): Unit = runBlocking {
        server.put("/map.json", "{\"regions\":[]}".toByteArray())
        val result = download()
        assertFalse(result.complete)
        assertEquals(OfflineDownloadState.NOT_PUBLISHED, result.parts.getValue(OfflinePart.MAP).state)
        assertFalse(result.parts.getValue(OfflinePart.MAP).catalogFailed)
        assertTrue(regionDownloadDescription(context, result).contains(context.getString(R.string.offline_status_not_published)))
    }

    @Test fun theWorldOverviewDoesNotCountAsTheRegionMap(): Unit = runBlocking {
        server.put("/map.json", catalog("/map.pmtiles", id = BasemapTileStore.WORLD_ID))
        val result = download()
        assertFalse(result.complete)
        assertEquals(OfflineDownloadState.NOT_PUBLISHED, result.parts.getValue(OfflinePart.MAP).state)
        assertEquals(0, server.count("/map.pmtiles"))
    }

    @Test fun missingSearchCatalogDoesNotPromiseSearch(): Unit = runBlocking {
        server.fail("/search.json")
        val result = download()
        assertFalse(result.complete)
        assertFalse(result.searchAvailable)
        assertTrue(result.mapAvailable)
        assertTrue(result.parts.getValue(OfflinePart.SEARCH).catalogFailed)
    }

    @Test fun anUnpublishedOptionalLayerDoesNotBlockVerifiedMapAndSearch(): Unit = runBlocking {
        server.put("/places.json", "{\"regions\":[]}".toByteArray())
        val result = download()
        assertTrue(result.complete)
        assertTrue(result.searchAvailable)
        assertEquals(OfflineDownloadState.NOT_PUBLISHED, result.parts.getValue(OfflinePart.PLACES).state)
    }

    @Test fun aDisabledPlacesLayerDoesNotFetchItsCatalog(): Unit = runBlocking {
        val result = downloader.download(region, includePlaces = false)
        assertTrue(result.complete)
        assertEquals(0, server.count("/places.json"))
        assertEquals(OfflineDownloadState.SKIPPED, result.parts.getValue(OfflinePart.PLACES).state)
    }

    @Test fun partialDownloadRetriesOnlyTheMissingArchive(): Unit = runBlocking {
        val json = JSONObject().put("regions", JSONArray().put(row("/map.pmtiles", "west"))
            .put(row("/east.pmtiles", "east")))
        server.put("/map.json", json.toString().toByteArray())
        server.put("/east.pmtiles", server.body("/map.pmtiles"))
        server.fail("/east.pmtiles")
        val first = download()
        assertFalse(first.complete)
        assertTrue(maps.verified("west"))
        server.recover("/east.pmtiles")
        val second = download()
        assertTrue(second.complete)
        assertEquals(1, server.count("/routing.obf"))
        assertEquals(1, server.count("/search.zip"))
        assertEquals(1, server.count("/places.pmtiles"))
        assertEquals(1, server.count("/map.pmtiles"))
        assertEquals(2, server.count("/east.pmtiles"))
        assertEquals(1, server.count("/glyphs.zip"))
    }

    @Test fun failedCatalogCanBeRetriedImmediatelyWithoutWaitingForTheMemo(): Unit = runBlocking {
        server.fail("/map.json")
        assertFalse(download().complete)
        server.recover("/map.json")
        assertTrue(download().complete)
        assertEquals(1, server.count("/routing.obf"))
        assertEquals(1, server.count("/search.zip"))
        assertEquals(2, server.count("/map.json"))
    }

    @Test fun failedGlyphsPreventReadyAndRetryLeavesMapAndRoutingUntouched(): Unit = runBlocking {
        server.fail("/glyphs.zip")
        val first = download()
        assertFalse(first.complete)
        assertFalse(first.mapAvailable)
        server.recover("/glyphs.zip")
        assertTrue(download().complete)
        assertEquals(1, server.count("/map.pmtiles"))
        assertEquals(1, server.count("/routing.obf"))
        assertEquals(2, server.count("/glyphs.zip"))
    }

    @Test fun cancellationBeforeStartingNeverCreatesAReadyRegion(): Unit = runBlocking {
        val result = downloader.download(region, includePlaces = true, active = { false })
        assertTrue(result.cancelled)
        assertFalse(result.complete)
        assertTrue(newDownloader().reports().getValue(region.id).cancelled)
        assertEquals(0, server.count("/routing.obf"))
        assertEquals(0, server.count("/map.json"))
    }

    @Test fun cancelledArchiveIsNotInstalledAndDoesNotDiscardVerifiedRouting(): Unit = runBlocking {
        val active = AtomicBoolean(true)
        val result = downloader.download(region, true, active = active::get, onProgress = { part, pct ->
            if (part == OfflinePart.MAP && pct > 0) active.set(false)
        })
        assertTrue(result.cancelled)
        assertFalse(result.complete)
        assertTrue(routing.verified(region.id))
        assertTrue(search.verified(region.id))
        assertFalse(maps.verified(region.id))
        assertFalse(File(root, "basemap/e03.pmtiles.tmp").exists())
        assertEquals(OfflineDownloadState.CANCELLED, result.parts.getValue(OfflinePart.MAP).state)
        assertTrue(download().complete)
        assertEquals(1, server.count("/routing.obf"))
        assertEquals(1, server.count("/search.zip"))
    }

    @Test fun invalidArchiveNeverBecomesAnInstalledMap(): Unit = runBlocking {
        server.put("/map.pmtiles", ByteArray(1024))
        assertFalse(download().complete)
        assertFalse(maps.verified(region.id))
        assertFalse(File(root, "basemap/e03.pmtiles").exists())
    }

    @Test fun retryRepairsAnIncompleteSpriteWithoutDownloadingVerifiedComponents(): Unit = runBlocking {
        assertTrue(download().complete)
        File(root, "sprites/ofm@2x.png").writeBytes(ByteArray(0))
        assertFalse(newDownloader().reports().getValue(region.id).complete)
        assertTrue(download().complete)
        assertTrue(GlyphPackStore.spritesInstalled(context))
        assertEquals(1, server.count("/glyphs.zip"))
        assertEquals(1, server.count("/map.pmtiles"))
        assertEquals(1, server.count("/routing.obf"))
    }

    @Test fun retryVerifiesAndReplacesACorruptInstalledFile(): Unit = runBlocking {
        assertTrue(download().complete)
        File(root, "basemap/e03.pmtiles").writeBytes(ByteArray(1024))
        assertFalse(newDownloader().reports().getValue(region.id).complete)
        assertTrue(download().complete)
        assertEquals(2, server.count("/map.pmtiles"))
        assertEquals(1, server.count("/routing.obf"))
        assertEquals(1, server.count("/search.zip"))
    }

    @Test fun installedResultsAndTheirCapabilitiesSurviveRecreation(): Unit = runBlocking {
        assertTrue(download().complete)
        val report = newDownloader().reports().getValue(region.id)
        assertTrue(report.complete)
        assertTrue(report.mapAvailable)
        assertTrue(report.searchAvailable)
        assertTrue(report.routingAvailable)
        val again = download()
        assertTrue(again.parts.values.filter { it.available }.all { it.state == OfflineDownloadState.INSTALLED })
        assertEquals(1, server.count("/map.pmtiles"))
    }

    @Test fun forgettingARegionRemovesItsReadyStatus(): Unit = runBlocking {
        assertTrue(download().complete)
        downloader.forget(region.id)
        assertFalse(newDownloader().reports().containsKey(region.id))
        assertTrue(routing.verified(region.id))
    }

    @Test fun aLargeSharedPackIsDeferredUntilCompletionIsRequested(): Unit = runBlocking {
        val child = region.copy(name = "Parte (Parent)")
        val pack = row("/search.zip", "parent").put("name", "Parent").put("sizeMb", 700)
        server.put("/search.json", JSONObject().put("regions", JSONArray().put(pack)).toString().toByteArray())
        val first = downloader.download(child, includePlaces = true)
        assertEquals(OfflineDownloadState.DEFERRED, first.parts.getValue(OfflinePart.SEARCH).state)
        assertFalse(first.complete)
        assertEquals(0, server.count("/search.zip"))
        assertTrue(downloader.download(child, includePlaces = true, includeSharedPack = true).complete)
        assertEquals(1, server.count("/search.zip"))
        assertEquals(1, server.count("/routing.obf"))
        assertEquals(1, server.count("/map.pmtiles"))
    }

    @Test fun missingOptionalCatalogIsStillAnErrorRatherThanAReadyRegion(): Unit = runBlocking {
        server.fail("/places.json")
        val report = download()
        assertFalse(report.complete)
        assertTrue(report.mapAvailable)
        assertTrue(report.parts.getValue(OfflinePart.PLACES).catalogFailed)
    }

    @Test fun airplaneModeKeepsRealRoutesMapTilesAndSearchAvailable(): Unit = runBlocking {
        assertTrue(download().complete)
        val device = UiDevice.getInstance(instrumentation)
        val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
        val wifi = Settings.Global.getInt(context.contentResolver, "wifi_on", 0)
        val bluetooth = Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0)
        try {
            device.executeShellCommand("cmd connectivity airplane-mode enable")
            device.executeShellCommand("svc wifi disable")
            assertEquals(1, Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0))
            server.close()
            assertTrue(newDownloader().reports().getValue(region.id).complete)
            val at = LatLng(43.7384, 7.4246)
            Log.i("E03", "PACKS: registered=${OfflinePacks.dbs.map { it.path to it.isOpen }}, rows=${OfflinePacks.count("poi")}, installed=${search.installedPaths()}")
            val results = OfflinePoiStore(context).search("Café E03", at)
            assertTrue("Fixture search must return Café E03; results=${results.map { it.id }}; registered=${OfflinePacks.dbs.map { it.path to it.isOpen }}", results.any { it.id == "e03-cafe" })
            val file = File(root, "basemap/e03.pmtiles")
            val header = PmtilesReader.header(file)!!
            val (x, y) = PmtilesReader.tileOf(at.lat, at.lng, header.maxZoom)
            val tile = PmtilesReader.tileBytes(file, header.maxZoom, x, y)
            assertNotNull("The installed map must supply a real vector tile", tile)
            assertTrue(PmtilesReader.layerNames(tile!!).contains(PmtilesReader.ROAD_LAYER))
            assertTrue(GlyphPackStore.installed(context))
            assertTrue(GlyphPackStore.spritesInstalled(context))
            captureScreen(newDownloader().reports().getValue(region.id), "e03-airplane.png", renderMap = true)
            val routes = ObfRouteEngine(File(root, "obf")).route(
                LatLng(43.73687, 7.42147), LatLng(43.73976, 7.42675), TravelMode.WALK, maxMs = 20000,
            )
            assertTrue("The real OBF must calculate an offline walking route", routes.isNotEmpty())
            Log.i("E03", "AIRPLANE_OK: offline route=${routes.first().polyline.size} points; map layers=${PmtilesReader.layerNames(tile)}; search=${results.size}; glyphs and sprites local")
        } finally {
            if (airplane == 0) device.executeShellCommand("cmd connectivity airplane-mode disable")
            if (wifi > 0) device.executeShellCommand("svc wifi enable")
            if (bluetooth == 1 && Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0) == 0) {
                device.executeShellCommand("cmd bluetooth_manager enable")
            }
        }
    }

    private fun captureScreen(report: RegionDownloadReport, name: String, renderMap: Boolean) {
        OfflineRegionTestActivity.report = report
        val intent = Intent(instrumentation.targetContext, OfflineRegionTestActivity::class.java).putExtra("offline_root", root.path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ActivityScenario.launch<OfflineRegionTestActivity>(intent).use { scenario ->
            val device = UiDevice.getInstance(instrumentation)
            assertTrue(device.wait(Until.hasObject(By.textContains("E03 ·")), 10000))
            if (renderMap) {
                var roads = 0
                val deadline = android.os.SystemClock.elapsedRealtime() + 15000
                while (roads == 0 && android.os.SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { roads = it.renderedRoads() }
                    if (roads == 0) android.os.SystemClock.sleep(100)
                }
                assertTrue("MapLibre must draw roads from the local map in airplane mode", roads > 0)
                Log.i("E03", "MAPLIBRE_OFFLINE: $roads road features rendered")
            } else assertTrue(device.wait(Until.hasObject(By.textContains("catálogo no disponible")), 5000))
            val out = File(instrumentation.targetContext.filesDir, name)
            assertTrue(device.takeScreenshot(out))
        }
        OfflineRegionTestActivity.report = null
    }

    private fun newDownloader() = RegionDownloader(context, http, routing, search, places, maps)
    private suspend fun download() = downloader.download(region, includePlaces = true).also {
        Log.i("E03", "${it.id}: complete=${it.complete}, parts=${it.parts.mapValues { (_, p) -> p.state }}")
    }
    private fun catalog(path: String, id: String = region.id) = JSONObject().put("regions", JSONArray().put(row(path, id))).toString().toByteArray()
    private fun row(path: String, id: String) = JSONObject().put("id", id).put("name", "Región E03")
        .put("url", server.url(path)).put("sizeMb", 1).put("rev", 20261128)
        .put("bbox", JSONArray(listOf(43.724, 7.409, 43.755, 7.44)))

    private fun placePack(): ByteArray {
        val file = File(root, "fixture.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE poi(id TEXT PRIMARY KEY,name TEXT,lat REAL,lng REAL,category TEXT,address TEXT,phone TEXT,website TEXT,hours TEXT)")
            db.execSQL("CREATE TABLE streetname(sid INTEGER PRIMARY KEY,street TEXT,street_norm TEXT)")
            db.execSQL("CREATE TABLE addr(hn TEXT,sid INTEGER,city TEXT,lat REAL,lng REAL)")
            db.execSQL("CREATE TABLE streetpt(sid INTEGER,lat REAL,lng REAL)")
            db.execSQL("INSERT INTO poi VALUES('e03-cafe','Café E03',43.7384,7.4246,'cafe','Avenida E03 12',NULL,NULL,NULL)")
        }
        return ByteArrayOutputStream().also { out -> ZipOutputStream(out).use {
            it.putNextEntry(ZipEntry("places.db")); file.inputStream().use { input -> input.copyTo(it) }; it.closeEntry()
        } }.toByteArray()
    }

    private class FixtureServer : AutoCloseable {
        private val socket = ServerSocket(0)
        private val workers = Executors.newCachedThreadPool()
        private val bodies = ConcurrentHashMap<String, ByteArray>()
        private val failed = ConcurrentHashMap.newKeySet<String>()
        private val counts = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        init { workers.execute {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                workers.execute {
                    runCatching { client.use {
                        val reader = it.getInputStream().bufferedReader()
                        val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                        while (!reader.readLine().isNullOrEmpty()) {}
                        counts.computeIfAbsent(path) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                        val status = if (path in failed) 503 else if (bodies.containsKey(path)) 200 else 404
                        val body = if (status == 200) bodies.getValue(path) else ByteArray(0)
                        val output = it.getOutputStream()
                        output.write("HTTP/1.1 $status Test\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        output.write(body); output.flush()
                    } }
                }
            }
        } }
        fun url(path: String) = "http://127.0.0.1:${socket.localPort}$path"
        fun put(path: String, bytes: ByteArray) { bodies[path] = bytes }
        fun body(path: String) = bodies.getValue(path)
        fun fail(path: String) { failed.add(path) }
        fun recover(path: String) { failed.remove(path) }
        fun count(path: String) = counts[path]?.get() ?: 0
        override fun close() { if (!socket.isClosed) socket.close(); workers.shutdownNow() }
    }
}
