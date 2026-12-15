package app.pana.core.offline

import app.pana.core.model.CollectionKind

/**
 * Represents a whole downloadable unit (a Playlist or an Album).
 * Individual songs are never independently pinned or partially evicted.
 */
data class OfflineCollectionUnit(
    val id: String,
    val kind: CollectionKind,
    val isExplicitlyDownloaded: Boolean,
    val lastAccessedEpochMs: Long,
    val tracks: List<OfflineTrackSize>
)

data class OfflineTrackSize(
    val trackId: String,
    val sizeBytes: Long
)

data class AtomicOfflinePlan(
    val explicitlyPinnedCollectionIds: Set<String>,
    val autoCachedCollectionIds: Set<String>,
    val evictedCollectionIds: Set<String>,
    val retainedTrackIds: Set<String>,
    val tracksToDeleteFromDisk: Set<String>,
    val pinnedBytesUsed: Long,
    val unpinnedBytesUsed: Long,
    val unpinnedPlaylistsBytes: Long,
    val unpinnedAlbumsBytes: Long
)

/**
 * Deterministic Atomic Whole-Unit Offline Cache Planner:
 *
 * 1. Explicitly downloaded Albums & Playlists are ALWAYS kept and DO NOT consume the
 *    unpinned storage slider cap.
 * 2. When `autoDownloadUnpinned` is enabled, remaining unpinned units are prioritized:
 *    - Tier 1: Unpinned PLAYLISTS (most recently accessed first)
 *    - Tier 2: Unpinned ALBUMS (most recently accessed first)
 * 3. Atomic Whole-Unit Guarantee: A playlist or album is admitted ONLY if ALL of its
 *    incremental (non-shared) tracks fit inside the remaining unpinned slider budget.
 *    Eviction kicks out the entire collection—never leaving a half-downloaded playlist or album.
 * 4. Track Reference Counting: Shared songs present in both a retained playlist and an
 *    evicted album remain safely on disk.
 */
object AtomicOfflinePlanner {

    fun computePlan(
        allCollections: List<OfflineCollectionUnit>,
        currentlyOnDiskTrackIds: Set<String>,
        autoDownloadUnpinned: Boolean,
        maxUnpinnedBytes: Long
    ): AtomicOfflinePlan {
        val trackSizeMap = HashMap<String, Long>()
        for (col in allCollections) {
            for (t in col.tracks) {
                trackSizeMap[t.trackId] = t.sizeBytes.coerceAtLeast(0L)
            }
        }

        val pinnedIds = LinkedHashSet<String>()
        val retainedTracks = LinkedHashSet<String>()
        var pinnedBytes = 0L

        // 1. Always retain explicitly downloaded Albums & Playlists (exempt from slider)
        val explicit = allCollections.filter { it.isExplicitlyDownloaded }
        for (col in explicit) {
            pinnedIds.add(col.id)
            for (t in col.tracks) {
                if (retainedTracks.add(t.trackId)) {
                    pinnedBytes += t.sizeBytes.coerceAtLeast(0L)
                }
            }
        }

        // 2. Prioritize unpinned units: PLAYLISTS first, then ALBUMS, most recently accessed first
        val unpinnedCandidates = allCollections
            .filterNot { it.isExplicitlyDownloaded }
            .sortedWith(
                compareBy<OfflineCollectionUnit> {
                    if (it.kind == CollectionKind.PLAYLIST) 0 else 1
                }.thenByDescending { it.lastAccessedEpochMs }
                    .thenBy { it.id }
            )

        val autoCachedIds = LinkedHashSet<String>()
        val evictedIds = LinkedHashSet<String>()
        var unpinnedBytesUsed = 0L
        var unpinnedPlaylistBytes = 0L
        var unpinnedAlbumBytes = 0L

        if (autoDownloadUnpinned && maxUnpinnedBytes > 0L) {
            for (unit in unpinnedCandidates) {
                if (unit.tracks.isEmpty()) continue

                // Compute ONLY incremental bytes not already retained by pinned or higher-priority units
                val incrementalTracks = unit.tracks.filter { it.trackId !in retainedTracks }
                val incrementalBytes = incrementalTracks.sumOf { it.sizeBytes.coerceAtLeast(0L) }

                if (unpinnedBytesUsed + incrementalBytes <= maxUnpinnedBytes) {
                    // Whole unit fits atomically!
                    autoCachedIds.add(unit.id)
                    unpinnedBytesUsed += incrementalBytes
                    if (unit.kind == CollectionKind.PLAYLIST) {
                        unpinnedPlaylistBytes += incrementalBytes
                    } else {
                        unpinnedAlbumBytes += incrementalBytes
                    }
                    for (t in incrementalTracks) {
                        retainedTracks.add(t.trackId)
                    }
                } else {
                    // Do NOT partially cache or partially keep this unit—evict whole unit
                    evictedIds.add(unit.id)
                }
            }
        } else {
            for (unit in unpinnedCandidates) {
                evictedIds.add(unit.id)
            }
        }

        val toDelete = currentlyOnDiskTrackIds.filter { it !in retainedTracks }.toSet()

        return AtomicOfflinePlan(
            explicitlyPinnedCollectionIds = pinnedIds,
            autoCachedCollectionIds = autoCachedIds,
            evictedCollectionIds = evictedIds,
            retainedTrackIds = retainedTracks,
            tracksToDeleteFromDisk = toDelete,
            pinnedBytesUsed = pinnedBytes,
            unpinnedBytesUsed = unpinnedBytesUsed,
            unpinnedPlaylistsBytes = unpinnedPlaylistBytes,
            unpinnedAlbumsBytes = unpinnedAlbumBytes
        )
    }
}
