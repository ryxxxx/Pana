package app.pana.core.offline

import app.pana.core.model.CollectionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AtomicOfflinePlannerTest {

    private fun tracks(prefix: String, count: Int, mbEach: Long = 5L): List<OfflineTrackSize> =
        (1..count).map { OfflineTrackSize("${prefix}_$it", mbEach * 1_000_000L) }

    @Test
    fun explicitlyDownloadedCollectionsAreExemptFromUnpinnedSliderCap() {
        val pinnedAlbum = OfflineCollectionUnit(
            id = "alb_pinned",
            kind = CollectionKind.ALBUM,
            isExplicitlyDownloaded = true,
            lastAccessedEpochMs = 100L,
            tracks = tracks("p", 10, mbEach = 10L) // 100 MB
        )
        val unpinnedPlaylist = OfflineCollectionUnit(
            id = "pl_1",
            kind = CollectionKind.PLAYLIST,
            isExplicitlyDownloaded = false,
            lastAccessedEpochMs = 200L,
            tracks = tracks("u", 4, mbEach = 5L) // 20 MB
        )

        // Slider is only 25 MB—pinned 100 MB album MUST NOT consume it, so 20 MB playlist still fits!
        val plan = AtomicOfflinePlanner.computePlan(
            allCollections = listOf(pinnedAlbum, unpinnedPlaylist),
            currentlyOnDiskTrackIds = emptySet(),
            autoDownloadUnpinned = true,
            maxUnpinnedBytes = 25_000_000L
        )

        assertTrue("alb_pinned" in plan.explicitlyPinnedCollectionIds)
        assertTrue("pl_1" in plan.autoCachedCollectionIds)
        assertEquals(100_000_000L, plan.pinnedBytesUsed)
        assertEquals(20_000_000L, plan.unpinnedBytesUsed)
    }

    @Test
    fun playlistsAlwaysPrioritizeAheadOfAlbumsAndNeverPartiallyEvict() {
        val olderPlaylist = OfflineCollectionUnit(
            id = "pl_old",
            kind = CollectionKind.PLAYLIST,
            isExplicitlyDownloaded = false,
            lastAccessedEpochMs = 100L,
            tracks = tracks("pl", 6, mbEach = 5L) // 30 MB
        )
        val newerAlbum = OfflineCollectionUnit(
            id = "alb_new",
            kind = CollectionKind.ALBUM,
            isExplicitlyDownloaded = false,
            lastAccessedEpochMs = 999L,
            tracks = tracks("al", 6, mbEach = 5L) // 30 MB
        )

        // Budget is 45 MB -> fits 30 MB playlist, leaves 15 MB (< 30 MB album).
        // Album MUST be evicted as a whole—zero tracks from alb_new retained!
        val onDisk = (olderPlaylist.tracks + newerAlbum.tracks).map { it.trackId }.toSet()
        val plan = AtomicOfflinePlanner.computePlan(
            allCollections = listOf(newerAlbum, olderPlaylist),
            currentlyOnDiskTrackIds = onDisk,
            autoDownloadUnpinned = true,
            maxUnpinnedBytes = 45_000_000L
        )

        assertTrue("pl_old" in plan.autoCachedCollectionIds)
        assertTrue("alb_new" in plan.evictedCollectionIds)
        assertFalse(plan.retainedTrackIds.any { it.startsWith("al_") })
        assertEquals(6, plan.tracksToDeleteFromDisk.size)
    }

    @Test
    fun sharedTracksBetweenRetainedPlaylistAndEvictedAlbumArePreserved() {
        val sharedTrack = OfflineTrackSize("shared_hit", 5_000_000L)
        val playlist = OfflineCollectionUnit(
            id = "pl_keep",
            kind = CollectionKind.PLAYLIST,
            isExplicitlyDownloaded = false,
            lastAccessedEpochMs = 500L,
            tracks = listOf(sharedTrack, OfflineTrackSize("pl_only", 5_000_000L)) // 10 MB
        )
        val evictedAlbum = OfflineCollectionUnit(
            id = "alb_evict",
            kind = CollectionKind.ALBUM,
            isExplicitlyDownloaded = false,
            lastAccessedEpochMs = 500L,
            tracks = listOf(sharedTrack, OfflineTrackSize("alb_1", 10_000_000L), OfflineTrackSize("alb_2", 10_000_000L))
        )

        val plan = AtomicOfflinePlanner.computePlan(
            allCollections = listOf(playlist, evictedAlbum),
            currentlyOnDiskTrackIds = setOf("shared_hit", "pl_only", "alb_1", "alb_2"),
            autoDownloadUnpinned = true,
            maxUnpinnedBytes = 15_000_000L
        )

        assertTrue("shared_hit" in plan.retainedTrackIds)
        assertFalse("shared_hit" in plan.tracksToDeleteFromDisk)
        assertEquals(setOf("alb_1", "alb_2"), plan.tracksToDeleteFromDisk)
    }
}
