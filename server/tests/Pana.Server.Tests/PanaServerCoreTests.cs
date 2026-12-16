using System.Net;
using System.Text;
using Jellyfin.Plugin.PanaConnect.Api;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;
using Pana.Server.Data;
using Pana.Server.Services;
using Xunit;

namespace Pana.Server.Tests;

public sealed class PanaServerCoreTests
{
    [Fact]
    public void PartialAlbumMerge_MarksOwnedAndGrayedOutMissingTracksAccurately()
    {
        var canonical = new CachedAlbumRecord(
            CacheKey: PanaDatabase.BuildAlbumCacheKey("Daft Punk", "Random Access Memories"),
            MusicBrainzReleaseGroupId: "rg-ram-2013",
            MusicBrainzReleaseId: "rel-ram-2013",
            Title: "Random Access Memories",
            Artist: "Daft Punk",
            ReleaseYear: 2013,
            CoverUrl: "https://coverartarchive.org/release-group/rg-ram-2013/front-500",
            Tracks:
            [
                new CachedAlbumTrack(1, 1, "Give Life Back to Music", "Daft Punk", 275000, "mb-1", null),
                new CachedAlbumTrack(1, 2, "The Game of Love", "Daft Punk", 322000, "mb-2", null),
                new CachedAlbumTrack(1, 8, "Get Lucky", "Daft Punk", 369000, "mb-8", null)
            ],
            UpdatedAtUtc: DateTimeOffset.UtcNow
        );

        var owned = new List<JellyfinOwnedTrack>
        {
            new("jf-1", "Give Life Back to Music", "Daft Punk", "Random Access Memories", "jf-alb", 1, 1, 2750000000L, "mb-1", "rg-ram-2013"),
            new("jf-8", "Get Lucky", "Daft Punk", "Random Access Memories", "jf-alb", 1, 8, 3690000000L, null, "rg-ram-2013")
        };

        var merged = PartialAlbumService.MergeCanonicalWithOwned("jf-alb", canonical, owned, [], fromCache: true);

        Assert.Equal(3, merged.TotalTrackCount);
        Assert.Equal(2, merged.OwnedTrackCount);
        Assert.True(merged.FromCache);
        Assert.True(merged.Tracks[0].IsAvailableOnJellyfin);
        Assert.False(merged.Tracks[1].IsAvailableOnJellyfin);
        Assert.Equal(AcquisitionState.NotRequested, merged.Tracks[1].AcquisitionState);
        Assert.True(merged.Tracks[2].IsAvailableOnJellyfin);
        Assert.Equal("jf-8", merged.Tracks[2].JellyfinItemId);
    }

    [Fact]
    public void SlskdCandidateScoring_PrefersLosslessAndRejectsDurationMismatch()
    {
        var flac = SlskdClient.ScoreCandidate("08 - Get Lucky.flac", null, 369, 369000, true, 1_200_000);
        var mp3High = SlskdClient.ScoreCandidate("08 - Get Lucky.mp3", 320, 369, 369000, true, 1_200_000);
        var badRip = SlskdClient.ScoreCandidate("08 - Get Lucky.mp3", 128, 369, 369000, true, 1_200_000);
        var wrongLength = SlskdClient.ScoreCandidate("08 - Get Lucky (Radio Edit).flac", null, 248, 369000, true, 1_200_000);

        Assert.True(flac > mp3High);
        Assert.Equal(0, badRip);
        Assert.Equal(0, wrongLength);
    }

    [Fact]
    public void AudioTranscoder_BuildsIsolatedArgumentListWithProtocolWhitelist()
    {
        var argList = AudioTranscoderService.BuildFfmpegArgumentList(
            "/downloads/song\" -f lavfi.flac",
            "/music/song.opus",
            new PanaAudioSettingsDto("opus", 160, false));

        Assert.Contains("-protocol_whitelist", argList);
        Assert.Contains("file,pipe", argList);
        Assert.Contains("file:/downloads/song\" -f lavfi.flac", argList);
        Assert.Contains("libopus", argList);
        Assert.Contains("160k", argList);
        Assert.DoesNotContain("-f", argList);
    }

