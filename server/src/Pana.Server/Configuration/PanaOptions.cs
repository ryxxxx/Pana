namespace Pana.Server.Configuration;

public sealed class PanaOptions
{
    public const string SectionName = "PANA";

    public string InternalApiSecret { get; set; } = string.Empty;
    public bool AllowUnauthenticatedDev { get; set; } = false;
    public bool AllowNonAdminAcquisitions { get; set; } = true;
    public JellyfinOptions Jellyfin { get; set; } = new();
    public SlskdOptions Slskd { get; set; } = new();
    public AudioOptions Audio { get; set; } = new();
    public PathsOptions Paths { get; set; } = new();
    public MusicBrainzOptions MusicBrainz { get; set; } = new();
}

public sealed class JellyfinOptions
{
    public string BaseUrl { get; set; } = string.Empty;
    public string ApiKey { get; set; } = string.Empty;
}

public sealed class SlskdOptions
{
    public string BaseUrl { get; set; } = string.Empty;
    public string ApiKey { get; set; } = string.Empty;
    public int SearchMinIntervalMs { get; set; } = 4000;
    public int SearchWaitMs { get; set; } = 6000;
}

public sealed class AudioOptions
{
    /// <summary>
    /// When true, `pana` watches finished slskd downloads, transcodes to TargetCodec/BitrateKbps,
    /// writes MusicBrainz/cover/lyrics tags, and moves files into MusicLibrary.
    /// Set to false if your existing slskd container already runs its own Opus 160 post-script.
    /// </summary>
    public bool PostProcessEnabled { get; set; } = true;

    /// <summary>Default server ingestion codec (opus, flac, mp3, aac).</summary>
    public string Codec { get; set; } = "opus";

    /// <summary>Default target bitrate in kbps when transcoding (server default: 160).</summary>
    public int BitrateKbps { get; set; } = 160;

    /// <summary>When true, preserves lossless sources without transcoding.</summary>
    public bool KeepOriginalLossless { get; set; } = false;

    /// <summary>Removes temporary source files from SlskdDownloads after verified library import.</summary>
    public bool CleanupSourceDownloads { get; set; } = true;

    /// <summary>Fetches and writes synced .lrc sidecar lyrics from LRCLIB during track ingestion.</summary>
    public bool EnableLyricsFetch { get; set; } = true;
}

public sealed class PathsOptions
{
    public string SlskdDownloads { get; set; } = "/downloads";
    public string MusicLibrary { get; set; } = "/music";
    /// <summary>
    /// Optional path prefix as seen inside the Jellyfin container (e.g. "/data/library/music")
    /// when different from pana's MusicLibrary mount ("/music"), used for targeted /Library/Media/Updated calls.
    /// </summary>
    public string JellyfinMusicLibrary { get; set; } = string.Empty;
    public string DatabasePath { get; set; } = "data/pana.db";
}

public sealed class MusicBrainzOptions
{
    public string UserAgent { get; set; } = "Pana/1.0 (+https://github.com/pana-music/pana)";
    public int MinIntervalMs { get; set; } = 1100;
    public bool EnableBackgroundBackfill { get; set; } = true;
}
