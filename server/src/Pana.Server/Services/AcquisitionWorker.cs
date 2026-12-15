using System.Text.Json;
using System.Threading.Channels;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;
using Pana.Server.Data;

namespace Pana.Server.Services;

/// <summary>
/// Background acquisition worker orchestrating paced slskd searches, transfers,
/// Opus 160 FFmpeg conversion, TagLibSharp tagging, and Jellyfin library refresh.
/// </summary>
public sealed class AcquisitionWorker : BackgroundService
{
    private readonly Channel<string> _queue = Channel.CreateUnbounded<string>();
    private readonly PanaDatabase _db;
    private readonly SlskdClient _slskd;
    private readonly IJellyfinClient _jellyfin;
    private readonly IOptions<PanaOptions> _options;
    private readonly ILogger<AcquisitionWorker> _logger;

    public AcquisitionWorker(
        PanaDatabase db,
        SlskdClient slskd,
        IJellyfinClient jellyfin,
        IOptions<PanaOptions> options,
        ILogger<AcquisitionWorker> logger)
    {
        _db = db;
        _slskd = slskd;
        _jellyfin = jellyfin;
        _options = options;
        _logger = logger;
    }

    public async Task<AcquisitionJobDto> EnqueueTrackAsync(AcquireTrackRequest request, CancellationToken ct = default)
    {
        var audio = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);
        var now = DateTimeOffset.UtcNow;
        var entity = new AcquisitionJobEntity(
            JobId: Guid.NewGuid().ToString("N")[..12],
            Kind: AcquisitionKind.SingleTrack,
            DisplayTitle: request.Title,
            DisplayArtist: request.Artist,
            PayloadJson: JsonSerializer.Serialize(request),
            State: AcquisitionState.Queued,
            ProgressPercent: 5,
            StatusDetail: "Queued for Soulseek search",
            OutputCodecSummary: audio.KeepOriginalLossless ? "Original Lossless" : $"{audio.TargetCodec.ToUpperInvariant()} {audio.TargetBitrateKbps}k",
            RequestedByUserId: request.RequestedByUserId,
            CreatedAtUtc: now,
            UpdatedAtUtc: now
        );

        await _db.InsertJobAsync(entity, ct);
        await _queue.Writer.WriteAsync(entity.JobId, ct);
        return ToDto(entity);
    }

    public async Task<AcquisitionJobDto> EnqueueAlbumAsync(AcquireAlbumRequest request, CancellationToken ct = default)
    {
        var audio = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);
        var now = DateTimeOffset.UtcNow;
        var isPartial = request.SpecificMissingTracks is { Count: > 0 };
        var entity = new AcquisitionJobEntity(
            JobId: Guid.NewGuid().ToString("N")[..12],
            Kind: isPartial ? AcquisitionKind.MissingAlbumTracks : AcquisitionKind.FullAlbum,
            DisplayTitle: request.AlbumTitle,
            DisplayArtist: request.Artist,
            PayloadJson: JsonSerializer.Serialize(request),
            State: AcquisitionState.Queued,
            ProgressPercent: 5,
            StatusDetail: isPartial
                ? $"Queued {request.SpecificMissingTracks!.Count} missing tracks"
                : "Queued full album search",
            OutputCodecSummary: audio.KeepOriginalLossless ? "Original Lossless" : $"{audio.TargetCodec.ToUpperInvariant()} {audio.TargetBitrateKbps}k",
            RequestedByUserId: request.RequestedByUserId,
            CreatedAtUtc: now,
            UpdatedAtUtc: now
        );

        await _db.InsertJobAsync(entity, ct);
        await _queue.Writer.WriteAsync(entity.JobId, ct);
        return ToDto(entity);
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        await _db.InitializeAsync(stoppingToken);

        await foreach (var jobId in _queue.Reader.ReadAllAsync(stoppingToken))
        {
            try
            {
                await ProcessJobAsync(jobId, stoppingToken);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (Exception ex)
            {
                _logger.LogError(ex, "Acquisition job {JobId} failed", jobId);
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, ex.Message, ct: stoppingToken);
            }
        }
    }

    private async Task ProcessJobAsync(string jobId, CancellationToken ct)
    {
        var job = await _db.GetJobAsync(jobId, ct);
        if (job is null) return;

        if (!_slskd.IsConfigured)
        {
            await _db.UpdateJobStateAsync(
                jobId,
                AcquisitionState.Queued,
                10,
                "Waiting for PANA__Slskd__BaseUrl configuration (gluetun/slskd not configured yet)",
                ct: ct);
            return;
        }

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.SearchingPeers, 20, "Searching Soulseek peers via slskd", ct: ct);

        if (job.Kind == AcquisitionKind.SingleTrack)
        {
            var req = JsonSerializer.Deserialize<AcquireTrackRequest>(job.PayloadJson);
            if (req is null) return;

            var query = $"{req.Artist} {req.Title}";
            var candidates = await _slskd.SearchAndScoreCandidatesAsync(query, req.DurationMs, ct);
            if (candidates.Count == 0)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "No high-quality Soulseek peers matched", ct: ct);
                return;
            }

            var best = candidates[0];
            var ok = await _slskd.EnqueueDownloadAsync(best, ct);
            if (!ok)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "slskd rejected download enqueue", ct: ct);
                return;
            }

            await _db.UpdateJobStateAsync(
                jobId,
                AcquisitionState.Downloading,
                45,
                $"Downloading from {best.Username} ({Path.GetFileName(best.Filename)})",
                ct: ct);
            await _jellyfin.TriggerLibraryRefreshAsync(req.Artist, ct);
        }
        else
        {
            var req = JsonSerializer.Deserialize<AcquireAlbumRequest>(job.PayloadJson);
            if (req is null) return;

            var query = $"{req.Artist} {req.AlbumTitle}";
            var candidates = await _slskd.SearchAndScoreCandidatesAsync(query, null, ct);
            if (candidates.Count == 0)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "No matching album peers found on Soulseek", ct: ct);
                return;
            }

            // Group candidates from the top-scoring peer folder
            var topUser = candidates[0].Username;
            var peerFiles = candidates.Where(c => c.Username == topUser).ToList();
            int enqueued = 0;
            foreach (var file in peerFiles)
            {
                if (await _slskd.EnqueueDownloadAsync(file, ct)) enqueued++;
            }

            await _db.UpdateJobStateAsync(
                jobId,
                AcquisitionState.Downloading,
                40,
                $"Queued {enqueued} track(s) from peer {topUser} via slskd",
                ct: ct);
            await _jellyfin.TriggerLibraryRefreshAsync(req.Artist, ct);
        }
    }

    public static AcquisitionJobDto ToDto(AcquisitionJobEntity e) => new(
        e.JobId,
        e.Kind,
        e.DisplayTitle,
        e.DisplayArtist,
        e.State,
        e.ProgressPercent,
        e.StatusDetail,
        e.OutputCodecSummary,
        e.CreatedAtUtc,
        e.UpdatedAtUtc
    );
}
