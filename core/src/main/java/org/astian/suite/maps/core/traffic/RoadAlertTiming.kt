package org.astian.suite.maps.core.traffic

/** Request cadence for a foreground drive. Uses elapsed time, independent of wall clock changes. */
object RoadAlertTiming {
    fun intervalMs(consecutiveFailures: Int, httpStatus: Int = 0): Long = if (httpStatus == 403 || httpStatus == 429) when (consecutiveFailures) {
        0, 1 -> 60_000L
        2 -> 120_000L
        3 -> 300_000L
        else -> 600_000L
    } else when (consecutiveFailures) {
        0 -> 30_000L
        1 -> 5_000L
        2 -> 15_000L
        3 -> 30_000L
        else -> 60_000L
    }

    /** Both HTTP forms are accepted. A provider's longer wait takes precedence over our backoff. */
    fun retryAfterMs(value: String?, nowMs: Long): Long {
        val text = value?.trim().orEmpty()
        val seconds = text.toLongOrNull()
        if (seconds != null) return seconds.coerceIn(0, 604_800) * 1_000
        return runCatching {
            (java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli() - nowMs).coerceIn(0, 604_800_000)
        }.getOrDefault(0)
    }
}
