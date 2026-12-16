using System.Collections.Concurrent;
using System.Text.Json;
using System.Threading.Channels;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;
using Pana.Server.Data;

namespace Pana.Server.Services;

/// <summary>
/// Background acquisition worker orchestrating paced slskd searches, download polling,
/// optional configurable FFmpeg Opus 160 conversion + TagLibSharp full metadata/cover/lyrics tagging,
/// automatic Jellyfin playlist appending, and targeted Jellyfin 12.4 library refresh.
/// </summary>
public sealed class AcquisitionWorker : BackgroundService
{
    private readonly Channel<string> _queue = Channel.CreateBounded<string>(
        new BoundedChannelOptions(500) { FullMode = BoundedChannelFullMode.Wait });
    private readonly ConcurrentDictionary<string, CancellationTokenSource> _activeJobCts = new(StringComparer.OrdinalIgnoreCase);
    private readonly PanaDatabase _db;
    private readonly SlskdClient _slskd;
    private readonly AudioTranscoderService _transcoder;
    private readonly IJellyfinClient _jellyfin;
    private readonly LyricsSyncService? _lyrics;
    private readonly IOptions<PanaOptions> _options;
    private readonly ILogger<AcquisitionWorker> _logger;

    public AcquisitionWorker(
        PanaDatabase db,
        SlskdClient slskd,
        AudioTranscoderService transcoder,
        IJellyfinClient jellyfin,
        IOptions<PanaOptions> options,
        ILogger<AcquisitionWorker> logger,
        LyricsSyncService? lyrics = null)
    {
        _db = db;
        _slskd = slskd;
        _transcoder = transcoder;
        _jellyfin = jellyfin;
        _options = options;
        _logger = logger;
        _lyrics = lyrics;
    }

    public async Task<AcquisitionJobDto> EnqueueTrackAsync(AcquireTrackRequest request, CancellationToken ct = default)
    {
        var existing = await _db.FindActiveDuplicateJobAsync(AcquisitionKind.SingleTrack, request.Title, request.Artist, ct);
        if (existing is not null) return ToDto(existing);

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
        var isPartial = request.SpecificMissingTracks is { Count: > 0 };
        var kind = isPartial ? AcquisitionKind.MissingAlbumTracks : AcquisitionKind.FullAlbum;
        var existing = await _db.FindActiveDuplicateJobAsync(kind, request.AlbumTitle, request.Artist, ct);
        if (existing is not null) return ToDto(existing);

        var audio = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);
        var now = DateTimeOffset.UtcNow;
        var entity = new AcquisitionJobEntity(
            JobId: Guid.NewGuid().ToString("N")[..12],
            Kind: kind,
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

    public async Task<AcquisitionJobDto> EnqueueManualCandidateAsync(
        AcquireManualCandidateRequest request,
        CancellationToken ct = default)
    {
        if (request.Files is null || request.Files.Count == 0)
        {
            throw new ArgumentException("At least one candidate file is required.");
        }

        var audio = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);
        var now = DateTimeOffset.UtcNow;
        var entity = new AcquisitionJobEntity(
            JobId: Guid.NewGuid().ToString("N")[..12],
            Kind: request.Kind,
            DisplayTitle: request.Title,
            DisplayArtist: request.Artist,
            PayloadJson: JsonSerializer.Serialize(request),
            State: AcquisitionState.Queued,
            ProgressPercent: 5,
            StatusDetail: $"Queued selected peer {request.Files[0].Username}",
            OutputCodecSummary: audio.KeepOriginalLossless ? "Original Lossless" : $"{audio.TargetCodec.ToUpperInvariant()} {audio.TargetBitrateKbps}k",
            RequestedByUserId: request.RequestedByUserId,
            CreatedAtUtc: now,
            UpdatedAtUtc: now
        );

        await _db.InsertJobAsync(entity, ct);
        await _queue.Writer.WriteAsync(entity.JobId, ct);
        return ToDto(entity);
    }

