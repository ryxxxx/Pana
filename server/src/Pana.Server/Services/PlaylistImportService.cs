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
/// Level 2 Playlist Import service: strictly validates external HTTPS playlist URLs against an
/// explicit host allowlist (preventing SSRF into `media-net`), parses public Spotify, Apple Music,
/// Deezer, YouTube Music, Tidal, and M3U8 playlists, syncs native Jellyfin playlists, and links
/// Soulseek acquisitions so newly downloaded songs automatically join the Jellyfin playlist.
/// </summary>
public sealed partial class PlaylistImportService
{
    public const int MaxTracksPerImport = 200;
    public const int MaxAutoQueuedAcquisitionsPerImport = 100;

    private static readonly Dictionary<string, string> AllowedHosts = new(StringComparer.OrdinalIgnoreCase)
    {
        ["open.spotify.com"] = "spotify",
        ["music.apple.com"] = "apple_music",
        ["embed.music.apple.com"] = "apple_music",
        ["deezer.com"] = "deezer",
        ["www.deezer.com"] = "deezer",
        ["music.youtube.com"] = "youtube_music",
        ["www.youtube.com"] = "youtube_music",
        ["youtube.com"] = "youtube_music",
        ["tidal.com"] = "tidal",
        ["listen.tidal.com"] = "tidal",
        ["embed.tidal.com"] = "tidal"
    };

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

    public static string DetectPlatform(string? url)
    {
        return TryValidatePlaylistUri(url, out _, out var platform) ? platform : "unknown";
    }

    public static bool TryValidatePlaylistUri(string? rawUrl, out Uri validUri, out string platform)
    {
        validUri = null!;
        platform = "unknown";

        if (string.IsNullOrWhiteSpace(rawUrl)) return false;
        if (!Uri.TryCreate(rawUrl.Trim(), UriKind.Absolute, out var uri)) return false;

        // Enforce strict HTTPS on default port 443 with no embedded credentials
        if (!string.Equals(uri.Scheme, Uri.UriSchemeHttps, StringComparison.OrdinalIgnoreCase)) return false;
        if (!uri.IsDefaultPort) return false;
        if (!string.IsNullOrEmpty(uri.UserInfo)) return false;

        if (!AllowedHosts.TryGetValue(uri.Host, out var resolvedPlatform)) return false;

        validUri = uri;
        platform = resolvedPlatform;
        return true;
    }

