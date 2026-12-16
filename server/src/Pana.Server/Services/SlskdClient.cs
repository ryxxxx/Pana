using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;

namespace Pana.Server.Services;

public sealed record SlskdCandidate(
    string Username,
    string Filename,
    long SizeBytes,
    int? BitRate,
    int? LengthSeconds,
    int Score,
    bool HasFreeSlot = false,
    long UploadSpeed = 0
)
{
    public SlskdCandidateFileDto ToDto() => new(
        Username,
        Filename,
        SizeBytes,
        BitRate,
        LengthSeconds,
        Score,
        HasFreeSlot,
        UploadSpeed
    );
}

public sealed record SlskdAlbumFolder(
    string Username,
    string Directory,
    IReadOnlyList<SlskdCandidate> Files,
    int FolderScore
)
{
    public SlskdFolderCandidateDto ToDto()
    {
        var extCounts = Files
            .GroupBy(f => Path.GetExtension(f.Filename).TrimStart('.').ToUpperInvariant())
            .OrderByDescending(g => g.Count())
            .Select(g => g.Key)
            .FirstOrDefault() ?? "AUDIO";
        var avgBitrate = Files.Where(f => f.BitRate is > 0).Select(f => f.BitRate!.Value).DefaultIfEmpty(0).Average();
        var summary = avgBitrate > 0 && extCounts != "FLAC" ? $"{extCounts} {(int)avgBitrate}k" : extCounts;
        return new SlskdFolderCandidateDto(
            Username: Username,
            Directory: Directory,
            FileCount: Files.Count,
            FormatSummary: summary,
            FolderScore: FolderScore,
            HasFreeSlot: Files.Any(f => f.HasFreeSlot),
            Files: Files.Select(f => f.ToDto()).ToList()
        );
    }
}

/// <summary>
/// Paced REST client targeting your existing `slskd` container behind `gluetun`
/// (e.g. http://gluetun:5030). Enforces minimum search spacing to avoid Soulseek drops.
/// </summary>
public sealed class SlskdClient
{
    private readonly HttpClient _http;
    private readonly SlskdOptions _options;
    private readonly ILogger<SlskdClient> _logger;
    private readonly SemaphoreSlim _searchPaceLock = new(1, 1);
    private DateTimeOffset _lastSearchUtc = DateTimeOffset.MinValue;

    public SlskdClient(HttpClient http, IOptions<PanaOptions> options, ILogger<SlskdClient> logger)
    {
        _http = http;
        _options = options.Value.Slskd;
        _logger = logger;
    }

    public bool IsConfigured => !string.IsNullOrWhiteSpace(_options.BaseUrl);

    public async Task<bool> CheckHealthAsync(CancellationToken ct = default)
    {
        if (!IsConfigured) return false;
        try
        {
            using var req = CreateRequest(HttpMethod.Get, "/api/v0/application");
            using var resp = await _http.SendAsync(req, ct);
            return resp.IsSuccessStatusCode;
        }
        catch
        {
            return false;
        }
    }

    public async Task<IReadOnlyList<SlskdCandidate>> SearchAndScoreCandidatesAsync(
        string query,
        int? expectedDurationMs,
        CancellationToken ct = default)
    {
        var all = await SearchAllScoredCandidatesAsync(query, expectedDurationMs, ct);
        // Prefer distinct peers so multi-peer fallback tries different users
        return all
            .GroupBy(c => c.Username, StringComparer.OrdinalIgnoreCase)
            .Select(g => g.OrderByDescending(c => c.Score).ThenByDescending(c => c.UploadSpeed).First())
            .OrderByDescending(c => c.Score)
            .ThenByDescending(c => c.UploadSpeed)
            .Take(10)
            .ToList();
    }

    public async Task<IReadOnlyList<SlskdAlbumFolder>> SearchAlbumFoldersAsync(
        string query,
        int? expectedTrackCount = null,
        CancellationToken ct = default)
    {
        var all = await SearchAllScoredCandidatesAsync(query, expectedDurationMs: null, ct);
        return GroupIntoAlbumFolders(all, expectedTrackCount);
    }

    public async Task<SlskdCandidateSearchResponse> SearchInteractiveCandidatesAsync(
        string query,
        int? expectedDurationMs,
        int? expectedTrackCount,
        CancellationToken ct = default)
    {
        var all = await SearchAllScoredCandidatesAsync(query, expectedDurationMs, ct);
        var distinctTracks = all
            .GroupBy(c => c.Username, StringComparer.OrdinalIgnoreCase)
            .Select(g => g.OrderByDescending(c => c.Score).First())
            .OrderByDescending(c => c.Score)
            .Take(12)
            .Select(c => c.ToDto())
            .ToList();
        var folders = GroupIntoAlbumFolders(all, expectedTrackCount)
            .Select(f => f.ToDto())
            .ToList();
        return new SlskdCandidateSearchResponse(query, distinctTracks, folders);
    }