    [Fact]
    public void Security_SanitizePathSegmentAndContainment_BlockLinuxTraversalAndQuotes()
    {
        Assert.Equal("Unknown", AudioTranscoderService.SanitizePathSegment(".."));
        Assert.Equal("Unknown", AudioTranscoderService.SanitizePathSegment("."));
        Assert.Equal("Unknown", AudioTranscoderService.SanitizePathSegment("..."));

        var quoteCleaned = AudioTranscoderService.SanitizePathSegment("Track\" -o /etc/passwd");
        Assert.DoesNotContain("\"", quoteCleaned);
        Assert.DoesNotContain("/", quoteCleaned);

        var root = Path.Combine(Path.GetTempPath(), "pana_root_check");
        Assert.Throws<InvalidOperationException>(() =>
            AudioTranscoderService.EnsurePathWithinRoot(root, Path.Combine(root, "..", "outside.opus")));
    }

    [Fact]
    public void Security_SlskdLocateDownloadedFile_BlocksTraversalAndWildcards()
    {
        var tempRoot = Path.Combine(Path.GetTempPath(), $"pana_dl_{Guid.NewGuid():N}");
        var siblingSecret = Path.Combine(Path.GetTempPath(), $"pana_secret_{Guid.NewGuid():N}.flac");
        Directory.CreateDirectory(tempRoot);
        var validSub = Path.Combine(tempRoot, "AlbumDir");
        Directory.CreateDirectory(validSub);
        var validFile = Path.Combine(validSub, "01 - Valid.flac");
        File.WriteAllText(validFile, "audio");
        File.WriteAllText(siblingSecret, "secret");

        try
        {
            // Wildcard `*` must NOT match 01 - Valid.flac
            Assert.Null(SlskdClient.LocateDownloadedFile(tempRoot, "AlbumDir/*.flac"));
            // Parent traversal `..` must NOT escape downloadsRoot
            Assert.Null(SlskdClient.LocateDownloadedFile(tempRoot, $"../{Path.GetFileName(siblingSecret)}"));
            // Legitimate peer file resolves cleanly
            Assert.Equal(validFile, SlskdClient.LocateDownloadedFile(tempRoot, @"RemoteUser\AlbumDir\01 - Valid.flac"));
        }
        finally
        {
            if (Directory.Exists(tempRoot)) Directory.Delete(tempRoot, recursive: true);
            if (File.Exists(siblingSecret)) File.Delete(siblingSecret);
        }
    }

    [Theory]
    [InlineData("http://gluetun:5030/api/v0/application?x=music.apple.com/")]
    [InlineData("https://169.254.169.254/latest/meta-data/?music.apple.com/")]
    [InlineData("http://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")]
    [InlineData("https://open.spotify.com:8443/playlist/37i9dQZF1DXcBWIGoYBM5M")]
    [InlineData("https://user:pass@music.apple.com/us/playlist/replay/pl.u-123")]
    [InlineData("https://evil-spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")]
    public void Security_PlaylistUriValidator_RejectsSsrfAndCleartextUrls(string maliciousUrl)
    {
        Assert.False(PlaylistImportService.TryValidatePlaylistUri(maliciousUrl, out _, out _));
        Assert.Equal("unknown", PlaylistImportService.DetectPlatform(maliciousUrl));
    }

    [Fact]
    public void Security_PanaConnectRouteNormalizer_BlocksDotSegmentsAndEncodedSlashes()
    {
        Assert.False(PanaConnectController.TryNormalizeApiSubpath("search/../acquire/track", "/PanaConnect/search/../acquire/track", out _));
        Assert.False(PanaConnectController.TryNormalizeApiSubpath("../../etc/passwd", "/PanaConnect/../../etc/passwd", out _));
        Assert.False(PanaConnectController.TryNormalizeApiSubpath("acquire/track", "/PanaConnect/%2e%2e/acquire/track", out _));
        Assert.False(PanaConnectController.TryNormalizeApiSubpath(@"search\..\acquire", @"/PanaConnect/search\..\acquire", out _));

        Assert.True(PanaConnectController.TryNormalizeApiSubpath("/acquire/jobs/abc123", "/PanaConnect/acquire/jobs/abc123", out var clean));
        Assert.Equal("acquire/jobs/abc123", clean);
    }