    public async Task<PlaylistImportResponse> ImportAsync(
        PlaylistImportRequest request,
        string? userId,
        CancellationToken ct = default,
        bool allowAcquisitions = true)
    {
        if (request.QueueMissingViaSoulseek && !request.PreviewOnly && !allowAcquisitions)
        {
            throw new UnauthorizedAccessException("Acquisitions are restricted to Jellyfin administrators.");
        }

        ParsedExternalPlaylist parsed;
        string sourceUrl;

        if (!string.IsNullOrWhiteSpace(request.RawM3uContent))
        {
            parsed = ParseM3uPlaylist(request.RawM3uContent, request.CustomName);
            sourceUrl = "m3u8://upload";
        }
        else
        {
            if (!TryValidatePlaylistUri(request.Url, out var validatedUri, out var platform))
            {
                throw new ArgumentException("Enter a valid HTTPS playlist URL from Spotify, Apple Music, Deezer, YouTube Music, or Tidal.");
            }

            sourceUrl = validatedUri.ToString();
            parsed = platform switch
            {
                "spotify" => await ParseSpotifyPublicPlaylistAsync(validatedUri, ct),
                "apple_music" => await ParseAppleMusicPublicPlaylistAsync(validatedUri, ct),
                "deezer" => await ParseDeezerPublicPlaylistAsync(validatedUri, ct),
                "youtube_music" => await ParseYouTubePlaylistAsync(validatedUri, ct),
                "tidal" => await ParseTidalPublicPlaylistAsync(validatedUri, ct),
                _ => throw new ArgumentException("Unsupported playlist platform.")
            };
        }

        var playlistName = !string.IsNullOrWhiteSpace(request.CustomName) ? request.CustomName.Trim() : parsed.Name;
        var boundedTracks = parsed.Tracks.Take(MaxTracksPerImport).ToList();

        // Bounded concurrent matching against Jellyfin
        var matchedHits = new JellyfinOwnedTrack?[boundedTracks.Count];
        using (var gate = new SemaphoreSlim(4, 4))
        {
            var tasks = boundedTracks.Select(async (t, idx) =>
            {
                await gate.WaitAsync(ct);
                try
                {
                    var ownedMatches = await _jellyfin.SearchOwnedTracksAsync(t.Title, ct);
                    matchedHits[idx] = ownedMatches.FirstOrDefault(o =>
                        PanaDatabase.NormalizeKey(o.Title) == PanaDatabase.NormalizeKey(t.Title)
                        && (string.IsNullOrWhiteSpace(t.Artist)
                            || PanaDatabase.NormalizeKey(o.Artist).Contains(PanaDatabase.NormalizeKey(t.Artist))
                            || PanaDatabase.NormalizeKey(t.Artist).Contains(PanaDatabase.NormalizeKey(o.Artist))));
                }
                finally
                {
                    gate.Release();
                }
            });
            await Task.WhenAll(tasks);
        }

        string? createdJellyfinPlaylistId = null;
        if (!request.PreviewOnly && request.SyncToJellyfin && !string.IsNullOrWhiteSpace(userId))
        {
            var initialIds = matchedHits
                .Where(h => h is not null)
                .Select(h => h!.ItemId)
                .Distinct(StringComparer.OrdinalIgnoreCase)
                .ToList();
            createdJellyfinPlaylistId = await _jellyfin.CreatePlaylistAsync(playlistName, userId, initialIds, ct);
        }

        var tracksOut = new List<ImportedPlaylistTrackDto>(boundedTracks.Count);
        int matched = 0;
        int queuedAcquisitions = 0;

        for (int i = 0; i < boundedTracks.Count; i++)
        {
            var t = boundedTracks[i];
            var hit = matchedHits[i];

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
                if (!request.PreviewOnly
                    && request.QueueMissingViaSoulseek
                    && queuedAcquisitions < MaxAutoQueuedAcquisitionsPerImport)
                {
                    var job = await _acquirer.EnqueueTrackAsync(new AcquireTrackRequest(
                        Title: t.Title,
                        Artist: t.Artist,
                        AlbumTitle: t.Album,
                        DurationMs: t.DurationMs > 0 ? t.DurationMs : null,
                        MusicBrainzRecordingId: null,
                        MusicBrainzReleaseGroupId: null,
                        Isrc: t.Isrc,
                        RequestedByUserId: userId,
                        TargetJellyfinPlaylistId: createdJellyfinPlaylistId), ct);
                    jobId = job.JobId;
                    state = job.State;
                    queuedAcquisitions++;
                }

                tracksOut.Add(new ImportedPlaylistTrackDto(
                    i + 1, t.Title, t.Artist, t.Album, t.DurationMs, t.Isrc,
                    IsAvailableOnJellyfin: false, JellyfinItemId: null,
                    AcquisitionState: state, QueuedJobId: jobId));
            }
        }

