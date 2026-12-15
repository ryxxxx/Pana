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

        // Resume any pending Queued jobs persisted before container restart
        var existingJobs = await _db.ListJobsAsync(100, stoppingToken);
        foreach (var pending in existingJobs.Where(j => j.State == AcquisitionState.Queued).Reverse())
        {
            await _queue.Writer.WriteAsync(pending.JobId, stoppingToken);
        }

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

    internal async Task ProcessJobAsync(string jobId, CancellationToken ct)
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

            var audioSettings = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);
            var ok = await AcquireSingleTrackWithFallbackAsync(jobId, req, audioSettings, ct);
            if (ok)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Completed, 100, "Ready on Jellyfin", ct: ct);
            }
        }
        else
        {
            var req = JsonSerializer.Deserialize<AcquireAlbumRequest>(job.PayloadJson);
            if (req is null) return;

            var audioSettings = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);

            // Partial album with explicit missing tracks -> acquire each missing track with 3-peer fallback
            if (req.SpecificMissingTracks is { Count: > 0 } missingList)
            {
                int succeeded = 0;
                string? lastDir = null;
                for (int i = 0; i < missingList.Count; i++)
                {
                    var m = missingList[i];
                    var pct = 15 + (int)(75.0 * i / missingList.Count);
                    await _db.UpdateJobStateAsync(jobId, AcquisitionState.SearchingPeers, pct, $"Searching ({i + 1}/{missingList.Count}): {m.Title}", ct: ct);

                    var imported = await TryAcquireTrackFileAsync(
                        jobId,
                        m with { AlbumTitle = m.AlbumTitle ?? req.AlbumTitle, Artist = string.IsNullOrWhiteSpace(m.Artist) ? req.Artist : m.Artist },
                        audioSettings,
                        trackNumber: (uint)(i + 1),
                        updateFailureOnJob: false,
                        ct);
                    if (imported is not null)
                    {
                        succeeded++;
                        lastDir = Path.GetDirectoryName(imported);
                    }
                }

                if (succeeded == 0)
                {
                    await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "Could not acquire any missing tracks from Soulseek", ct: ct);
                    return;
                }

                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "Scanning new tracks into Jellyfin", ct: ct);
                await _jellyfin.TriggerLibraryRefreshAsync(lastDir, ct);
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Completed, 100, $"Imported {succeeded}/{missingList.Count} missing track(s)", ct: ct);
                return;
            }

            // Full album request -> group by (Username, Folder) to grab complete album from a single peer, with fallback
            var query = $"{req.Artist} {req.AlbumTitle}";
            var folders = await _slskd.SearchAlbumFoldersAsync(query, null, ct);
            if (folders.Count == 0)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "No matching album folders found on Soulseek", ct: ct);
                return;
            }

            SlskdAlbumFolder? chosenFolder = null;
            var enqueued = new List<SlskdCandidate>();
            foreach (var folder in folders.Take(3))
            {
                enqueued.Clear();
                foreach (var file in folder.Files)
                {
                    if (await _slskd.EnqueueDownloadAsync(file, ct)) enqueued.Add(file);
                }
                if (enqueued.Count > 0)
                {
                    chosenFolder = folder;
                    break;
                }
            }

            if (chosenFolder is null || enqueued.Count == 0)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "slskd rejected album download across top 3 peers", ct: ct);
                return;
            }

            await _db.UpdateJobStateAsync(
                jobId,
                AcquisitionState.Downloading,
                30,
                $"Downloading {enqueued.Count} track(s) from {chosenFolder.Username}",
                ct: ct);

            string? lastAlbumDir = null;
            int doneCount = 0;

            for (int i = 0; i < enqueued.Count; i++)
            {
                var cand = enqueued[i];
                var ok = await WaitForSlskdCompletionAsync(jobId, cand, updateFailureOnJob: false, ct);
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

            if (doneCount == 0)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, $"Peer {chosenFolder.Username} failed to transfer album tracks", ct: ct);
                return;
            }

            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "Scanning album into Jellyfin", ct: ct);
            await _jellyfin.TriggerLibraryRefreshAsync(lastAlbumDir, ct);
            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Completed, 100, $"Imported {doneCount} track(s)", ct: ct);
        }
    }

    private async Task<bool> AcquireSingleTrackWithFallbackAsync(
        string jobId,
        AcquireTrackRequest req,
        PanaAudioSettingsDto audioSettings,
        CancellationToken ct)
    {
        var importedPath = await TryAcquireTrackFileAsync(jobId, req, audioSettings, trackNumber: 0, updateFailureOnJob: true, ct);
        if (importedPath is null) return false;

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "Scanning new track into Jellyfin", ct: ct);
        await _jellyfin.TriggerLibraryRefreshAsync(
            importedPath == "__external__" ? null : Path.GetDirectoryName(importedPath),
            ct);
        return true;
    }

    private async Task<string?> TryAcquireTrackFileAsync(
        string jobId,
        AcquireTrackRequest req,
        PanaAudioSettingsDto audioSettings,
        uint trackNumber,
        bool updateFailureOnJob,
        CancellationToken ct)
    {
        var query = $"{req.Artist} {req.Title}";
        var candidates = await _slskd.SearchAndScoreCandidatesAsync(query, req.DurationMs, ct);
        if (candidates.Count == 0)
        {
            if (updateFailureOnJob)
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "No high-quality Soulseek peers matched", ct: ct);
            return null;
        }

        string lastReason = "All candidate peers failed";
        foreach (var cand in candidates.Take(3))
        {
            if (!await _slskd.EnqueueDownloadAsync(cand, ct))
            {
                lastReason = $"Peer {cand.Username} rejected enqueue";
                continue;
            }

            await _db.UpdateJobStateAsync(
                jobId,
                AcquisitionState.Downloading,
                30,
                $"Downloading from {cand.Username}",
                ct: ct);

            var downloadedOk = await WaitForSlskdCompletionAsync(jobId, cand, updateFailureOnJob: false, ct);
            if (!downloadedOk)
            {
                lastReason = $"Peer {cand.Username} transfer failed";
                continue;
            }

            if (!_options.Value.Audio.PostProcessEnabled)
            {
                return "__external__";
            }

            var localFile = SlskdClient.LocateDownloadedFile(_options.Value.Paths.SlskdDownloads, cand.Filename);
            if (localFile is null)
            {
                lastReason = $"File from {cand.Username} not found under /downloads";
                continue;
            }

            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Transcoding, 80, $"Converting to {audioSettings.TargetCodec.ToUpperInvariant()} {audioSettings.TargetBitrateKbps}k", ct: ct);

            return await _transcoder.ProcessAndImportAsync(
                localFile,
                new TrackTagMetadata(
                    Title: req.Title,
                    Artist: req.Artist,
                    Album: req.AlbumTitle ?? "Singles",
                    DiscNumber: 1,
                    TrackNumber: trackNumber,
                    MusicBrainzReleaseGroupId: req.MusicBrainzReleaseGroupId,
                    MusicBrainzRecordingId: req.MusicBrainzRecordingId),
                audioSettings,
                ct);
        }

        if (updateFailureOnJob)
            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, lastReason, ct: ct);
        return null;
    }

    private async Task<bool> WaitForSlskdCompletionAsync(string jobId, SlskdCandidate candidate, bool updateFailureOnJob, CancellationToken ct)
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
                    if (updateFailureOnJob)
                        await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, $"slskd transfer failed ({progress.State})", ct: ct);
                    return false;
                }

                var mappedPct = 30 + (int)(progress.PercentComplete * 0.45);
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Downloading, mappedPct, $"slskd: {progress.State} ({progress.PercentComplete:0}%)", ct: ct);
            }

            await Task.Delay(TimeSpan.FromSeconds(3), ct);
        }

        if (updateFailureOnJob)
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
