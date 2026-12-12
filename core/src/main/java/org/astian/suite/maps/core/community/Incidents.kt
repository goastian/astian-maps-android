package org.astian.suite.maps.core.community

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import org.astian.suite.maps.core.AstianConfig
import org.astian.suite.maps.core.config.AstianLinks
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What a community report is about; [wire] is the API's name and [subtypes] the detail it may carry. */
enum class IncidentType(val wire: String, val subtypes: List<String>) {
    CONGESTION("congestion", listOf("moderate", "heavy", "standstill")),
    POLICE("police", listOf("visible", "hidden", "checkpoint")),
    COLLISION("collision", listOf("minor", "major", "opposite_side")),
    HAZARD("hazard", listOf("object", "stopped_vehicle", "animal")),
    POTHOLE("pothole", emptyList()),
    ROADWORKS("roadworks", listOf("lane_closed", "slow")),
    CLOSURE("closure", emptyList()),
    WEATHER("weather", listOf("rain", "fog", "flood")),
    CAMERA("camera", listOf("speed", "red_light", "mobile")),
    ;

    companion object {
        fun of(wire: String): IncidentType? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * An active report as the API returns it. [updatedAt] retains the API's precision. The server moves a new
 * report onto its road shortly after it is made; [roadName] is that road's name and [line] the
 * stretch a jam, a closure or roadworks covers, as (lat, lng) pairs in the direction of travel.
 */
data class Incident(
    val id: String,
    val type: IncidentType,
    val subtype: String?,
    val lat: Double,
    val lng: Double,
    val direction: Double?,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val confidence: Double,
    val confirmations: Int,
    val dismissals: Int,
    val source: String?,
    val lastConfirmedAtMs: Long? = null,
    val roadName: String? = null,
    val line: List<Pair<Double, Double>>? = null,
    val speedKmh: Double? = null,
    val delaySeconds: Int? = null,
    val updatedAtMs: Long? = null,
    val lengthMeters: Double? = null,
    val updatedAt: Instant? = null,
) {
    internal val version: Instant get() = updatedAt ?: Instant.ofEpochMilli(updatedAtMs ?: createdAtMs)
    fun expired(nowMs: Long = System.currentTimeMillis()): Boolean = expiresAtMs <= nowMs
}

/** west, south, east and north in degrees. */
data class IncidentBox(val west: Double, val south: Double, val east: Double, val north: Double) {
    fun contains(lat: Double, lng: Double): Boolean = lat in south..north && lng in west..east
    fun contains(other: IncidentBox): Boolean =
        west <= other.west && south <= other.south && east >= other.east && north >= other.north
    fun query(): String = listOf(west, south, east, north).joinToString(",") { String.format(java.util.Locale.ROOT, "%.5f", it) }

    companion object {
        /** A box [halfDeg] of latitude either side of a point, as wide on the ground east-west. */
        fun around(lat: Double, lng: Double, halfDeg: Double): IncidentBox {
            val halfLng = (halfDeg / kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.2)).coerceAtMost(1.45)
            return IncidentBox(
                (lng - halfLng).coerceIn(-180.0, 180.0), (lat - halfDeg).coerceIn(-90.0, 90.0),
                (lng + halfLng).coerceIn(-180.0, 180.0), (lat + halfDeg).coerceIn(-90.0, 90.0),
            )
        }
    }
}

class IncidentApiException(val status: Int, message: String, val retryAfterMs: Long? = null) : Exception(message)

data class IncidentCreated(val incident: Incident, val merged: Boolean, val withdrawToken: String?)

data class IncidentVoted(val incident: Incident, val active: Boolean)

data class IncidentSnapshot(
    val serverTime: Instant,
    val items: List<Incident>,
    val unreadableIds: Set<String>,
    val hasUnidentifiedRows: Boolean,
)

sealed interface IncidentFeedEvent {
    data object Connected : IncidentFeedEvent
    data class Changed(val incident: Incident) : IncidentFeedEvent
    data class Removed(val id: String) : IncidentFeedEvent
}

/**
 * Astian's community-report API (services/api, `/v1/incidents`). Nothing here talks to Google:
 * the requests carry [AstianConfig.ASTIAN_UA], the honest identity, and no cookie. The reporter
 * key is a random value the app replaces every day (ui/community/CommunityReports).
 */
@Singleton
class IncidentsClient @Inject constructor(private val http: OkHttpClient) {
    private val json = "application/json".toMediaType()
    private val supabase: Boolean get() = AstianLinks.communityApi().trimEnd('/') == org.astian.suite.maps.core.config.RoadReportsConfig.API
    val supportsStream: Boolean get() = !supabase

