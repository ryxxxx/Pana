using System.Text.Json;
using Microsoft.Data.Sqlite;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;

namespace Pana.Server.Data;

public sealed record CachedAlbumTrack(
    int DiscNumber,
    int TrackNumber,
    string Title,
    string Artist,
    int DurationMs,
    string? MusicBrainzRecordingId,
    string? Isrc
);

public sealed record CachedAlbumRecord(
    string CacheKey,
    string? MusicBrainzReleaseGroupId,
    string? MusicBrainzReleaseId,
    string Title,
    string Artist,
    int? ReleaseYear,
    string? CoverUrl,
    IReadOnlyList<CachedAlbumTrack> Tracks,
    DateTimeOffset UpdatedAtUtc
);

public sealed record AcquisitionJobEntity(
    string JobId,
    AcquisitionKind Kind,
    string DisplayTitle,
    string DisplayArtist,
    string PayloadJson,
    AcquisitionState State,
    int ProgressPercent,
    string? StatusDetail,
    string? OutputCodecSummary,
    string? RequestedByUserId,
    DateTimeOffset CreatedAtUtc,
    DateTimeOffset UpdatedAtUtc
);

/// <summary>
/// Lightweight SQLite WAL store for MusicBrainz partial-album caches (~3.5 KB/album),
/// Soulseek acquisition jobs, and dynamic runtime audio settings.
/// </summary>
public sealed class PanaDatabase
{
    private readonly string _connectionString;
    private readonly SemaphoreSlim _initLock = new(1, 1);
    private bool _initialized;

    public PanaDatabase(IOptions<PanaOptions> options)
    {
        var dbPath = options.Value.Paths.DatabasePath;
        if (!dbPath.Equals(":memory:", StringComparison.OrdinalIgnoreCase))
        {
            var dir = Path.GetDirectoryName(Path.GetFullPath(dbPath));
            if (!string.IsNullOrEmpty(dir))
            {
                Directory.CreateDirectory(dir);
            }
        }

        _connectionString = new SqliteConnectionStringBuilder
        {
            DataSource = dbPath,
            Mode = SqliteOpenMode.ReadWriteCreate,
            Cache = SqliteCacheMode.Shared
        }.ToString();
    }

    public async Task InitializeAsync(CancellationToken ct = default)
    {
        if (_initialized) return;
        await _initLock.WaitAsync(ct);
        try
        {
            if (_initialized) return;
            await using var conn = new SqliteConnection(_connectionString);
            await conn.OpenAsync(ct);

            await using var cmd = conn.CreateCommand();
            cmd.CommandText = """
                PRAGMA journal_mode = WAL;
                PRAGMA synchronous = NORMAL;

                CREATE TABLE IF NOT EXISTS album_metadata_cache (
                    cache_key TEXT PRIMARY KEY,
                    mb_release_group_id TEXT,
                    mb_release_id TEXT,
                    title TEXT NOT NULL,
                    artist TEXT NOT NULL,
                    release_year INTEGER,
                    cover_url TEXT,
                    tracks_json TEXT NOT NULL,
                    updated_at_utc TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_album_cache_mbid ON album_metadata_cache(mb_release_group_id);

                CREATE TABLE IF NOT EXISTS acquisition_jobs (
                    job_id TEXT PRIMARY KEY,
                    kind INTEGER NOT NULL,
                    display_title TEXT NOT NULL,
                    display_artist TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    state INTEGER NOT NULL,
                    progress_percent INTEGER NOT NULL,
                    status_detail TEXT,
                    output_codec_summary TEXT,
                    requested_by_user_id TEXT,
                    created_at_utc TEXT NOT NULL,
                    updated_at_utc TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_jobs_state ON acquisition_jobs(state);

                CREATE TABLE IF NOT EXISTS runtime_settings (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                """;
            await cmd.ExecuteNonQueryAsync(ct);
            _initialized = true;
        }
        finally
        {
            _initLock.Release();
        }
    }

    public static string BuildAlbumCacheKey(string artist, string album) =>
        $"{NormalizeKey(artist)}||{NormalizeKey(album)}";

    public static string NormalizeKey(string input) =>
        new string(input.Trim().ToLowerInvariant().Where(c => char.IsLetterOrDigit(c) || char.IsWhiteSpace(c)).ToArray())
            .Replace("  ", " ");

    public async Task<CachedAlbumRecord?> GetCachedAlbumAsync(
        string? mbReleaseGroupId,
        string? artist,
        string? album,
        CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);

