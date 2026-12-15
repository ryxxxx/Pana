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
builder.Services.AddHttpClient<PlaylistImportService>();
builder.Services.AddSingleton<PartialAlbumService>();
builder.Services.AddSingleton<AudioTranscoderService>();
builder.Services.AddSingleton<AcquisitionWorker>();
builder.Services.AddHostedService(sp => sp.GetRequiredService<AcquisitionWorker>());

var app = builder.Build();

// Initialize SQLite schema on startup
await app.Services.GetRequiredService<PanaDatabase>().InitializeAsync();

// Enforce shared internal secret so only Jellyfin's Pana Connect plugin can invoke /api/v1/*
app.Use(async (context, next) =>
{
    if (context.Request.Path.StartsWithSegments("/api/v1"))
    {
        var opts = context.RequestServices.GetRequiredService<IOptions<PanaOptions>>().Value;
        if (!string.IsNullOrWhiteSpace(opts.InternalApiSecret))
        {
            var supplied = context.Request.Headers["X-Pana-Internal-Secret"].FirstOrDefault();
            if (!string.Equals(supplied, opts.InternalApiSecret, StringComparison.Ordinal))
            {
                context.Response.StatusCode = StatusCodes.Status401Unauthorized;
                await context.Response.WriteAsJsonAsync(new { error = "Invalid or missing X-Pana-Internal-Secret." });
                return;
            }
        }
    }
    await next();
});

var api = app.MapGroup("/api/v1");

api.MapGet("/health", async (
    PanaDatabase db,
    SlskdClient slskd,
    IOptions<PanaOptions> opts,
    CancellationToken ct) =>
{
    var audio = await db.GetAudioSettingsAsync(opts.Value.Audio, ct);
    var cachedAlbums = await db.GetCachedAlbumCountAsync(ct);
    var jobs = await db.ListJobsAsync(100, ct);
    var activeJobs = jobs.Count(j => j.State is not AcquisitionState.Completed and not AcquisitionState.Failed);

    return Results.Ok(new PanaHealthDto(
        Service: "pana",
        Version: "1.0.0",
        SlskdConfigured: slskd.IsConfigured,
        SlskdReachable: await slskd.CheckHealthAsync(ct),
        AudioDefaults: audio,
        CachedAlbumsCount: cachedAlbums,
        ActiveJobsCount: activeJobs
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
    PartialAlbumService partialAlbums,
    CancellationToken ct) =>
{
    var resolved = await partialAlbums.ResolvePartialAlbumAsync(jellyfinAlbumId, mbReleaseGroupId, artist, album, ct);
    return resolved is null ? Results.NotFound(new { error = "Album could not be resolved." }) : Results.Ok(resolved);
});

api.MapPost("/acquire/track", async (
    AcquireTrackRequest request,
    HttpContext ctx,
    AcquisitionWorker worker,
    CancellationToken ct) =>
{
    var userId = ctx.Request.Headers["X-Jellyfin-User-Id"].FirstOrDefault() ?? request.RequestedByUserId;
    var job = await worker.EnqueueTrackAsync(request with { RequestedByUserId = userId }, ct);
    return Results.Accepted($"/api/v1/acquire/jobs/{job.JobId}", job);
});

api.MapPost("/acquire/album", async (
    AcquireAlbumRequest request,
    HttpContext ctx,
    AcquisitionWorker worker,
    CancellationToken ct) =>
{
    var userId = ctx.Request.Headers["X-Jellyfin-User-Id"].FirstOrDefault() ?? request.RequestedByUserId;
    var job = await worker.EnqueueAlbumAsync(request with { RequestedByUserId = userId }, ct);
    return Results.Accepted($"/api/v1/acquire/jobs/{job.JobId}", job);
});

api.MapGet("/acquire/jobs", async (PanaDatabase db, CancellationToken ct) =>
{
    var jobs = await db.ListJobsAsync(100, ct);
    return Results.Ok(jobs.Select(AcquisitionWorker.ToDto));
});

api.MapPost("/playlists/import", async (
    PlaylistImportRequest request,
    HttpContext ctx,
    PlaylistImportService importer,
    CancellationToken ct) =>
{
    var userId = ctx.Request.Headers["X-Jellyfin-User-Id"].FirstOrDefault();
    try
    {
        var result = await importer.ImportAsync(request, userId, ct);
        return Results.Ok(result);
    }
    catch (ArgumentException ex)
    {
        return Results.BadRequest(new { error = ex.Message });
    }
});

api.MapGet("/settings/audio", async (PanaDatabase db, IOptions<PanaOptions> opts, CancellationToken ct) =>
{
    var settings = await db.GetAudioSettingsAsync(opts.Value.Audio, ct);
    return Results.Ok(settings);
});

api.MapPut("/settings/audio", async (PanaAudioSettingsDto updated, PanaDatabase db, CancellationToken ct) =>
{
    var sanitized = updated with
    {
        TargetCodec = string.IsNullOrWhiteSpace(updated.TargetCodec) ? "opus" : updated.TargetCodec.Trim().ToLowerInvariant(),
        TargetBitrateKbps = Math.Clamp(updated.TargetBitrateKbps, 64, 512)
    };
    await db.SaveAudioSettingsAsync(sanitized, ct);
    return Results.Ok(sanitized);
});

app.Run();

public partial class Program;
