using Pana.Contracts;
using Pana.Server.Data;

namespace Pana.Server.Services;

/// <summary>
/// Resolves full canonical album tracklists (cached permanently in SQLite, ~3.5 KB/album)
/// and merges them with owned Jellyfin tracks + active Soulseek jobs so Pana can display
/// crisp owned songs alongside grayed-out missing songs with 1-tap Request Full Album.
/// </summary>
public sealed class PartialAlbumService
{
    private readonly PanaDatabase _db;
    private readonly IJellyfinClient _jellyfin;
    private readonly RateLimitedMusicBrainzClient _musicBrainz;

    public PartialAlbumService(
        PanaDatabase db,
        IJellyfinClient jellyfin,
        RateLimitedMusicBrainzClient musicBrainz)
    {
        _db = db;
        _jellyfin = jellyfin;
        _musicBrainz = musicBrainz;
    }

    public async Task<PartialAlbumResponse?> ResolvePartialAlbumAsync(
        string? jellyfinAlbumId,
        string? mbReleaseGroupId,
        string? artist,
        string? albumTitle,
        CancellationToken ct = default,
        string? preferredReleaseId = null)
    {
        var ownedTracks = !string.IsNullOrWhiteSpace(jellyfinAlbumId)
            ? await _jellyfin.GetAlbumTracksAsync(jellyfinAlbumId, ct)
            : [];

        // Enrich hints from owned Jellyfin tracks if not explicitly supplied
        if (ownedTracks.Count > 0)
        {
            artist ??= ownedTracks[0].Artist;
            albumTitle ??= ownedTracks[0].AlbumTitle;
            mbReleaseGroupId ??= ownedTracks.Select(t => t.MusicBrainzReleaseGroupId).FirstOrDefault(id => !string.IsNullOrWhiteSpace(id));
        }

        // 1. Check persistent SQLite cache first unless an explicit edition override was requested
        var forceEditionRefresh = !string.IsNullOrWhiteSpace(preferredReleaseId);
        var cached = forceEditionRefresh
            ? null
            : await _db.GetCachedAlbumAsync(mbReleaseGroupId, artist, albumTitle, ct);
        var fromCache = cached is not null;

        // 2. Cache miss or explicit edition change -> fetch via Interactive priority lane on MusicBrainz (1 req / 1.1s)
        if (cached is null)
        {
            cached = await _musicBrainz.FetchCanonicalAlbumAsync(
                mbReleaseGroupId,
                artist,
                albumTitle,
                MusicBrainzPriority.Interactive,
                ct,
                preferredReleaseId);

            if (cached is not null)
            {
                await _db.UpsertCachedAlbumAsync(cached, ct);
            }
        }

        var jobs = await _db.ListUnfinishedJobsAsync(ct);

        // Also include tracks matching the album title in Jellyfin even if grouped under a sibling AlbumId
        var lookupAlbumTitle = cached?.Title ?? albumTitle;
        if (!string.IsNullOrWhiteSpace(lookupAlbumTitle) && (cached is null || ownedTracks.Count < cached.Tracks.Count))
        {
            var normAlbum = PanaDatabase.NormalizeKey(lookupAlbumTitle);
            var extraHits = await _jellyfin.SearchOwnedTracksAsync(lookupAlbumTitle, ct);
            var seenIds = new HashSet<string>(ownedTracks.Select(t => t.ItemId), StringComparer.OrdinalIgnoreCase);
            var mergedOwned = ownedTracks.ToList();
            foreach (var hit in extraHits)
            {
                if (PanaDatabase.NormalizeKey(hit.AlbumTitle) == normAlbum && seenIds.Add(hit.ItemId))
                {
                    mergedOwned.Add(hit);
                }
            }
            ownedTracks = mergedOwned;
        }

        if (cached is not null)
        {
            return MergeCanonicalWithOwned(jellyfinAlbumId, cached, ownedTracks, jobs, fromCache);
        }

        // Graceful fallback if MusicBrainz had no record: return owned tracks only
        if (ownedTracks.Count == 0) return null;

        var fallbackSlots = ownedTracks
            .OrderBy(t => t.DiscNumber ?? 1)
            .ThenBy(t => t.TrackNumber ?? 0)
            .Select((t, idx) => new AlbumTrackSlotDto(
                DiscNumber: t.DiscNumber ?? 1,
                TrackNumber: t.TrackNumber ?? (idx + 1),
                Title: t.Title,
                Artist: t.Artist,
                DurationMs: (int)(t.RunTimeTicks / 10_000),
                MusicBrainzRecordingId: t.MusicBrainzRecordingId,
                Isrc: null,
                IsAvailableOnJellyfin: true,
                JellyfinItemId: t.ItemId,
                AcquisitionState: AcquisitionState.Completed,
                ActiveJobId: null
            ))
            .ToList();

        return new PartialAlbumResponse(
            JellyfinAlbumId: jellyfinAlbumId,
            MusicBrainzReleaseGroupId: mbReleaseGroupId,
            MusicBrainzReleaseId: null,
            Title: albumTitle ?? ownedTracks[0].AlbumTitle,
            Artist: artist ?? ownedTracks[0].Artist,
            ReleaseYear: null,
            CoverUrl: null,
            TotalTrackCount: fallbackSlots.Count,
            OwnedTrackCount: fallbackSlots.Count,
            FromCache: false,
            Tracks: fallbackSlots
        );
    }

