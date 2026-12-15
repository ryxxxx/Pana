using System.Text.Json;
using System.Text.RegularExpressions;
using Pana.Contracts;
using Pana.Server.Data;

namespace Pana.Server.Services;

public sealed record ParsedExternalTrack(string Title, string Artist, string? Album, int DurationMs, string? Isrc);

public sealed record ParsedExternalPlaylist(
    string Platform,
    string Name,
    string? CoverUrl,
    IReadOnlyList<ParsedExternalTrack> Tracks
);

/// <summary>
/// Level 1 Playlist Import service: parses public Spotify and Apple Music playlist URLs
/// shared from Android's OS Share Sheet or pasted into "+ New Playlist", matches tracks
/// against Jellyfin, and optionally queues missing tracks via Soulseek.
/// </summary>
public sealed partial class PlaylistImportService
{
    private readonly HttpClient _http;
    private readonly IJellyfinClient _jellyfin;
    private readonly AcquisitionWorker _acquirer;
    private readonly ILogger<PlaylistImportService> _logger;

    public PlaylistImportService(
        HttpClient http,
        IJellyfinClient jellyfin,
        AcquisitionWorker acquirer,
        ILogger<PlaylistImportService> logger)
    {
        _http = http;
        _jellyfin = jellyfin;
        _acquirer = acquirer;
        _logger = logger;
    }

    public static string DetectPlatform(string url)
    {
        if (url.Contains("spotify.com/", StringComparison.OrdinalIgnoreCase)) return "spotify";
        if (url.Contains("music.apple.com/", StringComparison.OrdinalIgnoreCase)) return "apple_music";
        return "unknown";
    }

    public async Task<PlaylistImportResponse> ImportAsync(
        PlaylistImportRequest request,
        string? userId,
        CancellationToken ct = default)
    {
        var platform = DetectPlatform(request.Url);
        if (platform == "unknown")
        {
            throw new ArgumentException("Only Spotify and Apple Music playlist URLs are currently supported.");
        }

        var parsed = platform == "spotify"
            ? await ParseSpotifyPublicPlaylistAsync(request.Url, ct)
            : await ParseAppleMusicPublicPlaylistAsync(request.Url, ct);

        var playlistName = !string.IsNullOrWhiteSpace(request.CustomName) ? request.CustomName.Trim() : parsed.Name;

        var tracksOut = new List<ImportedPlaylistTrackDto>(parsed.Tracks.Count);
        int matched = 0;

        for (int i = 0; i < parsed.Tracks.Count; i++)
        {
            var t = parsed.Tracks[i];
            var ownedMatches = await _jellyfin.SearchOwnedTracksAsync(t.Title, ct);
            var hit = ownedMatches.FirstOrDefault(o =>
                PanaDatabase.NormalizeKey(o.Title) == PanaDatabase.NormalizeKey(t.Title)
                && (string.IsNullOrWhiteSpace(t.Artist)
                    || PanaDatabase.NormalizeKey(o.Artist).Contains(PanaDatabase.NormalizeKey(t.Artist))));

            if (hit is not null)
            {
                matched++;
                tracksOut.Add(new ImportedPlaylistTrackDto(
                    i + 1, t.Title, t.Artist, t.Album ?? hit.AlbumTitle, t.DurationMs, t.Isrc,
                    IsAvailableOnJellyfin: true, JellyfinItemId: hit.ItemId,
                    AcquisitionState: AcquisitionState.Completed, QueuedJobId: null));
            }
            else
            {
                string? jobId = null;
                var state = AcquisitionState.NotRequested;
                if (request.QueueMissingViaSoulseek)
                {
                    var job = await _acquirer.EnqueueTrackAsync(new AcquireTrackRequest(
                        t.Title, t.Artist, t.Album, t.DurationMs, null, null, t.Isrc, userId), ct);
                    jobId = job.JobId;
                    state = job.State;
                }

                tracksOut.Add(new ImportedPlaylistTrackDto(
                    i + 1, t.Title, t.Artist, t.Album, t.DurationMs, t.Isrc,
                    IsAvailableOnJellyfin: false, JellyfinItemId: null,
                    AcquisitionState: state, QueuedJobId: jobId));
            }
        }

        return new PlaylistImportResponse(
            SourcePlatform: platform,
            SourceUrl: request.Url,
            PlaylistName: playlistName,
            CoverUrl: parsed.CoverUrl,
            TotalTracks: tracksOut.Count,
            MatchedOnJellyfinCount: matched,
            MissingCount: tracksOut.Count - matched,
            Tracks: tracksOut
        );
    }

    private async Task<ParsedExternalPlaylist> ParseSpotifyPublicPlaylistAsync(string url, CancellationToken ct)
    {
        var match = SpotifyPlaylistIdRegex().Match(url);
        if (!match.Success) throw new ArgumentException("Could not extract Spotify playlist ID from URL.");

        var playlistId = match.Groups[1].Value;
        var embedUrl = $"https://open.spotify.com/embed/playlist/{playlistId}";
        using var req = new HttpRequestMessage(HttpMethod.Get, embedUrl);
        req.Headers.TryAddWithoutValidation("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36");
        using var resp = await _http.SendAsync(req, ct);
        resp.EnsureSuccessStatusCode();
        var html = await resp.Content.ReadAsStringAsync(ct);

        return ParseSpotifyEmbedHtml(html);
    }

