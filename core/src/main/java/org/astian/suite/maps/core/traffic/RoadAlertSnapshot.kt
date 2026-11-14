package org.astian.suite.maps.core.traffic

import org.astian.suite.maps.core.community.Incident
import org.astian.suite.maps.core.community.IncidentBox
import org.astian.suite.maps.core.community.IncidentType
import org.json.JSONArray
import org.json.JSONObject

/** Only normalized, read-only incidents; never the provider response, cookies or user profiles. */
data class RoadAlertSnapshot(val box: IncidentBox, val checkedAtMs: Long, val items: List<Incident>) {
    fun encode(): String = JSONObject().put("version", 1).put("checked", checkedAtMs)
        .put("box", JSONArray(listOf(box.west, box.south, box.east, box.north)))
        .put("items", JSONArray().apply { items.filter { it.source == LiveRoadAlerts.SOURCE }.take(500).forEach { a ->
            put(JSONObject().put("id", a.id).put("type", a.type.wire).put("subtype", a.subtype)
                .put("lat", a.lat).put("lng", a.lng).put("direction", a.direction)
                .put("created", a.createdAtMs).put("expires", a.expiresAtMs).put("confidence", a.confidence)
                .put("confirmations", a.confirmations).put("dismissals", a.dismissals)
                .put("road", a.roadName).put("speed", a.speedKmh).put("delay", a.delaySeconds)
                .put("updated", a.updatedAtMs).put("length", a.lengthMeters)
                .put("line", a.line?.let { points -> JSONArray().apply { points.take(600).forEach { put(JSONArray(listOf(it.first, it.second))) } } }))
        } }).toString()

    companion object {
        const val MAX_AGE_MS = 20 * 60_000L
        const val MAX_BYTES = 2 * 1024 * 1024

        /** Restoring never renews a report's expiry or the snapshot's successful-read time. */
        fun decode(raw: String, area: IncidentBox, nowMs: Long, allowedAfterMs: Long = 0): RoadAlertSnapshot? = runCatching {
            require(raw.length <= MAX_BYTES)
            val root = JSONObject(raw)
            require(root.getInt("version") == 1)
            val checked = root.getLong("checked")
            require(checked > allowedAfterMs && checked <= nowMs + 60_000 && nowMs - checked < MAX_AGE_MS)
            val b = root.getJSONArray("box")
            val box = IncidentBox(b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3))
            require(box.contains((area.north + area.south) / 2, (area.west + area.east) / 2))
            val list = root.getJSONArray("items")
            require(list.length() <= 500)
            val items = buildList {
                for (i in 0 until list.length()) {
                    val a = list.getJSONObject(i)
                    val expires = a.getLong("expires")
                    if (expires <= nowMs) continue
                    val lat = a.getDouble("lat"); val lng = a.getDouble("lng")
                    require(lat in -90.0..90.0 && lng in -180.0..180.0)
                    val line = a.optJSONArray("line")?.let { points ->
                        require(points.length() <= 600)
                        List(points.length()) { index ->
                            val p = points.getJSONArray(index)
                            val y = p.getDouble(0); val x = p.getDouble(1)
                            require(y in -90.0..90.0 && x in -180.0..180.0)
                            y to x
                        }
                    }
                    if (!area.contains(lat, lng) && line?.any { area.contains(it.first, it.second) } != true) continue
                    add(Incident(a.getString("id"), IncidentType.of(a.getString("type")) ?: continue,
                        a.text("subtype"), lat, lng, a.number("direction"), a.getLong("created"), expires,
                        a.getDouble("confidence"), a.getInt("confirmations"), a.getInt("dismissals"), LiveRoadAlerts.SOURCE,
                        roadName = a.text("road"), line = line, speedKmh = a.number("speed"),
                        delaySeconds = a.number("delay")?.toInt(), updatedAtMs = a.number("updated")?.toLong(),
                        lengthMeters = a.number("length")))
                }
            }
            RoadAlertSnapshot(box, checked, items)
        }.getOrNull()

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else getString(key)
        private fun JSONObject.number(key: String): Double? = if (isNull(key)) null else getDouble(key)
    }
}
