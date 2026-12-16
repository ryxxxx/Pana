using System.Net;
using System.Net.Http.Json;
using System.Security.Claims;
using System.Text.Encodings.Web;
using System.Text.Json;
using Jellyfin.Plugin.PanaConnect.Api;
using Jellyfin.Plugin.PanaConnect.Configuration;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Data;
using Pana.Server.Services;
using Xunit;

namespace Pana.Server.Tests;

/// <summary>
/// End-to-end HTTP security integration tests verifying the full trust boundary between
/// the internet-facing Jellyfin `PanaConnectController` reverse-proxy and the private `Pana.Server`.
/// </summary>
public sealed class PanaSecurityIntegrationTests
{
    private const string SharedSecret = "pana-integration-secret-9f8e7d6c5b4a3210";

    [Fact]
    public async Task FailClosed_UnconfiguredInternalSecret_RejectsAllRequestsWith503()
    {
        await using var pana = new PanaServerSandbox(
            internalSecret: "",
            environment: Environments.Production,
            allowUnauthenticatedDev: false);
        using var client = pana.CreateClient();

        var healthResp = await client.GetAsync("/api/v1/health");
        var jobsResp = await client.GetAsync("/api/v1/acquire/jobs");

        Assert.Equal(HttpStatusCode.ServiceUnavailable, healthResp.StatusCode);
        Assert.Equal(HttpStatusCode.ServiceUnavailable, jobsResp.StatusCode);
    }

    [Fact]
    public async Task DirectApi_EnforcesConstantTimeSharedSecret()
    {
        await using var pana = new PanaServerSandbox(SharedSecret);
        using var client = pana.CreateClient();

        // Missing header -> 401
        var missingResp = await client.GetAsync("/api/v1/health");
        Assert.Equal(HttpStatusCode.Unauthorized, missingResp.StatusCode);

        // Wrong secret -> 401
        using var wrongReq = new HttpRequestMessage(HttpMethod.Get, "/api/v1/health");
        wrongReq.Headers.Add("X-Pana-Internal-Secret", "wrong-secret");
        var wrongResp = await client.SendAsync(wrongReq);
        Assert.Equal(HttpStatusCode.Unauthorized, wrongResp.StatusCode);

        // Valid secret -> 200
        using var validReq = new HttpRequestMessage(HttpMethod.Get, "/api/v1/health");
        validReq.Headers.Add("X-Pana-Internal-Secret", SharedSecret);
        var validResp = await client.SendAsync(validReq);
        Assert.Equal(HttpStatusCode.OK, validResp.StatusCode);
    }