        return new PlaylistImportResponse(
            SourcePlatform: parsed.Platform,
            SourceUrl: sourceUrl,
            PlaylistName: playlistName,
            CoverUrl: parsed.CoverUrl,
            TotalTracks: tracksOut.Count,
            MatchedOnJellyfinCount: matched,
            MissingCount: tracksOut.Count - matched,
            Tracks: tracksOut,
            JellyfinPlaylistId: createdJellyfinPlaylistId
        );
    }

    private async Task<string> FetchValidatedTextAsync(Uri initialUri, string userAgent, CancellationToken ct)
    {
        var current = initialUri;
        for (int hop = 0; hop <= 2; hop++)
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, current);
            req.Headers.TryAddWithoutValidation("User-Agent", userAgent);
            using var resp = await _http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);

            if ((int)resp.StatusCode is >= 300 and < 400 && resp.Headers.Location is not null)
            {
                var nextUri = resp.Headers.Location.IsAbsoluteUri
                    ? resp.Headers.Location
                    : new Uri(current, resp.Headers.Location);
                if (!TryValidatePlaylistUri(nextUri.ToString(), out var safeNext, out _))
                {
                    throw new ArgumentException("Playlist redirect target is not an allowed HTTPS music platform.");
                }
                current = safeNext;
                continue;
            }

            resp.EnsureSuccessStatusCode();
            return await ReadBoundedStringAsync(resp.Content, 5 * 1024 * 1024, ct);
        }

        throw new InvalidOperationException("Too many playlist redirects.");
    }

    private static async Task<string> ReadBoundedStringAsync(HttpContent content, int maxBytes, CancellationToken ct)
    {
        await using var stream = await content.ReadAsStreamAsync(ct);
        using var ms = new MemoryStream();
        var buffer = new byte[16 * 1024];
        int total = 0;
        while (true)
        {
            var read = await stream.ReadAsync(buffer, ct);
            if (read <= 0) break;
            total += read;
            if (total > maxBytes)
            {
                throw new InvalidOperationException("External playlist payload exceeded maximum allowed size.");
            }
            ms.Write(buffer, 0, read);
        }
        return System.Text.Encoding.UTF8.GetString(ms.ToArray());
    }

    private async Task<ParsedExternalPlaylist> ParseSpotifyPublicPlaylistAsync(Uri uri, CancellationToken ct)
    {
        var match = SpotifyPlaylistIdRegex().Match(uri.ToString());
        if (!match.Success) throw new ArgumentException("Could not extract Spotify playlist ID from URL.");

        var playlistId = match.Groups[1].Value;
        var embedUri = new Uri($"https://open.spotify.com/embed/playlist/{playlistId}");
        var html = await FetchValidatedTextAsync(embedUri, "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36", ct);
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

    private async Task<ParsedExternalPlaylist> ParseAppleMusicPublicPlaylistAsync(Uri uri, CancellationToken ct)
    {
        if (!uri.AbsolutePath.Contains("/playlist/", StringComparison.OrdinalIgnoreCase))
        {
            throw new ArgumentException("Apple Music URL must point to a public /playlist/ path.");
        }
        var html = await FetchValidatedTextAsync(uri, "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36", ct);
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

    private async Task<ParsedExternalPlaylist> ParseDeezerPublicPlaylistAsync(Uri uri, CancellationToken ct)
    {
        var match = DeezerPlaylistIdRegex().Match(uri.AbsolutePath);
        if (!match.Success) throw new ArgumentException("Could not extract Deezer playlist ID from URL.");

        var playlistId = match.Groups[1].Value;
        using var req = new HttpRequestMessage(HttpMethod.Get, $"https://api.deezer.com/playlist/{playlistId}");
        using var resp = await _http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        resp.EnsureSuccessStatusCode();
        var payload = await ReadBoundedStringAsync(resp.Content, 3 * 1024 * 1024, ct);

        using var doc = JsonDocument.Parse(payload);
        var root = doc.RootElement;
        if (root.TryGetProperty("error", out _))
        {
            throw new ArgumentException("Deezer playlist is private or unavailable.");
        }

        var name = root.TryGetProperty("title", out var tEl) ? tEl.GetString() ?? "Imported Deezer Playlist" : "Imported Deezer Playlist";
        var cover = root.TryGetProperty("picture_medium", out var pEl) ? pEl.GetString() : null;
        var tracks = new List<ParsedExternalTrack>();

        if (root.TryGetProperty("tracks", out var trObj)
            && trObj.TryGetProperty("data", out var dataArr)
            && dataArr.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in dataArr.EnumerateArray())
            {
                var title = item.TryGetProperty("title", out var tt) ? tt.GetString() ?? "" : "";
                var artist = item.TryGetProperty("artist", out var aObj) && aObj.TryGetProperty("name", out var an) ? an.GetString() ?? "" : "";
                var album = item.TryGetProperty("album", out var alObj) && alObj.TryGetProperty("title", out var aln) ? aln.GetString() : null;
                var durSec = item.TryGetProperty("duration", out var dEl) && dEl.ValueKind == JsonValueKind.Number ? dEl.GetInt32() : 0;
                if (!string.IsNullOrWhiteSpace(title))
                {
                    tracks.Add(new ParsedExternalTrack(title, artist, album, durSec * 1000, null));
                }
            }
        }

        return new ParsedExternalPlaylist("deezer", name, cover, tracks);
    }

    private async Task<ParsedExternalPlaylist> ParseYouTubePlaylistAsync(Uri uri, CancellationToken ct)
    {
        var listMatch = YouTubeListIdRegex().Match(uri.Query);
        if (!listMatch.Success) throw new ArgumentException("Could not extract YouTube playlist `list=` ID from URL.");

        var listId = listMatch.Groups[1].Value;
        var canonicalUri = new Uri($"https://www.youtube.com/playlist?list={listId}&hl=en");
        var html = await FetchValidatedTextAsync(canonicalUri, "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36", ct);

        var titleMatch = OgTitleRegex().Match(html);
        var name = titleMatch.Success
            ? System.Net.WebUtility.HtmlDecode(titleMatch.Groups[1].Value).Replace(" - YouTube", "").Trim()
            : "Imported YouTube Playlist";

        var tracks = new List<ParsedExternalTrack>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (Match m in YouTubeVideoRendererRegex().Matches(html))
        {
            var rawTitle = JsonEncodedStringUnescape(m.Groups[1].Value);
            var rawOwner = JsonEncodedStringUnescape(m.Groups[2].Value).Replace(" - Topic", "").Trim();
            if (string.IsNullOrWhiteSpace(rawTitle)) continue;

            var (artist, songTitle) = SplitArtistDashTitle(rawTitle, rawOwner);
            if (seen.Add($"{artist}||{songTitle}"))
            {
                tracks.Add(new ParsedExternalTrack(songTitle, artist, null, 0, null));
            }
        }

        return new ParsedExternalPlaylist("youtube_music", name, null, tracks);
    }

    private async Task<ParsedExternalPlaylist> ParseTidalPublicPlaylistAsync(Uri uri, CancellationToken ct)
    {
        var match = TidalPlaylistIdRegex().Match(uri.AbsolutePath);
        if (!match.Success) throw new ArgumentException("Could not extract Tidal playlist UUID from URL.");

        var uuid = match.Groups[1].Value;
        var canonical = new Uri($"https://tidal.com/browse/playlist/{uuid}");
        var html = await FetchValidatedTextAsync(canonical, "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36", ct);
        var parsed = ParseAppleMusicHtml(html); // Tidal public pages also emit schema.org MusicPlaylist JSON-LD
        return parsed with { Platform = "tidal", Name = parsed.Name.Replace("Imported Apple Music Playlist", "Imported Tidal Playlist") };
    }

    public static ParsedExternalPlaylist ParseM3uPlaylist(string rawContent, string? customName = null)
    {
        var tracks = new List<ParsedExternalTrack>();
        string playlistName = !string.IsNullOrWhiteSpace(customName) ? customName.Trim() : "Imported M3U Playlist";
        int pendingDurationMs = 0;
        string? pendingDisplay = null;

        foreach (var rawLine in rawContent.Split('\n'))
        {
            var line = rawLine.Trim();
            if (string.IsNullOrEmpty(line)) continue;

            if (line.StartsWith("#PLAYLIST:", StringComparison.OrdinalIgnoreCase))
            {
                var pName = line["#PLAYLIST:".Length..].Trim();
                if (!string.IsNullOrWhiteSpace(pName) && string.IsNullOrWhiteSpace(customName))
                    playlistName = pName;
                continue;
            }

            if (line.StartsWith("#EXTINF:", StringComparison.OrdinalIgnoreCase))
            {
                var rest = line["#EXTINF:".Length..];
                var commaIdx = rest.IndexOf(',');
                if (commaIdx >= 0)
                {
                    if (double.TryParse(rest[..commaIdx].Trim(), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var secs) && secs > 0)
                    {
                        pendingDurationMs = (int)(secs * 1000);
                    }
                    pendingDisplay = rest[(commaIdx + 1)..].Trim();
                }
                continue;
            }

            if (line.StartsWith('#')) continue;

            var display = !string.IsNullOrWhiteSpace(pendingDisplay)
                ? pendingDisplay
                : Path.GetFileNameWithoutExtension(line.Replace('\\', '/'));
            var (artist, title) = SplitArtistDashTitle(display, "");
            if (!string.IsNullOrWhiteSpace(title))
            {
                tracks.Add(new ParsedExternalTrack(title, artist, null, pendingDurationMs, null));
            }
            pendingDurationMs = 0;
            pendingDisplay = null;
        }

        return new ParsedExternalPlaylist("m3u8", playlistName, null, tracks);
    }

    private static (string Artist, string Title) SplitArtistDashTitle(string rawTitle, string fallbackArtist)
    {
        var idx = rawTitle.IndexOf(" - ", StringComparison.Ordinal);
        if (idx > 0 && idx < rawTitle.Length - 3)
        {
            return (rawTitle[..idx].Trim(), rawTitle[(idx + 3)..].Trim());
        }
        return (fallbackArtist, rawTitle.Trim());
    }

    private static string JsonEncodedStringUnescape(string raw)
    {
        try
        {
            return JsonSerializer.Deserialize<string>($"\"{raw}\"") ?? raw;
        }
        catch
        {
            return raw;
        }
    }

    [GeneratedRegex(@"open\.spotify\.com/(?:intl-[a-z]+/)?playlist/([A-Za-z0-9]+)", RegexOptions.IgnoreCase)]
    private static partial Regex SpotifyPlaylistIdRegex();

    [GeneratedRegex(@"/playlist/(\d+)", RegexOptions.IgnoreCase)]
    private static partial Regex DeezerPlaylistIdRegex();

    [GeneratedRegex(@"[?&]list=([A-Za-z0-9_-]{10,64})")]
    private static partial Regex YouTubeListIdRegex();

    [GeneratedRegex(@"/playlist[s]?/([0-9a-fA-F-]{32,36})", RegexOptions.IgnoreCase)]
    private static partial Regex TidalPlaylistIdRegex();

    [GeneratedRegex(@"""playlistVideoRenderer"":\{.*?""title"":\{""runs"":\[\{""text"":""((?:\\.|[^""\\])*)""\}\].*?""shortBylineText"":\{""runs"":\[\{""text"":""((?:\\.|[^""\\])*)""", RegexOptions.Singleline)]
    private static partial Regex YouTubeVideoRendererRegex();

    [GeneratedRegex(@"<script id=""__NEXT_DATA__""[^>]*>(.*?)</script>", RegexOptions.Singleline)]
    private static partial Regex NextDataScriptRegex();

    [GeneratedRegex(@"<meta[^>]+property=""og:title""[^>]+content=""([^""]+)""", RegexOptions.IgnoreCase)]
    private static partial Regex OgTitleRegex();

    [GeneratedRegex(@"<script[^>]+type=""application/ld\+json""[^>]*>(.*?)</script>", RegexOptions.Singleline | RegexOptions.IgnoreCase)]
    private static partial Regex AppleMusicLdJsonRegex();
}
