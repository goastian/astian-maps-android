package org.astian.suite.maps.offline

import org.junit.Assert.*
import org.junit.Test

class RegionDownloadReportTest {
    private fun complete() = RegionDownloadReport("test", "Test", OfflinePart.entries.associateWith {
        OfflineComponentResult(OfflineDownloadState.INSTALLED)
    })

    @Test fun aRoutingFileAloneNeverMeansTheRegionIsReady() {
        val report = RegionDownloadReport("test", "Test", mapOf(OfflinePart.ROUTING to OfflineComponentResult(OfflineDownloadState.DOWNLOADED)))
        assertFalse(report.complete)
        assertTrue(report.routingAvailable)
        assertFalse(report.mapAvailable)
        assertFalse(report.searchAvailable)
    }

    @Test fun everyRequiredComponentMustBeVerifiedBeforeReady() {
        for (part in OfflinePart.entries.filter { it.required }) {
            for (status in listOf(OfflineDownloadState.PENDING, OfflineDownloadState.NOT_PUBLISHED, OfflineDownloadState.FAILED, OfflineDownloadState.CANCELLED, OfflineDownloadState.DEFERRED)) {
                assertFalse("$part $status", complete().copy(parts = complete().parts + (part to OfflineComponentResult(status))).complete)
            }
        }
    }

    @Test fun aCatalogFailureIsNotTheSameAsAnUnpublishedOptionalLayer() {
        val base = complete()
        assertTrue(base.copy(parts = base.parts + (OfflinePart.PLACES to OfflineComponentResult(OfflineDownloadState.NOT_PUBLISHED))).complete)
        assertFalse(base.copy(parts = base.parts + (OfflinePart.PLACES to OfflineComponentResult(OfflineDownloadState.FAILED, catalogFailed = true))).complete)
    }

    @Test fun optingOutOfThePlacesLayerPreservesOfflineSearch() {
        val report = complete().copy(parts = complete().parts + (OfflinePart.PLACES to OfflineComponentResult(OfflineDownloadState.SKIPPED)))
        assertTrue(report.complete)
        assertTrue(report.searchAvailable)
    }

    @Test fun mapBytesWithoutFontsCannotPromiseAMapOffline() {
        val report = complete().copy(parts = complete().parts + (OfflinePart.GLYPHS to OfflineComponentResult(OfflineDownloadState.FAILED)))
        assertFalse(report.mapAvailable)
        assertTrue(report.routingAvailable)
        assertTrue(report.searchAvailable)
    }

    @Test fun aCancelledPartPreservesOtherVerifiedCapabilities() {
        val report = complete().copy(parts = complete().parts + (OfflinePart.MAP to OfflineComponentResult(OfflineDownloadState.CANCELLED)))
        assertTrue(report.cancelled)
        assertFalse(report.complete)
        assertFalse(report.mapAvailable)
        assertTrue(report.routingAvailable)
        assertTrue(report.searchAvailable)
    }

    @Test fun downloadedAndInstalledBothProvideTheSameCapabilities() {
        val report = complete().copy(parts = OfflinePart.entries.associateWith { OfflineComponentResult(OfflineDownloadState.DOWNLOADED) })
        assertTrue(report.complete)
        assertTrue(report.mapAvailable)
        assertTrue(report.routingAvailable)
        assertTrue(report.searchAvailable)
    }

    @Test fun aSharedPackDeferredForSizeNeverPromisesSearch() {
        val report = complete().copy(parts = complete().parts + (OfflinePart.SEARCH to OfflineComponentResult(OfflineDownloadState.DEFERRED)))
        assertFalse(report.complete)
        assertFalse(report.searchAvailable)
        assertTrue(report.mapAvailable)
    }

    @Test fun matchingArchiveIdTakesPriorityOverOverlappingRegions() {
        val region = RoutingRegion("test", "Test", "", 0, 0.0, 0.0, 10.0, 10.0)
        val own = archive("test", 0.0, 0.0, 10.0, 10.0)
        assertEquals(listOf(own), regionArchivesFor(region, listOf(archive("other", 1.0, 1.0, 9.0, 9.0), own)))
    }

    @Test fun aRegionSplitIntoArchivesNeedsEveryPiece() {
        val region = RoutingRegion("test", "Test", "", 0, 0.0, 0.0, 10.0, 10.0)
        val pieces = listOf(archive("west", 0.0, 0.0, 10.0, 5.0), archive("east", 0.0, 5.0, 10.0, 10.0))
        assertEquals(pieces, regionArchivesFor(region, pieces))
    }

    private fun archive(id: String, s: Double, w: Double, n: Double, e: Double) =
        PmtilesRegionStore.Region(id, id, "", 1.0, s, w, n, e)
}