    [Fact]
    public async Task ProxyBridge_StripsSmuggledAdminHeaders_AndEnforcesAdminRbacAndCodecAllowlist()
    {
        await using var pana = new PanaServerSandbox(SharedSecret);
        await using var bridge = await JellyfinBridgeSandbox.StartAsync(pana, new PluginConfiguration
        {
            PanaApiBaseUrl = "http://pana.internal",
            InternalApiSecret = SharedSecret,
            AllowNonAdminAcquisitions = true
        });

        using var client = bridge.CreateClient();

        // Unauthenticated caller cannot hit proxied endpoints
        var anonResp = await client.GetAsync("/PanaConnect/health");
        Assert.Equal(HttpStatusCode.Unauthorized, anonResp.StatusCode);

        // Anonymous /PanaConnect/status succeeds without leaking secrets, URLs, or acquisition policy
        var statusResp = await client.GetAsync("/PanaConnect/status");
        Assert.Equal(HttpStatusCode.OK, statusResp.StatusCode);
        var statusJson = await statusResp.Content.ReadAsStringAsync();
        Assert.DoesNotContain(SharedSecret, statusJson);
        Assert.DoesNotContain("pana.internal", statusJson);
        Assert.DoesNotContain("allowNonAdminAcquisitions", statusJson, StringComparison.OrdinalIgnoreCase);

        // Non-admin user attempts header smuggling (`X-Jellyfin-Is-Admin: true`, `X-Jellyfin-User-Id: root`)
        using var smuggleAudioReq = new HttpRequestMessage(HttpMethod.Put, "/PanaConnect/settings/audio")
        {
            Content = JsonContent.Create(new PanaAudioSettingsDto("flac", 320, true))
        };
        AuthenticateTestRequest(smuggleAudioReq, userId: "user-alice", isAdmin: false);
        smuggleAudioReq.Headers.Add("X-Jellyfin-Is-Admin", "true");
        smuggleAudioReq.Headers.Add("X-Jellyfin-User-Id", "root-admin");
        smuggleAudioReq.Headers.Add("X-Pana-Internal-Secret", SharedSecret);

        var smuggleAudioResp = await client.SendAsync(smuggleAudioReq);
        Assert.Equal(HttpStatusCode.Forbidden, smuggleAudioResp.StatusCode);

        // Non-admin also cannot wipe album cache even with smuggled header
        using var smuggleCacheReq = new HttpRequestMessage(HttpMethod.Delete, "/PanaConnect/albums/cache?artist=Shellac&album=1000+Hurts");
        AuthenticateTestRequest(smuggleCacheReq, userId: "user-alice", isAdmin: false);
        smuggleCacheReq.Headers.Add("X-Jellyfin-Is-Admin", "true");
        var smuggleCacheResp = await client.SendAsync(smuggleCacheReq);
        Assert.Equal(HttpStatusCode.Forbidden, smuggleCacheResp.StatusCode);

        // Verified administrator succeeds, and malicious codec/bitrate values are clamped to allowlist
        using var adminReq = new HttpRequestMessage(HttpMethod.Put, "/PanaConnect/settings/audio")
        {
            Content = JsonContent.Create(new PanaAudioSettingsDto("../../bin/sh", 99999, false))
        };
        AuthenticateTestRequest(adminReq, userId: "admin-1", isAdmin: true);
        var adminResp = await client.SendAsync(adminReq);
        Assert.Equal(HttpStatusCode.OK, adminResp.StatusCode);

        var saved = await adminResp.Content.ReadFromJsonAsync<PanaAudioSettingsDto>();
        Assert.NotNull(saved);
        Assert.Equal("opus", saved!.TargetCodec);
        Assert.Equal(512, saved.TargetBitrateKbps);
    }

