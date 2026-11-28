package org.astian.suite.maps.offline

import android.content.Context
import org.astian.suite.maps.R

fun OfflinePart.label(context: Context): String = context.getString(when (this) {
    OfflinePart.ROUTING -> R.string.offline_part_routing
    OfflinePart.SEARCH -> R.string.offline_part_search
    OfflinePart.PLACES -> R.string.offline_part_places
    OfflinePart.MAP -> R.string.offline_part_map
    OfflinePart.GLYPHS -> R.string.offline_part_glyphs
})

fun regionDownloadDescription(context: Context, report: RegionDownloadReport): String {
    if (report.complete) return context.getString(R.string.mapvm_region_ready, report.name)
    val available = buildList {
        if (report.routingAvailable) add(OfflinePart.ROUTING.label(context))
        if (report.mapAvailable) add(OfflinePart.MAP.label(context))
        if (report.searchAvailable) add(OfflinePart.SEARCH.label(context))
    }
    val missing = OfflinePart.entries.mapNotNull { part ->
        val result = report.parts[part] ?: OfflineComponentResult(OfflineDownloadState.PENDING)
        if (result.available || (!part.required && result.state == OfflineDownloadState.SKIPPED) ||
            (!part.required && result.state == OfflineDownloadState.NOT_PUBLISHED)) return@mapNotNull null
        val reason = context.getString(when {
            result.catalogFailed -> R.string.offline_status_catalog_failed
            result.state == OfflineDownloadState.NOT_PUBLISHED -> R.string.offline_status_not_published
            result.state == OfflineDownloadState.CANCELLED -> R.string.offline_status_cancelled
            result.state == OfflineDownloadState.DEFERRED -> R.string.offline_status_deferred
            result.state == OfflineDownloadState.FAILED -> R.string.offline_status_failed
            else -> R.string.offline_status_pending
        })
        "${part.label(context)}: $reason"
    }
    return listOfNotNull(
        available.takeIf { it.isNotEmpty() }?.let { context.getString(R.string.offline_available, it.joinToString(", ")) },
        context.getString(R.string.offline_missing, missing.joinToString("; ")),
    ).joinToString("\n")
}