    [Fact]
    public void Security_ConstantTimeSecretEquals_ValidatesAccurately()
    {
        Assert.True(PanaSecurity.ConstantTimeSecretEquals("super-secret-value-123", "super-secret-value-123"));
        Assert.False(PanaSecurity.ConstantTimeSecretEquals("super-secret-value-123", "super-secret-value-124"));
        Assert.False(PanaSecurity.ConstantTimeSecretEquals("", "super-secret-value-123"));
        Assert.False(PanaSecurity.ConstantTimeSecretEquals(null, "super-secret-value-123"));
    }

    [Fact]
    public void PlaylistParser_ExtractsMultiPlatformUrlsSpotifyEmbedAndM3u8()
    {
        Assert.Equal("spotify", PlaylistImportService.DetectPlatform("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"));
        Assert.Equal("apple_music", PlaylistImportService.DetectPlatform("https://music.apple.com/us/playlist/replay/pl.u-123"));
        Assert.Equal("deezer", PlaylistImportService.DetectPlatform("https://www.deezer.com/en/playlist/908622995"));
        Assert.Equal("youtube_music", PlaylistImportService.DetectPlatform("https://music.youtube.com/playlist?list=PL1234567890abcdef"));
        Assert.Equal("tidal", PlaylistImportService.DetectPlatform("https://tidal.com/browse/playlist/11111111-2222-3333-4444-555555555555"));

        const string sampleEmbed = """
            <html><body>
            <script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"state":{"data":{"entity":{
              "name":"Night Drive",
              "trackList":[
                {"title":"Midnight City","subtitle":"M83","duration":243000},
                {"title":"Nightcall","subtitle":"Kavinsky","duration":258000}
              ]
            }}}}}}
            </script></body></html>
            """;

        var parsed = PlaylistImportService.ParseSpotifyEmbedHtml(sampleEmbed);
        Assert.Equal("Night Drive", parsed.Name);
        Assert.Equal(2, parsed.Tracks.Count);
        Assert.Equal("Kavinsky", parsed.Tracks[1].Artist);

        const string sampleM3u = """
            #EXTM3U
            #PLAYLIST:Late Night Synth
            #EXTINF:243,M83 - Midnight City
            /music/M83/Midnight City.opus
            #EXTINF:258,Kavinsky - Nightcall
            /music/Kavinsky/Nightcall.opus
            """;
        var m3u = PlaylistImportService.ParseM3uPlaylist(sampleM3u);
        Assert.Equal("Late Night Synth", m3u.Name);
        Assert.Equal(2, m3u.Tracks.Count);
        Assert.Equal("M83", m3u.Tracks[0].Artist);
        Assert.Equal("Midnight City", m3u.Tracks[0].Title);
        Assert.Equal(243000, m3u.Tracks[0].DurationMs);
    }

    [Fact]
    public void LyricsParser_ParsesSyncedLrcTimestampsCorrectly()
    {
        const string sampleLrc = """
            [00:12.50]First line of verse
            [01:05.080]Chorus hits here
            """;
        var lines = LyricsSyncService.ParseLrcLines(sampleLrc);
        Assert.Equal(2, lines.Count);
        Assert.Equal(12_500L, lines[0].StartMs);
        Assert.Equal("First line of verse", lines[0].Text);
        Assert.Equal(65_080L, lines[1].StartMs);
        Assert.Equal("Chorus hits here", lines[1].Text);
    }