    public static PartialAlbumResponse MergeCanonicalWithOwned(
        string? jellyfinAlbumId,
        CachedAlbumRecord canonical,
        IReadOnlyList<JellyfinOwnedTrack> ownedTracks,
        IReadOnlyList<AcquisitionJobEntity> jobs,
        bool fromCache)
    {
        var ownedByMbRec = ownedTracks
            .Where(t => !string.IsNullOrWhiteSpace(t.MusicBrainzRecordingId))
            .GroupBy(t => t.MusicBrainzRecordingId!, StringComparer.OrdinalIgnoreCase)
            .ToDictionary(g => g.Key, g => g.First(), StringComparer.OrdinalIgnoreCase);

        var ownedByTitle = ownedTracks
            .GroupBy(t => PanaDatabase.NormalizeKey(t.Title))
            .ToDictionary(g => g.Key, g => g.First());

        var ownedBySlot = ownedTracks
            .Where(t => t.TrackNumber.HasValue)
            .GroupBy(t => (t.DiscNumber ?? 1, t.TrackNumber!.Value))
            .ToDictionary(g => g.Key, g => g.First());

        var activeAlbumJob = jobs.FirstOrDefault(j =>
            j.Kind is AcquisitionKind.FullAlbum or AcquisitionKind.MissingAlbumTracks
            && j.State is not AcquisitionState.Failed and not AcquisitionState.Completed
            && PanaDatabase.NormalizeKey(j.DisplayTitle) == PanaDatabase.NormalizeKey(canonical.Title));

        var slots = new List<AlbumTrackSlotDto>(canonical.Tracks.Count);
        var usedOwnedIds = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        int ownedCount = 0;

        foreach (var track in canonical.Tracks.OrderBy(t => t.DiscNumber).ThenBy(t => t.TrackNumber))
        {
            JellyfinOwnedTrack? match = null;
            if (!string.IsNullOrWhiteSpace(track.MusicBrainzRecordingId))
                ownedByMbRec.TryGetValue(track.MusicBrainzRecordingId, out match);

            match ??= ownedByTitle.GetValueOrDefault(PanaDatabase.NormalizeKey(track.Title));
            match ??= ownedBySlot.GetValueOrDefault((track.DiscNumber, track.TrackNumber));

            if (match is not null && !usedOwnedIds.Add(match.ItemId))
            {
                match = null;
            }

            if (match is not null)
            {
                ownedCount++;
                slots.Add(new AlbumTrackSlotDto(
                    DiscNumber: track.DiscNumber,
                    TrackNumber: track.TrackNumber,
                    Title: track.Title,
                    Artist: track.Artist,
                    DurationMs: track.DurationMs > 0 ? track.DurationMs : (int)(match.RunTimeTicks / 10_000),
                    MusicBrainzRecordingId: track.MusicBrainzRecordingId ?? match.MusicBrainzRecordingId,
                    Isrc: track.Isrc,
                    IsAvailableOnJellyfin: true,
                    JellyfinItemId: match.ItemId,
                    AcquisitionState: AcquisitionState.Completed,
                    ActiveJobId: null
                ));
            }
            else
            {
                var trackJob = jobs.FirstOrDefault(j =>
                    j.State is not AcquisitionState.Failed and not AcquisitionState.Completed
                    && PanaDatabase.NormalizeKey(j.DisplayTitle) == PanaDatabase.NormalizeKey(track.Title))
                    ?? activeAlbumJob;

                slots.Add(new AlbumTrackSlotDto(
                    DiscNumber: track.DiscNumber,
                    TrackNumber: track.TrackNumber,
                    Title: track.Title,
                    Artist: track.Artist,
                    DurationMs: track.DurationMs,
                    MusicBrainzRecordingId: track.MusicBrainzRecordingId,
                    Isrc: track.Isrc,
                    IsAvailableOnJellyfin: false,
                    JellyfinItemId: null,
                    AcquisitionState: trackJob?.State ?? AcquisitionState.NotRequested,
                    ActiveJobId: trackJob?.JobId
                ));
            }
        }

        return new PartialAlbumResponse(
            JellyfinAlbumId: jellyfinAlbumId,
            MusicBrainzReleaseGroupId: canonical.MusicBrainzReleaseGroupId,
            MusicBrainzReleaseId: canonical.MusicBrainzReleaseId,
            Title: canonical.Title,
            Artist: canonical.Artist,
            ReleaseYear: canonical.ReleaseYear,
            CoverUrl: canonical.CoverUrl,
            TotalTrackCount: slots.Count,
            OwnedTrackCount: ownedCount,
            FromCache: fromCache,
            Tracks: slots
        );
    }
}
