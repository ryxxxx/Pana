using System.Text.Json;
using System.Threading.Channels;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;
using Pana.Server.Data;

namespace Pana.Server.Services;

/// <summary>
/// Background acquisition worker orchestrating paced slskd searches, download polling,
/// optional configurable FFmpeg Opus 160 conversion + TagLibSharp tagging, and targeted
/// Jellyfin 12.4 library refresh.
/// </summary>
public sealed class AcquisitionWorker : BackgroundService
{
    private readonly Channel<string> _queue = Channel.CreateUnbounded<string>();
    private readonly PanaDatabase _db;
    private readonly SlskdClient _slskd;
    private readonly AudioTranscoderService _transcoder;
    private readonly IJellyfinClient _jellyfin;
    private readonly IOptions<PanaOptions> _options;
    private readonly ILogger<AcquisitionWorker> _logger;

    public AcquisitionWorker(
        PanaDatabase db,
        SlskdClient slskd,
        AudioTranscoderService transcoder,
        IJellyfinClient jellyfin,
        IOptions<PanaOptions> options,
        ILogger<AcquisitionWorker> logger)
    {
        _db = db;
        _slskd = slskd;
        _transcoder = transcoder;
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

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.SearchingPeers, 15, "Searching Soulseek peers via slskd", ct: ct);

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
            if (!await _slskd.EnqueueDownloadAsync(best, ct))
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "slskd rejected download enqueue", ct: ct);
                return;
            }

            await _db.UpdateJobStateAsync(
                jobId,
                AcquisitionState.Downloading,
                30,
                $"Downloading from {best.Username}",
                ct: ct);

            var downloadedOk = await WaitForSlskdCompletionAsync(jobId, best, ct);
            if (!downloadedOk) return;

            if (_options.Value.Audio.PostProcessEnabled)
            {
                var localFile = SlskdClient.LocateDownloadedFile(_options.Value.Paths.SlskdDownloads, best.Filename);
                if (localFile is null)
                {
                    await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "Transfer finished in slskd, but file was not found under /downloads", ct: ct);
                    return;
                }

                var audioSettings = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Transcoding, 80, $"Converting to {audioSettings.TargetCodec.ToUpperInvariant()} {audioSettings.TargetBitrateKbps}k", ct: ct);

                var importedPath = await _transcoder.ProcessAndImportAsync(
                    localFile,
                    new TrackTagMetadata(
                        Title: req.Title,
                        Artist: req.Artist,
                        Album: req.AlbumTitle ?? "Singles",
                        DiscNumber: 1,
                        TrackNumber: 0,
                        MusicBrainzReleaseGroupId: req.MusicBrainzReleaseGroupId,
                        MusicBrainzRecordingId: req.MusicBrainzRecordingId),
                    audioSettings,
                    ct);

                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "Scanning new track into Jellyfin", ct: ct);
                await _jellyfin.TriggerLibraryRefreshAsync(Path.GetDirectoryName(importedPath), ct);
            }
            else
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "External slskd post-script active; notifying Jellyfin", ct: ct);
                await _jellyfin.TriggerLibraryRefreshAsync(null, ct);
            }

            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Completed, 100, "Ready on Jellyfin", ct: ct);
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

            var topUser = candidates[0].Username;
            var peerFiles = candidates.Where(c => c.Username == topUser).ToList();
            var enqueued = new List<SlskdCandidate>();
            foreach (var file in peerFiles)
            {
                if (await _slskd.EnqueueDownloadAsync(file, ct)) enqueued.Add(file);
            }

            if (enqueued.Count == 0)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "slskd rejected album download enqueue", ct: ct);
                return;
            }

            await _db.UpdateJobStateAsync(
                jobId,
                AcquisitionState.Downloading,
                30,
                $"Downloading {enqueued.Count} track(s) from {topUser}",
                ct: ct);

            var audioSettings = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);
            string? lastAlbumDir = null;
            int doneCount = 0;

            for (int i = 0; i < enqueued.Count; i++)
            {
                var cand = enqueued[i];
                var ok = await WaitForSlskdCompletionAsync(jobId, cand, ct);
                if (!ok) continue;

                if (_options.Value.Audio.PostProcessEnabled)
                {
                    var localFile = SlskdClient.LocateDownloadedFile(_options.Value.Paths.SlskdDownloads, cand.Filename);
                    if (localFile is not null)
                    {
                        var title = Path.GetFileNameWithoutExtension(localFile);
                        var importedPath = await _transcoder.ProcessAndImportAsync(
                            localFile,
                            new TrackTagMetadata(
                                Title: title,
                                Artist: req.Artist,
                                Album: req.AlbumTitle,
                                DiscNumber: 1,
                                TrackNumber: (uint)(i + 1),
                                MusicBrainzReleaseGroupId: req.MusicBrainzReleaseGroupId,
                                MusicBrainzRecordingId: null),
                            audioSettings,
                            ct);
                        lastAlbumDir = Path.GetDirectoryName(importedPath);
                    }
                }
                doneCount++;
                var pct = 30 + (int)(60.0 * doneCount / enqueued.Count);
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Transcoding, pct, $"Imported {doneCount}/{enqueued.Count} tracks", ct: ct);
            }

            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "Scanning album into Jellyfin", ct: ct);
            await _jellyfin.TriggerLibraryRefreshAsync(lastAlbumDir, ct);
            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Completed, 100, $"Imported {doneCount} track(s)", ct: ct);
        }
    }

    private async Task<bool> WaitForSlskdCompletionAsync(string jobId, SlskdCandidate candidate, CancellationToken ct)
    {
        var deadline = DateTimeOffset.UtcNow.AddMinutes(8);
        while (DateTimeOffset.UtcNow < deadline)
        {
            ct.ThrowIfCancellationRequested();
            var progress = await _slskd.GetTransferProgressAsync(candidate.Username, candidate.Filename, ct);
            if (progress is not null)
            {
                if (progress.IsCompleted) return true;
                if (progress.IsFailed)
                {
                    await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, $"slskd transfer failed ({progress.State})", ct: ct);
                    return false;
                }

                var mappedPct = 30 + (int)(progress.PercentComplete * 0.45);
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Downloading, mappedPct, $"slskd: {progress.State} ({progress.PercentComplete:0}%)", ct: ct);
            }

            await Task.Delay(TimeSpan.FromSeconds(3), ct);
        }

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "Timed out waiting for Soulseek peer transfer", ct: ct);
        return false;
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