    [Fact]
    public async Task ProxyBridge_EnforcesCrossUserJobIsolationAndBlocksIdor()
    {
        await using var pana = new PanaServerSandbox(SharedSecret);
        var db = pana.Services.GetRequiredService<PanaDatabase>();
        var now = DateTimeOffset.UtcNow;

        var alicePayload = new AcquireTrackRequest("Alice Secret Track", "Boards of Canada", "Geogaddi", null, null, null, null);
        var aliceFailedJob = new AcquisitionJobEntity(
            JobId: "job-alice-1",
            Kind: AcquisitionKind.SingleTrack,
            DisplayTitle: "Alice Secret Track",
            DisplayArtist: "Boards of Canada",
            PayloadJson: JsonSerializer.Serialize(alicePayload),
            State: AcquisitionState.Failed,
            ProgressPercent: 0,
            StatusDetail: "No matching peers found on Soulseek.",
            OutputCodecSummary: null,
            RequestedByUserId: "user-alice",
            CreatedAtUtc: now,
            UpdatedAtUtc: now);

        var bobPayload = new AcquireTrackRequest("Bob Finished Track", "Aphex Twin", "SAW 85-92", null, null, null, null);
        var bobCompletedJob = new AcquisitionJobEntity(
            JobId: "job-bob-1",
            Kind: AcquisitionKind.SingleTrack,
            DisplayTitle: "Bob Finished Track",
            DisplayArtist: "Aphex Twin",
            PayloadJson: JsonSerializer.Serialize(bobPayload),
            State: AcquisitionState.Completed,
            ProgressPercent: 100,
            StatusDetail: null,
            OutputCodecSummary: "Opus 160 kbps",
            RequestedByUserId: "user-bob",
            CreatedAtUtc: now,
            UpdatedAtUtc: now);

        await db.InsertJobAsync(aliceFailedJob);
        await db.InsertJobAsync(bobCompletedJob);

        await using var bridge = await JellyfinBridgeSandbox.StartAsync(pana, new PluginConfiguration
        {
            PanaApiBaseUrl = "http://pana.internal",
            InternalApiSecret = SharedSecret,
            AllowNonAdminAcquisitions = true
        });
        using var client = bridge.CreateClient();

        // 1. Bob lists jobs -> sees only Bob's job, never Alice's job (even if Bob spoofs X-Jellyfin-User-Id: user-alice)
        using var bobListReq = new HttpRequestMessage(HttpMethod.Get, "/PanaConnect/acquire/jobs");
        AuthenticateTestRequest(bobListReq, userId: "user-bob", isAdmin: false);
        bobListReq.Headers.Add("X-Jellyfin-User-Id", "user-alice");
        var bobListResp = await client.SendAsync(bobListReq);
        Assert.Equal(HttpStatusCode.OK, bobListResp.StatusCode);

        var bobVisibleJobs = await bobListResp.Content.ReadFromJsonAsync<List<AcquisitionJobDto>>();
        Assert.NotNull(bobVisibleJobs);
        Assert.Single(bobVisibleJobs!);
        Assert.Equal("job-bob-1", bobVisibleJobs[0].JobId);

        // 2. Bob attempts IDOR delete on Alice's job -> 403 Forbidden
        using var bobDeleteAliceReq = new HttpRequestMessage(HttpMethod.Delete, "/PanaConnect/acquire/jobs/job-alice-1");
        AuthenticateTestRequest(bobDeleteAliceReq, userId: "user-bob", isAdmin: false);
        var bobDeleteAliceResp = await client.SendAsync(bobDeleteAliceReq);
        Assert.Equal(HttpStatusCode.Forbidden, bobDeleteAliceResp.StatusCode);

        // 3. Bob attempts IDOR retry on Alice's failed job -> 403 Forbidden
        using var bobRetryAliceReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/acquire/jobs/job-alice-1/retry");
        AuthenticateTestRequest(bobRetryAliceReq, userId: "user-bob", isAdmin: false);
        var bobRetryAliceResp = await client.SendAsync(bobRetryAliceReq);
        Assert.Equal(HttpStatusCode.Forbidden, bobRetryAliceResp.StatusCode);

        // 4. Bob clears finished jobs -> clears Bob's completed job, leaves Alice's failed job intact
        using var bobClearReq = new HttpRequestMessage(HttpMethod.Delete, "/PanaConnect/acquire/jobs/finished");
        AuthenticateTestRequest(bobClearReq, userId: "user-bob", isAdmin: false);
        var bobClearResp = await client.SendAsync(bobClearReq);
        Assert.Equal(HttpStatusCode.OK, bobClearResp.StatusCode);

        Assert.NotNull(await db.GetJobAsync("job-alice-1"));
        Assert.Null(await db.GetJobAsync("job-bob-1"));

        // 5. Verified admin sees Alice's job and can delete it
        using var adminDeleteReq = new HttpRequestMessage(HttpMethod.Delete, "/PanaConnect/acquire/jobs/job-alice-1");
        AuthenticateTestRequest(adminDeleteReq, userId: "admin-1", isAdmin: true);
        var adminDeleteResp = await client.SendAsync(adminDeleteReq);
        Assert.Equal(HttpStatusCode.OK, adminDeleteResp.StatusCode);
        Assert.Null(await db.GetJobAsync("job-alice-1"));
    }