    private fun Request.Builder.backendHeaders(): Request.Builder = apply {
        if (supabase) {
            header("apikey", org.astian.suite.maps.core.config.RoadReportsConfig.PUBLISHABLE_KEY)
        }
    }

    /** Held open as long as the stream is followed; the server sends a keepalive every 15 s. */
    private val streamHttp: OkHttpClient by lazy {
        http.newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).readTimeout(45, TimeUnit.SECONDS).build()
    }

    suspend fun list(box: IncidentBox): IncidentSnapshot {
        val request = get("/incidents?bbox=${box.query()}").newBuilder()
            .cacheControl(CacheControl.FORCE_NETWORK).build()
        val body = suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(::readBody) }
                    continuation.resumeWith(result)
                }
            })
        }
        return withContext(Dispatchers.Default) { parseSnapshot(JSONObject(body)) }
    }

    suspend fun create(
        type: IncidentType,
        subtype: String?,
        lat: Double,
        lng: Double,
        direction: Double?,
        reporterKey: String,
        requestId: String = java.util.UUID.randomUUID().toString(),
        road: IncidentRoad? = null,
    ): IncidentCreated = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("type", type.wire)
            .put("coordinates", JSONObject().put("latitude", lat).put("longitude", lng))
            .put("reporterKey", reporterKey)
            .put("source", "android")
        if (subtype != null) payload.put("subtype", subtype)
        if (direction != null) payload.put("directionDegrees", ((direction % 360) + 360) % 360)
        if (supabase) {
            payload.put("requestId", requestId)
            road?.let { piece -> payload.put("road",JSONObject().apply {
                piece.name?.let { put("name",it) }
                put("line",org.json.JSONArray().apply { piece.line.forEach { p -> put(org.json.JSONArray().put(p.lng).put(p.lat)) } })
            }) }
        }
        val o = JSONObject(call(post("/incidents", payload)))
        IncidentCreated(
            incident = parseIncident(o.getJSONObject("incident")) ?: throw IncidentApiException(0, "unreadable incident"),
            merged = o.optBoolean("merged"),
            withdrawToken = o.optString("withdrawToken").takeIf { it.isNotBlank() },
        )
    }

    suspend fun vote(id: String, present: Boolean, reporterKey: String): IncidentVoted = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("vote", if (present) "present" else "cleared").put("reporterKey", reporterKey)
        val o = JSONObject(call(post("/incidents/$id/votes", payload)))
        IncidentVoted(
            incident = parseIncident(o.getJSONObject("incident")) ?: throw IncidentApiException(0, "unreadable incident"),
            active = o.optBoolean("active", true),
        )
    }

    suspend fun withdraw(id: String, token: String) = withContext(Dispatchers.IO) {
        call(post("/incidents/$id/withdraw", JSONObject().put("withdrawToken", token)))
        Unit
    }

    fun follow(box: IncidentBox): Flow<IncidentFeedEvent> = callbackFlow {
        val call = streamHttp.newCall(get("/incidents/stream?bbox=${box.query()}", accept = "text/event-stream"))
        launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) readBody(response)
                    val source = response.body.source()
                    var connected = false
                    var frame = false
                    var event = ""
                    val data = StringBuilder()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                // The first frame is written after the server registers the subscription.
                                if (!connected && frame) {
                                    connected = true
                                    send(IncidentFeedEvent.Connected)
                                }
                                parseEvent(event, data.toString())?.let { send(it) }
                                frame = false
                                event = ""
                                data.setLength(0)
                            }
                            else -> {
                                frame = true
                                when {
                                    line.startsWith("event:") -> event = line.substring(6).trim()
                                    line.startsWith("data:") -> {
                                        if (data.isNotEmpty()) data.append('\n')
                                        data.append(line.substring(5).removePrefix(" "))
                                    }
                                }
                            }
                        }
                    }
                }
                close()
            } catch (error: Exception) {
                close(error)
            }
        }
        awaitClose { call.cancel() }
    }

    private fun get(path: String, accept: String = "application/json"): Request =
        Request.Builder().url(AstianLinks.communityApi() + path)
            .header("User-Agent", AstianConfig.ASTIAN_UA)
            .header("Accept", accept)
            .backendHeaders()
            .build()

    private fun post(path: String, body: JSONObject): Request =
        Request.Builder().url(AstianLinks.communityApi() + path)
            .header("User-Agent", AstianConfig.ASTIAN_UA)
            .header("Accept", "application/json")
            .backendHeaders()
            .post(body.toString().toRequestBody(json))
            .build()

    private fun call(request: Request): String =
        http.newCall(request).execute().use(::readBody)

    private fun readBody(response: Response): String {
        val text = response.body.string()
        if (!response.isSuccessful) {
            val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull().orEmpty()
            val retryAfter = response.header("Retry-After")?.let { value ->
                value.toLongOrNull()?.coerceIn(0, 86_400)?.times(1_000) ?: runCatching {
                    (java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() - System.currentTimeMillis()).coerceAtLeast(0)
                }.getOrNull()
            }
            throw IncidentApiException(response.code, detail.ifBlank { "HTTP ${response.code}" }, retryAfter)
        }
        return text
    }

    companion object {
        internal fun parseSnapshot(body: JSONObject): IncidentSnapshot {
            val rows = body.getJSONArray("items")
            val items = mutableListOf<Incident>()
            val unreadableIds = mutableSetOf<String>()
            var hasUnidentifiedRows = false
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i)
                val incident = row?.let(::parseIncident)
                if (incident != null) {
                    items.add(incident)
                } else {
                    val id = row?.let(::incidentId)
                    if (id == null) hasUnidentifiedRows = true else unreadableIds.add(id)
                }
            }
            return IncidentSnapshot(instant(body.getString("serverTime")), items, unreadableIds, hasUnidentifiedRows)
        }

        private fun parseEvent(event: String, data: String): IncidentFeedEvent? {
            if (event != "incident" && event != "removed") return null
            val row = runCatching { JSONObject(data) }.getOrNull() ?: return null
            return if (event == "removed") incidentId(row)?.let { IncidentFeedEvent.Removed(it) }
            else parseIncident(row)?.let { IncidentFeedEvent.Changed(it) }
        }

        internal fun incidentId(row: JSONObject): String? =
            (row.opt("id") as? String)?.takeIf { it.isNotBlank() }

        /** One incident object of the API, or null when its type is one this build does not know. */
        fun parseIncident(o: JSONObject): Incident? = runCatching { decodeIncident(o) }.getOrNull()

        private fun decodeIncident(o: JSONObject): Incident? {
            val type = IncidentType.of(o.optString("type")) ?: return null
            val at = o.getJSONObject("coordinates")
            val lat = at.getDouble("latitude").takeIf { it in -90.0..90.0 } ?: return null
            val lng = at.getDouble("longitude").takeIf { it in -180.0..180.0 } ?: return null
            val confidence = if (o.isNull("confidence")) 0.5 else o.getDouble("confidence")
            val direction = if (o.isNull("directionDegrees")) null else o.getDouble("directionDegrees")
            if (!confidence.isFinite() || direction?.isFinite() == false) return null
            val updatedAt = o.optString("updatedAt").takeUnless { o.isNull("updatedAt") }?.let(::instant)
            val road = o.optJSONObject("road")
            val line = road?.optJSONArray("line")?.let { points ->
                (0 until points.length()).mapNotNull { i ->
                    points.optJSONArray(i)?.takeIf { it.length() >= 2 }?.let { point ->
                        val y = point.getDouble(1)
                        val x = point.getDouble(0)
                        require(y in -90.0..90.0 && x in -180.0..180.0)
                        y to x
                    }
                }.takeIf { it.size >= 2 }
            }
            return Incident(
                id = incidentId(o) ?: return null,
                type = type,
                subtype = o.optString("subtype").takeIf { it.isNotBlank() && it in type.subtypes },
                lat = lat,
                lng = lng,
                direction = direction,
                createdAtMs = instantMs(o.getString("createdAt")),
                expiresAtMs = instantMs(o.getString("expiresAt")),
                confidence = confidence,
                confirmations = o.optInt("confirmations"),
                dismissals = o.optInt("dismissals"),
                source = o.optString("source").takeIf { it.isNotBlank() },
                lastConfirmedAtMs = o.optString("lastConfirmedAt").takeIf { it.isNotBlank() && it != "null" }?.let(::instantMs),
                roadName = road?.optString("name")?.takeIf { it.isNotBlank() && it != "null" },
                line = line,
                updatedAtMs = updatedAt?.toEpochMilli(),
                updatedAt = updatedAt,
            )
        }

        private fun instant(iso: String): Instant = OffsetDateTime.parse(iso).toInstant()
        private fun instantMs(iso: String): Long = instant(iso).toEpochMilli()
    }
}
