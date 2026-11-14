package org.astian.suite.maps.web

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.astian.suite.maps.core.community.IncidentBox
import org.astian.suite.maps.core.traffic.RoadAlertSnapshot
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** One private, disposable area snapshot. cacheDir is excluded from Android Auto Backup. */
internal object RoadAlertCache {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val generation = AtomicLong()
    private fun file(context: Context) = AtomicFile(File(context.cacheDir, "road-alerts.json"))
    private fun prefs(context: Context) = context.getSharedPreferences("astian_community", Context.MODE_PRIVATE)

    suspend fun read(context: Context, box: IncidentBox): RoadAlertSnapshot? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val p = prefs(context)
            if (!p.getBoolean("enabled", true) || !p.getBoolean("live_enabled", true)) return@withLock null
            val disk = file(context)
            if (disk.baseFile.length() > RoadAlertSnapshot.MAX_BYTES) { disk.delete(); return@withLock null }
            val saved = runCatching { RoadAlertSnapshot.decode(disk.readFully().toString(Charsets.UTF_8), box,
                System.currentTimeMillis(), p.getLong("live_cache_after", 0)) }.getOrNull()
            if (saved == null) disk.delete()
            saved
        }
    }

    suspend fun write(context: Context, snapshot: RoadAlertSnapshot, expectedGeneration: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (generation.get() != expectedGeneration) return@withLock
            val p = prefs(context)
            if (!p.getBoolean("enabled", true) || !p.getBoolean("live_enabled", true)) return@withLock
            val bytes = runCatching { snapshot.encode().toByteArray(Charsets.UTF_8) }.getOrElse {
                file(context).delete()
                return@withLock
            }
            if (bytes.size > RoadAlertSnapshot.MAX_BYTES) { file(context).delete(); return@withLock }
            val disk = file(context)
            var stream: java.io.FileOutputStream? = null
            try { stream = disk.startWrite(); stream.write(bytes); disk.finishWrite(stream) }
            catch (_: java.io.IOException) { disk.failWrite(stream) }
        }
    }

    fun invalidate(context: Context) {
        generation.incrementAndGet()
        prefs(context).edit().putLong("live_cache_after", System.currentTimeMillis()).apply()
        scope.launch { mutex.withLock { file(context).delete() } }
    }
}
