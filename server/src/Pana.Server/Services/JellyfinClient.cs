using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.Extensions.Options;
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

public interface IJellyfinClient
{
    bool IsConfigured { get; }
    Task<IReadOnlyList<JellyfinOwnedTrack>> GetAlbumTracksAsync(string jellyfinAlbumId, CancellationToken ct);
    Task<IReadOnlyList<JellyfinOwnedTrack>> SearchOwnedTracksAsync(string query, CancellationToken ct);
    Task TriggerLibraryRefreshAsync(string? pathHint = null, CancellationToken ct = default);
}

public sealed class JellyfinClient : IJellyfinClient
{
    private readonly HttpClient _http;
    private readonly JellyfinOptions _options;
    private readonly ILogger<JellyfinClient> _logger;

    public JellyfinClient(HttpClient http, IOptions<PanaOptions> options, ILogger<JellyfinClient> logger)
    {
        _http = http;
        _options = options.Value.Jellyfin;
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

    public async Task TriggerLibraryRefreshAsync(string? pathHint = null, CancellationToken ct = default)
    {
        if (!IsConfigured) return;

        try
        {
            var baseUrl = _options.BaseUrl.TrimEnd('/');
            using var req = new HttpRequestMessage(HttpMethod.Post, $"{baseUrl}/Library/Refresh");
            req.Headers.Add("X-Emby-Token", _options.ApiKey);
            using var resp = await _http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode)
            {
                _logger.LogWarning("Jellyfin library refresh returned {Status}", resp.StatusCode);
            }
        }
        catch (Exception ex)
        {
            _logger.LogWarning(ex, "Failed to notify Jellyfin for library refresh (pathHint={PathHint})", pathHint);
        }
    }

    private async Task<IReadOnlyList<JellyfinOwnedTrack>> QueryAudioItemsAsync(string url, CancellationToken ct)
    {
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, url);
            req.Headers.Add("X-Emby-Token", _options.ApiKey);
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
                    artist = artistsEl[0].GetString() ?? "";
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
            _logger.LogWarning(ex, "Jellyfin query failed for {Url}", url);
            return [];
        }
    }
}
