package org.astian.suite.maps.offline

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The map's fonts and sprite on disk, so the basemap renders with no signal. A labeled vector tile
 * only completes once every glyph range it needs and the style's sprite have RESOLVED; with a
 * remote host that never answers, every such tile stays incomplete and the map is blank. Serving
 * them from `file://` fixes that (`asset://` hung the same way as the network on this engine).
 *
 * The glyph pack is the `map-fonts` release (the Roboto-over-Noto set Astian Maps already serves from its
 * GitHub Pages online), unzipped into `files/glyphs/<stack>/<range>.pbf`; it rides along with the
 * first basemap download. The sprite is bundled in the APK and copied into `files/sprites/` once.
 */
object GlyphPackStore {
    private val PACK_URL: String get() = org.astian.suite.maps.core.config.AstianLinks.mapFontsPack()
    private val mutex = Mutex()
    /** The glyph set's generation. 2 = Google Sans Flex over Roboto over Noto (2026-09-30); a pack
     *  unzipped before that has no marker and reads as 1. The asset name on the release is fixed,
     *  so this is how a phone learns its copy is the older set. */
    private const val PACK_VERSION = 2
    private fun versionFile(context: Context) = File(glyphRoot(context), "version.txt")

    /** Installed, but an older glyph set than the one published. It still draws; [ensureInstalled]
     *  with `refresh` replaces it. */
    fun stale(context: Context): Boolean =
        installed(context) && (runCatching { versionFile(context).readText().trim().toInt() }.getOrDefault(1) < PACK_VERSION)

    private fun glyphRoot(context: Context) = File(StorageLocation.root(context), "glyphs")
    private fun spriteRoot(context: Context) = File(context.filesDir, "sprites")

    /** The bundled Liberty asset asks for Roboto stacks; the pack (and the live style) carry the
     *  composited set under the Noto names. */
    fun stackName(font: String): String = when (font) {
        "Roboto Regular" -> "Noto Sans Regular"
        "Roboto Italic" -> "Noto Sans Italic"
        "Roboto Medium", "Roboto Bold" -> "Noto Sans Bold"
        else -> font
    }

    private val REQUIRED_STACKS = listOf("Noto Sans Regular", "Noto Sans Bold", "Noto Sans Italic")

    fun installed(context: Context): Boolean = REQUIRED_STACKS.all {
        File(glyphRoot(context), "$it/0-255.pbf").let { file -> file.isFile && file.length() > 0 }
    }

    fun spritesInstalled(context: Context): Boolean = SPRITES.all { sprite ->
        listOf("$sprite.json", "$sprite.png", "$sprite@2x.json", "$sprite@2x.png").all {
            File(spriteRoot(context), it).let { file -> file.isFile && file.length() > 0 }
        }
    }

    /** The style `glyphs` template for the installed pack, or null when it is not on disk. */
    fun glyphUrl(context: Context): String? =
        if (installed(context)) "file://${glyphRoot(context).absolutePath}/{fontstack}/{range}.pbf" else null

    /** The style `sprite` base for the copied sprite [name] ("ofm", the Liberty look's, or "astian",
     *  the web style's), or null if the copy failed. */
    fun spriteUrl(context: Context, name: String = "ofm"): String? {
        ensureSprite(context)
        return if (File(spriteRoot(context), "$name.json").isFile) "file://${spriteRoot(context).absolutePath}/$name" else null
    }

    private val SPRITES = listOf("ofm", "astian")

    /** Copy the bundled sprites (OpenFreeMap's and the web style's, 4 files each) into files/ once. */
    fun ensureSprite(context: Context) {
        val root = spriteRoot(context)
        for (sprite in SPRITES) {
            if (listOf("$sprite.json", "$sprite.png", "$sprite@2x.json", "$sprite@2x.png").all { File(root, it).let { file -> file.isFile && file.length() > 0 } }) continue
            runCatching {
                root.mkdirs()
                for (name in listOf("$sprite.json", "$sprite.png", "$sprite@2x.json", "$sprite@2x.png")) {
                    context.assets.open("sprites/$name").use { input -> File(root, name).outputStream().use { input.copyTo(it) } }
                }
            }
        }
    }

    /** Download and unzip the glyph pack if it is not installed. True when installed afterwards. */
    suspend fun ensureInstalled(context: Context, http: OkHttpClient, refresh: Boolean = false, active: () -> Boolean = { true }): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!active()) return@withLock false
            val root = glyphRoot(context)
            // Staged and swapped beside the pack. The cache folder is always internal and the pack
            // can be on the card, and a rename across volumes fails after the old pack is gone.
            val staging = File(root.parentFile, "glyphs.new")
            val old = File(root.parentFile, "glyphs.old")
            if (!root.exists() && old.exists()) old.renameTo(root) // a swap that was cut short
            // A stale pack is replaced only when asked (the caller checks the connection); a failed
            // refresh leaves the old pack in place, which still draws every label.
            if (installed(context) && !(refresh && stale(context))) return@withLock true
            val tmp = File(context.cacheDir, "map-fonts.zip.tmp")
            val client = http.newBuilder().callTimeout(0, java.util.concurrent.TimeUnit.SECONDS).readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
            runCatching {
                client.newCall(Request.Builder().url(PACK_URL).build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body!!.byteStream().use { input -> tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            check(active()) { "canceled" }
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    } }
                }
                staging.deleteRecursively(); staging.mkdirs()
                ZipInputStream(tmp.inputStream().buffered()).use { zip ->
                    while (true) {
                        check(active()) { "canceled" }
                        val e = zip.nextEntry ?: break
                        if (e.isDirectory || !e.name.endsWith(".pbf")) { zip.closeEntry(); continue }
                        // "<stack>/<range>.pbf", possibly under a top folder in the archive
                        val parts = e.name.split('/').filter { it.isNotBlank() }
                        if (parts.size < 2) { zip.closeEntry(); continue }
                        val out = File(staging, "${parts[parts.size - 2]}/${parts.last()}")
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                        zip.closeEntry()
                    }
                }
                check(active()) { "canceled" }
                check(REQUIRED_STACKS.all { File(staging, "$it/0-255.pbf").length() > 0 }) { "pack has missing font stacks" }
                File(staging, "version.txt").writeText(PACK_VERSION.toString())
                old.deleteRecursively()
                if (root.exists()) check(root.renameTo(old)) { "could not set the old pack aside" }
                if (!staging.renameTo(root)) { old.renameTo(root); error("rename failed") }
                old.deleteRecursively()
                tmp.delete()
                android.util.Log.i("AstianBasemap", "glyph pack installed")
                true
            }.getOrElse {
                tmp.delete(); staging.deleteRecursively()
                if (it is kotlinx.coroutines.CancellationException) throw it
                android.util.Log.w("AstianBasemap", "glyph pack install failed", it); installed(context)
            }
        }
    }

    fun delete(context: Context) {
        glyphRoot(context).deleteRecursively()
    }
}
