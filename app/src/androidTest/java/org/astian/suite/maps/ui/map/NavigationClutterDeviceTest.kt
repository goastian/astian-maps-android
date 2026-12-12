package org.astian.suite.maps.ui.map

import android.app.ActivityManager
import android.content.Intent
import android.graphics.PointF
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream
import org.astian.suite.maps.R
import org.astian.suite.maps.core.config.AstianLinks
import org.astian.suite.maps.service.NavigationService
import org.astian.suite.maps.ui.community.CommunityReports
import org.astian.suite.maps.ui.community.IncidentRecoveryDeviceTest.IncidentServer
import org.json.JSONObject
import org.astian.suite.maps.offline.StorageLocation
import org.astian.suite.maps.ui.AppLocale
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng

@RunWith(AndroidJUnit4::class)
class NavigationClutterDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    private lateinit var screen: NavigationUiTestActivity
    private val configurator = Configurator.getInstance()
    private var priorIdleTimeout = 0L

    @Before fun useShortIdleWait() {
        priorIdleTimeout = configurator.waitForIdleTimeout
        configurator.waitForIdleTimeout = 300L
    }

    @After fun restoreIdleWait() { configurator.waitForIdleTimeout = priorIdleTimeout }

    @Test fun dayAndNightKeepTheMapVisibleWhenPanelsOpen() = inAirplane {
        navigation("es", "portrait-day", dark = false, checkPanels = true)
        navigation("en", "portrait-night", dark = true, checkPanels = true)
    }

    @Test fun landscapeAndLargeTextKeepPrimaryControlsAccessible() = inAirplane {
        navigation("de", "landscape-large", landscape = true, scale = 1.5f, checkPanels = true)
        navigation("fr", "portrait-large", dark = false, scale = 1.6f)
    }

    @Test fun smallViewportAndMajorLanguages() = inAirplane {
        device.executeShellCommand("wm size 840x1866")
        try {
            navigation("pt-BR", "small-pt", scale = 1.45f, dark = false)
            navigation("ja", "small-ja", scale = 1.45f)
            navigation("zh-TW", "small-zh", scale = 1.45f)
            navigation("he", "small-he", scale = 1.45f)
        } finally {
            device.executeShellCommand("wm size reset")
        }
    }

    @Test fun airplaneDistinguishesDownloadedRoadsFromMissingDetail() = inAirplane {
        launch("es", Intent(context, NavigationUiTestActivity::class.java)) {
            awaitText(R.string.drive_map_downloaded)
            assertTrue(snapshot().roads > 0)
            capture("airplane-downloaded")
        }
        launch("es", Intent(context, NavigationUiTestActivity::class.java).putExtra("outside", true)) {
            awaitText(R.string.drive_map_no_detail)
            assertFalse(device.hasObject(By.text("Mapa descargado")))
            capture("airplane-no-detail")
        }
    }

    @Test fun activeNavigationCanRequestAudioFocusInBackground() {
        launch("en", Intent(context, NavigationUiTestActivity::class.java)) { activity ->
            val service = Intent(context, NavigationService::class.java)
            activity.onActivity { NavigationService.start(it) }
            try {
                val serviceManager = context.getSystemService(ActivityManager::class.java)
                @Suppress("DEPRECATION")
                fun navigatingInForeground() = serviceManager.getRunningServices(Int.MAX_VALUE).any {
                    it.service.className == NavigationService::class.java.name && it.foreground
                }
                val serviceDeadline = SystemClock.elapsedRealtime() + 10_000
                while (!navigatingInForeground() && SystemClock.elapsedRealtime() < serviceDeadline) {
                    SystemClock.sleep(100)
                }
                assertTrue("Navigation service must be running before backgrounding the app", navigatingInForeground())
                activity.onActivity { assertTrue(it.moveTaskToBack(true)) }
                val stopDeadline = SystemClock.elapsedRealtime() + 15_000
                while (activity.state.isAtLeast(Lifecycle.State.STARTED) && SystemClock.elapsedRealtime() < stopDeadline) {
                    SystemClock.sleep(100)
                }
                assertEquals("Navigation activity must be stopped before requesting focus", Lifecycle.State.CREATED, activity.state)
                assertTrue(navigatingInForeground())

                val audio = context.getSystemService(AudioManager::class.java)
                val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                    .build()
                try {
                    assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, audio.requestAudioFocus(focus))
                } finally {
                    audio.abandonAudioFocusRequest(focus)
                }
            } finally {
                context.stopService(service)
            }
        }
    }

    @Test fun stoppedAndMovingDetailMatchesInGuidedAndFreeDrive() = inAirplane {
        for (free in listOf(false, true)) {
            val intent = Intent(context, NavigationUiTestActivity::class.java).putExtra("free", free)
            launch("es", intent) { activity ->
                val mode = if (free) "free" else "guided"
                awaitText(R.string.drive_map_downloaded)
                waitForHouseNumbers("visible")
                capture("$mode-stopped")
                activity.onActivity { it.setSpeed(9f) }
                waitForHouseNumbers("none")
                capture("$mode-moving")
                activity.onActivity { it.setSpeed(0f) }
                waitForHouseNumbers("visible")
            }
        }
    }

    private fun waitForHouseNumbers(expected: String) {
        val visibility = AtomicReference<String>()
        val deadline = System.currentTimeMillis() + 12_000
        do {
            instrumentation.runOnMainSync { screen.camera { map ->
                visibility.set(map.style?.getLayer("astian-housenumber")?.visibility?.value)
            } }
            if (visibility.get() == expected) return
            Thread.sleep(200)
        } while (System.currentTimeMillis() < deadline)
        assertEquals("House number layer visibility", expected, visibility.get())
    }

    @Test fun sharedPolicyAndPanelBoundsOnPixel() {
        assertFalse(DriveMapDetail.reduced(true, 0f, false))
        assertTrue(DriveMapDetail.reduced(true, 4.5f, false))
        assertTrue(DriveMapDetail.reduced(true, 2f, true))
        assertFalse(DriveMapDetail.reduced(true, 1f, true))
        assertFalse(DriveMapDetail.reduced(false, 12f, true))
        val height = 2400.0
        val density = 2.625
        val cap = NavFraming.bottomPanelRoom(height, density)
        val arrow = height * (1 + NavFraming.DEFAULT_PAD) / 2
        assertTrue(height - cap > arrow + NavFraming.ARROW_BELOW_PX)
        assertTrue(BottomOverlay.NAV_STOPS.keepsDriveMapClear(true))
        assertTrue(BottomOverlay.RESULTS.keepsDriveMapClear(true))
        assertFalse(BottomOverlay.RESULTS.keepsDriveMapClear(false))
        assertFalse(BottomOverlay.animateChange(BottomOverlay.NAV_CONTROLS, BottomOverlay.STEPS))
    }

    private fun navigation(
        locale: String,
        name: String,
        dark: Boolean = true,
        landscape: Boolean = false,
        scale: Float = 1f,
        checkPanels: Boolean = false,
    ) {
        val intent = Intent(context, NavigationUiTestActivity::class.java)
            .putExtra("font_scale", scale).putExtra("landscape", landscape).putExtra("dark", dark)
            .putExtra("speed_mps", 3f)
        val links = AstianLinks.overrides
        DriveNoticeFixture().use { fixture ->
            AstianLinks.overrides = links + (AstianLinks.COMMUNITY_API to fixture.url)
            instrumentation.runOnMainSync {
                CommunityReports.setEnabled(context, false)
                CommunityReports.setEnabled(context, true)
            }
            try {
                launch(locale, intent) { activity ->
                    awaitText(R.string.drive_map_downloaded)
                    val more = text(R.string.place_more_options)
                    val report = text(R.string.community_report)
                    if (locale != "en") {
                        assertNotEquals("Localized report control", "Report", report)
                        assertNotEquals("Localized incident type", "Roadworks", text(R.string.incident_roadworks))
                    }
                    assertTrue("More options visible in $name", device.wait(Until.hasObject(By.desc(more)), 10_000))
                    capture("$name-clear")
                    assertTrue("Report visible in $name", device.hasObject(By.desc(report)))
                    assertTrue(device.hasObject(By.desc(text(R.string.nav_voice_button))) ||
                        device.hasObject(By.desc(text(R.string.nav_hold_controls))))
                    assertTrue("End navigation visible in $name", device.hasObject(By.desc(text(R.string.nav_end))))
                    assertTrue("Lane label visible in $name",
                        device.hasObject(By.descContains(text(R.string.nav_recommended_lanes, "2").substringBefore("2").trim())))
                    val baseline = snapshot()
                    assertTrue("Roads and route are rendered in $name", baseline.roads > 0 && baseline.route > 0)
                    assertOnScreen(baseline, name)
                    capture("$name-clear")

                    lateinit var point: org.astian.suite.maps.core.model.LatLng
                    activity.onActivity { point = it.turn }
                    val now = Instant.now()
                    val incident = JSONObject().put("id", "e09-$name-${now.epochSecond}")
                        .put("type", "roadworks")
                        .put("coordinates", JSONObject().put("latitude", point.lat - 0.00025).put("longitude", point.lng))
                        .put("createdAt", now.toString()).put("updatedAt", now.toString())
                        .put("expiresAt", now.plusSeconds(180).toString()).put("roadName", "Avenue des Spélugues")
                    fixture.incident.set(incident)
                    val alert = device.wait(Until.findObject(By.textContains(text(R.string.incident_roadworks))), 12_000)
                    assertNotNull("Community alert in $name", alert)
                    val afterAlert = snapshot()
                    val bounds = alert.visibleBounds
                    assertFalse("Alert covers the position in $name", bounds.contains(afterAlert.puck.x.toInt(), afterAlert.puck.y.toInt()))
                    assertFalse("Alert covers the turn in $name", bounds.contains(afterAlert.turn.x.toInt(), afterAlert.turn.y.toInt()))
                    assertOnScreen(afterAlert, name)
                    if (landscape) {
                        val coverage = device.findObject(By.text(text(R.string.drive_map_downloaded)))
                        val endControl = device.findObject(By.desc(text(R.string.nav_end)))
                        assertNotNull(endControl)
                        assertNotNull(coverage)
                        assertTrue("Map status clears the ETA controls in landscape",
                            coverage.visibleBounds.bottom <= endControl.visibleBounds.top)
                    }
                    capture("$name-alert")

                    if (checkPanels) {
                        alert.click()
                        awaitText(R.string.community_still_there)
                        capture("$name-details")
                        device.pressBack()
                        activity.onActivity { it.openReport() }
                        awaitText(R.string.community_what)
                        capture("$name-report")
                        device.pressBack()
                        assertTrue("Report closed in $name",
                            device.wait(Until.gone(By.text(text(R.string.community_what))), 6_000))
                        val steps = device.wait(Until.findObject(By.descContains(text(R.string.nav_steps_handle_cd))), 10_000)
                        assertNotNull("Open steps after the report dialog closes in $name", steps)
                        steps.click()
                        assertTrue(device.wait(Until.hasObject(By.descContains(text(R.string.steps_close_cd))), 5_000))
                        val withSteps = snapshot()
                        capture("$name-steps")
                        assertOnScreen(withSteps, name)
                        assertFrame(afterAlert, withSteps)
                        device.pressBack()
                        assertTrue(device.wait(Until.hasObject(By.desc(more)), 5_000))
                        assertFrame(afterAlert, snapshot())
                        val mapY = device.displayHeight * 3 / 5
                        val mapX = device.displayWidth * (if (landscape) 6 else 1) / 10
                        device.swipe(mapX, mapY, mapX + device.displayWidth / 5, mapY, 20)
                        awaitText(R.string.mapscreen_recenter)
                        device.findObject(By.text(text(R.string.mapscreen_recenter))).click()
                    }
                }
            } finally {
                AstianLinks.overrides = links
            }
        }
    }

    private class DriveNoticeFixture : AutoCloseable {
        private val server = IncidentServer()
        private val worker = Executors.newSingleThreadExecutor()
        val incident = AtomicReference<JSONObject?>()
        val url get() = server.url

        init {
            worker.execute {
                var stream: IncidentServer.Request? = null
                var sent: JSONObject? = null
                try {
                    while (!Thread.currentThread().isInterrupted) {
                        val active = incident.get()
                        server.getOrNull(150)?.let { request ->
                            runCatching {
                                if (active == null) request.snapshot(Instant.now())
                                else request.snapshot(Instant.now(), active)
                            }
                        }
                        server.streamOrNull(150)?.let { request ->
                            if (runCatching { request.openStream() }.isSuccess) {
                                stream = request
                                sent = null
                            }
                        }
                        val current = stream
                        if (active != null && active !== sent && current != null) {
                            if (runCatching { current.event("incident", active) }.isSuccess) sent = active
                            else stream = null
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }

        override fun close() {
            worker.shutdownNow()
            server.close()
        }
    }

    private fun assertFrame(before: Snapshot, after: Snapshot) {
        assertEquals("Zoom after opening or closing a panel", before.camera.zoom, after.camera.zoom, 0.06)
        assertEquals("Position X after opening or closing a panel", before.puck.x, after.puck.x, 24f)
        assertEquals("Position Y after opening or closing a panel", before.puck.y, after.puck.y, 24f)
    }

    private fun assertOnScreen(frame: Snapshot, name: String) {
        for (point in listOf(frame.puck, frame.turn)) {
            assertTrue("Map point outside $name: $point", point.x in 0f..frame.width && point.y in 0f..frame.height)
        }
    }

    private data class Snapshot(
        val camera: CameraPosition, val roads: Int, val route: Int,
        val puck: PointF, val turn: PointF, val width: Float, val height: Float,
    )

    private fun snapshot(): Snapshot {
        val ref = AtomicReference<Snapshot>()
        val until = System.currentTimeMillis() + 14_000L
        do {
            instrumentation.runOnMainSync { screen.camera { map ->
                val width = map.width
                val height = map.height
                val box = RectF(0f, 0f, width, height)
                val style = map.style
                if (style?.isFullyLoaded == true && width > 0 && height > 0) {
                    val roadIds = style.layers.map { it.id }.filter { it.startsWith("highway_") || it.startsWith("road_") }
                    val roads = if (roadIds.isEmpty()) 0 else map.queryRenderedFeatures(box, *roadIds.toTypedArray()).size
                    val route = map.queryRenderedFeatures(box, "astian-route", "astian-route-ahead", "astian-route-cut",
                        "astian-route-ahead-b", "astian-route-cut-b").size
                    val turn = screen.turn
                    ref.set(Snapshot(map.cameraPosition, roads, route,
                        map.projection.toScreenLocation(LatLng(turn.lat - 0.0012, turn.lng)),
                        map.projection.toScreenLocation(LatLng(turn.lat, turn.lng)), width, height))
                }
            } }
            val value = ref.get()
            if (value != null && value.roads > 0 && value.route > 0 &&
                value.turn.x in 0f..value.width && value.turn.y in 0f..value.height) return value
            Thread.sleep(150)
        } while (System.currentTimeMillis() < until)
        return checkNotNull(ref.get()) { "Map style did not load" }
    }

    private fun launch(
        locale: String,
        intent: Intent,
        run: (ActivityScenario<NavigationUiTestActivity>) -> Unit,
    ) {
        device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_FINE_LOCATION")
        device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_COARSE_LOCATION")
        device.executeShellCommand("appops set ${context.packageName} android:mock_location allow")
        val previous = AppLocale.language.value
        instrumentation.runOnMainSync { AppLocale.set(context, locale) }
        try {
            ActivityScenario.launch<NavigationUiTestActivity>(intent).use { scenario ->
                scenario.onActivity { screen = it }
                run(scenario)
            }
        } finally {
            instrumentation.runOnMainSync { AppLocale.set(context, previous) }
            device.executeShellCommand("appops set ${context.packageName} android:mock_location default")
        }
    }

    private fun text(id: Int, vararg args: Any): String = screen.getString(id, *args)

    private fun awaitText(id: Int) {
        val label = text(id)
        assertTrue("Missing ${Locale.getDefault()} label: $label", device.wait(Until.hasObject(By.text(label)), 40_000))
    }

    private fun capture(name: String) {
        device.executeShellCommand("screencap -p /sdcard/Download/astian-e09-$name.png")
    }

    private fun inAirplane(run: () -> Unit) {
        val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0)
        val wifi = Settings.Global.getInt(context.contentResolver, "wifi_on", 0)
        val bluetooth = Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0)
        val root = StorageLocation.root(context)
        val archive = File(root, "basemap/e09-monaco.pmtiles")
        archive.parentFile?.mkdirs()
        instrumentation.context.assets.open("e03/monaco.pmtiles").use { input ->
            archive.outputStream().use { input.copyTo(it) }
        }
        val glyphs = File(root, "glyphs")
        val added = mutableListOf<File>()
        for (pack in listOf("e03/glyphs.zip", "e18/glyphs-punctuation.zip")) {
            ZipInputStream(instrumentation.context.assets.open(pack)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".pbf")) {
                        val file = File(glyphs, entry.name.split('/').takeLast(2).joinToString("/"))
                        if (!file.exists()) {
                            file.parentFile?.mkdirs()
                            file.outputStream().use { zip.copyTo(it) }
                            added += file
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        try {
            device.executeShellCommand("cmd connectivity airplane-mode enable")
            device.executeShellCommand("svc wifi disable")
            assertEquals(1, Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON))
            run()
        } finally {
            archive.delete()
            added.forEach { it.delete() }
            if (airplane == 0) device.executeShellCommand("cmd connectivity airplane-mode disable")
            if (wifi > 0) device.executeShellCommand("svc wifi enable")
            if (bluetooth == 1 && Settings.Global.getInt(context.contentResolver, "bluetooth_on", 0) == 0) {
                device.executeShellCommand("cmd bluetooth_manager enable")
            }
        }
    }
}