    public async Task<AcquisitionJobDto?> RetryJobAsync(
        string jobId,
        string? requestingUserId,
        bool isAdmin,
        CancellationToken ct = default)
    {
        var existing = await _db.GetJobAsync(jobId, ct);
        if (existing is null) return null;

        if (!isAdmin
            && !string.IsNullOrWhiteSpace(requestingUserId)
            && !string.IsNullOrWhiteSpace(existing.RequestedByUserId)
            && !string.Equals(existing.RequestedByUserId, requestingUserId, StringComparison.OrdinalIgnoreCase))
        {
            throw new UnauthorizedAccessException("Cannot retry another user's acquisition job.");
        }

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.Queued, 5, "Re-queued for Soulseek search", ct: ct);
        await _queue.Writer.WriteAsync(jobId, ct);
        var updated = await _db.GetJobAsync(jobId, ct);
        return updated is null ? null : ToDto(updated);
    }

    public async Task<bool> CancelOrDeleteJobAsync(
        string jobId,
        CancellationToken ct = default,
        string? requestingUserId = null,
        bool isAdmin = true)
    {
        var existing = await _db.GetJobAsync(jobId, ct);
        if (existing is null) return false;

        if (!isAdmin
            && !string.IsNullOrWhiteSpace(requestingUserId)
            && !string.IsNullOrWhiteSpace(existing.RequestedByUserId)
            && !string.Equals(existing.RequestedByUserId, requestingUserId, StringComparison.OrdinalIgnoreCase))
        {
            throw new UnauthorizedAccessException("Cannot cancel another user's acquisition job.");
        }

        if (_activeJobCts.TryRemove(jobId, out var cts))
        {
            try { await cts.CancelAsync(); } catch { /* ignore */ }
            cts.Dispose();
        }
        return await _db.DeleteJobAsync(jobId, ct);
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        await _db.InitializeAsync(stoppingToken);

        // Resume ALL unfinished jobs (including jobs interrupted mid-search/download/transcode by a container restart)
        var unfinishedJobs = await _db.ListUnfinishedJobsAsync(stoppingToken);
        foreach (var pending in unfinishedJobs)
        {
            if (pending.State != AcquisitionState.Queued)
            {
                await _db.UpdateJobStateAsync(
                    pending.JobId,
                    AcquisitionState.Queued,
                    5,
                    "Resuming after server restart",
                    ct: stoppingToken);
            }
            await _queue.Writer.WriteAsync(pending.JobId, stoppingToken);
        }

        await foreach (var jobId in _queue.Reader.ReadAllAsync(stoppingToken))
        {
            using var linkedCts = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken);
            _activeJobCts[jobId] = linkedCts;
            try
            {
                await ProcessJobAsync(jobId, linkedCts.Token);
            }
            catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
            {
                break;
            }
            catch (OperationCanceledException)
            {
                _logger.LogInformation("Acquisition job {JobId} was cancelled by user", jobId);
            }
            catch (Exception ex)
            {
                _logger.LogError(ex, "Acquisition job {JobId} failed", jobId);
                await _db.UpdateJobStateAsync(
                    jobId,
                    AcquisitionState.Failed,
                    0,
                    SanitizePublicErrorSummary(ex),
                    ct: stoppingToken);
            }
            finally
            {
                _activeJobCts.TryRemove(jobId, out _);
            }
        }
    }

    private static string SanitizePublicErrorSummary(Exception ex)
    {
        return ex switch
        {
            FileNotFoundException => "Downloaded file could not be located on server.",
            InvalidOperationException ioe when ioe.Message.StartsWith("Audio transcoding failed", StringComparison.OrdinalIgnoreCase)
                => "Audio transcoding failed while converting peer file.",
            InvalidOperationException ioe when ioe.Message.Contains("symbolic link", StringComparison.OrdinalIgnoreCase)
                => "Rejected unsafe peer file in downloads folder.",
            HttpRequestException => "Upstream service connection failed during acquisition.",
            _ => "Acquisition failed due to an internal processing error."
        };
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
                "Waiting for slskd configuration",
                ct: ct);
            return;
        }

        var audioSettings = await _db.GetAudioSettingsAsync(_options.Value.Audio, ct);

        // Check if this job was created with an explicit manual peer selection
        if (job.PayloadJson.Contains("\"Files\":", StringComparison.Ordinal) || job.PayloadJson.Contains("\"files\":", StringComparison.Ordinal))
        {
            var manual = JsonSerializer.Deserialize<AcquireManualCandidateRequest>(
                job.PayloadJson,
                new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
            if (manual?.Files is { Count: > 0 })
            {
                await ProcessManualCandidateJobAsync(jobId, manual, audioSettings, ct);
                return;
            }
        }

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.SearchingPeers, 15, "Searching Soulseek peers via slskd", ct: ct);

        if (job.Kind == AcquisitionKind.SingleTrack)
        {
            var req = JsonSerializer.Deserialize<AcquireTrackRequest>(job.PayloadJson);
            if (req is null) return;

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

            var (coverBytes, coverMime) = _lyrics is not null
                ? await _lyrics.TryFetchCoverArtBytesAsync(req.MusicBrainzReleaseGroupId, ct)
                : (null, null);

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
                        m with
                        {
                            AlbumTitle = m.AlbumTitle ?? req.AlbumTitle,
                            Artist = string.IsNullOrWhiteSpace(m.Artist) ? req.Artist : m.Artist,
                            ReleaseYear = m.ReleaseYear ?? req.ReleaseYear
                        },
                        audioSettings,
                        trackNumber: m.TrackNumber is > 0 ? (uint)m.TrackNumber.Value : (uint)(i + 1),
                        updateFailureOnJob: false,
                        coverBytes,
                        coverMime,
                        ct);
                    if (imported is not null)
                    {
                        succeeded++;
                        lastDir = imported == "__external__" ? null : Path.GetDirectoryName(imported);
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
                if (await _slskd.EnqueueDownloadsBatchAsync(folder.Username, folder.Files, ct))
                {
                    enqueued.AddRange(folder.Files);
                    chosenFolder = folder;
                    break;
                }
            }

            if (chosenFolder is null || enqueued.Count == 0)
            {
                await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, "slskd rejected album download across top 3 peers", ct: ct);
                return;
            }

            await DownloadAndImportCandidateFilesAsync(
                jobId,
                chosenFolder.Username,
                enqueued,
                req.Artist,
                req.AlbumTitle,
                req.MusicBrainzReleaseGroupId,
                req.ReleaseYear,
                coverBytes,
                coverMime,
                audioSettings,
                ct);
        }
    }

    private async Task ProcessManualCandidateJobAsync(
        string jobId,
        AcquireManualCandidateRequest req,
        PanaAudioSettingsDto audioSettings,
        CancellationToken ct)
    {
        var candidates = req.Files.Select(f => new SlskdCandidate(
            f.Username, f.Filename, f.SizeBytes, f.BitRate, f.LengthSeconds, f.Score, f.HasFreeSlot, f.UploadSpeed)).ToList();

        var enqueued = new List<SlskdCandidate>();
        foreach (var peerGroup in candidates.GroupBy(c => c.Username, StringComparer.OrdinalIgnoreCase))
        {
            var batch = peerGroup.ToList();
            if (await _slskd.EnqueueDownloadsBatchAsync(peerGroup.Key, batch, ct))
            {
                enqueued.AddRange(batch);
            }
        }

        if (enqueued.Count == 0)
        {
            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, $"Selected peer {candidates[0].Username} rejected download", ct: ct);
            return;
        }

        var (coverBytes, coverMime) = _lyrics is not null
            ? await _lyrics.TryFetchCoverArtBytesAsync(req.MusicBrainzReleaseGroupId, ct)
            : (null, null);

        await DownloadAndImportCandidateFilesAsync(
            jobId,
            enqueued[0].Username,
            enqueued,
            req.Artist,
            req.AlbumTitle ?? req.Title,
            req.MusicBrainzReleaseGroupId,
            req.ReleaseYear,
            coverBytes,
            coverMime,
            audioSettings,
            ct,
            explicitSingleTitle: req.Kind == AcquisitionKind.SingleTrack ? req.Title : null,
            explicitRecordingId: req.MusicBrainzRecordingId,
            explicitIsrc: req.Isrc);
    }

    private async Task DownloadAndImportCandidateFilesAsync(
        string jobId,
        string peerUsername,
        IReadOnlyList<SlskdCandidate> enqueued,
        string artist,
        string albumTitle,
        string? mbReleaseGroupId,
        int? releaseYear,
        byte[]? coverBytes,
        string? coverMime,
        PanaAudioSettingsDto audioSettings,
        CancellationToken ct,
        string? explicitSingleTitle = null,
        string? explicitRecordingId = null,
        string? explicitIsrc = null)
    {
        await _db.UpdateJobStateAsync(
            jobId,
            AcquisitionState.Downloading,
            30,
            $"Downloading {enqueued.Count} track(s) from {peerUsername}",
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
                    var title = explicitSingleTitle ?? CleanTrackTitleFromFilename(Path.GetFileNameWithoutExtension(localFile));
                    var fetchedLyrics = (_options.Value.Audio.EnableLyricsFetch && _lyrics is not null)
                        ? await _lyrics.TryFetchRawLyricsAsync(title, artist, albumTitle, cand.LengthSeconds.HasValue ? cand.LengthSeconds.Value * 1000 : null, ct)
                        : null;

                    var importedPath = await _transcoder.ProcessAndImportAsync(
                        localFile,
                        new TrackTagMetadata(
                            Title: title,
                            Artist: artist,
                            Album: albumTitle,
                            DiscNumber: 1,
                            TrackNumber: explicitSingleTitle is not null ? 0u : (uint)(i + 1),
                            MusicBrainzReleaseGroupId: mbReleaseGroupId,
                            MusicBrainzRecordingId: explicitRecordingId,
                            ReleaseYear: releaseYear is > 0 ? (uint)releaseYear.Value : null,
                            Isrc: explicitIsrc,
                            CoverArtBytes: coverBytes,
                            CoverArtMimeType: coverMime,
                            EmbeddedLyrics: fetchedLyrics?.PlainText,
                            SyncedLrcContent: fetchedLyrics?.SyncedLrc),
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
            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Failed, 0, $"Peer {peerUsername} failed to transfer tracks", ct: ct);
            return;
        }

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "Scanning into Jellyfin", ct: ct);
        await _jellyfin.TriggerLibraryRefreshAsync(lastAlbumDir, ct);
        await _db.UpdateJobStateAsync(jobId, AcquisitionState.Completed, 100, $"Imported {doneCount} track(s)", ct: ct);
    }

    private static string CleanTrackTitleFromFilename(string rawName)
    {
        var trimmed = rawName.Trim();
        int idx = 0;
        while (idx < trimmed.Length && (char.IsDigit(trimmed[idx]) || trimmed[idx] is '-' or '.' or ' ' or '_'))
        {
            idx++;
        }
        var candidate = idx > 0 && idx < trimmed.Length ? trimmed[idx..].Trim() : trimmed;
        return string.IsNullOrWhiteSpace(candidate) ? trimmed : candidate;
    }

    private async Task<bool> AcquireSingleTrackWithFallbackAsync(
        string jobId,
        AcquireTrackRequest req,
        PanaAudioSettingsDto audioSettings,
        CancellationToken ct)
    {
        var (coverBytes, coverMime) = _lyrics is not null
            ? await _lyrics.TryFetchCoverArtBytesAsync(req.MusicBrainzReleaseGroupId, ct)
            : (null, null);

        var resolvedTrackNum = req.TrackNumber is > 0 ? (uint)req.TrackNumber.Value : 0u;
        var importedPath = await TryAcquireTrackFileAsync(jobId, req, audioSettings, trackNumber: resolvedTrackNum, updateFailureOnJob: true, coverBytes, coverMime, ct);
        if (importedPath is null) return false;

        await _db.UpdateJobStateAsync(jobId, AcquisitionState.Importing, 95, "Scanning new track into Jellyfin", ct: ct);
        await _jellyfin.TriggerLibraryRefreshAsync(
            importedPath == "__external__" ? null : Path.GetDirectoryName(importedPath),
            ct);

        if (!string.IsNullOrWhiteSpace(req.TargetJellyfinPlaylistId) && _jellyfin.IsConfigured)
        {
            await TryAppendImportedTrackToJellyfinPlaylistAsync(req, ct);
        }

        return true;
    }

    private async Task TryAppendImportedTrackToJellyfinPlaylistAsync(AcquireTrackRequest req, CancellationToken ct)
    {
        for (int attempt = 0; attempt < 3; attempt++)
        {
            await Task.Delay(TimeSpan.FromMilliseconds(1500 + attempt * 1500), ct);
            var matches = await _jellyfin.SearchOwnedTracksAsync(req.Title, ct);
            var hit = matches.FirstOrDefault(m =>
                PanaDatabase.NormalizeKey(m.Title) == PanaDatabase.NormalizeKey(req.Title)
                && (string.IsNullOrWhiteSpace(req.Artist)
                    || PanaDatabase.NormalizeKey(m.Artist).Contains(PanaDatabase.NormalizeKey(req.Artist))));
            if (hit is not null)
            {
                await _jellyfin.AddItemsToPlaylistAsync(req.TargetJellyfinPlaylistId!, req.RequestedByUserId, [hit.ItemId], ct);
                return;
            }
        }
    }

    private async Task<string?> TryAcquireTrackFileAsync(
        string jobId,
        AcquireTrackRequest req,
        PanaAudioSettingsDto audioSettings,
        uint trackNumber,
        bool updateFailureOnJob,
        byte[]? coverBytes,
        string? coverMime,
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
                lastReason = $"File from {cand.Username} not found in downloads directory";
                continue;
            }

            await _db.UpdateJobStateAsync(jobId, AcquisitionState.Transcoding, 80, $"Converting to {audioSettings.TargetCodec.ToUpperInvariant()} {audioSettings.TargetBitrateKbps}k", ct: ct);

            var fetchedLyrics = (_options.Value.Audio.EnableLyricsFetch && _lyrics is not null)
                ? await _lyrics.TryFetchRawLyricsAsync(req.Title, req.Artist, req.AlbumTitle, req.DurationMs, ct)
                : null;

            return await _transcoder.ProcessAndImportAsync(
                localFile,
                new TrackTagMetadata(
                    Title: req.Title,
                    Artist: req.Artist,
                    Album: req.AlbumTitle ?? "Singles",
                    DiscNumber: req.DiscNumber is > 0 ? (uint)req.DiscNumber.Value : 1u,
                    TrackNumber: trackNumber,
                    MusicBrainzReleaseGroupId: req.MusicBrainzReleaseGroupId,
                    MusicBrainzRecordingId: req.MusicBrainzRecordingId,
                    ReleaseYear: req.ReleaseYear is > 0 ? (uint)req.ReleaseYear.Value : null,
                    Isrc: req.Isrc,
                    CoverArtBytes: coverBytes,
                    CoverArtMimeType: coverMime,
                    EmbeddedLyrics: fetchedLyrics?.PlainText,
                    SyncedLrcContent: fetchedLyrics?.SyncedLrc),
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
