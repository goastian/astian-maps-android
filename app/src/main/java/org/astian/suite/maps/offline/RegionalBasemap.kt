package org.astian.suite.maps.offline

import android.content.Context
import java.io.File
import org.astian.suite.maps.core.model.LatLng
import org.json.JSONArray
import org.json.JSONObject

internal const val LOCAL_BASEMAP_SOURCE = "astian-basemap"
internal const val REGIONAL_LAYER_SUFFIX = "--offline-region-"

internal fun routeArchiveFiles(
    line: List<LatLng>,
    installed: Map<String, File>,
    bounds: Map<String, DoubleArray>,
): List<File> = installed.entries.asSequence()
    .filter { (id, _) -> id != BasemapTileStore.WORLD_ID }
    .filter { (id, _) ->
        bounds[id]?.let { box ->
            (1 until line.size).any { i ->
                val a = line[i - 1]
                val b = line[i]
                val south = minOf(a.lat, b.lat)
                val north = maxOf(a.lat, b.lat)
                val west = minOf(a.lng, b.lng)
                val east = maxOf(a.lng, b.lng)
                val crossesDateline = east - west > 180
                // Keep neighboring archives visible before the puck reaches the border.
                val padLat = 0.12
                val padLon = padLat / kotlin.math.cos(Math.toRadians((south + north) / 2)).coerceAtLeast(0.1)
                south - padLat <= box[2] && north + padLat >= box[0] &&
                    if (crossesDateline) box[1] <= west + padLon || box[3] >= east - padLon
                    else box[1] <= east + padLon && box[3] >= west - padLon
            }
        } == true
    }
    .sortedBy { it.key }
    .map { it.value }
    .toList()

internal fun localBasemapStyle(
    context: Context,
    json: String,
    archives: List<String>,
    removeOtherSources: Boolean = false,
): String {
    val root = JSONObject(json)
    val sources = if (removeOtherSources) JSONObject() else root.getJSONObject("sources").apply { remove("openmaptiles") }
    archives.forEachIndexed { index, archive ->
        sources.put(regionalId(LOCAL_BASEMAP_SOURCE, index), JSONObject().put("type", "vector").put("url", archive))
    }
    val layers = root.getJSONArray("layers")
    val combined = JSONArray()
    for (i in 0 until layers.length()) {
        val original = layers.getJSONObject(i)
        val source = original.optString("source")
        if (source != "openmaptiles") {
            if (!removeOtherSources || source.isEmpty()) combined.put(original)
            continue
        }
        val layout = original.optJSONObject("layout")
        val fonts = layout?.optJSONArray("text-font")
        if (fonts != null && (0 until fonts.length()).all { fonts.opt(it) is String }) {
            layout.put("text-font", JSONArray((0 until fonts.length()).map { GlyphPackStore.stackName(fonts.getString(it)) }))
        }
        archives.indices.forEach { index ->
            val layer = JSONObject(original.toString())
                .put("id", regionalId(original.getString("id"), index))
                .put("source", regionalId(LOCAL_BASEMAP_SOURCE, index))
            combined.put(layer)
        }
    }
    GlyphPackStore.glyphUrl(context)?.let { root.put("glyphs", it) }
    val sprite = if (root.optString("sprite").endsWith("/astian")) "astian" else "ofm"
    GlyphPackStore.spriteUrl(context, sprite)?.let { root.put("sprite", it) }
    return root.put("sources", sources).put("layers", combined).toString()
}

internal fun regionalId(id: String, index: Int): String = if (index == 0) id else "$id$REGIONAL_LAYER_SUFFIX$index"