    public static IReadOnlyList<SlskdAlbumFolder> GroupIntoAlbumFolders(
        IReadOnlyList<SlskdCandidate> candidates,
        int? expectedTrackCount = null)
    {
        if (candidates.Count == 0) return [];

        return candidates
            .GroupBy(c => (User: c.Username.ToLowerInvariant(), Dir: ExtractParentDirectory(c.Filename)))
            .Where(g => !string.IsNullOrWhiteSpace(g.Key.Dir))
            .Select(g =>
            {
                var files = g
                    .GroupBy(f => Path.GetFileName(f.Filename.Replace('\\', '/')), StringComparer.OrdinalIgnoreCase)
                    .Select(fg => fg.OrderByDescending(x => x.Score).First())
                    .OrderBy(f => f.Filename, StringComparer.OrdinalIgnoreCase)
                    .ToList();

                var avgQuality = files.Count > 0 ? (int)files.Average(f => f.Score) : 0;
                var completenessBonus = expectedTrackCount is > 0
                    ? (files.Count >= expectedTrackCount.Value ? 150 : Math.Min(files.Count * 12, 120))
                    : Math.Min(files.Count * 15, 160);

                // Avoid tiny 1-file folders when looking for a full album if larger folders exist
                var multiFileBonus = files.Count >= 3 ? 60 : 0;
                return new SlskdAlbumFolder(
                    Username: files[0].Username,
                    Directory: g.Key.Dir,
                    Files: files,
                    FolderScore: avgQuality + completenessBonus + multiFileBonus
                );
            })
            .OrderByDescending(f => f.FolderScore)
            .Take(8)
            .ToList();
    }

    private static string ExtractParentDirectory(string remoteFilename)
    {
        var normalized = remoteFilename.Replace('\\', '/');
        var lastSlash = normalized.LastIndexOf('/');
        return lastSlash > 0 ? normalized[..lastSlash] : "";
    }

    private async Task<IReadOnlyList<SlskdCandidate>> SearchAllScoredCandidatesAsync(
        string query,
        int? expectedDurationMs,
        CancellationToken ct = default)
    {
        if (!IsConfigured) return [];

        await _searchPaceLock.WaitAsync(ct);
        try
        {
            var minGap = TimeSpan.FromMilliseconds(Math.Max(1500, _options.SearchMinIntervalMs));
            var elapsed = DateTimeOffset.UtcNow - _lastSearchUtc;
            if (elapsed < minGap)
            {
                await Task.Delay(minGap - elapsed, ct);
            }
            _lastSearchUtc = DateTimeOffset.UtcNow;
        }
        finally
        {
            _searchPaceLock.Release();
        }

        var searchId = Guid.NewGuid().ToString();
        using (var postReq = CreateRequest(HttpMethod.Post, "/api/v0/searches"))
        {
            postReq.Content = JsonContent.Create(new
            {
                id = searchId,
                searchText = query,
                filterResponses = true,
                minimumPeerUploadSpeed = 0,
                searchTimeout = Math.Max(4000, _options.SearchWaitMs)
            });
            using var postResp = await _http.SendAsync(postReq, ct);
            if (!postResp.IsSuccessStatusCode)
            {
                var errBody = await postResp.Content.ReadAsStringAsync(ct);
                _logger.LogWarning("slskd search submit returned {Status} for {Query}: {Body}", postResp.StatusCode, query, errBody);
                return [];
            }
        }

        await Task.Delay(TimeSpan.FromMilliseconds(Math.Clamp(_options.SearchWaitMs, 100, 15000)), ct);

        var candidates = await FetchScoredSearchResponsesAsync(searchId, query, expectedDurationMs, ct);

        // Clean up search in slskd
        _ = Task.Run(async () =>
        {
            try
            {
                using var delReq = CreateRequest(HttpMethod.Delete, $"/api/v0/searches/{searchId}");
                await _http.SendAsync(delReq);
            }
            catch { /* non-fatal */ }
        });

        return candidates
            .OrderByDescending(c => c.Score)
            .ThenByDescending(c => c.UploadSpeed)
            .ToList();
    }

