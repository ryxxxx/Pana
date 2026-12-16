using System.Security.Cryptography;
using System.Text;
using System.Threading.RateLimiting;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;
using Pana.Server.Data;
using Pana.Server.Services;

var builder = WebApplication.CreateBuilder(args);

builder.Services.Configure<PanaOptions>(builder.Configuration.GetSection(PanaOptions.SectionName));
builder.Services.AddSingleton<PanaDatabase>();
builder.Services.AddHttpClient<IJellyfinClient, JellyfinClient>();
builder.Services.AddHttpClient<RateLimitedMusicBrainzClient>();
builder.Services.AddHttpClient<UniversalCatalogSearchService>();
builder.Services.AddHttpClient<SlskdClient>();
builder.Services.AddHttpClient<LyricsSyncService>();
builder.Services.AddHttpClient<PlaylistImportService>()
    .ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler
    {
        // Redirects are manually validated against the HTTPS host allowlist to block SSRF
        AllowAutoRedirect = false,
        ConnectTimeout = TimeSpan.FromSeconds(8)
    });
builder.Services.AddSingleton<PartialAlbumService>();
builder.Services.AddSingleton<AudioTranscoderService>();
builder.Services.AddSingleton<AcquisitionWorker>();
builder.Services.AddHostedService(sp => sp.GetRequiredService<AcquisitionWorker>());
builder.Services.AddHostedService<LibraryBackfillWorker>();

builder.Services.AddRateLimiter(limiter =>
{
    limiter.RejectionStatusCode = StatusCodes.Status429TooManyRequests;
    limiter.AddPolicy("mutations", ctx =>
    {
        var userKey = ctx.Request.Headers["X-Jellyfin-User-Id"].FirstOrDefault()
            ?? ctx.Connection.RemoteIpAddress?.ToString()
            ?? "anon";
        return RateLimitPartition.GetFixedWindowLimiter(
            userKey,
            _ => new FixedWindowRateLimiterOptions
            {
                PermitLimit = 30,
                Window = TimeSpan.FromMinutes(1),
                QueueLimit = 0
            });
    });
});

var app = builder.Build();

// Initialize SQLite schema on startup
await app.Services.GetRequiredService<PanaDatabase>().InitializeAsync();

// Enforce shared internal secret (fail-closed) using constant-time SHA-256 comparison
app.Use(async (context, next) =>
{
    if (context.Request.Path.StartsWithSegments("/api/v1"))
    {
        var opts = context.RequestServices.GetRequiredService<IOptions<PanaOptions>>().Value;
        var env = context.RequestServices.GetRequiredService<IHostEnvironment>();

        if (string.IsNullOrWhiteSpace(opts.InternalApiSecret))
        {
            if (!(env.IsDevelopment() && opts.AllowUnauthenticatedDev))
            {
                context.Response.StatusCode = StatusCodes.Status503ServiceUnavailable;
                await context.Response.WriteAsJsonAsync(new { error = "PANA__InternalApiSecret must be configured." });
                return;
            }
        }
        else
        {
            var supplied = context.Request.Headers["X-Pana-Internal-Secret"].FirstOrDefault();
            if (!PanaSecurity.ConstantTimeSecretEquals(supplied, opts.InternalApiSecret))
            {
                context.Response.StatusCode = StatusCodes.Status401Unauthorized;
                await context.Response.WriteAsJsonAsync(new { error = "Invalid or missing X-Pana-Internal-Secret." });
                return;
            }
        }
    }
    await next();
});

app.UseRateLimiter();

var api = app.MapGroup("/api/v1");

api.MapGet("/health", async (
    PanaDatabase db,
    SlskdClient slskd,
    IOptions<PanaOptions> opts,
    CancellationToken ct) =>
{
    var audio = await db.GetAudioSettingsAsync(opts.Value.Audio, ct);
    var cachedAlbums = await db.GetCachedAlbumCountAsync(ct);
    var unfinished = await db.ListUnfinishedJobsAsync(ct);

    return Results.Ok(new PanaHealthDto(
        Service: "pana",
        Version: "1.0.0",
        SlskdConfigured: slskd.IsConfigured,
        SlskdReachable: await slskd.CheckHealthAsync(ct),
        AudioDefaults: audio,
        CachedAlbumsCount: cachedAlbums,
        ActiveJobsCount: unfinished.Count
    ));
});

