using Microsoft.Extensions.Options;
using Pana.Server.Configuration;
using Pana.Server.Data;

namespace Pana.Server.Services;

/// <summary>
/// Low-priority background worker that warms MusicBrainz canonical album metadata
/// for owned Jellyfin albums using <see cref="MusicBrainzPriority.Background"/>,
/// so interactive user requests always preempt backfill without latency spikes.
/// </summary>
public sealed class LibraryBackfillWorker : BackgroundService
{
    private readonly PanaDatabase _db;
    private readonly IJellyfinClient _jellyfin;
    private readonly RateLimitedMusicBrainzClient _musicBrainz;
    private readonly IOptions<PanaOptions> _options;
    private readonly ILogger<LibraryBackfillWorker> _logger;

    public LibraryBackfillWorker(
        PanaDatabase db,
        IJellyfinClient jellyfin,
        RateLimitedMusicBrainzClient musicBrainz,
        IOptions<PanaOptions> options,
        ILogger<LibraryBackfillWorker> logger)
    {
        _db = db;
        _jellyfin = jellyfin;
        _musicBrainz = musicBrainz;
        _options = options;
        _logger = logger;
    }

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        // Wait after startup before beginning gentle background warming
        await Task.Delay(TimeSpan.FromSeconds(30), stoppingToken);

        while (!stoppingToken.IsCancellationRequested)
        {
            if (_options.Value.MusicBrainz.EnableBackgroundBackfill && _jellyfin.IsConfigured)
            {
                try
                {
                    var albums = await _jellyfin.ListOwnedAlbumsAsync(200, stoppingToken);
                    int warmed = 0;
                    foreach (var album in albums)
                    {
                        stoppingToken.ThrowIfCancellationRequested();
                        var existing = await _db.GetCachedAlbumAsync(album.MusicBrainzReleaseGroupId, album.Artist, album.Title, stoppingToken);
                        if (existing is not null) continue;

                        var fetched = await _musicBrainz.FetchCanonicalAlbumAsync(
                            album.MusicBrainzReleaseGroupId,
                            album.Artist,
                            album.Title,
                            MusicBrainzPriority.Background,
                            stoppingToken);

                        if (fetched is not null)
                        {
                            await _db.UpsertCachedAlbumAsync(fetched, stoppingToken);
                            warmed++;
                        }
                    }

                    if (warmed > 0)
                    {
                        _logger.LogInformation("Background MusicBrainz backfill cached {WarmedCount} album tracklists", warmed);
                    }
                }
                catch (OperationCanceledException) when (stoppingToken.IsCancellationRequested)
                {
                    break;
                }
                catch (Exception ex)
                {
                    _logger.LogDebug(ex, "Background MusicBrainz backfill pass encountered a transient error");
                }
            }

            await Task.Delay(TimeSpan.FromHours(6), stoppingToken);
        }
    }
}
