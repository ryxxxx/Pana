package app.pana.core.model

import kotlinx.serialization.Serializable

const val SMART_FAVOURITES_PLAYLIST_ID = "pana_smart_favourites"

@Serializable
enum class CollectionKind {
    PLAYLIST,
    ALBUM
}

@Serializable
enum class OfflineDownloadMode {
    EVERYTHING,
    FAVOURITES_ONLY
}

@Serializable
enum class AcquisitionState {
    NOT_REQUESTED,
    QUEUED,
    SEARCHING_PEERS,
    DOWNLOADING,
    TRANSCODING,
    IMPORTING,
    COMPLETED,
    FAILED
}

@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val albumTitle: String,
    val albumId: String? = null,
    val discNumber: Int = 1,
    val trackNumber: Int = 1,
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    val streamUrl: String? = null,
    val localFilePath: String? = null,
    val estimatedSizeBytes: Long = 4_500_000L, // ~4.5 MB default for Opus 160
    val isAvailableOnJellyfin: Boolean = true,
    val isCachedOffline: Boolean = false,
    val isFavorite: Boolean = false,
    val acquisitionState: AcquisitionState = if (isAvailableOnJellyfin) AcquisitionState.COMPLETED else AcquisitionState.NOT_REQUESTED,
    val musicBrainzRecordingId: String? = null,
    val musicBrainzReleaseGroupId: String? = null,
    val playlistItemId: String? = null
)

@Serializable
data class MusicCollection(
    val id: String,
    val kind: CollectionKind,
    val title: String,
    val subtitle: String,
    val artist: String? = null,
    val releaseYear: Int? = null,
    val coverUrl: String? = null,
    val musicBrainzReleaseGroupId: String? = null,
    val totalTrackCount: Int,
    val ownedTrackCount: Int,
    val isPinned: Boolean = false,
    val isFavorite: Boolean = false,
    val isPublic: Boolean = false,
    val isExplicitlyDownloaded: Boolean = false,
    val isAutoCachedOffline: Boolean = false,
    val lastAccessedEpochMs: Long = 0L,
    val tracks: List<Track> = emptyList()
) {
    val missingTrackCount: Int
        get() = (totalTrackCount - ownedTrackCount).coerceAtLeast(0)

    val isPartial: Boolean
        get() = missingTrackCount > 0 && ownedTrackCount > 0
}

@Serializable
data class OfflineAudioConfig(
    val downloadMode: OfflineDownloadMode = OfflineDownloadMode.FAVOURITES_ONLY,
    val autoDownloadUnpinned: Boolean = true,
    val maxUnpinnedStorageGb: Int = 24,
    val preferDirectPlayServerOpus: Boolean = true,
    val clientTranscodeBitrateKbps: Int = 160,
    val wifiOnly: Boolean = true
)

@Serializable
data class UniversalSearchResult(
    val query: String,
    val provider: String,
    val elapsedMs: Long,
    val localTracks: List<Track>,
    val remoteTracks: List<Track>,
    val albums: List<MusicCollection>
)

@Serializable
data class ImportedPlaylistPreview(
    val sourcePlatform: String,
    val sourceUrl: String,
    val playlistName: String,
    val coverUrl: String?,
    val totalTracks: Int,
    val matchedCount: Int,
    val missingCount: Int,
    val tracks: List<Track>
)

@Serializable
data class AcquisitionJob(
    val jobId: String,
    val displayTitle: String,
    val displayArtist: String,
    val state: AcquisitionState,
    val progressPercent: Int,
    val statusDetail: String? = null,
    val outputCodecSummary: String? = null
)

@Serializable
data class JellyfinSession(
    val serverUrl: String,
    val userId: String,
    val username: String,
    val accessToken: String,
    val serverName: String = "Jellyfin",
    val panaConnectAvailable: Boolean = false
)
