package org.astian.suite.maps.ui.community

import android.content.Intent
import android.content.res.Configuration
import android.os.LocaleList
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.astian.suite.maps.R
import org.astian.suite.maps.core.config.AstianLinks
import org.astian.suite.maps.core.model.LatLng
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class IncidentRecoveryDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val base = Instant.now()
    private lateinit var server: IncidentServer
    private lateinit var screen: ActivityScenario<CommunityIntegrationActivity>
    private lateinit var oldLinks: Map<String, String>
    private var wasEnabled = true
    private var wasLiveEnabled = true

    @Before fun setup() {
        server = IncidentServer()
        oldLinks = AstianLinks.overrides
        AstianLinks.overrides = oldLinks + (AstianLinks.COMMUNITY_API to server.url)
        instrumentation.runOnMainSync {
            wasEnabled = CommunityReports.enabled.value
            wasLiveEnabled = CommunityReports.liveEnabled.value
            CommunityReports.setEnabled(context, false)
            CommunityReports.setLiveEnabled(context, false)
            CommunityReports.setEnabled(context, true)
        }
        screen = ActivityScenario.launch(Intent(context, CommunityIntegrationActivity::class.java))
    }

    @After fun cleanup() {
        if (::screen.isInitialized) screen.close()
        AstianLinks.overrides = oldLinks
        instrumentation.runOnMainSync {
            CommunityReports.setEnabled(context, false)
            CommunityReports.setLiveEnabled(context, wasLiveEnabled)
            CommunityReports.setEnabled(context, wasEnabled)
        }
        server.close()
    }

    @Test fun reconnectRemovesMissedWithdrawalAndCachedReportsStillExpire() {
        val expires = Instant.now().plusSeconds(8)
        val withdrawn = incident("withdrawn")
        val expiring = incident("expiring", expires = expires)
        server.get().snapshot(base, withdrawn, expiring)
        eventually { ids() == setOf("withdrawn", "expiring") }
        val first = server.stream()
        first.openStream()
        server.get().snapshot(base.plusSeconds(1), withdrawn, expiring)
        eventually { !CommunityReports.freshness.value.stale }
        first.disconnect()

        val device = UiDevice.getInstance(instrumentation)
        val staleLabel = By.text(context.getString(R.string.community_reports_stale))
        assertTrue(device.wait(Until.hasObject(staleLabel), 5_000))
        val disconnected = server.stream()
        eventually(12_000) { ids() == setOf("withdrawn") }
        assertTrue(CommunityReports.freshness.value.stale)
        disconnected.openStream()
        val recoveredAt = Instant.now()
        server.get().snapshot(recoveredAt)
        eventually { ids().isEmpty() && !CommunityReports.freshness.value.stale }
        assertTrue(device.wait(Until.gone(staleLabel), 5_000))
        disconnected.event("incident", withdrawn)
        disconnected.event("incident", incident("new", recoveredAt.plusSeconds(1)))
        eventually { ids() == setOf("new") }
    }

    @Test fun delayedGetAndEventsPreserveAConfirmationAndTerminalRemoval() {
        val original = incident("confirmed")
        val removed = incident("removed")
        val unreadable = incident("unreadable")
        server.get().snapshot(base, original, removed, unreadable)
        eventually { ids() == setOf("confirmed", "removed", "unreadable") }
        val live = server.stream().apply { openStream() }
        val delayed = server.get()
        val version = base.plusSeconds(4).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        live.event("incident", incident("bad").put("updatedAt", "invalid"))
        live.event("incident", incident("confirmed", version.plusNanos(123_900_000)).put("confirmations", 2))
        live.event("incident", incident("confirmed", version.plusNanos(123_100_000)).put("confirmations", 1))
        live.event("removed", JSONObject().put("id", "removed").put("updatedAt", removed.getString("updatedAt")))
        live.event("incident", incident("removed", version.plusSeconds(1)))
        live.event("incident", incident("stream-only", version))
        eventually { ids() == setOf("confirmed", "unreadable", "stream-only") && confirmations() == 2 }
        delayed.snapshot(base.plusSeconds(1), original, removed, unreadable.put("confidence", "NaN"), "corrupt", incident("valid"))
        eventually { ids() == setOf("confirmed", "unreadable", "stream-only", "valid") && !CommunityReports.freshness.value.stale }
        assertEquals(2, confirmations())
    }

    @Test fun obsoleteAreaAndDisabledSessionCancelHttpAndStopReception() {
        val oldGet = server.get()
        val oldStream = server.stream().apply { openStream() }
        screen.onActivity { it.mapState.value = it.mapState.value.copy(myLocation = LatLng(4.95, -74.06)) }
        val newGet = server.get()
        val newStream = server.stream().apply { openStream() }
        assertTrue(oldGet.awaitDisconnect())
        assertTrue(oldStream.awaitDisconnect())
        oldGet.snapshot(base.plusSeconds(10), incident("obsolete"))
        newGet.snapshot(base, incident("in-zone", lat = 4.95))
        eventually { ids() == setOf("in-zone") }
        val lateGet = server.get()
        screen.onActivity { CommunityReports.setEnabled(it, false) }
        assertTrue(lateGet.awaitDisconnect())
        assertTrue(newStream.awaitDisconnect())
        lateGet.snapshot(base.plusSeconds(12), incident("disabled", lat = 4.95))
        assertTrue(ids().isEmpty())
        assertNull(server.getOrNull(2_750))
        assertNull(server.streamOrNull(500))

        screen.onActivity { CommunityReports.setEnabled(it, true) }
        val enabledGet = server.get()
        assertTrue(ids().isEmpty())
        enabledGet.snapshot(base.plusSeconds(13), incident("enabled", lat = 4.95))
        eventually { ids() == setOf("enabled") }
    }

    @Test fun unsuccessfulDownloadsAndConnectionsBackOffWithoutChangingLastSuccess() {
        val firstGet = server.get()
        firstGet.unavailable()
        val firstStream = server.stream()
        firstStream.unavailable()
        val secondGet = server.get()
        secondGet.unavailable()
        val secondStream = server.stream()
        secondStream.unavailable()
        val thirdGet = server.get()
        val thirdStream = server.stream()
        Log.i("H17", "GET intervals ms ${secondGet.receivedAt - firstGet.receivedAt}, ${thirdGet.receivedAt - secondGet.receivedAt}. " +
            "SSE intervals ms ${secondStream.receivedAt - firstStream.receivedAt}, ${thirdStream.receivedAt - secondStream.receivedAt}.")
        assertTrue(secondGet.receivedAt - firstGet.receivedAt >= 1_950)
        assertTrue(thirdGet.receivedAt - secondGet.receivedAt >= 3_950)
        assertTrue(secondStream.receivedAt - firstStream.receivedAt >= 1_950)
        assertTrue(thirdStream.receivedAt - secondStream.receivedAt >= 3_950)
        assertNotNull(CommunityReports.freshness.value.lastAttemptAtMs)
        assertNull(CommunityReports.freshness.value.lastSuccessAtMs)
        thirdGet.snapshot(base, incident("kept"))
        eventually { ids() == setOf("kept") && CommunityReports.freshness.value.lastSuccessAtMs != null }
        val success = CommunityReports.freshness.value.lastSuccessAtMs
        thirdStream.openStream()
        server.get().unavailable()
        eventually { CommunityReports.freshness.value.stale }
        assertEquals(success, CommunityReports.freshness.value.lastSuccessAtMs)
        assertFalse(ids().isEmpty())
    }

    @Test fun communityAndTripTextResolveInEachPackagedLanguage() {
        val tags = org.astian.suite.maps.ui.AppLocale.SUPPORTED + listOf("ar", "en-GB", "kmr", "sl", "tr")
        fun localized(tag: String): android.content.Context {
            val config = Configuration(context.resources.configuration)
            config.setLocales(LocaleList(Locale.forLanguageTag(tag)))
            return context.createConfigurationContext(config)
        }
        val english = localized("en")
        val baseNotice = english.getString(R.string.community_reports_stale)
        val baseSize = english.getString(R.string.offline_trip_size, "12 MB")
        assertEquals(baseNotice, localized("en-GB").getString(R.string.community_reports_stale))
        for (tag in tags) {
            val locale = localized(tag)
            val notice = locale.getString(R.string.community_reports_stale)
            val size = locale.getString(R.string.offline_trip_size, "12 MB")
            val regions = locale.getString(R.string.offline_trip_component_regions, "Test layer", "Test region")
            if (tag != "en" && tag != "en-GB") {
                assertTrue("Missing localized stale notice for $tag", notice.isNotBlank() && notice != baseNotice)
                assertTrue("Missing localized trip text for $tag", size != baseSize)
            }
            assertTrue("Missing trip size for $tag", size.contains("12 MB"))
            assertTrue("Missing trip labels for $tag", regions.contains("Test layer") && regions.contains("Test region"))
        }
    }

    private fun ids() = CommunityReports.items.value.map { it.id }.toSet()
    private fun confirmations() = CommunityReports.items.value.firstOrNull { it.id == "confirmed" }?.confirmations

    private fun incident(id: String, updated: Instant = base.minusSeconds(1), lat: Double = 4.65,
                         expires: Instant = base.plusSeconds(3_600)): JSONObject = JSONObject()
        .put("id", id).put("type", "hazard")
        .put("coordinates", JSONObject().put("latitude", lat).put("longitude", -74.06))
        .put("createdAt", base.minusSeconds(30).toString()).put("expiresAt", expires.toString())
        .put("updatedAt", updated.toString())

    private fun eventually(timeoutMs: Long = 6_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            var passed = false
            instrumentation.runOnMainSync { passed = predicate() }
            if (passed) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Condition failed. Reports=${ids()}, freshness=${CommunityReports.freshness.value}")
    }

    internal class IncidentServer : AutoCloseable {
        private val listener = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val workers = Executors.newCachedThreadPool()
        private val sockets = ConcurrentHashMap.newKeySet<Socket>()
        private val gets = LinkedBlockingQueue<Request>()
        private val streams = LinkedBlockingQueue<Request>()
        val url = "http://127.0.0.1:${listener.localPort}"

        init {
            workers.execute {
                while (!listener.isClosed) {
                    val socket = runCatching { listener.accept() }.getOrNull() ?: break
                    sockets.add(socket)
                    workers.execute { serve(socket) }
                }
            }
        }

        private fun serve(socket: Socket) {
            val request = Request(socket)
            try {
                val input = socket.getInputStream().bufferedReader()
                val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
                while (!input.readLine().isNullOrEmpty()) { }
                when {
                    path.startsWith("/incidents/stream?") -> streams.add(request)
                    path.startsWith("/incidents?") -> gets.add(request)
                    else -> request.unavailable()
                }
                input.read()
            } catch (_: java.io.IOException) {
            } finally {
                request.closed.countDown()
                sockets.remove(socket)
                socket.close()
            }
        }

        fun getOrNull(timeoutMs: Long): Request? = gets.poll(timeoutMs, TimeUnit.MILLISECONDS)
        fun streamOrNull(timeoutMs: Long): Request? = streams.poll(timeoutMs, TimeUnit.MILLISECONDS)
        fun get() = checkNotNull(getOrNull(10_000)) { "No GET arrived" }
        fun stream() = checkNotNull(streamOrNull(10_000)) { "No SSE arrived" }

        override fun close() {
            listener.close()
            sockets.forEach { it.close() }
            workers.shutdownNow()
        }

        class Request(private val socket: Socket) {
            val receivedAt: Long = SystemClock.elapsedRealtime()
            val closed = CountDownLatch(1)

            fun openStream() = write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\nretry: 5000\n\n")
            fun event(kind: String, row: JSONObject) = write("event: $kind\ndata: $row\n\n")
            fun snapshot(time: Instant, vararg rows: Any) {
                val json = JSONObject().put("serverTime", time.toString()).put("items", JSONArray(rows.toList()))
                respond("200 OK", json.toString())
            }
            fun unavailable() = respond("503 Service Unavailable", "{}")
            fun disconnect() = socket.close()
            fun awaitDisconnect(): Boolean = closed.await(5, TimeUnit.SECONDS)

            private fun respond(status: String, payload: String) {
                if (socket.isClosed) return
                write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${payload.toByteArray().size}\r\nConnection: close\r\n\r\n$payload")
                disconnect()
            }

            private fun write(message: String) {
                socket.getOutputStream().apply {
                    write(message.toByteArray())
                    flush()
                }
            }
        }
    }
}
