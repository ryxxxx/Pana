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
enum class AcquisitionKind {
    SINGLE_TRACK,
    FULL_ALBUM,
    MISSING_ALBUM_TRACKS,
    PLAYLIST_MISSING_TRACKS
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
    val artists: List<String> = emptyList(),
    val discNumber: Int = 1,
    val trackNumber: Int = 1,
    val durationMs: Long = 0L,
    val releaseYear: Int? = null,
    val isrc: String? = null,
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
) {
    val allArtists: List<String>
        get() {
            val rawList = if (artists.isNotEmpty()) {
                artists.flatMap { it.split(" feat. ", " ft. ", " featuring ", ignoreCase = true) }
            } else {
                artist.split(", ", " & ", " feat. ", " ft. ", " featuring ", "; ", ignoreCase = true)
            }
            return rawList
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
        }
}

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
    val musicBrainzReleaseId: String? = null,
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
    val clientTranscodeBitrateKbps: Int = 0,
    val wifiOnly: Boolean = true
)

@Serializable
data class ServerAudioSettings(
    val targetCodec: String = "opus",
    val targetBitrateKbps: Int = 160,
    val keepOriginalLossless: Boolean = false
)

@Serializable
data class LyricLine(
    val startMs: Long? = null,
    val text: String
)

@Serializable
data class TrackLyrics(
    val source: String,
    val isSynced: Boolean,
    val lines: List<LyricLine>
)

@Serializable
data class AlbumEdition(
    val releaseId: String,
    val releaseGroupId: String,
    val title: String,
    val disambiguation: String? = null,
    val country: String? = null,
    val releaseYear: Int? = null,
    val formatSummary: String,
    val trackCount: Int,
    val isOfficial: Boolean = true
)

@Serializable
data class SlskdCandidateFile(
    val username: String,
    val filename: String,
    val sizeBytes: Long,
    val bitRate: Int? = null,
    val lengthSeconds: Int? = null,
    val score: Int,
    val hasFreeSlot: Boolean = false,
    val uploadSpeed: Long = 0L
)

@Serializable
data class SlskdFolderCandidate(
    val username: String,
    val directory: String,
    val fileCount: Int,
    val formatSummary: String,
    val folderScore: Int,
    val hasFreeSlot: Boolean = false,
    val files: List<SlskdCandidateFile> = emptyList()
)

@Serializable
data class SlskdCandidateResults(
    val query: String,
    val trackCandidates: List<SlskdCandidateFile> = emptyList(),
    val albumFolders: List<SlskdFolderCandidate> = emptyList()
)

@Serializable
data class ArtistProfile(
    val id: String? = null,
    val name: String,
    val overview: String? = null,
    val imageUrl: String? = null,
    val genres: List<String> = emptyList()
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
    val tracks: List<Track>,
    val jellyfinPlaylistId: String? = null
)

@Serializable
data class AcquisitionJob(
    val jobId: String,
    val kind: AcquisitionKind = AcquisitionKind.SINGLE_TRACK,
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
    val panaConnectAvailable: Boolean = false,
    val isAdmin: Boolean = false
)