api.MapGet("/search", async (
    string q,
    int? limit,
    UniversalCatalogSearchService search,
    CancellationToken ct) =>
{
    var result = await search.SearchAsync(q, Math.Clamp(limit ?? 15, 1, 30), ct);
    return Results.Ok(result);
});

api.MapGet("/albums/partial", async (
    string? jellyfinAlbumId,
    string? mbReleaseGroupId,
    string? artist,
    string? album,
    string? preferredReleaseId,
    PartialAlbumService partialAlbums,
    CancellationToken ct) =>
{
    var resolved = await partialAlbums.ResolvePartialAlbumAsync(
        jellyfinAlbumId, mbReleaseGroupId, artist, album, ct, preferredReleaseId);
    return resolved is null ? Results.NotFound(new { error = "Album could not be resolved." }) : Results.Ok(resolved);
});

api.MapGet("/albums/editions", async (
    string? mbReleaseGroupId,
    string? artist,
    string? album,
    RateLimitedMusicBrainzClient mb,
    CancellationToken ct) =>
{
    var editions = await mb.ListAlbumEditionsAsync(mbReleaseGroupId, artist, album, ct);
    return Results.Ok(editions);
});

api.MapGet("/lyrics", async (
    string title,
    string artist,
    string? album,
    int? durationMs,
    LyricsSyncService lyrics,
    CancellationToken ct) =>
{
    var found = await lyrics.FetchStructuredLyricsAsync(title, artist, album, durationMs, ct);
    return found is null ? Results.NotFound(new { error = "Lyrics not found." }) : Results.Ok(found);
});

api.MapGet("/acquire/candidates", async (
    string q,
    int? durationMs,
    int? expectedTracks,
    HttpContext ctx,
    IOptions<PanaOptions> opts,
    SlskdClient slskd,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsAcquisitionAllowed(ctx, opts.Value))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    var response = await slskd.SearchInteractiveCandidatesAsync(q, durationMs, expectedTracks, ct);
    return Results.Ok(response);
}).RequireRateLimiting("mutations");

api.MapPost("/acquire/track", async (
    AcquireTrackRequest request,
    HttpContext ctx,
    IOptions<PanaOptions> opts,
    AcquisitionWorker worker,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsAcquisitionAllowed(ctx, opts.Value))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    var userId = PanaSecurity.GetTrustedUserId(ctx);
    var job = await worker.EnqueueTrackAsync(request with { RequestedByUserId = userId }, ct);
    return Results.Accepted($"/api/v1/acquire/jobs/{job.JobId}", job);
}).RequireRateLimiting("mutations");

api.MapPost("/acquire/album", async (
    AcquireAlbumRequest request,
    HttpContext ctx,
    IOptions<PanaOptions> opts,
    AcquisitionWorker worker,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsAcquisitionAllowed(ctx, opts.Value))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    var userId = PanaSecurity.GetTrustedUserId(ctx);
    var job = await worker.EnqueueAlbumAsync(request with { RequestedByUserId = userId }, ct);
    return Results.Accepted($"/api/v1/acquire/jobs/{job.JobId}", job);
}).RequireRateLimiting("mutations");

api.MapPost("/acquire/candidate", async (
    AcquireManualCandidateRequest request,
    HttpContext ctx,
    IOptions<PanaOptions> opts,
    AcquisitionWorker worker,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsAcquisitionAllowed(ctx, opts.Value))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    var userId = PanaSecurity.GetTrustedUserId(ctx);
    try
    {
        var job = await worker.EnqueueManualCandidateAsync(request with { RequestedByUserId = userId }, ct);
        return Results.Accepted($"/api/v1/acquire/jobs/{job.JobId}", job);
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { error = ex.Message });
    }
}).RequireRateLimiting("mutations");

api.MapPost("/acquire/jobs/{jobId}/retry", async (
    string jobId,
    HttpContext ctx,
    IOptions<PanaOptions> opts,
    AcquisitionWorker worker,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsAcquisitionAllowed(ctx, opts.Value))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    try
    {
        var retried = await worker.RetryJobAsync(
            jobId,
            PanaSecurity.GetTrustedUserId(ctx),
            PanaSecurity.IsTrustedAdmin(ctx),
            ct);
        return retried is null ? Results.NotFound() : Results.Accepted($"/api/v1/acquire/jobs/{retried.JobId}", retried);
    }
    catch (UnauthorizedAccessException)
    {
        return Results.StatusCode(StatusCodes.Status403Forbidden);
    }
}).RequireRateLimiting("mutations");

