package org.astian.suite.maps.ui.community

import android.os.SystemClock.elapsedRealtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.astian.suite.maps.core.community.IncidentApiException
import org.astian.suite.maps.core.community.IncidentFeedEvent
import org.astian.suite.maps.core.community.IncidentSnapshot
import kotlin.random.Random

internal data class IncidentFreshness(
    val lastAttemptAtMs: Long? = null,
    val lastSuccessAtMs: Long? = null,
    val stale: Boolean = false,
)

internal suspend fun refreshIncidents(
    list: suspend () -> IncidentSnapshot,
    follow: () -> Flow<IncidentFeedEvent>,
    isCurrent: () -> Boolean,
    merge: (IncidentSnapshot) -> Boolean,
    change: (IncidentFeedEvent) -> Unit,
    publish: (IncidentFreshness) -> Unit,
) = coroutineScope {
    val wake = Channel<Unit>(Channel.CONFLATED)
    var connections = 0
    var caughtUp = 0
    var connected = false
    var failed = false
    var lastAttempt: Long? = null
    var lastSuccess: Long? = null

    fun update() {
        if (!isCurrent()) return
        val stale = failed || (connections > 0 && (!connected || connections != caughtUp)) ||
            lastSuccess?.let { elapsedRealtime() - it >= REFRESH_INTERVAL_MS + 15_000 } == true
        publish(IncidentFreshness(lastAttempt, lastSuccess, stale))
    }

    launch {
        while (isCurrent()) {
            update()
            delay(1_000)
        }
    }
    launch {
        var failures = 0
        while (isCurrent()) {
            var openedAt: Long? = null
            var retryAfter = 0L
            try {
                follow().collect { event ->
                    if (!isCurrent()) throw CancellationException()
                    if (event == IncidentFeedEvent.Connected) {
                        openedAt = elapsedRealtime()
                        connected = true
                        connections++
                        update()
                        wake.trySend(Unit)
                    } else change(event)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                retryAfter = (error as? IncidentApiException)?.retryAfterMs ?: 0
            } finally {
                connected = false
                update()
            }
            if (openedAt?.let { elapsedRealtime() - it >= 15_000 } == true) failures = 0
            delay(maxOf(retryDelay(failures), retryAfter))
            failures = (failures + 1).coerceAtMost(5)
        }
    }

    var failures = 0
    while (isCurrent()) {
        wake.tryReceive()
        val startedOn = connections
        lastAttempt = elapsedRealtime()
        update()
        var retryAfter = 0L
        try {
            val snapshot = list()
            if (!isCurrent()) break
            failed = !merge(snapshot)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            retryAfter = (error as? IncidentApiException)?.retryAfterMs ?: 0
            failed = true
        }
        if (!failed) {
            lastSuccess = elapsedRealtime()
            caughtUp = startedOn
            failures = 0
        }
        update()
        if (failed) {
            val failedAt = elapsedRealtime()
            val retryIn = maxOf(retryDelay(failures), retryAfter)
            val reconnected = withTimeoutOrNull(retryIn) { wake.receive() } != null
            if (reconnected) {
                delay((failedAt + maxOf(MIN_RECOVERY_GAP_MS, retryAfter) - elapsedRealtime()).coerceAtLeast(0))
            }
            failures = (failures + 1).coerceAtMost(5)
        } else {
            withTimeoutOrNull(REFRESH_INTERVAL_MS) { wake.receive() }
            delay((lastAttempt + MIN_ATTEMPT_GAP_MS - elapsedRealtime()).coerceAtLeast(0))
        }
    }
}

private const val REFRESH_INTERVAL_MS = 60_000L
private const val MIN_ATTEMPT_GAP_MS = 1_000L
private const val MIN_RECOVERY_GAP_MS = 2_000L

private fun retryDelay(failures: Int): Long {
    val interval = (2_000L shl failures).coerceAtMost(48_000L)
    return interval + Random.nextLong(interval / 4 + 1)
}
