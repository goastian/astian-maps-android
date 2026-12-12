package org.astian.suite.maps.ui.map

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.astian.suite.maps.R

internal object DriveMapDetail {
    fun reduced(followingCar: Boolean, speedMps: Float?, wasReduced: Boolean): Boolean {
        if (!followingCar || speedMps == null || !speedMps.isFinite()) return false
        return if (wasReduced) speedMps > 1f else speedMps >= 4.5f
    }
}

internal enum class DriveMapRender { LOADING, READY, UNAVAILABLE }

enum class OfflineMapDetail { DOWNLOADED, NO_DETAIL, UNAVAILABLE }

@StringRes
internal fun driveMapStatus(render: DriveMapRender, offline: OfflineMapDetail?, noConnection: Boolean): Int? =
    when {
        offline == OfflineMapDetail.NO_DETAIL -> R.string.drive_map_no_detail
        offline == OfflineMapDetail.UNAVAILABLE || render == DriveMapRender.UNAVAILABLE -> R.string.drive_map_unavailable
        render == DriveMapRender.LOADING -> R.string.drive_map_loading
        offline == OfflineMapDetail.DOWNLOADED -> R.string.drive_map_downloaded
        noConnection -> R.string.drive_map_no_detail
        else -> null
    }

@Composable
internal fun DriveMapStatus(@StringRes label: Int, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 2.dp,
    ) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