api.MapGet("/acquire/jobs", async (HttpContext ctx, PanaDatabase db, CancellationToken ct) =>
{
    var isAdmin = PanaSecurity.IsTrustedAdmin(ctx);
    var userId = PanaSecurity.GetTrustedUserId(ctx);
    var jobs = await db.ListJobsAsync(100, ct);

    if (!isAdmin && !string.IsNullOrWhiteSpace(userId))
    {
        jobs = jobs
            .Where(j => string.IsNullOrWhiteSpace(j.RequestedByUserId)
                || string.Equals(j.RequestedByUserId, userId, StringComparison.OrdinalIgnoreCase))
            .ToList();
    }

    return Results.Ok(jobs.Select(AcquisitionWorker.ToDto));
});

api.MapDelete("/acquire/jobs/finished", async (HttpContext ctx, PanaDatabase db, CancellationToken ct) =>
{
    var deleted = await db.ClearFinishedJobsForUserAsync(
        PanaSecurity.GetTrustedUserId(ctx),
        PanaSecurity.IsTrustedAdmin(ctx),
        ct);
    return Results.Ok(new { cleared = deleted });
});

api.MapDelete("/acquire/jobs/{jobId}", async (
    string jobId,
    HttpContext ctx,
    AcquisitionWorker worker,
    CancellationToken ct) =>
{
    try
    {
        var removed = await worker.CancelOrDeleteJobAsync(
            jobId,
            ct,
            PanaSecurity.GetTrustedUserId(ctx),
            PanaSecurity.IsTrustedAdmin(ctx));
        return removed ? Results.Ok(new { deleted = true, jobId }) : Results.NotFound();
    }
    catch (UnauthorizedAccessException)
    {
        return Results.StatusCode(StatusCodes.Status403Forbidden);
    }
});

api.MapDelete("/albums/cache", async (
    string? mbReleaseGroupId,
    string? artist,
    string? album,
    HttpContext ctx,
    PanaDatabase db,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsTrustedAdmin(ctx))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    var removed = await db.DeleteCachedAlbumAsync(mbReleaseGroupId, artist, album, ct);
    return Results.Ok(new { cleared = removed });
});

api.MapPost("/playlists/import", async (
    PlaylistImportRequest request,
    HttpContext ctx,
    IOptions<PanaOptions> opts,
    PlaylistImportService importer,
    CancellationToken ct) =>
{
    var userId = PanaSecurity.GetTrustedUserId(ctx);
    var allowAcquire = PanaSecurity.IsAcquisitionAllowed(ctx, opts.Value);
    try
    {
        var result = await importer.ImportAsync(request, userId, ct, allowAcquisitions: allowAcquire);
        return Results.Ok(result);
    }
    catch (UnauthorizedAccessException)
    {
        return Results.StatusCode(StatusCodes.Status403Forbidden);
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { error = ex.Message });
    }
}).RequireRateLimiting("mutations");

api.MapPost("/playlists/{playlistId}/cover", async (
    string playlistId,
    PlaylistCoverUploadRequest request,
    HttpContext ctx,
    IJellyfinClient jellyfin,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsSafeIdentifier(playlistId))
        return Results.BadRequest(new { error = "Invalid playlist identifier." });

    if (!PanaSecurity.TryDecodeVerifiedJpeg(request?.JpegBase64, maxBytes: 5 * 1024 * 1024, out var jpegBytes))
        return Results.BadRequest(new { error = "Payload must be a valid JPEG image up to 5 MB." });

    var userId = PanaSecurity.GetTrustedUserId(ctx);
    var isAdmin = PanaSecurity.IsTrustedAdmin(ctx);
    if (!isAdmin && string.IsNullOrWhiteSpace(userId))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    var (status, primaryTag) = await jellyfin.UpdatePlaylistCoverAsync(playlistId, userId, isAdmin, jpegBytes, ct);
    return status switch
    {
        PlaylistCoverUpdateResult.Updated => Results.Ok(new { updated = true, primaryImageTag = primaryTag }),
        PlaylistCoverUpdateResult.NotFound => Results.NotFound(new { error = "Playlist not found." }),
        PlaylistCoverUpdateResult.Forbidden => Results.StatusCode(StatusCodes.Status403Forbidden),
        _ => Results.StatusCode(StatusCodes.Status502BadGateway)
    };
}).RequireRateLimiting("mutations");

