namespace Pana.Contracts;

/// <summary>
/// Unified search response merging instant Jellyfin/local ownership status
/// with high-speed global catalog results.
/// </summary>
public sealed record UniversalSearchResponse(
    string Query,
    string Provider,
    long ElapsedMs,
    IReadOnlyList<CatalogTrackDto> Tracks,
    IReadOnlyList<CatalogAlbumDto> Albums
);

public sealed record CatalogTrackDto(
    string ExternalId,
    string Provider,
    string Title,
    string Artist,
    string AlbumTitle,
    string? AlbumExternalId,
    string? MusicBrainzRecordingId,
    string? MusicBrainzReleaseGroupId,
    string? Isrc,
    int DurationMs,
    string? CoverUrl,
    bool IsOwnedOnJellyfin,
    string? JellyfinItemId,
    AcquisitionState AcquisitionState
);

public sealed record CatalogAlbumDto(
    string ExternalId,
    string Provider,
    string Title,
    string Artist,
    int? ReleaseYear,
    int TotalTracks,
    int OwnedTracks,
    string? MusicBrainzReleaseGroupId,
    string? CoverUrl,
    string? JellyfinAlbumId
);

/// <summary>
/// Canonical album tracklist merging Jellyfin owned tracks with missing
/// (grayed-out) tracks from MusicBrainz / catalog metadata.
/// </summary>
public sealed record PartialAlbumResponse(
    string? JellyfinAlbumId,
    string? MusicBrainzReleaseGroupId,
    string? MusicBrainzReleaseId,
    string Title,
    string Artist,
    int? ReleaseYear,
    string? CoverUrl,
    int TotalTrackCount,
    int OwnedTrackCount,
    bool FromCache,
    IReadOnlyList<AlbumTrackSlotDto> Tracks
);

public sealed record AlbumTrackSlotDto(
    int DiscNumber,
    int TrackNumber,
    string Title,
    string Artist,
    int DurationMs,
    string? MusicBrainzRecordingId,
    string? Isrc,
    bool IsAvailableOnJellyfin,
    string? JellyfinItemId,
    AcquisitionState AcquisitionState,
    string? ActiveJobId
);

public sealed record MusicBrainzEditionDto(
    string ReleaseId,
    string ReleaseGroupId,
    string Title,
    string? Disambiguation,
    string? Country,
    int? ReleaseYear,
    string FormatSummary,
    int TrackCount,
    bool IsOfficial
);

public enum AcquisitionKind
{
    SingleTrack = 0,
    FullAlbum = 1,
    MissingAlbumTracks = 2,
    PlaylistMissingTracks = 3
}

public enum AcquisitionState
{
    NotRequested = 0,
    Queued = 1,
    SearchingPeers = 2,
    Downloading = 3,
    Transcoding = 4,
    Importing = 5,
    Completed = 6,
    Failed = 7
}

public sealed record AcquireTrackRequest(
    string Title,
    string Artist,
    string? AlbumTitle,
    int? DurationMs,
    string? MusicBrainzRecordingId,
    string? MusicBrainzReleaseGroupId,
    string? Isrc,
    string? RequestedByUserId = null,
    int? ReleaseYear = null,
    string? TargetJellyfinPlaylistId = null,
    int? TrackNumber = null,
    int? DiscNumber = null
);

public sealed record AcquireAlbumRequest(
    string AlbumTitle,
    string Artist,
    string? MusicBrainzReleaseGroupId,
    string? JellyfinAlbumId,
    IReadOnlyList<AcquireTrackRequest>? SpecificMissingTracks = null,
    string? RequestedByUserId = null,
    int? ReleaseYear = null
);

public sealed record SlskdCandidateFileDto(
    string Username,
    string Filename,
    long SizeBytes,
    int? BitRate,
    int? LengthSeconds,
    int Score,
    bool HasFreeSlot = false,
    long UploadSpeed = 0
);

public sealed record SlskdFolderCandidateDto(
    string Username,
    string Directory,
    int FileCount,
    string FormatSummary,
    int FolderScore,
    bool HasFreeSlot,
    IReadOnlyList<SlskdCandidateFileDto> Files
);

public sealed record SlskdCandidateSearchResponse(
    string Query,
    IReadOnlyList<SlskdCandidateFileDto> TrackCandidates,
    IReadOnlyList<SlskdFolderCandidateDto> AlbumFolders
);

public sealed record AcquireManualCandidateRequest(
    AcquisitionKind Kind,
    string Title,
    string Artist,
    string? AlbumTitle,
    IReadOnlyList<SlskdCandidateFileDto> Files,
    string? MusicBrainzReleaseGroupId = null,
    string? MusicBrainzRecordingId = null,
    int? ReleaseYear = null,
    string? Isrc = null,
    string? RequestedByUserId = null
);

public sealed record AcquisitionJobDto(
    string JobId,
    AcquisitionKind Kind,
    string DisplayTitle,
    string DisplayArtist,
    AcquisitionState State,
    int ProgressPercent,
    string? StatusDetail,
    string? OutputCodecSummary,
    DateTimeOffset CreatedAtUtc,
    DateTimeOffset UpdatedAtUtc
);

public sealed record PlaylistImportRequest(
    string? Url,
    bool QueueMissingViaSoulseek = false,
    string? CustomName = null,
    bool PreviewOnly = false,
    bool SyncToJellyfin = true,
    string? RawM3uContent = null
);

public sealed record ImportedPlaylistTrackDto(
    int Position,
    string Title,
    string Artist,
    string? AlbumTitle,
    int DurationMs,
    string? Isrc,
    bool IsAvailableOnJellyfin,
    string? JellyfinItemId,
    AcquisitionState AcquisitionState,
    string? QueuedJobId
);

public sealed record PlaylistImportResponse(
    string SourcePlatform,
    string SourceUrl,
    string PlaylistName,
    string? CoverUrl,
    int TotalTracks,
    int MatchedOnJellyfinCount,
    int MissingCount,
    IReadOnlyList<ImportedPlaylistTrackDto> Tracks,
    string? JellyfinPlaylistId = null
);

public sealed record LyricLineDto(
    long? StartMs,
    string Text
);

public sealed record LyricsResponseDto(
    string Source,
    bool IsSynced,
    IReadOnlyList<LyricLineDto> Lines
);

public sealed record PanaAudioSettingsDto(
    string TargetCodec,
    int TargetBitrateKbps,
    bool KeepOriginalLossless
);

public sealed record PanaHealthDto(
    string Service,
    string Version,
    bool SlskdConfigured,
    bool SlskdReachable,
    PanaAudioSettingsDto AudioDefaults,
    int CachedAlbumsCount,
    int ActiveJobsCount
);

public sealed record PlaylistCoverUploadRequest(string JpegBase64);

public enum PlaylistCoverUpdateResult
{
    Updated,
    NotFound,
    Forbidden,
    Failed
}
