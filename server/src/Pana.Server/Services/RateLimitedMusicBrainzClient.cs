using System.Collections.Concurrent;
using System.Text.Json;
using Microsoft.Extensions.Options;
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

    public async Task<CachedAlbumRecord?> FetchCanonicalAlbumAsync(
        string? mbReleaseGroupId,
        string? artist,
        string? albumTitle,
        MusicBrainzPriority priority = MusicBrainzPriority.Interactive,
        CancellationToken ct = default)
    {
        try
        {
            var rgId = mbReleaseGroupId;
            if (string.IsNullOrWhiteSpace(rgId))
            {
                if (string.IsNullOrWhiteSpace(artist) || string.IsNullOrWhiteSpace(albumTitle))
                    return null;

                rgId = await SearchReleaseGroupIdAsync(artist, albumTitle, priority, ct);
                if (string.IsNullOrWhiteSpace(rgId)) return null;
            }

            // Pick the primary official release in the Release Group with full tracklist
            var url = $"https://musicbrainz.org/ws/2/release?release-group={Uri.EscapeDataString(rgId)}&inc=recordings+artist-credits+isrcs&fmt=json&limit=5";
            using var doc = await ScheduleAsync(priority, token => GetJsonAsync(url, token), ct);
            if (doc is null || !doc.RootElement.TryGetProperty("releases", out var releases) || releases.GetArrayLength() == 0)
            {
                return null;
            }

            // Prefer official release with the highest track count (standard edition)
            JsonElement bestRelease = releases[0];
            int bestScore = -1;
            foreach (var rel in releases.EnumerateArray())
            {
                var status = rel.TryGetProperty("status", out var st) ? st.GetString() : null;
                var trackCount = CountMediaTracks(rel);
                var score = (status == "Official" ? 1000 : 0) + trackCount;
                if (score > bestScore)
                {
                    bestScore = score;
                    bestRelease = rel;
                }
            }

            var releaseId = bestRelease.TryGetProperty("id", out var ridEl) ? ridEl.GetString() : null;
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

            return new CachedAlbumRecord(
                CacheKey: PanaDatabase.BuildAlbumCacheKey(resolvedArtist, resolvedTitle),
                MusicBrainzReleaseGroupId: rgId,
                MusicBrainzReleaseId: releaseId,
                Title: resolvedTitle,
                Artist: resolvedArtist,
                ReleaseYear: year,
                CoverUrl: $"https://coverartarchive.org/release-group/{rgId}/front-500",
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
