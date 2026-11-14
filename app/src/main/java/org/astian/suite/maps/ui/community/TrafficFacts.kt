package org.astian.suite.maps.ui.community

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.astian.suite.maps.R
import org.astian.suite.maps.core.community.Incident
import org.astian.suite.maps.ui.formatDistance
import org.astian.suite.maps.ui.formatSpeedLimit

@Composable
internal fun TrafficFacts(incident: Incident) {
    val facts=buildList {
        incident.speedKmh?.let { val (speed,unit)=formatSpeedLimit(it);add("$speed $unit") }
        incident.delaySeconds?.takeIf { it>0 }?.let { add(stringResource(R.string.road_alerts_delay,(it+59)/60)) }
        incident.lengthMeters?.takeIf { it>0 }?.let { add(formatDistance(it)) }
    }
    if (facts.isNotEmpty()) Text(facts.joinToString(" · "),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
