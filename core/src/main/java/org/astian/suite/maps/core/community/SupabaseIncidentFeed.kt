package org.astian.suite.maps.core.community

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.astian.suite.maps.core.config.RoadReportsConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor

/** Server-authored changes to the sanitized public read model, bounded to nearby quarter-degree cells. */
@Singleton
class SupabaseIncidentFeed @Inject constructor(http: OkHttpClient) {
    private val client = http.newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    fun follow(box: IncidentBox): Flow<IncidentFeedEvent> = callbackFlow {
        val topic="realtime:road-incidents-${java.util.UUID.randomUUID()}"
        val seq=AtomicInteger(1)
        val ready=CompletableDeferred<Unit>()
        val announced=java.util.concurrent.atomic.AtomicBoolean(false)
        fun emit(event: IncidentFeedEvent) {
            if (trySend(event).isFailure) close(IOException("Realtime consumer fell behind"))
        }
        fun message(event: String,payload: JSONObject,ref: String=seq.incrementAndGet().toString(),name: String=topic) =
            JSONObject().put("topic",name).put("event",event).put("payload",payload).put("ref",ref).put("join_ref","1").toString()
        val changes=JSONArray()
        for (lat in floor(box.south/0.25).toInt()..floor(box.north/0.25).toInt()) {
            for (lng in floor(box.west/0.25).toInt()..floor(box.east/0.25).toInt()) {
                changes.put(JSONObject().put("event","*").put("schema","public").put("table","road_incidents").put("filter","cell=eq.$lat:$lng"))
            }
        }
        val socket=client.newWebSocket(Request.Builder().url(RoadReportsConfig.REALTIME + "?apikey=" + RoadReportsConfig.PUBLISHABLE_KEY + "&vsn=1.0.0").build(),object:WebSocketListener() {
            override fun onOpen(webSocket: WebSocket,response: Response) {
                val config=JSONObject().put("private",false).put("presence",JSONObject().put("enabled",false))
                    .put("broadcast",JSONObject().put("self",false)).put("postgres_changes",changes)
                webSocket.send(message("phx_join",JSONObject().put("config",config),"1"))
            }
            override fun onMessage(webSocket: WebSocket,text: String) {
                try {
                    val m=JSONObject(text)
                    val payload=m.optJSONObject("payload") ?: return
                    when (m.optString("event")) {
                        "phx_reply" -> if (m.optString("ref")=="1") {
                            if (payload.optString("status")!="ok") { close(IOException("Realtime subscription rejected"));return }
                            ready.complete(Unit)
                        }
                        "system" -> {
                            if (payload.optString("status")=="ok" && payload.optString("extension")=="postgres_changes" && announced.compareAndSet(false,true)) emit(IncidentFeedEvent.Connected)
                            else if (payload.optString("status")=="error") close(IOException("Realtime change feed unavailable"))
                        }
                        "postgres_changes" -> {
                            val data=payload.optJSONObject("data") ?: return
                            if (data.optString("type")=="DELETE") {
                                data.optJSONObject("old_record")?.let(IncidentsClient.Companion::incidentId)
                                    ?.let { emit(IncidentFeedEvent.Removed(it)) }
                            } else {
                                val record=data.optJSONObject("record") ?: return
                                val row=record.optJSONObject("incident")
                                when (record.opt("active")) {
                                    false -> (IncidentsClient.incidentId(record) ?: row?.let(IncidentsClient.Companion::incidentId))
                                        ?.let { emit(IncidentFeedEvent.Removed(it)) }
                                    true -> row?.let(IncidentsClient.Companion::parseIncident)?.let { incident ->
                                        if (box.contains(incident.lat, incident.lng)) emit(IncidentFeedEvent.Changed(incident))
                                    }
                                }
                            }
                        }
                        "phx_error", "phx_close" -> close(IOException("Realtime channel closed"))
                    }
                } catch (_:Exception) { close(IOException("Invalid realtime message")) }
            }
            override fun onFailure(webSocket: WebSocket,t: Throwable,response: Response?) { close(IOException("Realtime disconnected",t)) }
            override fun onClosed(webSocket: WebSocket,code: Int,reason: String) { close() }
        })
        val heartbeat=launch {
            ready.await()
            while (true) {
                delay(20_000)
                socket.send(message("heartbeat",JSONObject(),name="phoenix"))
            }
        }
        val timeout=launch { delay(15_000);if (!announced.get()) close(IOException("Realtime subscription timed out")) }
        awaitClose { timeout.cancel();heartbeat.cancel();socket.cancel() }
    }
}