    [Fact]
    public async Task ProxyBridge_BlocksNonAdminAcquisitionsAcrossDirectAndPlaylistRoutesWhenDisabled()
    {
        await using var pana = new PanaServerSandbox(SharedSecret, allowNonAdminAcquisitions: false);
        await using var bridge = await JellyfinBridgeSandbox.StartAsync(pana, new PluginConfiguration
        {
            PanaApiBaseUrl = "http://pana.internal",
            InternalApiSecret = SharedSecret,
            AllowNonAdminAcquisitions = false
        });
        using var client = bridge.CreateClient();

        // Direct track acquisition blocked for non-admin
        using var trackReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/acquire/track")
        {
            Content = JsonContent.Create(new AcquireTrackRequest("Windowlicker", "Aphex Twin", null, null, null, null, null))
        };
        AuthenticateTestRequest(trackReq, userId: "user-member", isAdmin: false);
        trackReq.Headers.Add("X-Pana-Allow-NonAdmin-Acquire", "true"); // attempt header override
        var trackResp = await client.SendAsync(trackReq);
        Assert.Equal(HttpStatusCode.Forbidden, trackResp.StatusCode);

        // Interactive peer search also blocked for non-admin
        using var candReq = new HttpRequestMessage(HttpMethod.Get, "/PanaConnect/acquire/candidates?q=Aphex+Twin");
        AuthenticateTestRequest(candReq, userId: "user-member", isAdmin: false);
        var candResp = await client.SendAsync(candReq);
        Assert.Equal(HttpStatusCode.Forbidden, candResp.StatusCode);

        // Playlist import with QueueMissingViaSoulseek=true blocked for non-admin (no smuggling acquisitions via M3U)
        const string sampleM3u = "#EXTM3U\n#EXTINF:240,Aphex Twin - Windowlicker\n01.flac";
        using var importAcquireReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/playlists/import")
        {
            Content = JsonContent.Create(new PlaylistImportRequest(
                Url: null,
                QueueMissingViaSoulseek: true,
                CustomName: "Smuggled",
                PreviewOnly: false,
                SyncToJellyfin: false,
                RawM3uContent: sampleM3u))
        };
        AuthenticateTestRequest(importAcquireReq, userId: "user-member", isAdmin: false);
        var importAcquireResp = await client.SendAsync(importAcquireReq);
        Assert.Equal(HttpStatusCode.Forbidden, importAcquireResp.StatusCode);

        // Read-only M3U preview (QueueMissingViaSoulseek=false) still allowed for non-admin
        using var previewReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/playlists/import")
        {
            Content = JsonContent.Create(new PlaylistImportRequest(
                Url: null,
                QueueMissingViaSoulseek: false,
                CustomName: "Safe Preview",
                PreviewOnly: true,
                SyncToJellyfin: false,
                RawM3uContent: sampleM3u))
        };
        AuthenticateTestRequest(previewReq, userId: "user-member", isAdmin: false);
        var previewResp = await client.SendAsync(previewReq);
        Assert.Equal(HttpStatusCode.OK, previewResp.StatusCode);
    }

    [Fact]
    public async Task ProxyBridge_RejectsEncodedTraversalAndRateLimitsAbusiveUserWithoutBlockingOthers()
    {
        await using var pana = new PanaServerSandbox(SharedSecret);
        await using var bridge = await JellyfinBridgeSandbox.StartAsync(pana, new PluginConfiguration
        {
            PanaApiBaseUrl = "http://pana.internal",
            InternalApiSecret = SharedSecret,
            AllowNonAdminAcquisitions = true
        });
        using var client = bridge.CreateClient();

        // 1. Double-encoded dot-segment traversal (%252e%252e survives client System.Uri canonicalization) blocked with 400
        using var doubleEncodedReq = new HttpRequestMessage(HttpMethod.Get, "/PanaConnect/search/%252e%252e/health");
        AuthenticateTestRequest(doubleEncodedReq, userId: "user-alice", isAdmin: false);
        var doubleEncodedResp = await client.SendAsync(doubleEncodedReq);
        Assert.Equal(HttpStatusCode.BadRequest, doubleEncodedResp.StatusCode);

        // 2. Raw wire `--path-as-is` single-encoded %2e%2e (bypassing System.Uri via TestServer.SendAsync RawTarget) blocked with 400
        var rawWireCtx = await bridge.Server.SendAsync(ctx =>
        {
            ctx.Request.Method = HttpMethods.Get;
            ctx.Request.Path = "/PanaConnect/health";
            ctx.Features.Get<IHttpRequestFeature>()!.RawTarget = "/PanaConnect/search/%2e%2e/health";
            ctx.Request.Headers[TestJellyfinAuthHandler.UserHeader] = "user-alice";
            ctx.Request.Headers[TestJellyfinAuthHandler.AdminHeader] = "false";
        });
        Assert.Equal(StatusCodes.Status400BadRequest, rawWireCtx.Response.StatusCode);

        // Per-user rate limiter: 30 mutations/min allowed per user, 31st rejected with 429
        HttpStatusCode lastSpamStatus = HttpStatusCode.OK;
        for (var i = 0; i < 32; i++)
        {
            using var spamReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/acquire/jobs/nonexistent-id/retry");
            AuthenticateTestRequest(spamReq, userId: "user-spammer", isAdmin: false);
            using var spamResp = await client.SendAsync(spamReq);
            lastSpamStatus = spamResp.StatusCode;
            if (lastSpamStatus == HttpStatusCode.TooManyRequests)
                break;
        }
        Assert.Equal(HttpStatusCode.TooManyRequests, lastSpamStatus);

        // Separate user's partition remains unaffected (returns 404 NotFound, NOT 429)
        using var neighborReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/acquire/jobs/nonexistent-id/retry");
        AuthenticateTestRequest(neighborReq, userId: "user-neighbor", isAdmin: false);
        using var neighborResp = await client.SendAsync(neighborReq);
        Assert.Equal(HttpStatusCode.NotFound, neighborResp.StatusCode);
    }

