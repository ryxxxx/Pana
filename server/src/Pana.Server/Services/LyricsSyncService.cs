using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;

namespace Pana.Server.Services;

public sealed record RawFetchedLyrics(
    string? SyncedLrc,
    string? PlainText
);

/// <summary>
/// Fetches time-synced LRC lyrics from LRCLIB and Cover Art Archive front-500 artwork
/// for track ingestion and live fallback display.
/// </summary>
public sealed partial class LyricsSyncService
{
    private readonly HttpClient _http;
    private readonly PanaOptions _options;
    private readonly ILogger<LyricsSyncService> _logger;
    private readonly ConcurrentDictionary<string, byte[]> _coverCache = new(StringComparer.OrdinalIgnoreCase);

    public LyricsSyncService(
        HttpClient http,
        IOptions<PanaOptions> options,
        ILogger<LyricsSyncService> logger)
    {
        _http = http;
        _options = options.Value;
        _logger = logger;
    }

    public async Task<RawFetchedLyrics?> TryFetchRawLyricsAsync(
        string title,
        string artist,
        string? album,
        int? durationMs,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(title) || string.IsNullOrWhiteSpace(artist))
            return null;

        try
        {
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(TimeSpan.FromSeconds(5));

            var primaryArtist = artist.Split([", ", " & ", " feat. "], StringSplitOptions.RemoveEmptyEntries)[0].Trim();
            var query = new List<string>
            {
                $"track_name={Uri.EscapeDataString(title.Trim())}",
                $"artist_name={Uri.EscapeDataString(primaryArtist)}"
            };
            if (!string.IsNullOrWhiteSpace(album))
            {
                query.Add($"album_name={Uri.EscapeDataString(album.Trim())}");
            }
            if (durationMs is > 0)
            {
                query.Add($"duration={Math.Max(1, durationMs.Value / 1000)}");
            }

            var getUrl = $"https://lrclib.net/api/get?{string.Join('&', query)}";
            var hit = await FetchSingleLrcLibObjectAsync(getUrl, timeoutCts.Token);
            if (hit is not null) return hit;

            var searchUrl = $"https://lrclib.net/api/search?track_name={Uri.EscapeDataString(title.Trim())}&artist_name={Uri.EscapeDataString(primaryArtist)}";
            using var req = new HttpRequestMessage(HttpMethod.Get, searchUrl);
            req.Headers.TryAddWithoutValidation("User-Agent", _options.MusicBrainz.UserAgent);
            using var resp = await _http.SendAsync(req, timeoutCts.Token);
            if (!resp.IsSuccessStatusCode) return null;

            using var doc = await JsonDocument.ParseAsync(await resp.Content.ReadAsStreamAsync(timeoutCts.Token), cancellationToken: timeoutCts.Token);
            if (doc.RootElement.ValueKind != JsonValueKind.Array || doc.RootElement.GetArrayLength() == 0)
                return null;

            foreach (var item in doc.RootElement.EnumerateArray())
            {
                var synced = item.TryGetProperty("syncedLyrics", out var sEl) ? sEl.GetString() : null;
                var plain = item.TryGetProperty("plainLyrics", out var pEl) ? pEl.GetString() : null;
                if (!string.IsNullOrWhiteSpace(synced))
                    return new RawFetchedLyrics(synced, plain);
            }

            var first = doc.RootElement[0];
            var fallbackPlain = first.TryGetProperty("plainLyrics", out var fp) ? fp.GetString() : null;
            return !string.IsNullOrWhiteSpace(fallbackPlain) ? new RawFetchedLyrics(null, fallbackPlain) : null;
        }
        catch (Exception ex)
        {
            _logger.LogDebug(ex, "LRCLIB lookup skipped for {Artist} - {Title}", artist, title);
            return null;
        }
    }

    public async Task<LyricsResponseDto?> FetchStructuredLyricsAsync(
        string title,
        string artist,
        string? album,
        int? durationMs,
        CancellationToken ct = default)
    {
        var raw = await TryFetchRawLyricsAsync(title, artist, album, durationMs, ct);
        if (raw is null) return null;

        if (!string.IsNullOrWhiteSpace(raw.SyncedLrc))
        {
            var parsed = ParseLrcLines(raw.SyncedLrc);
            if (parsed.Count > 0)
            {
                return new LyricsResponseDto("lrclib", IsSynced: true, parsed);
            }
        }

        if (!string.IsNullOrWhiteSpace(raw.PlainText))
        {
            var lines = raw.PlainText
                .Split('\n')
                .Select(l => new LyricLineDto(null, l.TrimEnd('\r')))
                .ToList();
            return new LyricsResponseDto("lrclib", IsSynced: false, lines);
        }

        return null;
    }

    public static IReadOnlyList<LyricLineDto> ParseLrcLines(string lrcContent)
    {
        var lines = new List<LyricLineDto>();
        foreach (var rawLine in lrcContent.Split('\n'))
        {
            var line = rawLine.Trim('\r', ' ');
            if (string.IsNullOrEmpty(line)) continue;

            var matches = LrcTimestampRegex().Matches(line);
            if (matches.Count == 0) continue;

            var lastBracketEnd = matches[^1].Index + matches[^1].Length;
            var lyricText = line[lastBracketEnd..].Trim();

            foreach (Match m in matches)
            {
                var mins = int.Parse(m.Groups[1].Value);
                var secs = int.Parse(m.Groups[2].Value);
                var fracRaw = m.Groups[3].Value;
                var millis = fracRaw.Length switch
                {
                    1 => int.Parse(fracRaw) * 100,
                    2 => int.Parse(fracRaw) * 10,
                    3 => int.Parse(fracRaw),
                    _ => 0
                };
                var totalMs = (mins * 60_000L) + (secs * 1_000L) + millis;
                lines.Add(new LyricLineDto(totalMs, lyricText));
            }
        }

        return lines.OrderBy(l => l.StartMs ?? 0L).ToList();
    }

    public async Task<(byte[]? Bytes, string? MimeType)> TryFetchCoverArtBytesAsync(
        string? mbReleaseGroupId,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(mbReleaseGroupId)) return (null, null);
        var cleanId = mbReleaseGroupId.Trim();
        if (!Guid.TryParse(cleanId, out _)) return (null, null);

        if (_coverCache.TryGetValue(cleanId, out var cached))
        {
            return (cached, "image/jpeg");
        }

        try
        {
            using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            timeoutCts.CancelAfter(TimeSpan.FromSeconds(6));
            var url = $"https://coverartarchive.org/release-group/{cleanId}/front-500";
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            req.Headers.TryAddWithoutValidation("User-Agent", _options.MusicBrainz.UserAgent);
            using var resp = await _http.SendAsync(req, timeoutCts.Token);
            if (!resp.IsSuccessStatusCode) return (null, null);

            var bytes = await resp.Content.ReadAsByteArrayAsync(timeoutCts.Token);
            if (bytes.Length is > 256 and < 4_000_000)
            {
                if (_coverCache.Count > 64) _coverCache.Clear();
                _coverCache[cleanId] = bytes;
                var mime = resp.Content.Headers.ContentType?.MediaType ?? "image/jpeg";
                return (bytes, mime);
            }
        }
        catch
        {
            // Cover art enrichment is opportunistic
        }

        return (null, null);
    }

    private async Task<RawFetchedLyrics?> FetchSingleLrcLibObjectAsync(string url, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.TryAddWithoutValidation("User-Agent", _options.MusicBrainz.UserAgent);
        using var resp = await _http.SendAsync(req, ct);
        if (!resp.IsSuccessStatusCode) return null;

        using var doc = await JsonDocument.ParseAsync(await resp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
        if (doc.RootElement.ValueKind != JsonValueKind.Object) return null;
        var synced = doc.RootElement.TryGetProperty("syncedLyrics", out var sEl) ? sEl.GetString() : null;
        var plain = doc.RootElement.TryGetProperty("plainLyrics", out var pEl) ? pEl.GetString() : null;
        if (string.IsNullOrWhiteSpace(synced) && string.IsNullOrWhiteSpace(plain)) return null;
        return new RawFetchedLyrics(synced, plain);
    }

    [GeneratedRegex(@"\[(\d{1,3}):(\d{2})(?:[\.:](\d{1,3}))?\]")]
    private static partial Regex LrcTimestampRegex();
}