    [Fact]
    public async Task SqliteCache_RoundTripsCachedAlbumAndRuntimeAudioSettings()
    {
        var tempDb = Path.Combine(Path.GetTempPath(), $"pana_test_{Guid.NewGuid():N}.db");
        try
        {
            var opts = Options.Create(new PanaOptions { Paths = new PathsOptions { DatabasePath = tempDb } });
            var db = new PanaDatabase(opts);
            await db.InitializeAsync();

            var album = new CachedAlbumRecord(
                PanaDatabase.BuildAlbumCacheKey("M83", "Hurry Up, We're Dreaming"),
                "rg-m83",
                "rel-m83",
                "Hurry Up, We're Dreaming",
                "M83",
                2011,
                null,
                [new CachedAlbumTrack(1, 2, "Midnight City", "M83", 243000, "mb-mc", null)],
                DateTimeOffset.UtcNow);

            await db.UpsertCachedAlbumAsync(album);
            var fetched = await db.GetCachedAlbumAsync("rg-m83", null, null);
            Assert.NotNull(fetched);
            Assert.Equal("M83", fetched!.Artist);
            Assert.Single(fetched.Tracks);

            var customAudio = new PanaAudioSettingsDto("opus", 192, false);
            await db.SaveAudioSettingsAsync(customAudio);
            var loadedAudio = await db.GetAudioSettingsAsync(new AudioOptions());
            Assert.Equal(192, loadedAudio.TargetBitrateKbps);
        }
        finally
        {
            if (File.Exists(tempDb)) File.Delete(tempDb);
        }
    }

    [Fact]
    public void SlskdAlbumFolderGrouping_PrefersCompletePeerFolderOverScatteredSingles()
    {
        var candidates = new List<SlskdCandidate>
        {
            new("peer_single", @"Music/Singles/01 - Track One.flac", 30_000_000, null, 200, 120),
            new("peer_album", @"Music/Album/01 - Track One.flac", 28_000_000, null, 200, 110),
            new("peer_album", @"Music/Album/02 - Track Two.flac", 29_000_000, null, 210, 110),
            new("peer_album", @"Music/Album/03 - Track Three.flac", 27_000_000, null, 195, 110),
            new("peer_album", @"Music/Album/04 - Track Four.flac", 31_000_000, null, 220, 110)
        };

        var folders = SlskdClient.GroupIntoAlbumFolders(candidates, expectedTrackCount: 4);
        Assert.NotEmpty(folders);
        Assert.Equal("peer_album", folders[0].Username);
        Assert.Equal(4, folders[0].Files.Count);
    }

    [Fact]
    public void PartialAlbumMerge_NeverMatchesSameOwnedTrackToDuplicateDiscSlots()
    {
        var canonical = new CachedAlbumRecord(
            CacheKey: PanaDatabase.BuildAlbumCacheKey("Shellac", "1000 Hurts"),
            MusicBrainzReleaseGroupId: "rg-1000",
            MusicBrainzReleaseId: "rel-1000",
            Title: "1000 Hurts",
            Artist: "Shellac",
            ReleaseYear: 2000,
            CoverUrl: null,
            Tracks:
            [
                new CachedAlbumTrack(1, 1, "Prayer to God", "Shellac", 170000, null, null),
                new CachedAlbumTrack(2, 1, "Prayer to God", "Shellac", 170000, null, null)
            ],
            UpdatedAtUtc: DateTimeOffset.UtcNow
        );

        var owned = new List<JellyfinOwnedTrack>
        {
            new("jf-prayer", "Prayer to God", "Shellac", "1000 Hurts", "jf-alb", 1, 1, 1700000000L, null, "rg-1000")
        };

        var merged = PartialAlbumService.MergeCanonicalWithOwned("jf-alb", canonical, owned, [], fromCache: true);
        Assert.Equal(1, merged.OwnedTrackCount);
        Assert.Single(merged.Tracks, t => t.JellyfinItemId == "jf-prayer");
    }

