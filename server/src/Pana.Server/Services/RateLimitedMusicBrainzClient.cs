using System.Collections.Concurrent;
using System.Text.Json;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;
using Pana.Server.Data;

namespace Pana.Server.Services;

public enum MusicBrainzPriority
{
    Interactive = 0,
    Background = 1
}

/// <summary>
/// Strict 2-lane priority rate-limited MusicBrainz client (1 req / 1.1s).
/// Interactive user taps always preempt background library backfill.
/// </summary>
public sealed class RateLimitedMusicBrainzClient
{
    private readonly HttpClient _http;
    private readonly MusicBrainzOptions _options;
    private readonly ILogger<RateLimitedMusicBrainzClient> _logger;

    private readonly SemaphoreSlim _gate = new(1, 1);
    private readonly ConcurrentQueue<TaskCompletionSource<bool>> _interactiveQueue = new();
    private readonly ConcurrentQueue<TaskCompletionSource<bool>> _backgroundQueue = new();
    private DateTimeOffset _lastCallUtc = DateTimeOffset.MinValue;
    private int _draining;

    public RateLimitedMusicBrainzClient(
        HttpClient http,
        IOptions<PanaOptions> options,
        ILogger<RateLimitedMusicBrainzClient> logger)
    {
        _http = http;
        _options = options.Value.MusicBrainz;
        _logger = logger;
    }

    public async Task<T> ScheduleAsync<T>(
        MusicBrainzPriority priority,
        Func<CancellationToken, Task<T>> action,
        CancellationToken ct)
    {
        var tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        using var reg = ct.Register(() => tcs.TrySetCanceled(ct));

        if (priority == MusicBrainzPriority.Interactive)
            _interactiveQueue.Enqueue(tcs);
        else
            _backgroundQueue.Enqueue(tcs);

        EnsureDrainRunning();
        await tcs.Task.ConfigureAwait(false);
        return await action(ct).ConfigureAwait(false);
    }

    private void EnsureDrainRunning()
    {
        if (Interlocked.CompareExchange(ref _draining, 1, 0) != 0) return;

        _ = Task.Run(async () =>
        {
            try
            {
                while (true)
                {
                    if (!_interactiveQueue.TryDequeue(out var next) && !_backgroundQueue.TryDequeue(out next))
                    {
                        break;
                    }

                    if (next.Task.IsCanceled) continue;

                    await _gate.WaitAsync().ConfigureAwait(false);
                    try
                    {
                        var minGap = TimeSpan.FromMilliseconds(Math.Max(100, _options.MinIntervalMs));
                        var elapsed = DateTimeOffset.UtcNow - _lastCallUtc;
                        if (elapsed < minGap)
                        {
                            await Task.Delay(minGap - elapsed).ConfigureAwait(false);
                        }
                        _lastCallUtc = DateTimeOffset.UtcNow;
                    }
                    finally
                    {
                        _gate.Release();
                    }

                    next.TrySetResult(true);
                }
            }
            finally
            {
                Interlocked.Exchange(ref _draining, 0);
                if (!_interactiveQueue.IsEmpty || !_backgroundQueue.IsEmpty)
                {
                    EnsureDrainRunning();
                }
            }
        });
    }

