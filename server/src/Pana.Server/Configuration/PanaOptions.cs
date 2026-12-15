namespace Pana.Server.Configuration;

public sealed class PanaOptions
{
    public const string SectionName = "PANA";

    public string InternalApiSecret { get; set; } = string.Empty;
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
    /// <summary>Default server ingestion codec (opus, flac, mp3, aac).</summary>
    public string Codec { get; set; } = "opus";

    /// <summary>Default target bitrate in kbps when transcoding (server default: 160).</summary>
    public int BitrateKbps { get; set; } = 160;

    /// <summary>When true, preserves lossless sources without transcoding.</summary>
    public bool KeepOriginalLossless { get; set; } = false;
}

public sealed class PathsOptions
{
    public string SlskdDownloads { get; set; } = "/downloads";
    public string MusicLibrary { get; set; } = "/music";
    public string DatabasePath { get; set; } = "data/pana.db";
}

public sealed class MusicBrainzOptions
{
    public string UserAgent { get; set; } = "Pana/1.0 (+https://github.com/pana-music/pana)";
    public int MinIntervalMs { get; set; } = 1100;
}