    private async Task<List<SlskdCandidate>> FetchScoredSearchResponsesAsync(
        string searchId,
        string query,
        int? expectedDurationMs,
        CancellationToken ct)
    {
        using var getReq = CreateRequest(HttpMethod.Get, $"/api/v0/searches/{searchId}/responses");
        using var getResp = await _http.SendAsync(getReq, ct);
        if (!getResp.IsSuccessStatusCode)
        {
            _logger.LogWarning("slskd search responses returned {Status} for {Query}", getResp.StatusCode, query);
            return [];
        }

        var candidates = new List<SlskdCandidate>();
        using var doc = await JsonDocument.ParseAsync(await getResp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
        if (doc.RootElement.ValueKind != JsonValueKind.Array) return [];

        foreach (var peer in doc.RootElement.EnumerateArray())
        {
            var username = peer.TryGetProperty("username", out var uEl) ? uEl.GetString() ?? "" : "";
            var hasFreeSlot = peer.TryGetProperty("hasFreeUploadSlot", out var sEl) && sEl.ValueKind == JsonValueKind.True;
            var uploadSpeed = peer.TryGetProperty("uploadSpeed", out var spEl) && spEl.ValueKind == JsonValueKind.Number ? spEl.GetInt64() : 0L;

            if (!peer.TryGetProperty("files", out var files) || files.ValueKind != JsonValueKind.Array) continue;

            foreach (var f in files.EnumerateArray())
            {
                var filename = f.TryGetProperty("filename", out var fnEl) ? fnEl.GetString() ?? "" : "";
                var size = f.TryGetProperty("size", out var szEl) && szEl.ValueKind == JsonValueKind.Number ? szEl.GetInt64() : 0L;
                int? bitrate = f.TryGetProperty("bitRate", out var brEl) && brEl.ValueKind == JsonValueKind.Number ? brEl.GetInt32() : null;
                int? lengthSec = f.TryGetProperty("length", out var lnEl) && lnEl.ValueKind == JsonValueKind.Number ? lnEl.GetInt32() : null;

                var score = ScoreCandidate(filename, bitrate, lengthSec, expectedDurationMs, hasFreeSlot, uploadSpeed);
                if (score > 0)
                {
                    candidates.Add(new SlskdCandidate(username, filename, size, bitrate, lengthSec, score, hasFreeSlot, uploadSpeed));
                }
            }
        }

        return candidates;
    }

    public Task<bool> EnqueueDownloadAsync(SlskdCandidate candidate, CancellationToken ct = default)
        => EnqueueDownloadsBatchAsync(candidate.Username, [candidate], ct);

    public async Task<bool> EnqueueDownloadsBatchAsync(
        string username,
        IReadOnlyList<SlskdCandidate> files,
        CancellationToken ct = default)
    {
        if (!IsConfigured || files.Count == 0 || string.IsNullOrWhiteSpace(username)) return false;
        using var req = CreateRequest(HttpMethod.Post, $"/api/v0/transfers/downloads/{Uri.EscapeDataString(username)}");
        req.Content = JsonContent.Create(files.Select(f => new { filename = f.Filename, size = f.SizeBytes }).ToArray());
        using var resp = await _http.SendAsync(req, ct);
        return resp.IsSuccessStatusCode;
    }

    public sealed record SlskdTransferProgress(string State, double PercentComplete, bool IsCompleted, bool IsFailed);

    /// <summary>
    /// Polls slskd `/api/v0/transfers/downloads/{username}` for a specific remote file's transfer status.
    /// </summary>
    public async Task<SlskdTransferProgress?> GetTransferProgressAsync(
        string username,
        string remoteFilename,
        CancellationToken ct = default)
    {
        if (!IsConfigured) return null;
        try
        {
            using var req = CreateRequest(HttpMethod.Get, $"/api/v0/transfers/downloads/{Uri.EscapeDataString(username)}");
            using var resp = await _http.SendAsync(req, ct);
            if (!resp.IsSuccessStatusCode) return null;

            using var doc = await JsonDocument.ParseAsync(await resp.Content.ReadAsStreamAsync(ct), cancellationToken: ct);
            if (!doc.RootElement.TryGetProperty("directories", out var dirs) || dirs.ValueKind != JsonValueKind.Array)
                return null;

            foreach (var dir in dirs.EnumerateArray())
            {
                if (!dir.TryGetProperty("files", out var files) || files.ValueKind != JsonValueKind.Array) continue;
                foreach (var f in files.EnumerateArray())
                {
                    var fn = f.TryGetProperty("filename", out var fnEl) ? fnEl.GetString() : null;
                    if (!string.Equals(fn, remoteFilename, StringComparison.OrdinalIgnoreCase)) continue;

                    var state = f.TryGetProperty("state", out var stEl) ? stEl.GetString() ?? "" : "";
                    var pct = f.TryGetProperty("percentComplete", out var pEl) && pEl.ValueKind == JsonValueKind.Number
                        ? pEl.GetDouble()
                        : 0.0;

                    var isCompleted = state.Contains("Succeeded", StringComparison.OrdinalIgnoreCase);
                    var isFailed = state.Contains("Errored", StringComparison.OrdinalIgnoreCase)
                        || state.Contains("Rejected", StringComparison.OrdinalIgnoreCase)
                        || state.Contains("TimedOut", StringComparison.OrdinalIgnoreCase)
                        || state.Contains("Cancelled", StringComparison.OrdinalIgnoreCase);

                    return new SlskdTransferProgress(state, pct, isCompleted, isFailed);
                }
            }
            return null;
        }
        catch (Exception ex)
        {
            _logger.LogDebug(ex, "slskd transfer poll failed for {User}/{File}", username, remoteFilename);
            return null;
        }
    }

    /// <summary>
    /// Safely resolves where slskd saves a completed remote file under `/downloads`.
    /// Rejects dot-segment traversal, wildcard injection, and symbolic links.
    /// </summary>
    public static string? LocateDownloadedFile(string downloadsRoot, string remoteFilename)
    {
        if (string.IsNullOrWhiteSpace(downloadsRoot)
            || string.IsNullOrWhiteSpace(remoteFilename)
            || !Directory.Exists(downloadsRoot))
        {
            return null;
        }

        if (remoteFilename.Any(char.IsControl)) return null;

        var fullRoot = Path.GetFullPath(downloadsRoot);
        var normalized = remoteFilename.Replace('\\', '/');
        var segments = normalized.Split('/', StringSplitOptions.RemoveEmptyEntries);
        if (segments.Length == 0) return null;

        var fileName = segments[^1];
        if (fileName is "." or ".." || fileName.IndexOfAny(['/', '\\']) >= 0)
        {
            return null;
        }

        if (segments.Length >= 2)
        {
            var parentSegment = segments[^2];
            if (parentSegment is not "." and not "..")
            {
                try
                {
                    var direct = AudioTranscoderService.EnsurePathWithinRoot(fullRoot, Path.Combine(fullRoot, parentSegment, fileName));
                    if (IsRegularSafeFile(direct)) return direct;
                }
                catch
                {
                    return null;
                }
            }
        }

        // Fallback bounded recursive scan using exact filename matching (never passing untrusted glob patterns)
        int inspected = 0;
        foreach (var path in Directory.EnumerateFiles(fullRoot, "*", SearchOption.AllDirectories))
        {
            if (++inspected > 5000) break;
            if (!string.Equals(Path.GetFileName(path), fileName, StringComparison.OrdinalIgnoreCase)) continue;
            try
            {
                var verified = AudioTranscoderService.EnsurePathWithinRoot(fullRoot, path);
                if (IsRegularSafeFile(verified)) return verified;
            }
            catch
            {
                // Ignore any path escaping root
            }
        }

        return null;
    }

    private static bool IsRegularSafeFile(string path)
    {
        if (!File.Exists(path)) return false;
        var attrs = File.GetAttributes(path);
        return (attrs & FileAttributes.ReparsePoint) == 0;
    }

    /// <summary>
    /// Scores Soulseek files for high-fidelity conversion into Opus 160:
    /// prefers lossless FLAC/WAV -> high-bitrate Opus/MP3 320 -> rejects low-bitrate transcodes.
    /// </summary>
    public static int ScoreCandidate(
        string filename,
        int? bitrateKbps,
        int? lengthSeconds,
        int? expectedDurationMs,
        bool hasFreeSlot,
        long uploadSpeed)
    {
        var ext = Path.GetExtension(filename).ToLowerInvariant();
        var score = ext switch
        {
            ".flac" => 100,
            ".wav" or ".alac" => 90,
            ".opus" when (bitrateKbps ?? 160) >= 160 => 82,
            ".mp3" when (bitrateKbps ?? 0) >= 320 => 78,
            ".m4a" or ".aac" when (bitrateKbps ?? 0) >= 256 => 72,
            ".mp3" when (bitrateKbps ?? 0) >= 192 => 45,
            _ => 0
        };

        if (score == 0) return 0;

        if (expectedDurationMs is > 0 && lengthSeconds is > 0)
        {
            var diffSec = Math.Abs(lengthSeconds.Value - (expectedDurationMs.Value / 1000.0));
            if (diffSec > 18) return 0; // likely wrong remix/radio edit
            if (diffSec <= 3) score += 15;
        }

        if (hasFreeSlot) score += 12;
        if (uploadSpeed > 500_000) score += 8;

        return score;
    }

    private HttpRequestMessage CreateRequest(HttpMethod method, string relativePath)
    {
        var req = new HttpRequestMessage(method, $"{_options.BaseUrl.TrimEnd('/')}{relativePath}");
        if (!string.IsNullOrWhiteSpace(_options.ApiKey))
        {
            req.Headers.TryAddWithoutValidation("X-API-Key", _options.ApiKey);
        }
        return req;
    }
}
