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
    public void AudioTranscoder_BuildsConfigurableOpus160FfmpegCommand()
    {
        var args = AudioTranscoderService.BuildFfmpegArgs(
            "/downloads/song.flac",
            "/music/song.opus",
            new PanaAudioSettingsDto("opus", 160, false));

        Assert.Contains("-c:a libopus", args);
        Assert.Contains("-b:a 160k", args);
        Assert.Contains("-vbr on", args);
    }

    [Fact]
    public void PlaylistParser_ExtractsSpotifyEmbedTracksAndDetectsPlatforms()
    {
        Assert.Equal("spotify", PlaylistImportService.DetectPlatform("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"));
        Assert.Equal("apple_music", PlaylistImportService.DetectPlatform("https://music.apple.com/us/playlist/replay/pl.u-123"));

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
}