        await using var cmd = conn.CreateCommand();
        if (!string.IsNullOrWhiteSpace(mbReleaseGroupId))
        {
            cmd.CommandText = "SELECT * FROM album_metadata_cache WHERE mb_release_group_id = $mbid LIMIT 1;";
            cmd.Parameters.AddWithValue("$mbid", mbReleaseGroupId.Trim());
        }
        else if (!string.IsNullOrWhiteSpace(artist) && !string.IsNullOrWhiteSpace(album))
        {
            cmd.CommandText = "SELECT * FROM album_metadata_cache WHERE cache_key = $key LIMIT 1;";
            cmd.Parameters.AddWithValue("$key", BuildAlbumCacheKey(artist, album));
        }
        else
        {
            return null;
        }

        await using var reader = await cmd.ExecuteReaderAsync(ct);
        if (!await reader.ReadAsync(ct)) return null;

        var tracksJson = reader.GetString(reader.GetOrdinal("tracks_json"));
        var tracks = JsonSerializer.Deserialize<List<CachedAlbumTrack>>(tracksJson) ?? [];

        return new CachedAlbumRecord(
            CacheKey: reader.GetString(reader.GetOrdinal("cache_key")),
            MusicBrainzReleaseGroupId: reader.IsDBNull(reader.GetOrdinal("mb_release_group_id")) ? null : reader.GetString(reader.GetOrdinal("mb_release_group_id")),
            MusicBrainzReleaseId: reader.IsDBNull(reader.GetOrdinal("mb_release_id")) ? null : reader.GetString(reader.GetOrdinal("mb_release_id")),
            Title: reader.GetString(reader.GetOrdinal("title")),
            Artist: reader.GetString(reader.GetOrdinal("artist")),
            ReleaseYear: reader.IsDBNull(reader.GetOrdinal("release_year")) ? null : reader.GetInt32(reader.GetOrdinal("release_year")),
            CoverUrl: reader.IsDBNull(reader.GetOrdinal("cover_url")) ? null : reader.GetString(reader.GetOrdinal("cover_url")),
            Tracks: tracks,
            UpdatedAtUtc: DateTimeOffset.Parse(reader.GetString(reader.GetOrdinal("updated_at_utc")))
        );
    }

    public async Task UpsertCachedAlbumAsync(CachedAlbumRecord record, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);

        await using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            INSERT INTO album_metadata_cache
                (cache_key, mb_release_group_id, mb_release_id, title, artist, release_year, cover_url, tracks_json, updated_at_utc)
            VALUES
                ($key, $rgid, $rid, $title, $artist, $year, $cover, $tracks, $updated)
            ON CONFLICT(cache_key) DO UPDATE SET
                mb_release_group_id = excluded.mb_release_group_id,
                mb_release_id = excluded.mb_release_id,
                title = excluded.title,
                artist = excluded.artist,
                release_year = excluded.release_year,
                cover_url = excluded.cover_url,
                tracks_json = excluded.tracks_json,
                updated_at_utc = excluded.updated_at_utc;
            """;
        cmd.Parameters.AddWithValue("$key", record.CacheKey);
        cmd.Parameters.AddWithValue("$rgid", (object?)record.MusicBrainzReleaseGroupId ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$rid", (object?)record.MusicBrainzReleaseId ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$title", record.Title);
        cmd.Parameters.AddWithValue("$artist", record.Artist);
        cmd.Parameters.AddWithValue("$year", (object?)record.ReleaseYear ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$cover", (object?)record.CoverUrl ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$tracks", JsonSerializer.Serialize(record.Tracks));
        cmd.Parameters.AddWithValue("$updated", record.UpdatedAtUtc.ToString("O"));
        await cmd.ExecuteNonQueryAsync(ct);
    }

    public async Task<int> DeleteCachedAlbumAsync(
        string? mbReleaseGroupId,
        string? artist,
        string? album,
        CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);

        await using var cmd = conn.CreateCommand();
        if (!string.IsNullOrWhiteSpace(mbReleaseGroupId) && !string.IsNullOrWhiteSpace(artist) && !string.IsNullOrWhiteSpace(album))
        {
            cmd.CommandText = "DELETE FROM album_metadata_cache WHERE mb_release_group_id = $mbid OR cache_key = $key;";
            cmd.Parameters.AddWithValue("$mbid", mbReleaseGroupId.Trim());
            cmd.Parameters.AddWithValue("$key", BuildAlbumCacheKey(artist, album));
        }
        else if (!string.IsNullOrWhiteSpace(mbReleaseGroupId))
        {
            cmd.CommandText = "DELETE FROM album_metadata_cache WHERE mb_release_group_id = $mbid;";
            cmd.Parameters.AddWithValue("$mbid", mbReleaseGroupId.Trim());
        }
        else if (!string.IsNullOrWhiteSpace(artist) && !string.IsNullOrWhiteSpace(album))
        {
            cmd.CommandText = "DELETE FROM album_metadata_cache WHERE cache_key = $key;";
            cmd.Parameters.AddWithValue("$key", BuildAlbumCacheKey(artist, album));
        }
        else
        {
            return 0;
        }
        return await cmd.ExecuteNonQueryAsync(ct);
    }

    public async Task<bool> DeleteJobAsync(string jobId, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = "DELETE FROM acquisition_jobs WHERE job_id = $id;";
        cmd.Parameters.AddWithValue("$id", jobId);
        return await cmd.ExecuteNonQueryAsync(ct) > 0;
    }

    public Task<int> ClearFinishedJobsAsync(CancellationToken ct = default) =>
        ClearFinishedJobsForUserAsync(userId: null, isAdmin: true, ct);

    public async Task<int> ClearFinishedJobsForUserAsync(string? userId, bool isAdmin, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        if (isAdmin || string.IsNullOrWhiteSpace(userId))
        {
            cmd.CommandText = "DELETE FROM acquisition_jobs WHERE state IN ($completed, $failed);";
        }
        else
        {
            cmd.CommandText = "DELETE FROM acquisition_jobs WHERE state IN ($completed, $failed) AND requested_by_user_id = $uid;";
            cmd.Parameters.AddWithValue("$uid", userId);
        }
        cmd.Parameters.AddWithValue("$completed", (int)AcquisitionState.Completed);
        cmd.Parameters.AddWithValue("$failed", (int)AcquisitionState.Failed);
        return await cmd.ExecuteNonQueryAsync(ct);
    }

    public async Task<IReadOnlyList<AcquisitionJobEntity>> ListUnfinishedJobsAsync(CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT * FROM acquisition_jobs WHERE state NOT IN ($completed, $failed) ORDER BY created_at_utc ASC;";
        cmd.Parameters.AddWithValue("$completed", (int)AcquisitionState.Completed);
        cmd.Parameters.AddWithValue("$failed", (int)AcquisitionState.Failed);
        var list = new List<AcquisitionJobEntity>();
        await using var reader = await cmd.ExecuteReaderAsync(ct);
        while (await reader.ReadAsync(ct))
        {
            list.Add(ReadJob(reader));
        }
        return list;
    }

    public async Task<AcquisitionJobEntity?> FindActiveDuplicateJobAsync(
        AcquisitionKind kind,
        string displayTitle,
        string displayArtist,
        CancellationToken ct = default)
    {
        var unfinished = await ListUnfinishedJobsAsync(ct);
        var normTitle = NormalizeKey(displayTitle);
        var normArtist = NormalizeKey(displayArtist);
        return unfinished.FirstOrDefault(j =>
            j.Kind == kind
            && NormalizeKey(j.DisplayTitle) == normTitle
            && (string.IsNullOrEmpty(normArtist) || NormalizeKey(j.DisplayArtist) == normArtist));
    }

    public async Task<int> GetCachedAlbumCountAsync(CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT COUNT(*) FROM album_metadata_cache;";
        return Convert.ToInt32(await cmd.ExecuteScalarAsync(ct));
    }

    public async Task InsertJobAsync(AcquisitionJobEntity job, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            INSERT INTO acquisition_jobs
                (job_id, kind, display_title, display_artist, payload_json, state, progress_percent, status_detail, output_codec_summary, requested_by_user_id, created_at_utc, updated_at_utc)
            VALUES
                ($id, $kind, $title, $artist, $payload, $state, $pct, $detail, $codec, $uid, $created, $updated);
            """;
        cmd.Parameters.AddWithValue("$id", job.JobId);
        cmd.Parameters.AddWithValue("$kind", (int)job.Kind);
        cmd.Parameters.AddWithValue("$title", job.DisplayTitle);
        cmd.Parameters.AddWithValue("$artist", job.DisplayArtist);
        cmd.Parameters.AddWithValue("$payload", job.PayloadJson);
        cmd.Parameters.AddWithValue("$state", (int)job.State);
        cmd.Parameters.AddWithValue("$pct", job.ProgressPercent);
        cmd.Parameters.AddWithValue("$detail", (object?)job.StatusDetail ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$codec", (object?)job.OutputCodecSummary ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$uid", (object?)job.RequestedByUserId ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$created", job.CreatedAtUtc.ToString("O"));
        cmd.Parameters.AddWithValue("$updated", job.UpdatedAtUtc.ToString("O"));
        await cmd.ExecuteNonQueryAsync(ct);
    }

    public async Task UpdateJobStateAsync(
        string jobId,
        AcquisitionState state,
        int progressPercent,
        string? statusDetail = null,
        string? outputCodecSummary = null,
        CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            UPDATE acquisition_jobs
            SET state = $state,
                progress_percent = $pct,
                status_detail = COALESCE($detail, status_detail),
                output_codec_summary = COALESCE($codec, output_codec_summary),
                updated_at_utc = $updated
            WHERE job_id = $id;
            """;
        cmd.Parameters.AddWithValue("$id", jobId);
        cmd.Parameters.AddWithValue("$state", (int)state);
        cmd.Parameters.AddWithValue("$pct", progressPercent);
        cmd.Parameters.AddWithValue("$detail", (object?)statusDetail ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$codec", (object?)outputCodecSummary ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$updated", DateTimeOffset.UtcNow.ToString("O"));
        await cmd.ExecuteNonQueryAsync(ct);
    }

    public async Task<AcquisitionJobEntity?> GetJobAsync(string jobId, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT * FROM acquisition_jobs WHERE job_id = $id LIMIT 1;";
        cmd.Parameters.AddWithValue("$id", jobId);
        await using var reader = await cmd.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct) ? ReadJob(reader) : null;
    }

    public async Task<IReadOnlyList<AcquisitionJobEntity>> ListJobsAsync(int limit = 100, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT * FROM acquisition_jobs ORDER BY created_at_utc DESC LIMIT $limit;";
        cmd.Parameters.AddWithValue("$limit", limit);
        var list = new List<AcquisitionJobEntity>();
        await using var reader = await cmd.ExecuteReaderAsync(ct);
        while (await reader.ReadAsync(ct))
        {
            list.Add(ReadJob(reader));
        }
        return list;
    }

    public async Task<PanaAudioSettingsDto> GetAudioSettingsAsync(AudioOptions defaults, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = "SELECT value FROM runtime_settings WHERE key = 'audio_settings' LIMIT 1;";
        var raw = await cmd.ExecuteScalarAsync(ct) as string;
        if (!string.IsNullOrWhiteSpace(raw))
        {
            var parsed = JsonSerializer.Deserialize<PanaAudioSettingsDto>(raw);
            if (parsed is not null) return parsed;
        }
        return new PanaAudioSettingsDto(defaults.Codec, defaults.BitrateKbps, defaults.KeepOriginalLossless);
    }

    public async Task SaveAudioSettingsAsync(PanaAudioSettingsDto settings, CancellationToken ct = default)
    {
        await InitializeAsync(ct);
        await using var conn = new SqliteConnection(_connectionString);
        await conn.OpenAsync(ct);
        await using var cmd = conn.CreateCommand();
        cmd.CommandText = """
            INSERT INTO runtime_settings (key, value) VALUES ('audio_settings', $val)
            ON CONFLICT(key) DO UPDATE SET value = excluded.value;
            """;
        cmd.Parameters.AddWithValue("$val", JsonSerializer.Serialize(settings));
        await cmd.ExecuteNonQueryAsync(ct);
    }

    private static AcquisitionJobEntity ReadJob(SqliteDataReader r) => new(
        JobId: r.GetString(r.GetOrdinal("job_id")),
        Kind: (AcquisitionKind)r.GetInt32(r.GetOrdinal("kind")),
        DisplayTitle: r.GetString(r.GetOrdinal("display_title")),
        DisplayArtist: r.GetString(r.GetOrdinal("display_artist")),
        PayloadJson: r.GetString(r.GetOrdinal("payload_json")),
        State: (AcquisitionState)r.GetInt32(r.GetOrdinal("state")),
        ProgressPercent: r.GetInt32(r.GetOrdinal("progress_percent")),
        StatusDetail: r.IsDBNull(r.GetOrdinal("status_detail")) ? null : r.GetString(r.GetOrdinal("status_detail")),
        OutputCodecSummary: r.IsDBNull(r.GetOrdinal("output_codec_summary")) ? null : r.GetString(r.GetOrdinal("output_codec_summary")),
        RequestedByUserId: r.IsDBNull(r.GetOrdinal("requested_by_user_id")) ? null : r.GetString(r.GetOrdinal("requested_by_user_id")),
        CreatedAtUtc: DateTimeOffset.Parse(r.GetString(r.GetOrdinal("created_at_utc"))),
        UpdatedAtUtc: DateTimeOffset.Parse(r.GetString(r.GetOrdinal("updated_at_utc")))
    );
}