    [Fact]
    public async Task AcquisitionWorker_FallsBackToSecondPeerAndEnforcesPerUserOwnership()
    {
        var tempDb = Path.Combine(Path.GetTempPath(), $"pana_acq_{Guid.NewGuid():N}.db");
        try
        {
            var opts = Options.Create(new PanaOptions
            {
                Paths = new PathsOptions { DatabasePath = tempDb },
                Slskd = new SlskdOptions { BaseUrl = "http://slskd.test", ApiKey = "key", SearchWaitMs = 100, SearchMinIntervalMs = 100 },
                Audio = new AudioOptions { PostProcessEnabled = false }
            });
            var db = new PanaDatabase(opts);
            await db.InitializeAsync();

            var handler = new StubSlskdHandler();
            var slskd = new SlskdClient(new HttpClient(handler), opts, NullLogger<SlskdClient>.Instance);
            var transcoder = new AudioTranscoderService(opts, NullLogger<AudioTranscoderService>.Instance);
            var jf = new StubJellyfinClient();
            var worker = new AcquisitionWorker(db, slskd, transcoder, jf, opts, NullLogger<AcquisitionWorker>.Instance);

            var dto = await worker.EnqueueTrackAsync(new AcquireTrackRequest("Prayer to God", "Shellac", "1000 Hurts", 170000, null, null, null, RequestedByUserId: "user-a"));

            // Another non-admin user cannot delete user-a's job
            await Assert.ThrowsAsync<UnauthorizedAccessException>(() =>
                worker.CancelOrDeleteJobAsync(dto.JobId, requestingUserId: "user-b", isAdmin: false));

            await worker.ProcessJobAsync(dto.JobId, CancellationToken.None);

            var finalJob = await db.GetJobAsync(dto.JobId);
            Assert.NotNull(finalJob);
            Assert.Equal(AcquisitionState.Completed, finalJob!.State);
            Assert.Equal(1, jf.RefreshCalls);
            Assert.Contains("peer_good", handler.EnqueuedUsers);

            // Non-admin user-b clearing finished jobs must not wipe user-a's finished job
            Assert.Equal(0, await db.ClearFinishedJobsForUserAsync("user-b", isAdmin: false));
            Assert.NotNull(await db.GetJobAsync(dto.JobId));

            // Owner user-a can clear their own finished job
            Assert.Equal(1, await db.ClearFinishedJobsForUserAsync("user-a", isAdmin: false));
            Assert.Null(await db.GetJobAsync(dto.JobId));
        }
        finally
        {
            if (File.Exists(tempDb)) File.Delete(tempDb);
        }
    }

    [Fact]
    public async Task AcquisitionWorker_DeduplicatesRetriesAlbumKindAndSupportsCacheReset()
    {
        var tempDb = Path.Combine(Path.GetTempPath(), $"pana_dedup_{Guid.NewGuid():N}.db");
        try
        {
            var opts = Options.Create(new PanaOptions { Paths = new PathsOptions { DatabasePath = tempDb } });
            var db = new PanaDatabase(opts);
            await db.InitializeAsync();

            var slskd = new SlskdClient(new HttpClient(new StubSlskdHandler()), opts, NullLogger<SlskdClient>.Instance);
            var transcoder = new AudioTranscoderService(opts, NullLogger<AudioTranscoderService>.Instance);
            var worker = new AcquisitionWorker(db, slskd, transcoder, new StubJellyfinClient(), opts, NullLogger<AcquisitionWorker>.Instance);

            var albumJob = await worker.EnqueueAlbumAsync(new AcquireAlbumRequest("1000 Hurts", "Shellac", "rg-1000", null, RequestedByUserId: "user-a"));
            Assert.Equal(AcquisitionKind.FullAlbum, albumJob.Kind);

            await db.UpdateJobStateAsync(albumJob.JobId, AcquisitionState.Failed, 0, "Peer offline");
            var retried = await worker.RetryJobAsync(albumJob.JobId, "user-a", isAdmin: false);
            Assert.NotNull(retried);
            Assert.Equal(AcquisitionKind.FullAlbum, retried!.Kind);
            Assert.Equal(AcquisitionState.Queued, retried.State);

            Assert.True(await worker.CancelOrDeleteJobAsync(albumJob.JobId, requestingUserId: "user-a", isAdmin: false));
            Assert.Null(await db.GetJobAsync(albumJob.JobId));

            var album = new CachedAlbumRecord(
                PanaDatabase.BuildAlbumCacheKey("Shellac", "1000 Hurts"),
                "rg-1000", "rel-1000", "1000 Hurts", "Shellac", 2000, null, [], DateTimeOffset.UtcNow);
            await db.UpsertCachedAlbumAsync(album);
            var deleted = await db.DeleteCachedAlbumAsync("rg-1000", "Shellac", "1000 Hurts");
            Assert.Equal(1, deleted);
            Assert.Null(await db.GetCachedAlbumAsync("rg-1000", "Shellac", "1000 Hurts"));
        }
        finally
        {
            if (File.Exists(tempDb)) File.Delete(tempDb);
        }
    }

