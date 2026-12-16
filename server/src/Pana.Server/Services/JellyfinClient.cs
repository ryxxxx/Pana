using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;

namespace Pana.Server.Services;

public sealed record JellyfinOwnedTrack(
    string ItemId,
    string Title,
    string Artist,
    string AlbumTitle,
    string? AlbumId,
    int? DiscNumber,
    int? TrackNumber,
    long RunTimeTicks,
    string? MusicBrainzRecordingId,
    string? MusicBrainzReleaseGroupId
);

public sealed record JellyfinOwnedAlbumSummary(
    string AlbumId,
    string Title,
    string Artist,
    string? MusicBrainzReleaseGroupId
);

public interface IJellyfinClient
{
    bool IsConfigured { get; }
    Task<IReadOnlyList<JellyfinOwnedTrack>> GetAlbumTracksAsync(string jellyfinAlbumId, CancellationToken ct);
    Task<IReadOnlyList<JellyfinOwnedTrack>> SearchOwnedTracksAsync(string query, CancellationToken ct);
    Task<IReadOnlyList<JellyfinOwnedAlbumSummary>> ListOwnedAlbumsAsync(int limit, CancellationToken ct);
    Task<string?> CreatePlaylistAsync(string name, string? userId, IReadOnlyList<string> itemIds, CancellationToken ct);
    Task<bool> AddItemsToPlaylistAsync(string playlistId, string? userId, IReadOnlyList<string> itemIds, CancellationToken ct);
    Task<(PlaylistCoverUpdateResult Status, string? PrimaryImageTag)> UpdatePlaylistCoverAsync(
        string playlistId,
        string? requestingUserId,
        bool isAdmin,
        byte[] jpegBytes,
        CancellationToken ct = default);
    Task TriggerLibraryRefreshAsync(string? pathHint = null, CancellationToken ct = default);
}

public sealed class JellyfinClient : IJellyfinClient
{
    private readonly HttpClient _http;
    private readonly JellyfinOptions _options;
    private readonly PathsOptions _paths;
    private readonly ILogger<JellyfinClient> _logger;

    public JellyfinClient(HttpClient http, IOptions<PanaOptions> options, ILogger<JellyfinClient> logger)
    {
        _http = http;
        _options = options.Value.Jellyfin;
        _paths = options.Value.Paths;
        _logger = logger;
    }

    public bool IsConfigured =>
        !string.IsNullOrWhiteSpace(_options.BaseUrl) && !string.IsNullOrWhiteSpace(_options.ApiKey);

    public async Task<IReadOnlyList<JellyfinOwnedTrack>> GetAlbumTracksAsync(string jellyfinAlbumId, CancellationToken ct)
    {
        if (!IsConfigured || string.IsNullOrWhiteSpace(jellyfinAlbumId)) return [];

        var url = $"{_options.BaseUrl.TrimEnd('/')}/Items?ParentId={Uri.EscapeDataString(jellyfinAlbumId)}&IncludeItemTypes=Audio&Fields=ProviderIds&Recursive=true";
        return await QueryAudioItemsAsync(url, ct);
    }

    public async Task<IReadOnlyList<JellyfinOwnedTrack>> SearchOwnedTracksAsync(string query, CancellationToken ct)
    {
        if (!IsConfigured || string.IsNullOrWhiteSpace(query)) return [];

        var url = $"{_options.BaseUrl.TrimEnd('/')}/Items?SearchTerm={Uri.EscapeDataString(query)}&IncludeItemTypes=Audio&Fields=ProviderIds&Recursive=true&Limit=50";
        return await QueryAudioItemsAsync(url, ct);
    }

