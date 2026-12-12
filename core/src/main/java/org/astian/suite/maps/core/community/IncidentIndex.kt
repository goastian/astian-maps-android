package org.astian.suite.maps.core.community

import java.time.Instant

class IncidentIndex {
    private val reports = mutableMapOf<String, Incident>()
    private val removed = mutableSetOf<String>()
    private var lastSnapshot: Instant? = null
    private var absenceCutoff: Instant? = null
    private var snapshotIds = emptySet<String>()
    private var box: IncidentBox? = null

    fun moveTo(area: IncidentBox) {
        if (box == area) return
        box = area
        reports.values.removeAll { !area.contains(it.lat, it.lng) }
        lastSnapshot = null
        absenceCutoff = null
        snapshotIds = emptySet()
    }

    fun merge(snapshot: IncidentSnapshot): Boolean {
        if (lastSnapshot?.let { snapshot.serverTime < it } == true) return false
        lastSnapshot = snapshot.serverTime
        snapshot.items.forEach(::put)
        if (!snapshot.hasUnidentifiedRows) {
            snapshotIds = snapshot.items.mapTo(snapshot.unreadableIds.toMutableSet()) { it.id }
            absenceCutoff = snapshot.serverTime
            reports.values.removeAll { it.id !in snapshotIds && it.version <= snapshot.serverTime }
        }
        return true
    }

    fun upsert(incident: Incident) {
        // A complete snapshot supersedes earlier events for IDs it did not observe.
        if (incident.id !in reports && incident.id !in snapshotIds &&
            absenceCutoff?.let { incident.version <= it } == true
        ) return
        put(incident)
    }

    private fun put(incident: Incident) {
        if (incident.id in removed) return
        if (reports[incident.id]?.let { incident.version <= it.version } == true) return
        if (box?.contains(incident.lat, incident.lng) == false) reports.remove(incident.id)
        else reports[incident.id] = incident
    }

    fun remove(id: String) {
        // Both backends end a report permanently. SSE can send its pre-withdrawal updatedAt.
        removed.add(id)
        reports.remove(id)
    }

    fun active(nowMs: Long): List<Incident> = reports.values.filterNot { it.expired(nowMs) }
}
