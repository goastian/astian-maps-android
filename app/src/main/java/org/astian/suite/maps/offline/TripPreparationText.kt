package org.astian.suite.maps.offline

import android.content.Context
import android.text.format.Formatter
import org.astian.suite.maps.R

internal fun TripCoverage.label() = when (this) {
    TripCoverage.FULL -> R.string.offline_trip_full
    TripCoverage.PARTIAL -> R.string.offline_trip_partial
    TripCoverage.NONE -> R.string.offline_trip_none
}

internal fun TripComponent.title() = when (part) {
    OfflinePart.MAP -> R.string.offline_trip_map
    OfflinePart.ROUTING -> R.string.offline_trip_routing
    OfflinePart.GLYPHS -> R.string.offline_trip_glyphs
    else -> error("Unsupported trip component: $part")
}

internal fun TripComponent.detail(context: Context): String {
    val status = context.getString(coverage.label())
    return if (regionsToDownload.isEmpty()) status
    else context.getString(R.string.offline_trip_component_regions, status, regionsToDownload.joinToString())
}

internal fun TripPlan.spaceLabel(context: Context): String {
    val bytes = requiredBytes ?: return context.getString(R.string.offline_trip_size_unknown)
    return if (bytes == 0L && coverage != TripCoverage.FULL) context.getString(R.string.offline_trip_size_unknown)
    else if (bytes == 0L) context.getString(R.string.offline_trip_size_ready)
    else context.getString(R.string.offline_trip_size, Formatter.formatFileSize(context, bytes))
}