    public async Task<IReadOnlyList<JellyfinOwnedAlbumSummary>> ListOwnedAlbumsAsync(int limit, CancellationToken ct)
    {
        if (!IsConfigured) return [];
        try
        {
            var clamped = Math.Clamp(limit, 1, 500);
            var url = $"{_options.BaseUrl.TrimEnd('/')}/Items?IncludeItemTypes=MusicAlbum&Fields=ProviderIds&Recursive=true&SortBy=DateCreated&SortOrder=Descending&Limit={clamped}";
            using var req = CreateAuthedRequest(HttpMethod.Get, url);
            using var resp = await _http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode) return [];

            using var doc = await JsonDocument.ParseAsync(await resp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
            if (!doc.RootElement.TryGetProperty("Items", out var items) || items.ValueKind != JsonValueKind.Array)
                return [];

            var list = new List<JellyfinOwnedAlbumSummary>();
            foreach (var item in items.EnumerateArray())
            {
                var id = item.TryGetProperty("Id", out var idEl) ? idEl.GetString() ?? "" : "";
                var title = item.TryGetProperty("Name", out var nEl) ? nEl.GetString() ?? "" : "";
                var artist = item.TryGetProperty("AlbumArtist", out var aaEl) ? aaEl.GetString() ?? "" : "";
                if (string.IsNullOrWhiteSpace(artist)
                    && item.TryGetProperty("Artists", out var arts)
                    && arts.ValueKind == JsonValueKind.Array
                    && arts.GetArrayLength() > 0)
                {
                    artist = arts[0].GetString() ?? "";
                }

                string? mbRg = null;
                if (item.TryGetProperty("ProviderIds", out var pids) && pids.ValueKind == JsonValueKind.Object)
                {
                    if (pids.TryGetProperty("MusicBrainzReleaseGroup", out var mbrg)) mbRg = mbrg.GetString();
                }

                if (!string.IsNullOrWhiteSpace(id) && !string.IsNullOrWhiteSpace(title))
                {
                    list.Add(new JellyfinOwnedAlbumSummary(id, title, artist, mbRg));
                }
            }
            return list;
        }
        catch (Exception ex)
        {
            _logger.LogDebug(ex, "Failed to list Jellyfin albums for backfill");
            return [];
        }
    }

    public async Task<string?> CreatePlaylistAsync(
        string name,
        string? userId,
        IReadOnlyList<string> itemIds,
        CancellationToken ct)
    {
        if (!IsConfigured || string.IsNullOrWhiteSpace(name) || string.IsNullOrWhiteSpace(userId))
            return null;

        try
        {
            var url = $"{_options.BaseUrl.TrimEnd('/')}/Playlists";
            using var req = CreateAuthedRequest(HttpMethod.Post, url);
            req.Content = JsonContent.Create(new
            {
                Name = name.Trim(),
                UserId = userId,
                MediaType = "Audio",
                Ids = itemIds,
                IsPublic = false
            });
            using var resp = await _http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode) return null;

            using var doc = await JsonDocument.ParseAsync(await resp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
            return doc.RootElement.TryGetProperty("Id", out var idEl) ? idEl.GetString() : null;
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to create native Jellyfin playlist {Name}", name);
            return null;
        }
    }

    public async Task<bool> AddItemsToPlaylistAsync(
        string playlistId,
        string? userId,
        IReadOnlyList<string> itemIds,
        CancellationToken ct)
    {
        if (!IsConfigured || string.IsNullOrWhiteSpace(playlistId) || itemIds.Count == 0)
            return false;

        try
        {
            var idsCsv = Uri.EscapeDataString(string.Join(',', itemIds));
            var userQuery = !string.IsNullOrWhiteSpace(userId) ? $"&UserId={Uri.EscapeDataString(userId)}" : "";
            var url = $"{_options.BaseUrl.TrimEnd('/')}/Playlists/{Uri.EscapeDataString(playlistId)}/Items?Ids={idsCsv}{userQuery}";
            using var req = CreateAuthedRequest(HttpMethod.Post, url);
            req.Content = new StringContent("", System.Text.Encoding.UTF8, "application/json");
            using var resp = await _http.SendAsync(req, ct);
            return resp.IsSuccessStatusCode;
        }
        catch (Exception ex)
        {
            _logger.LogDebug(ex, "Failed to append acquired items to Jellyfin playlist {PlaylistId}", playlistId);
            return false;
        }
    }

