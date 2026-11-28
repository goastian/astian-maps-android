package org.astian.suite.maps.core.data

import net.osmand.binary.BinaryMapIndexReader
import java.io.File
import java.io.RandomAccessFile

object ObfFileVerifier {
    fun verified(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() <= 1024) return false
        val log = "org.apache.commons.logging.Log"
        if (System.getProperty(log) == null) System.setProperty(log, "org.apache.commons.logging.impl.SimpleLog")
        RandomAccessFile(file, "r").use { input ->
            val reader = BinaryMapIndexReader(input, file)
            try { reader.containsRouteData() } finally { reader.close() }
        }
    }.getOrDefault(false)
}
