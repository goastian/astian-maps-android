package org.astian.suite.maps.offline

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.astian.suite.maps.core.config.AstianLinks
import org.astian.suite.maps.core.util.AtomicFiles
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RegionDownloader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val http: OkHttpClient,
    private val routing: ObfStore,
    private val search: PoiPackStore,
    private val places: PlacesTileStore,
    private val maps: BasemapTileStore,
) {
    private val reportFile get() = File(StorageLocation.root(context), "obf/region-downloads.json")

    suspend fun download(
        region: RoutingRegion,
        includePlaces: Boolean,
        includeSharedPack: Boolean = false,
        active: () -> Boolean = { true },
        onProgress: (OfflinePart, Int) -> Unit = { _, _ -> },
        onResult: (RegionDownloadReport) -> Unit = {},
    ): RegionDownloadReport = withContext(Dispatchers.IO) {
        var report = RegionDownloadReport(region.id, region.name)
        suspend fun part(kind: OfflinePart, work: suspend () -> OfflineComponentResult) {
            onProgress(kind, 0)
            val result = if (!active()) OfflineComponentResult(OfflineDownloadState.CANCELLED) else try {
                work().let { if (active()) it else OfflineComponentResult(OfflineDownloadState.CANCELLED, it.ids) }
            } catch (cancelled: CancellationException) {
                report = report.copy(parts = report.parts + (kind to OfflineComponentResult(OfflineDownloadState.CANCELLED)))
                save(report); onResult(report)
                throw cancelled
            } catch (_: Exception) {
                OfflineComponentResult(if (active()) OfflineDownloadState.FAILED else OfflineDownloadState.CANCELLED)
            }
            report = report.copy(parts = report.parts + (kind to result))
            save(report)
            onResult(report)
        }
        part(OfflinePart.ROUTING) {
            if (routing.verified(region.id)) OfflineComponentResult(OfflineDownloadState.INSTALLED, listOf(region.id))
            else {
                val ok = routing.download(region, active) { onProgress(OfflinePart.ROUTING, it) }
                if (ok) routing.writeRev(region.id, region.rev)
                transferResult(ok, active, listOf(region.id))
            }
        }
        part(OfflinePart.SEARCH) {
            val pack = try {
                RegionPacks.packFor(region, search.catalog(AstianLinks.poiPackManifest()), search.installedIds())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return@part catalogFailure(active) }
            when {
                pack == null -> OfflineComponentResult(OfflineDownloadState.NOT_PUBLISHED)
                search.verified(pack.id) -> OfflineComponentResult(OfflineDownloadState.INSTALLED, listOf(pack.id))
                !includeSharedPack && !RegionPacks.autoWith(region, pack) -> OfflineComponentResult(OfflineDownloadState.DEFERRED)
                else -> transferResult(search.download(pack, active) { onProgress(OfflinePart.SEARCH, it) }, active, listOf(pack.id))
            }
        }
        part(OfflinePart.PLACES) {
            if (!includePlaces) OfflineComponentResult(OfflineDownloadState.SKIPPED)
            else fetchRegionArchives(region, places, AstianLinks.placesManifest(), active) { onProgress(OfflinePart.PLACES, it) }
        }
        part(OfflinePart.MAP) {
            fetchRegionArchives(region, maps, AstianLinks.basemapManifest(), active) { onProgress(OfflinePart.MAP, it) }
        }
        part(OfflinePart.GLYPHS) {
            val installed = GlyphPackStore.installed(context) && GlyphPackStore.spritesInstalled(context)
            GlyphPackStore.ensureSprite(context)
            val ok = GlyphPackStore.ensureInstalled(context, http, active = active) && GlyphPackStore.spritesInstalled(context)
            if (ok && installed) OfflineComponentResult(OfflineDownloadState.INSTALLED)
            else transferResult(ok, active)
        }
        report
    }

    suspend fun fetchRegionArchives(
        region: RoutingRegion,
        store: PmtilesRegionStore,
        manifestUrl: String,
        active: () -> Boolean = { true },
        onProgress: (Int) -> Unit = {},
    ): OfflineComponentResult = withContext(Dispatchers.IO) {
        if (!active()) return@withContext OfflineComponentResult(OfflineDownloadState.CANCELLED)
        val picks = try {
            val catalog = store.catalog(manifestUrl, refresh = true)
            regionArchivesFor(region, if (store is BasemapTileStore) catalog.filter { it.id != BasemapTileStore.WORLD_ID } else catalog)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return@withContext catalogFailure(active) }
        if (!active()) return@withContext OfflineComponentResult(OfflineDownloadState.CANCELLED)
        if (picks.isEmpty()) return@withContext OfflineComponentResult(OfflineDownloadState.NOT_PUBLISHED)
        var downloaded = false
        val verified = mutableListOf<String>()
        for (archive in picks) {
            if (!active()) return@withContext OfflineComponentResult(OfflineDownloadState.CANCELLED, verified)
            if (!store.verified(archive.id)) {
                if (!store.download(archive, active = active, replace = true, onProgress = onProgress)) {
                    return@withContext transferResult(false, active, verified)
                }
                downloaded = true
            }
            verified += archive.id
        }
        OfflineComponentResult(if (downloaded) OfflineDownloadState.DOWNLOADED else OfflineDownloadState.INSTALLED, verified)
    }

    suspend fun reports(): Map<String, RegionDownloadReport> = withContext(Dispatchers.IO) {
        readReports().mapValues { (_, report) ->
            report.copy(parts = report.parts.mapValues { (part, result) ->
                if (!result.available || verified(part, result)) result
                else OfflineComponentResult(OfflineDownloadState.FAILED)
            })
        }
    }

    @Synchronized fun forget(id: String) {
        if (!reportFile.isFile) return
        val json = JSONObject(reportFile.readText())
        json.remove(id)
        AtomicFiles.writeText(reportFile, json.toString())
    }

    private fun verified(part: OfflinePart, result: OfflineComponentResult): Boolean = when (part) {
        OfflinePart.ROUTING -> result.ids.isNotEmpty() && result.ids.all(routing::verified)
        OfflinePart.SEARCH -> result.ids.isNotEmpty() && result.ids.all(search::verified)
        OfflinePart.PLACES -> result.ids.isNotEmpty() && result.ids.all(places::verified)
        OfflinePart.MAP -> result.ids.isNotEmpty() && result.ids.all(maps::verified)
        OfflinePart.GLYPHS -> GlyphPackStore.installed(context) && GlyphPackStore.spritesInstalled(context)
    }

    private fun readReports(): Map<String, RegionDownloadReport> = runCatching {
        val json = JSONObject(reportFile.readText())
        json.keys().asSequence().associateWith { id ->
            val row = json.getJSONObject(id)
            val parts = row.getJSONObject("parts")
            RegionDownloadReport(id, row.getString("name"), parts.keys().asSequence().associate { key ->
                val result = parts.getJSONObject(key)
                val ids = result.getJSONArray("ids")
                OfflinePart.valueOf(key) to OfflineComponentResult(
                    OfflineDownloadState.valueOf(result.getString("state")),
                    (0 until ids.length()).map { ids.getString(it) }, result.optBoolean("catalogFailed"),
                )
            })
        }
    }.getOrDefault(emptyMap())

    @Synchronized private fun save(report: RegionDownloadReport) {
        reportFile.parentFile?.mkdirs()
        val reports = readReports() + (report.id to report)
        val json = JSONObject()
        reports.forEach { (id, row) ->
            val parts = JSONObject()
            row.parts.forEach { (kind, result) ->
                parts.put(kind.name, JSONObject().put("state", result.state.name)
                    .put("ids", org.json.JSONArray(result.ids)).put("catalogFailed", result.catalogFailed))
            }
            json.put(id, JSONObject().put("name", row.name).put("parts", parts))
        }
        AtomicFiles.writeText(reportFile, json.toString())
    }

    private fun catalogFailure(active: () -> Boolean) = OfflineComponentResult(
        if (active()) OfflineDownloadState.FAILED else OfflineDownloadState.CANCELLED, catalogFailed = true,
    )

    private fun transferResult(ok: Boolean, active: () -> Boolean, ids: List<String> = emptyList()) = OfflineComponentResult(
        when { !active() -> OfflineDownloadState.CANCELLED; ok -> OfflineDownloadState.DOWNLOADED; else -> OfflineDownloadState.FAILED }, ids,
    )
}