    public async Task<(PlaylistCoverUpdateResult Status, string? PrimaryImageTag)> UpdatePlaylistCoverAsync(
        string playlistId,
        string? requestingUserId,
        bool isAdmin,
        byte[] jpegBytes,
        CancellationToken ct = default)
    {
        if (!IsConfigured || string.IsNullOrWhiteSpace(playlistId) || jpegBytes.Length == 0)
            return (PlaylistCoverUpdateResult.Failed, null);

        if (!isAdmin && string.IsNullOrWhiteSpace(requestingUserId))
            return (PlaylistCoverUpdateResult.Forbidden, null);

        var baseUrl = _options.BaseUrl.TrimEnd('/');
        var escPlaylistId = Uri.EscapeDataString(playlistId);

        try
        {
            if (!isAdmin)
            {
                var escUserId = Uri.EscapeDataString(requestingUserId!);
                using var itemReq = CreateAuthedRequest(HttpMethod.Get, $"{baseUrl}/Users/{escUserId}/Items/{escPlaylistId}");
                using var itemResp = await _http.SendAsync(itemReq, ct);
                if (itemResp.StatusCode == System.Net.HttpStatusCode.NotFound)
                    return (PlaylistCoverUpdateResult.NotFound, null);
                if (!itemResp.IsSuccessStatusCode)
                    return (PlaylistCoverUpdateResult.Forbidden, null);

                bool canDelete = false;
                using (var itemDoc = await JsonDocument.ParseAsync(await itemResp.Content.ReadAsStreamAsync(ct), cancellationToken: ct))
                {
                    var type = itemDoc.RootElement.TryGetProperty("Type", out var tEl) ? tEl.GetString() : null;
                    if (!string.Equals(type, "Playlist", StringComparison.OrdinalIgnoreCase))
                        return (PlaylistCoverUpdateResult.Forbidden, null);

                    canDelete = itemDoc.RootElement.TryGetProperty("CanDelete", out var cdEl)
                        && cdEl.ValueKind == JsonValueKind.True;
                }

                if (!canDelete)
                {
                    var normalizedCaller = NormalizeJellyfinId(requestingUserId);
                    bool canEditShare = false;
                    using var plReq = CreateAuthedRequest(HttpMethod.Get, $"{baseUrl}/Playlists/{escPlaylistId}");
                    using var plResp = await _http.SendAsync(plReq, ct);
                    if (plResp.IsSuccessStatusCode)
                    {
                        using var plDoc = await JsonDocument.ParseAsync(await plResp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
                        if (plDoc.RootElement.TryGetProperty("UserId", out var ownerEl)
                            && NormalizeJellyfinId(ownerEl.GetString()) == normalizedCaller)
                        {
                            canEditShare = true;
                        }
                        else if (plDoc.RootElement.TryGetProperty("Shares", out var sharesEl)
                            && sharesEl.ValueKind == JsonValueKind.Array)
                        {
                            foreach (var share in sharesEl.EnumerateArray())
                            {
                                var shareUser = share.TryGetProperty("UserId", out var suEl) ? suEl.GetString() : null;
                                var shareEdit = share.TryGetProperty("CanEdit", out var ceEl) && ceEl.ValueKind == JsonValueKind.True;
                                if (shareEdit && NormalizeJellyfinId(shareUser) == normalizedCaller)
                                {
                                    canEditShare = true;
                                    break;
                                }
                            }
                        }
                    }

                    if (!canEditShare)
                        return (PlaylistCoverUpdateResult.Forbidden, null);
                }
            }
            else
            {
                // Even for admins, ensure this endpoint only modifies Playlist items
                using var plCheckReq = CreateAuthedRequest(HttpMethod.Get, $"{baseUrl}/Playlists/{escPlaylistId}");
                using var plCheckResp = await _http.SendAsync(plCheckReq, ct);
                if (plCheckResp.StatusCode == System.Net.HttpStatusCode.NotFound)
                    return (PlaylistCoverUpdateResult.NotFound, null);
                if (!plCheckResp.IsSuccessStatusCode)
                    return (PlaylistCoverUpdateResult.Forbidden, null);
            }

            var primaryImageUrl = $"{baseUrl}/Items/{escPlaylistId}/Images/Primary";

            // Clear any existing index-0 auto-generated 2x2 collage first
            try
            {
                using var delReq = CreateAuthedRequest(HttpMethod.Delete, primaryImageUrl);
                using var delResp = await _http.SendAsync(delReq, ct);
            }
            catch
            {
                // Non-fatal if no prior Primary image existed
            }

            var base64Payload = Convert.ToBase64String(jpegBytes);
            using var postReq = CreateAuthedRequest(HttpMethod.Post, primaryImageUrl);
            postReq.Content = new ByteArrayContent(Encoding.ASCII.GetBytes(base64Payload));
            postReq.Content.Headers.ContentType = new MediaTypeHeaderValue("image/jpeg");

            using var postResp = await _http.SendAsync(postReq, ct);
            if (!postResp.IsSuccessStatusCode)
            {
                _logger.LogWarning("Jellyfin rejected playlist cover upload for {PlaylistId} with {Status}", playlistId, postResp.StatusCode);
                return (PlaylistCoverUpdateResult.Failed, null);
            }

            string? freshTag = null;
            if (!string.IsNullOrWhiteSpace(requestingUserId))
            {
                try
                {
                    var escUserId = Uri.EscapeDataString(requestingUserId);
                    using var tagReq = CreateAuthedRequest(
                        HttpMethod.Get,
                        $"{baseUrl}/Users/{escUserId}/Items/{escPlaylistId}?EnableImages=true&EnableImageTypes=Primary");
                    using var tagResp = await _http.SendAsync(tagReq, ct);
                    if (tagResp.IsSuccessStatusCode)
                    {
                        using var tagDoc = await JsonDocument.ParseAsync(await tagResp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
                        if (tagDoc.RootElement.TryGetProperty("ImageTags", out var tagsObj)
                            && tagsObj.ValueKind == JsonValueKind.Object
                            && tagsObj.TryGetProperty("Primary", out var pTag))
                        {
                            freshTag = pTag.GetString();
                        }
                    }
                }
                catch
                {
                    // Non-fatal; client also appends cache-bust timestamp
                }
            }

            return (PlaylistCoverUpdateResult.Updated, freshTag);
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to update playlist cover for {PlaylistId}", playlistId);
            return (PlaylistCoverUpdateResult.Failed, null);
        }
    }

    private static string NormalizeJellyfinId(string? rawId)
    {
        if (string.IsNullOrWhiteSpace(rawId)) return string.Empty;
        return Guid.TryParse(rawId, out var g)
            ? g.ToString("N")
            : rawId.Trim().Replace("-", "", StringComparison.Ordinal).ToLowerInvariant();
    }

    public async Task TriggerLibraryRefreshAsync(string? pathHint = null, CancellationToken ct = default)
    {
        if (!IsConfigured) return;

        try
        {
            var baseUrl = _options.BaseUrl.TrimEnd('/');
            if (!string.IsNullOrWhiteSpace(pathHint))
            {
                var mappedPath = MapPathForJellyfin(pathHint);
                // Targeted Jellyfin 12.4 notification so newly imported tracks appear in seconds
                using var targetedReq = CreateAuthedRequest(HttpMethod.Post, $"{baseUrl}/Library/Media/Updated");
                targetedReq.Content = JsonContent.Create(new
                {
                    Updates = new[]
                    {
                        new { Path = mappedPath, UpdateType = "Created" }
                    }
                });
                using var targetedResp = await _http.SendAsync(targetedReq, ct);
                if (targetedResp.IsSuccessStatusCode) return;
            }

            using var req = CreateAuthedRequest(HttpMethod.Post, $"{baseUrl}/Library/Refresh");
            using var resp = await _http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode)
            {
                _logger.LogWarning("Jellyfin library refresh returned {Status}", resp.StatusCode);
            }
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to notify Jellyfin for library refresh");
        }
    }

    private string MapPathForJellyfin(string localPath)
    {
        if (string.IsNullOrWhiteSpace(_paths.JellyfinMusicLibrary)) return localPath;
        var srcPrefix = _paths.MusicLibrary.TrimEnd('/');
        if (localPath.StartsWith(srcPrefix, StringComparison.Ordinal))
        {
            return _paths.JellyfinMusicLibrary.TrimEnd('/') + localPath[srcPrefix.Length..];
        }
        return localPath;
    }

    private HttpRequestMessage CreateAuthedRequest(HttpMethod method, string url)
    {
        var req = new HttpRequestMessage(method, url);
        req.Headers.TryAddWithoutValidation("Authorization", $"MediaBrowser Token=\"{_options.ApiKey}\"");
        req.Headers.TryAddWithoutValidation("X-Emby-Token", _options.ApiKey);
        return req;
    }

    private async Task<IReadOnlyList<JellyfinOwnedTrack>> QueryAudioItemsAsync(string url, CancellationToken ct)
    {
        try
        {
            using var req = CreateAuthedRequest(HttpMethod.Get, url);
            using var resp = await _http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode) return [];

            using var doc = await JsonDocument.ParseAsync(await resp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
            if (!doc.RootElement.TryGetProperty("Items", out var items)) return [];

            var results = new List<JellyfinOwnedTrack>();
            foreach (var item in items.EnumerateArray())
            {
                var id = item.TryGetProperty("Id", out var idEl) ? idEl.GetString() ?? "" : "";
                var name = item.TryGetProperty("Name", out var nEl) ? nEl.GetString() ?? "" : "";
                var artist = "";
                if (item.TryGetProperty("Artists", out var artistsEl) && artistsEl.ValueKind == JsonValueKind.Array && artistsEl.GetArrayLength() > 0)
                {
                    var allArtists = new List<string>();
                    foreach (var a in artistsEl.EnumerateArray())
                    {
                        var an = a.GetString();
                        if (!string.IsNullOrWhiteSpace(an)) allArtists.Add(an);
                    }
                    artist = string.Join(", ", allArtists);
                }
                else if (item.TryGetProperty("AlbumArtist", out var aaEl))
                {
                    artist = aaEl.GetString() ?? "";
                }

                var album = item.TryGetProperty("Album", out var alEl) ? alEl.GetString() ?? "" : "";
                var albumId = item.TryGetProperty("AlbumId", out var aidEl) ? aidEl.GetString() : null;
                int? disc = item.TryGetProperty("ParentIndexNumber", out var dEl) && dEl.ValueKind == JsonValueKind.Number ? dEl.GetInt32() : null;
                int? track = item.TryGetProperty("IndexNumber", out var tEl) && tEl.ValueKind == JsonValueKind.Number ? tEl.GetInt32() : null;
                var ticks = item.TryGetProperty("RunTimeTicks", out var rEl) && rEl.ValueKind == JsonValueKind.Number ? rEl.GetInt64() : 0L;

                string? mbRec = null;
                string? mbRg = null;
                if (item.TryGetProperty("ProviderIds", out var pids) && pids.ValueKind == JsonValueKind.Object)
                {
                    if (pids.TryGetProperty("MusicBrainzTrack", out var mbt)) mbRec = mbt.GetString();
                    if (pids.TryGetProperty("MusicBrainzReleaseGroup", out var mbrg)) mbRg = mbrg.GetString();
                }

                results.Add(new JellyfinOwnedTrack(id, name, artist, album, albumId, disc, track, ticks, mbRec, mbRg));
            }
            return results;
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Jellyfin query failed");
            return [];
        }
    }
}