    [Fact]
    public async Task ProxyBridge_PlaylistCoverUpload_EnforcesPlaylistOwnershipAndJpegValidation()
    {
        await using var pana = new PanaServerSandbox(SharedSecret);
        await using var bridge = await JellyfinBridgeSandbox.StartAsync(pana, new PluginConfiguration
        {
            PanaApiBaseUrl = "http://pana.internal",
            InternalApiSecret = SharedSecret,
            AllowNonAdminAcquisitions = false
        });
        using var client = bridge.CreateClient();

        // Valid minimal JPEG header (FF D8 FF E0 ...) + padding >= 16 bytes
        var validJpeg = new byte[32];
        validJpeg[0] = 0xFF;
        validJpeg[1] = 0xD8;
        validJpeg[2] = 0xFF;
        validJpeg[3] = 0xE0;
        var validJpegB64 = Convert.ToBase64String(validJpeg);

        // 1. Non-admin owner updating their own playlist ("playlist_alice") succeeds even when AllowNonAdminAcquisitions is false
        using var ownerReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/playlists/playlist_alice/cover")
        {
            Content = JsonContent.Create(new PlaylistCoverUploadRequest(validJpegB64))
        };
        AuthenticateTestRequest(ownerReq, userId: "user-alice", isAdmin: false);
        using var ownerResp = await client.SendAsync(ownerReq);
        Assert.Equal(HttpStatusCode.OK, ownerResp.StatusCode);

        // 2. Non-admin Bob attempting to overwrite Alice's playlist cover (even if smuggled header claims Alice) -> 403 Forbidden
        using var bobHijackReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/playlists/playlist_alice/cover")
        {
            Content = JsonContent.Create(new PlaylistCoverUploadRequest(validJpegB64))
        };
        AuthenticateTestRequest(bobHijackReq, userId: "user-bob", isAdmin: false);
        bobHijackReq.Headers.Add("X-Jellyfin-User-Id", "user-alice");
        using var bobHijackResp = await client.SendAsync(bobHijackReq);
        Assert.Equal(HttpStatusCode.Forbidden, bobHijackResp.StatusCode);

        // 3. Non-JPEG payload (e.g. HTML/script smuggling) -> 400 BadRequest
        var nonJpegB64 = Convert.ToBase64String("<html>not a jpeg image at all</html>"u8.ToArray());
        using var badMimeReq = new HttpRequestMessage(HttpMethod.Post, "/PanaConnect/playlists/playlist_alice/cover")
        {
            Content = JsonContent.Create(new PlaylistCoverUploadRequest(nonJpegB64))
        };
        AuthenticateTestRequest(badMimeReq, userId: "user-alice", isAdmin: false);
        using var badMimeResp = await client.SendAsync(badMimeReq);
        Assert.Equal(HttpStatusCode.BadRequest, badMimeResp.StatusCode);
    }

    private static void AuthenticateTestRequest(HttpRequestMessage request, string userId, bool isAdmin)
    {
        request.Headers.Remove(TestJellyfinAuthHandler.UserHeader);
        request.Headers.Remove(TestJellyfinAuthHandler.AdminHeader);
        request.Headers.Add(TestJellyfinAuthHandler.UserHeader, userId);
        request.Headers.Add(TestJellyfinAuthHandler.AdminHeader, isAdmin ? "true" : "false");
    }