api.MapGet("/settings/audio", async (PanaDatabase db, IOptions<PanaOptions> opts, CancellationToken ct) =>
{
    var settings = await db.GetAudioSettingsAsync(opts.Value.Audio, ct);
    return Results.Ok(settings);
});

api.MapPut("/settings/audio", async (
    PanaAudioSettingsDto updated,
    HttpContext ctx,
    PanaDatabase db,
    CancellationToken ct) =>
{
    if (!PanaSecurity.IsTrustedAdmin(ctx))
        return Results.StatusCode(StatusCodes.Status403Forbidden);

    var normalizedCodec = PanaSecurity.NormalizeAllowedCodec(updated.TargetCodec);
    var sanitized = updated with
    {
        TargetCodec = normalizedCodec,
        TargetBitrateKbps = Math.Clamp(updated.TargetBitrateKbps, 64, 512)
    };
    await db.SaveAudioSettingsAsync(sanitized, ct);
    return Results.Ok(sanitized);
}).RequireRateLimiting("mutations");

app.Run();

public static class PanaSecurity
{
    private static readonly HashSet<string> AllowedCodecs = new(StringComparer.OrdinalIgnoreCase)
    {
        "opus", "flac", "mp3", "aac", "m4a"
    };

    public static bool ConstantTimeSecretEquals(string? supplied, string? expected)
    {
        if (string.IsNullOrEmpty(supplied) || string.IsNullOrEmpty(expected))
            return false;

        Span<byte> suppliedHash = stackalloc byte[32];
        Span<byte> expectedHash = stackalloc byte[32];
        SHA256.HashData(Encoding.UTF8.GetBytes(supplied), suppliedHash);
        SHA256.HashData(Encoding.UTF8.GetBytes(expected), expectedHash);
        return CryptographicOperations.FixedTimeEquals(suppliedHash, expectedHash);
    }

    public static bool IsTrustedAdmin(HttpContext ctx) =>
        string.Equals(ctx.Request.Headers["X-Jellyfin-Is-Admin"].FirstOrDefault(), "true", StringComparison.OrdinalIgnoreCase);

    public static string? GetTrustedUserId(HttpContext ctx) =>
        ctx.Request.Headers["X-Jellyfin-User-Id"].FirstOrDefault();

    public static bool IsAcquisitionAllowed(HttpContext ctx, PanaOptions opts)
    {
        if (IsTrustedAdmin(ctx)) return true;
        if (!opts.AllowNonAdminAcquisitions) return false;
        var bridgeFlag = ctx.Request.Headers["X-Pana-Allow-NonAdmin-Acquire"].FirstOrDefault();
        if (string.Equals(bridgeFlag, "false", StringComparison.OrdinalIgnoreCase))
            return false;
        return true;
    }

    public static string NormalizeAllowedCodec(string? codec)
    {
        var clean = codec?.Trim().ToLowerInvariant();
        return !string.IsNullOrWhiteSpace(clean) && AllowedCodecs.Contains(clean) ? clean : "opus";
    }

    public static bool IsSafeIdentifier(string? id)
    {
        if (string.IsNullOrWhiteSpace(id) || id.Length > 64) return false;
        foreach (var ch in id)
        {
            if (!char.IsLetterOrDigit(ch) && ch is not '-' and not '_')
                return false;
        }
        return true;
    }

    public static bool TryDecodeVerifiedJpeg(string? base64, int maxBytes, out byte[] jpegBytes)
    {
        jpegBytes = [];
        if (string.IsNullOrWhiteSpace(base64)) return false;

        var trimmed = base64.Trim();
        // Base64 expands by ~4/3; reject oversized strings before allocation
        var maxBase64Chars = ((long)maxBytes * 4 / 3) + 64;
        if (trimmed.Length > maxBase64Chars) return false;

        byte[] decoded;
        try
        {
            decoded = Convert.FromBase64String(trimmed);
        }
        catch (FormatException)
        {
            return false;
        }

        if (decoded.Length < 16 || decoded.Length > maxBytes)
            return false;

        // Verify JPEG SOI + marker (FF D8 FF)
        if (decoded[0] != 0xFF || decoded[1] != 0xD8 || decoded[2] != 0xFF)
            return false;

        jpegBytes = decoded;
        return true;
    }
}

public partial class Program;