    private sealed class StubJellyfinClient : IJellyfinClient
    {
        public bool IsConfigured => true;
        public int RefreshCalls { get; private set; }
        public Task<IReadOnlyList<JellyfinOwnedTrack>> GetAlbumTracksAsync(string jellyfinAlbumId, CancellationToken ct = default) => Task.FromResult<IReadOnlyList<JellyfinOwnedTrack>>([]);
        public Task<IReadOnlyList<JellyfinOwnedTrack>> SearchOwnedTracksAsync(string query, CancellationToken ct = default) => Task.FromResult<IReadOnlyList<JellyfinOwnedTrack>>([]);
        public Task<IReadOnlyList<JellyfinOwnedAlbumSummary>> ListOwnedAlbumsAsync(int limit, CancellationToken ct = default) => Task.FromResult<IReadOnlyList<JellyfinOwnedAlbumSummary>>([]);
        public Task<string?> CreatePlaylistAsync(string name, string? userId, IReadOnlyList<string> itemIds, CancellationToken ct = default) => Task.FromResult<string?>("jf-pl-1");
        public Task<bool> AddItemsToPlaylistAsync(string playlistId, string? userId, IReadOnlyList<string> itemIds, CancellationToken ct = default) => Task.FromResult(true);
        public Task<(PlaylistCoverUpdateResult Status, string? PrimaryImageTag)> UpdatePlaylistCoverAsync(string playlistId, string? requestingUserId, bool isAdmin, byte[] jpegBytes, CancellationToken ct = default)
            => Task.FromResult<(PlaylistCoverUpdateResult, string?)>((PlaylistCoverUpdateResult.Updated, "tag-1"));
        public Task TriggerLibraryRefreshAsync(string? folderPath = null, CancellationToken ct = default) { RefreshCalls++; return Task.CompletedTask; }
    }

    private sealed class StubSlskdHandler : HttpMessageHandler
    {
        public List<string> EnqueuedUsers { get; } = [];

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var path = request.RequestUri?.AbsolutePath ?? "";
            if (request.Method == HttpMethod.Post && path == "/api/v0/searches")
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("{}") });

            if (request.Method == HttpMethod.Get && path.EndsWith("/responses"))
            {
                const string json = """
                [
                  {"username":"peer_bad","hasFreeUploadSlot":true,"uploadSpeed":900000,"files":[{"filename":"Shellac/01 - Prayer to God.flac","size":20000000,"length":170}]},
                  {"username":"peer_good","hasFreeUploadSlot":true,"uploadSpeed":600000,"files":[{"filename":"Shellac/01 - Prayer to God.flac","size":19000000,"length":170}]}
                ]
                """;
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(json, Encoding.UTF8, "application/json") });
            }

            if (request.Method == HttpMethod.Post && path.StartsWith("/api/v0/transfers/downloads/"))
            {
                var user = path.Split('/').Last();
                EnqueuedUsers.Add(user);
                if (user == "peer_bad")
                    return Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadRequest));
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.Created));
            }

            if (request.Method == HttpMethod.Get && path == "/api/v0/transfers/downloads/peer_good")
            {
                const string json = """
                {"directories":[{"files":[{"filename":"Shellac/01 - Prayer to God.flac","state":"Completed, Succeeded","percentComplete":100}]}]}
                """;
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(json, Encoding.UTF8, "application/json") });
            }

            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("{}") });
        }
    }
}