    private sealed class PanaServerSandbox : WebApplicationFactory<Program>
    {
        private readonly string _tempDir = Path.Combine(Path.GetTempPath(), $"pana_it_{Guid.NewGuid():N}");
        private readonly string _internalSecret;
        private readonly string _environment;
        private readonly bool _allowUnauthenticatedDev;
        private readonly bool _allowNonAdminAcquisitions;

        public PanaServerSandbox(
            string internalSecret,
            string environment = "Production",
            bool allowUnauthenticatedDev = false,
            bool allowNonAdminAcquisitions = true)
        {
            _internalSecret = internalSecret;
            _environment = environment;
            _allowUnauthenticatedDev = allowUnauthenticatedDev;
            _allowNonAdminAcquisitions = allowNonAdminAcquisitions;
            Directory.CreateDirectory(_tempDir);
            Directory.CreateDirectory(Path.Combine(_tempDir, "downloads"));
            Directory.CreateDirectory(Path.Combine(_tempDir, "music"));
        }

        protected override void ConfigureWebHost(IWebHostBuilder builder)
        {
            builder.UseEnvironment(_environment);
            builder.ConfigureAppConfiguration((_, cfg) =>
            {
                cfg.AddInMemoryCollection(new Dictionary<string, string?>
                {
                    ["PANA:InternalApiSecret"] = _internalSecret,
                    ["PANA:AllowUnauthenticatedDev"] = _allowUnauthenticatedDev ? "true" : "false",
                    ["PANA:AllowNonAdminAcquisitions"] = _allowNonAdminAcquisitions ? "true" : "false",
                    ["PANA:EnableBackgroundBackfill"] = "false",
                    ["PANA:EnableLyricsFetch"] = "false",
                    ["PANA:Paths:DatabasePath"] = Path.Combine(_tempDir, "pana_test.db"),
                    ["PANA:Paths:SlskdDownloads"] = Path.Combine(_tempDir, "downloads"),
                    ["PANA:Paths:MusicLibrary"] = Path.Combine(_tempDir, "music"),
                    ["PANA:Jellyfin:BaseUrl"] = "http://jellyfin.stub",
                    ["PANA:Jellyfin:ApiKey"] = "",
                    ["PANA:Slskd:BaseUrl"] = "http://slskd.stub",
                    ["PANA:Slskd:ApiKey"] = ""
                });
            });

            builder.ConfigureServices(services =>
            {
                services.RemoveAll<IJellyfinClient>();
                services.AddSingleton<IJellyfinClient>(new StubJellyfinClient());
            });
        }

        public override async ValueTask DisposeAsync()
        {
            await base.DisposeAsync();
            try
            {
                if (Directory.Exists(_tempDir))
                    Directory.Delete(_tempDir, recursive: true);
            }
            catch
            {
                // Best-effort temp cleanup
            }
        }
    }

    private sealed class JellyfinBridgeSandbox : IAsyncDisposable
    {
        private readonly WebApplication _app;

        private JellyfinBridgeSandbox(WebApplication app)
        {
            _app = app;
        }

        public static async Task<JellyfinBridgeSandbox> StartAsync(
            PanaServerSandbox upstreamPana,
            PluginConfiguration pluginConfig)
        {
            var builder = WebApplication.CreateBuilder();
            builder.WebHost.UseTestServer();
            builder.Logging.ClearProviders();

            builder.Services
                .AddAuthentication(TestJellyfinAuthHandler.SchemeName)
                .AddScheme<AuthenticationSchemeOptions, TestJellyfinAuthHandler>(TestJellyfinAuthHandler.SchemeName, _ => { });
            builder.Services.AddAuthorization();

            builder.Services.AddSingleton<IHttpClientFactory>(new InMemoryUpstreamHttpClientFactory(upstreamPana));
            builder.Services.AddTransient(sp => new PanaConnectController(
                sp.GetRequiredService<IHttpClientFactory>(),
                sp.GetRequiredService<ILogger<PanaConnectController>>(),
                () => pluginConfig));

            builder.Services
                .AddControllers()
                .AddApplicationPart(typeof(PanaConnectController).Assembly)
                .AddControllersAsServices();

            var app = builder.Build();
            app.UseAuthentication();
            app.UseAuthorization();
            app.MapControllers();
            await app.StartAsync();
            return new JellyfinBridgeSandbox(app);
        }