    public async Task<IReadOnlyList<MusicBrainzEditionDto>> ListAlbumEditionsAsync(
        string? mbReleaseGroupId,
        string? artist,
        string? albumTitle,
        CancellationToken ct = default)
    {
        try
        {
            var rgId = mbReleaseGroupId;
            if (string.IsNullOrWhiteSpace(rgId))
            {
                if (string.IsNullOrWhiteSpace(artist) || string.IsNullOrWhiteSpace(albumTitle))
                    return [];
                rgId = await SearchReleaseGroupIdAsync(artist, albumTitle, MusicBrainzPriority.Interactive, ct);
                if (string.IsNullOrWhiteSpace(rgId)) return [];
            }

            var url = $"https://musicbrainz.org/ws/2/release?release-group={Uri.EscapeDataString(rgId)}&inc=media&fmt=json&limit=25";
            using var doc = await ScheduleAsync(MusicBrainzPriority.Interactive, token => GetJsonAsync(url, token), ct);
            if (doc is null || !doc.RootElement.TryGetProperty("releases", out var releases) || releases.ValueKind != JsonValueKind.Array)
                return [];

            var editions = new List<MusicBrainzEditionDto>();
            foreach (var rel in releases.EnumerateArray())
            {
                var relId = rel.TryGetProperty("id", out var idEl) ? idEl.GetString() : null;
                if (string.IsNullOrWhiteSpace(relId)) continue;

                var title = rel.TryGetProperty("title", out var tEl) ? tEl.GetString() ?? albumTitle ?? "" : albumTitle ?? "";
                var disambig = rel.TryGetProperty("disambiguation", out var disEl) ? disEl.GetString() : null;
                var country = rel.TryGetProperty("country", out var cEl) ? cEl.GetString() : null;
                var status = rel.TryGetProperty("status", out var stEl) ? stEl.GetString() : null;
                int? year = null;
                if (rel.TryGetProperty("date", out var dEl) && dEl.GetString() is { Length: >= 4 } ds && int.TryParse(ds[..4], out var y))
                {
                    year = y;
                }

                var trackCount = CountMediaTracks(rel);
                if (trackCount == 0) continue;

                var format = SummarizeMediaFormats(rel);
                editions.Add(new MusicBrainzEditionDto(
                    ReleaseId: relId,
                    ReleaseGroupId: rgId,
                    Title: title,
                    Disambiguation: string.IsNullOrWhiteSpace(disambig) ? null : disambig,
                    Country: string.IsNullOrWhiteSpace(country) ? null : country,
                    ReleaseYear: year,
                    FormatSummary: format,
                    TrackCount: trackCount,
                    IsOfficial: string.Equals(status, "Official", StringComparison.OrdinalIgnoreCase)
                ));
            }

            return editions
                .OrderByDescending(e => e.IsOfficial)
                .ThenByDescending(e => e.FormatSummary.Contains("Digital", StringComparison.OrdinalIgnoreCase) || e.FormatSummary.Contains("CD", StringComparison.OrdinalIgnoreCase))
                .ThenBy(e => e.ReleaseYear ?? 9999)
                .ToList();
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "MusicBrainz edition listing failed for {Artist} - {Album}", artist, albumTitle);
            return [];
        }
    }

    public async Task<CachedAlbumRecord?> FetchCanonicalAlbumAsync(
        string? mbReleaseGroupId,
        string? artist,
        string? albumTitle,
        MusicBrainzPriority priority = MusicBrainzPriority.Interactive,
        CancellationToken ct = default,
        string? preferredReleaseId = null)
    {
        try
        {
            var rgId = mbReleaseGroupId;
            if (string.IsNullOrWhiteSpace(rgId) && string.IsNullOrWhiteSpace(preferredReleaseId))
            {
                if (string.IsNullOrWhiteSpace(artist) || string.IsNullOrWhiteSpace(albumTitle))
                    return null;

                rgId = await SearchReleaseGroupIdAsync(artist, albumTitle, priority, ct);
                if (string.IsNullOrWhiteSpace(rgId)) return null;
            }

            JsonElement bestRelease;
            if (!string.IsNullOrWhiteSpace(preferredReleaseId))
            {
                var directUrl = $"https://musicbrainz.org/ws/2/release/{Uri.EscapeDataString(preferredReleaseId.Trim())}?inc=recordings+artist-credits+isrcs+release-groups&fmt=json";
                using var directDoc = await ScheduleAsync(priority, token => GetJsonAsync(directUrl, token), ct);
                if (directDoc is null) return null;
                bestRelease = directDoc.RootElement.Clone();
                if (string.IsNullOrWhiteSpace(rgId)
                    && bestRelease.TryGetProperty("release-group", out var rgObj)
                    && rgObj.TryGetProperty("id", out var rgObjId))
                {
                    rgId = rgObjId.GetString();
                }
            }
            else
            {
                // Pick the primary official Digital/CD release in the Release Group with full tracklist
                var url = $"https://musicbrainz.org/ws/2/release?release-group={Uri.EscapeDataString(rgId!)}&inc=recordings+artist-credits+isrcs&fmt=json&limit=20";
                using var doc = await ScheduleAsync(priority, token => GetJsonAsync(url, token), ct);
                if (doc is null || !doc.RootElement.TryGetProperty("releases", out var releases) || releases.GetArrayLength() == 0)
                {
                    return null;
                }

                // Prefer official Digital Media > CD > Vinyl/Cassette, avoiding duplicate-disc combo packs
                JsonElement candidate = releases[0];
                int bestScore = int.MinValue;
                foreach (var rel in releases.EnumerateArray())
                {
                    var status = rel.TryGetProperty("status", out var st) ? st.GetString() : null;
                    var trackCount = CountMediaTracks(rel);
                    if (trackCount == 0) continue;

                    var hasDuplicateDisc = HasDuplicateDisc(rel);
                    var formatScore = ScoreMediaFormat(rel);
                    var score = (status == "Official" ? 1000 : 0)
                        + formatScore
                        + (hasDuplicateDisc ? -800 : 200)
                        + Math.Min(trackCount, 60);
                    if (score > bestScore)
                    {
                        bestScore = score;
                        candidate = rel;
                    }
                }
                bestRelease = candidate.Clone();
            }

            var releaseId = bestRelease.TryGetProperty("id", out var ridEl) ? ridEl.GetString() : preferredReleaseId;
            var resolvedTitle = bestRelease.TryGetProperty("title", out var tEl) ? tEl.GetString() ?? albumTitle ?? "" : albumTitle ?? "";
            var resolvedArtist = ExtractArtistCredit(bestRelease) ?? artist ?? "";
            int? year = null;
            if (bestRelease.TryGetProperty("date", out var dEl) && dEl.GetString() is { Length: >= 4 } ds && int.TryParse(ds[..4], out var parsedYear))
            {
                year = parsedYear;
            }

            var tracks = new List<CachedAlbumTrack>();
            if (bestRelease.TryGetProperty("media", out var mediaEl) && mediaEl.ValueKind == JsonValueKind.Array)
            {
                int discIdx = 0;
                foreach (var disc in mediaEl.EnumerateArray())
                {
                    discIdx++;
                    var discNum = disc.TryGetProperty("position", out var pEl) && pEl.ValueKind == JsonValueKind.Number
                        ? pEl.GetInt32()
                        : discIdx;

                    if (!disc.TryGetProperty("tracks", out var tArr) || tArr.ValueKind != JsonValueKind.Array) continue;
                    int pos = 0;
                    foreach (var trk in tArr.EnumerateArray())
                    {
                        pos++;
                        var trkNum = trk.TryGetProperty("position", out var tp) && tp.ValueKind == JsonValueKind.Number ? tp.GetInt32() : pos;
                        var trkTitle = trk.TryGetProperty("title", out var tt) ? tt.GetString() ?? "" : "";
                        var durMs = trk.TryGetProperty("length", out var len) && len.ValueKind == JsonValueKind.Number ? len.GetInt32() : 0;

                        string? recId = null;
                        string? isrc = null;
                        string trkArtist = resolvedArtist;
                        if (trk.TryGetProperty("recording", out var rec) && rec.ValueKind == JsonValueKind.Object)
                        {
                            if (rec.TryGetProperty("id", out var recIdEl)) recId = recIdEl.GetString();
                            if (durMs == 0 && rec.TryGetProperty("length", out var rlen) && rlen.ValueKind == JsonValueKind.Number)
                                durMs = rlen.GetInt32();
                            if (rec.TryGetProperty("isrcs", out var isrcs) && isrcs.ValueKind == JsonValueKind.Array && isrcs.GetArrayLength() > 0)
                                isrc = isrcs[0].GetString();
                            trkArtist = ExtractArtistCredit(rec) ?? resolvedArtist;
                        }

                        tracks.Add(new CachedAlbumTrack(discNum, trkNum, trkTitle, trkArtist, durMs, recId, isrc));
                    }
                }
            }

            if (tracks.Count == 0) return null;

            // Collapse duplicate combo discs only during automatic edition selection
            if (string.IsNullOrWhiteSpace(preferredReleaseId))
            {
                var byDisc = tracks.GroupBy(t => t.DiscNumber).OrderBy(g => g.Key).ToList();
                if (byDisc.Count > 1)
                {
                    var disc1Keys = byDisc[0].Select(t => PanaDatabase.NormalizeKey(t.Title)).Where(k => k.Length > 0).ToHashSet();
                    tracks = byDisc
                        .Where((g, idx) =>
                        {
                            if (idx == 0) return true;
                            var list = g.ToList();
                            var overlap = list.Count(t => disc1Keys.Contains(PanaDatabase.NormalizeKey(t.Title)));
                            return list.Count == 0 || overlap * 2 < list.Count;
                        })
                        .SelectMany(g => g)
                        .ToList();
                }
            }

            return new CachedAlbumRecord(
                CacheKey: PanaDatabase.BuildAlbumCacheKey(artist ?? resolvedArtist, albumTitle ?? resolvedTitle),
                MusicBrainzReleaseGroupId: rgId,
                MusicBrainzReleaseId: releaseId,
                Title: resolvedTitle,
                Artist: resolvedArtist,
                ReleaseYear: year,
                CoverUrl: !string.IsNullOrWhiteSpace(rgId) ? $"https://coverartarchive.org/release-group/{rgId}/front-500" : null,
                Tracks: tracks,
                UpdatedAtUtc: DateTimeOffset.UtcNow
            );
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "MusicBrainz lookup failed for {Artist} - {Album} ({MbId})", artist, albumTitle, mbReleaseGroupId);
            return null;
        }
    }

    private async Task<string?> SearchReleaseGroupIdAsync(string artist, string album, MusicBrainzPriority priority, CancellationToken ct)
    {
        var query = $"artist:\"{artist}\" AND releasegroup:\"{album}\"";
        var url = $"https://musicbrainz.org/ws/2/release-group?query={Uri.EscapeDataString(query)}&fmt=json&limit=3";
        using var doc = await ScheduleAsync(priority, token => GetJsonAsync(url, token), ct);
        if (doc is null || !doc.RootElement.TryGetProperty("release-groups", out var rgs) || rgs.GetArrayLength() == 0)
            return null;
        return rgs[0].TryGetProperty("id", out var idEl) ? idEl.GetString() : null;
    }

    private async Task<JsonDocument?> GetJsonAsync(string url, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.TryAddWithoutValidation("User-Agent", _options.UserAgent);
        req.Headers.TryAddWithoutValidation("Accept", "application/json");
        using var resp = await _http.SendAsync(req, ct);
        if (!resp.IsSuccessStatusCode)
        {
            _logger.LogWarning("MusicBrainz returned {Status} for {Url}", resp.StatusCode, url);
            return null;
        }
        return await JsonDocument.ParseAsync(await resp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
    }

    private static string SummarizeMediaFormats(JsonElement release)
    {
        if (!release.TryGetProperty("media", out var media) || media.ValueKind != JsonValueKind.Array)
            return "Release";

        var formats = new List<string>();
        foreach (var m in media.EnumerateArray())
        {
            var fmt = m.TryGetProperty("format", out var fEl) ? fEl.GetString() : null;
            if (!string.IsNullOrWhiteSpace(fmt)) formats.Add(fmt);
        }

        if (formats.Count == 0) return "Digital / CD";
        return string.Join(" + ", formats.Distinct(StringComparer.OrdinalIgnoreCase).Take(2));
    }

    private static int ScoreMediaFormat(JsonElement release)
    {
        if (!release.TryGetProperty("media", out var media) || media.ValueKind != JsonValueKind.Array)
            return 0;

        bool hasDigital = false;
        bool hasCd = false;
        bool hasVinylOrTape = false;
        bool hasVideoDisc = false;

        foreach (var m in media.EnumerateArray())
        {
            var fmt = m.TryGetProperty("format", out var fEl) ? fEl.GetString() : null;
            if (string.IsNullOrWhiteSpace(fmt)) continue;

            if (fmt.Contains("Digital", StringComparison.OrdinalIgnoreCase))
                hasDigital = true;
            else if (fmt.Contains("CD", StringComparison.OrdinalIgnoreCase))
                hasCd = true;
            else if (fmt.Contains("DVD", StringComparison.OrdinalIgnoreCase) || fmt.Contains("Blu-ray", StringComparison.OrdinalIgnoreCase))
                hasVideoDisc = true;
            else if (fmt.Contains("Vinyl", StringComparison.OrdinalIgnoreCase) || fmt.Contains("Cassette", StringComparison.OrdinalIgnoreCase))
                hasVinylOrTape = true;
        }

        if (hasVideoDisc) return -150;
        if (hasDigital && !hasVinylOrTape) return 400;
        if (hasCd && !hasVinylOrTape) return 300;
        if (hasDigital || hasCd) return 150;
        return 0;
    }

    private static bool HasDuplicateDisc(JsonElement release)
    {
        if (!release.TryGetProperty("media", out var media) || media.ValueKind != JsonValueKind.Array || media.GetArrayLength() <= 1)
            return false;

        HashSet<string>? disc1Titles = null;
        int discIndex = 0;
        foreach (var m in media.EnumerateArray())
        {
            if (!m.TryGetProperty("tracks", out var tArr) || tArr.ValueKind != JsonValueKind.Array)
            {
                discIndex++;
                continue;
            }
            var titles = new List<string>();
            foreach (var tr in tArr.EnumerateArray())
            {
                var title = tr.TryGetProperty("title", out var tEl) ? tEl.GetString() : null;
                if (!string.IsNullOrWhiteSpace(title))
                    titles.Add(PanaDatabase.NormalizeKey(title));
            }
            if (discIndex == 0)
            {
                disc1Titles = titles.ToHashSet();
            }
            else if (disc1Titles is { Count: > 0 } && titles.Count > 0)
            {
                var overlap = titles.Count(t => disc1Titles.Contains(t));
                if (overlap * 2 >= titles.Count) return true;
            }
            discIndex++;
        }
        return false;
    }

    private static int CountMediaTracks(JsonElement release)
    {
        if (!release.TryGetProperty("media", out var media) || media.ValueKind != JsonValueKind.Array) return 0;
        int sum = 0;
        foreach (var m in media.EnumerateArray())
        {
            if (m.TryGetProperty("track-count", out var tc) && tc.ValueKind == JsonValueKind.Number)
                sum += tc.GetInt32();
        }
        return sum;
    }

    private static string? ExtractArtistCredit(JsonElement obj)
    {
        if (!obj.TryGetProperty("artist-credit", out var ac) || ac.ValueKind != JsonValueKind.Array || ac.GetArrayLength() == 0)
            return null;
        return string.Concat(ac.EnumerateArray().Select(c =>
            (c.TryGetProperty("name", out var n) ? n.GetString() : "") +
            (c.TryGetProperty("joinphrase", out var j) ? j.GetString() : "")));
    }
}