    public static ParsedExternalPlaylist ParseSpotifyEmbedHtml(string html)
    {
        var nextDataMatch = NextDataScriptRegex().Match(html);
        if (!nextDataMatch.Success)
        {
            throw new InvalidOperationException("Spotify embed payload did not contain __NEXT_DATA__.");
        }

        using var doc = JsonDocument.Parse(nextDataMatch.Groups[1].Value);
        var entity = doc.RootElement
            .GetProperty("props")
            .GetProperty("pageProps")
            .GetProperty("state")
            .GetProperty("data")
            .GetProperty("entity");

        var name = entity.TryGetProperty("name", out var nEl) ? nEl.GetString() ?? "Imported Spotify Playlist" : "Imported Spotify Playlist";
        string? cover = null;
        if (entity.TryGetProperty("visualIdentity", out var vi) && vi.TryGetProperty("image", out var imgs) && imgs.GetArrayLength() > 0)
        {
            cover = imgs[0].TryGetProperty("url", out var u) ? u.GetString() : null;
        }

        var tracks = new List<ParsedExternalTrack>();
        if (entity.TryGetProperty("trackList", out var tl) && tl.ValueKind == JsonValueKind.Array)
        {
            foreach (var t in tl.EnumerateArray())
            {
                var title = t.TryGetProperty("title", out var tt) ? tt.GetString() ?? "" : "";
                var subtitle = t.TryGetProperty("subtitle", out var st) ? st.GetString() ?? "" : "";
                var dur = t.TryGetProperty("duration", out var du) && du.ValueKind == JsonValueKind.Number ? du.GetInt32() : 0;
                if (!string.IsNullOrWhiteSpace(title))
                {
                    tracks.Add(new ParsedExternalTrack(title, subtitle, null, dur, null));
                }
            }
        }

        return new ParsedExternalPlaylist("spotify", name, cover, tracks);
    }

    private async Task<ParsedExternalPlaylist> ParseAppleMusicPublicPlaylistAsync(string url, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, url);
        req.Headers.TryAddWithoutValidation("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36");
        using var resp = await _http.SendAsync(req, ct);
        resp.EnsureSuccessStatusCode();
        var html = await resp.Content.ReadAsStringAsync(ct);

        return ParseAppleMusicHtml(html);
    }

    public static ParsedExternalPlaylist ParseAppleMusicHtml(string html)
    {
        var tracks = new List<ParsedExternalTrack>();
        var titleMatch = OgTitleRegex().Match(html);
        var name = titleMatch.Success ? System.Net.WebUtility.HtmlDecode(titleMatch.Groups[1].Value).Replace(" on Apple Music", "") : "Imported Apple Music Playlist";

        foreach (Match m in AppleMusicLdJsonRegex().Matches(html))
        {
            try
            {
                using var doc = JsonDocument.Parse(m.Groups[1].Value);
                var root = doc.RootElement;
                if (root.TryGetProperty("name", out var nEl) && !string.IsNullOrWhiteSpace(nEl.GetString()))
                    name = nEl.GetString()!;

                if (root.TryGetProperty("track", out var tArr) && tArr.ValueKind == JsonValueKind.Array)
                {
                    foreach (var item in tArr.EnumerateArray())
                    {
                        var tTitle = item.TryGetProperty("name", out var tn) ? tn.GetString() ?? "" : "";
                        var tArtist = "";
                        if (item.TryGetProperty("byArtist", out var ba))
                        {
                            tArtist = ba.ValueKind == JsonValueKind.Array && ba.GetArrayLength() > 0
                                ? (ba[0].TryGetProperty("name", out var an) ? an.GetString() ?? "" : "")
                                : (ba.TryGetProperty("name", out var an2) ? an2.GetString() ?? "" : "");
                        }
                        if (!string.IsNullOrWhiteSpace(tTitle))
                        {
                            tracks.Add(new ParsedExternalTrack(tTitle, tArtist, null, 0, null));
                        }
                    }
                }
            }
            catch { /* skip non-playlist json-ld blocks */ }
        }

        return new ParsedExternalPlaylist("apple_music", name, null, tracks);
    }

    [GeneratedRegex(@"open\.spotify\.com/(?:intl-[a-z]+/)?playlist/([A-Za-z0-9]+)", RegexOptions.IgnoreCase)]
    private static partial Regex SpotifyPlaylistIdRegex();

    [GeneratedRegex(@"<script id=""__NEXT_DATA__""[^>]*>(.*?)</script>", RegexOptions.Singleline)]
    private static partial Regex NextDataScriptRegex();

    [GeneratedRegex(@"<meta[^>]+property=""og:title""[^>]+content=""([^""]+)""", RegexOptions.IgnoreCase)]
    private static partial Regex OgTitleRegex();

    [GeneratedRegex(@"<script[^>]+type=""application/ld\+json""[^>]*>(.*?)</script>", RegexOptions.Singleline | RegexOptions.IgnoreCase)]
    private static partial Regex AppleMusicLdJsonRegex();
}