        public HttpClient CreateClient() => _app.GetTestClient();

        public TestServer Server => _app.GetTestServer();

        public async ValueTask DisposeAsync()
        {
            await _app.StopAsync();
            await _app.DisposeAsync();
        }
    }

    private sealed class InMemoryUpstreamHttpClientFactory(PanaServerSandbox upstream) : IHttpClientFactory
    {
        public HttpClient CreateClient(string name)
        {
            var client = upstream.Server.CreateClient();
            client.BaseAddress = new Uri("http://pana.internal");
            return client;
        }
    }

    private sealed class TestJellyfinAuthHandler(
        IOptionsMonitor<AuthenticationSchemeOptions> options,
        ILoggerFactory logger,
        UrlEncoder encoder)
        : AuthenticationHandler<AuthenticationSchemeOptions>(options, logger, encoder)
    {
        public const string SchemeName = "TestJellyfinAuth";
        public const string UserHeader = "X-Test-Verified-Jellyfin-User";
        public const string AdminHeader = "X-Test-Verified-Jellyfin-Admin";

        protected override Task<AuthenticateResult> HandleAuthenticateAsync()
        {
            var userId = Request.Headers[UserHeader].FirstOrDefault();
            if (string.IsNullOrWhiteSpace(userId))
                return Task.FromResult(AuthenticateResult.NoResult());

            var isAdmin = string.Equals(
                Request.Headers[AdminHeader].FirstOrDefault(),
                "true",
                StringComparison.OrdinalIgnoreCase);

            var claims = new List<Claim>
            {
                new("Jellyfin-UserId", userId),
                new(ClaimTypes.NameIdentifier, userId)
            };
            if (isAdmin)
            {
                claims.Add(new Claim(ClaimTypes.Role, "Administrator"));
                claims.Add(new Claim("Jellyfin-IsAdministrator", "true"));
            }

            var identity = new ClaimsIdentity(claims, SchemeName);
            var principal = new ClaimsPrincipal(identity);
            return Task.FromResult(AuthenticateResult.Success(new AuthenticationTicket(principal, SchemeName)));
        }
    }

    private sealed class StubJellyfinClient : IJellyfinClient
    {
        public bool IsConfigured => true;

        public Task<IReadOnlyList<JellyfinOwnedTrack>> GetAlbumTracksAsync(string jellyfinAlbumId, CancellationToken ct)
            => Task.FromResult<IReadOnlyList<JellyfinOwnedTrack>>([]);

        public Task<IReadOnlyList<JellyfinOwnedTrack>> SearchOwnedTracksAsync(string query, CancellationToken ct)
            => Task.FromResult<IReadOnlyList<JellyfinOwnedTrack>>([]);

        public Task<IReadOnlyList<JellyfinOwnedAlbumSummary>> ListOwnedAlbumsAsync(int limit, CancellationToken ct)
            => Task.FromResult<IReadOnlyList<JellyfinOwnedAlbumSummary>>([]);

        public Task<string?> CreatePlaylistAsync(string name, string? userId, IReadOnlyList<string> itemIds, CancellationToken ct)
            => Task.FromResult<string?>("jf-pl-stub");

        public Task<bool> AddItemsToPlaylistAsync(string playlistId, string? userId, IReadOnlyList<string> itemIds, CancellationToken ct)
            => Task.FromResult(true);

        public Task<(PlaylistCoverUpdateResult Status, string? PrimaryImageTag)> UpdatePlaylistCoverAsync(
            string playlistId,
            string? requestingUserId,
            bool isAdmin,
            byte[] jpegBytes,
            CancellationToken ct = default)
        {
            if (playlistId == "playlist_alice")
            {
                var allowed = isAdmin || string.Equals(requestingUserId, "user-alice", StringComparison.OrdinalIgnoreCase);
                return Task.FromResult(allowed
                    ? (PlaylistCoverUpdateResult.Updated, (string?)"fresh-tag-alice")
                    : (PlaylistCoverUpdateResult.Forbidden, (string?)null));
            }
            return Task.FromResult((PlaylistCoverUpdateResult.NotFound, (string?)null));
        }

        public Task TriggerLibraryRefreshAsync(string? pathHint = null, CancellationToken ct = default)
            => Task.CompletedTask;
    }
}
