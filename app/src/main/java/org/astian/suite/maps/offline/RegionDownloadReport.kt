package org.astian.suite.maps.offline

enum class OfflinePart(val required: Boolean, val step: Int) {
    ROUTING(true, -1), SEARCH(true, 0), PLACES(false, 1), MAP(true, 2), GLYPHS(true, 3),
}

enum class OfflineDownloadState {
    PENDING, INSTALLED, DOWNLOADED, NOT_PUBLISHED, FAILED, CANCELLED, SKIPPED, DEFERRED,
}

data class OfflineComponentResult(
    val state: OfflineDownloadState,
    val ids: List<String> = emptyList(),
    val catalogFailed: Boolean = false,
) {
    val available: Boolean get() = state == OfflineDownloadState.INSTALLED || state == OfflineDownloadState.DOWNLOADED
}

data class RegionDownloadReport(
    val id: String,
    val name: String,
    val parts: Map<OfflinePart, OfflineComponentResult> = emptyMap(),
) {
    val complete: Boolean get() = OfflinePart.entries.all { part ->
        val result = parts[part] ?: return@all false
        result.available || (!part.required && result.state in setOf(OfflineDownloadState.SKIPPED, OfflineDownloadState.NOT_PUBLISHED))
    }
    val routingAvailable: Boolean get() = parts[OfflinePart.ROUTING]?.available == true
    val mapAvailable: Boolean get() = parts[OfflinePart.MAP]?.available == true && parts[OfflinePart.GLYPHS]?.available == true
    val searchAvailable: Boolean get() = parts[OfflinePart.SEARCH]?.available == true
    val cancelled: Boolean get() = parts.values.any { it.state == OfflineDownloadState.CANCELLED }
}

fun regionArchivesFor(region: RoutingRegion, archives: List<PmtilesRegionStore.Region>): List<PmtilesRegionStore.Region> {
    archives.firstOrNull { it.id == region.id }?.let { return listOf(it) }
    return archives.filter { region.covers((it.s + it.n) / 2, (it.w + it.e) / 2) }.ifEmpty {
        listOfNotNull(archives.filter { it.covers((region.s + region.n) / 2, (region.w + region.e) / 2) }.minByOrNull { it.area() })
    }
}
