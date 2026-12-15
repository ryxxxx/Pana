using System.Diagnostics;
using Microsoft.Extensions.Options;
using Pana.Contracts;
using Pana.Server.Configuration;

namespace Pana.Server.Services;

public sealed record TrackTagMetadata(
    string Title,
    string Artist,
    string Album,
    uint DiscNumber,
    uint TrackNumber,
    string? MusicBrainzReleaseGroupId,
    string? MusicBrainzRecordingId
);

/// <summary>
/// Configurable FFmpeg transcoding pipeline (default: Opus 160 kbps) + TagLibSharp
/// MusicBrainz tagging + atomic placement into Jellyfin's `/music` library directory.
/// </summary>
public sealed class AudioTranscoderService
{
    private readonly PathsOptions _paths;
    private readonly ILogger<AudioTranscoderService> _logger;

    public AudioTranscoderService(IOptions<PanaOptions> options, ILogger<AudioTranscoderService> logger)
    {
        _paths = options.Value.Paths;
        _logger = logger;
    }

    public async Task<string> ProcessAndImportAsync(
        string sourceFilePath,
        TrackTagMetadata metadata,
        PanaAudioSettingsDto audioSettings,
        CancellationToken ct = default)
    {
        var safeArtist = SanitizePathSegment(metadata.Artist);
        var safeAlbum = SanitizePathSegment(string.IsNullOrWhiteSpace(metadata.Album) ? "Singles" : metadata.Album);
        var safeTitle = SanitizePathSegment(metadata.Title);

        var sourceExt = Path.GetExtension(sourceFilePath).ToLowerInvariant();
        var keepLossless = audioSettings.KeepOriginalLossless && sourceExt is ".flac" or ".alac" or ".wav";
        var targetExt = keepLossless ? sourceExt : ResolveExtension(audioSettings.TargetCodec);

        var albumDir = Path.Combine(_paths.MusicLibrary, safeArtist, safeAlbum);
        Directory.CreateDirectory(albumDir);

        var trackPrefix = metadata.TrackNumber > 0 ? $"{metadata.TrackNumber:00} - " : "";
        var finalPath = Path.Combine(albumDir, $"{trackPrefix}{safeTitle}{targetExt}");
        var tempPath = finalPath + ".pana.tmp" + targetExt;

        if (keepLossless)
        {
            File.Copy(sourceFilePath, tempPath, overwrite: true);
        }
        else
        {
            var args = BuildFfmpegArgs(sourceFilePath, tempPath, audioSettings);
            await RunFfmpegAsync(args, ct);
        }

        ApplyTags(tempPath, metadata);
        File.Move(tempPath, finalPath, overwrite: true);
        _logger.LogInformation("Imported track to {FinalPath} ({Codec} {Bitrate}k)", finalPath, audioSettings.TargetCodec, audioSettings.TargetBitrateKbps);
        return finalPath;
    }

    public static string BuildFfmpegArgs(string inputPath, string outputPath, PanaAudioSettingsDto settings)
    {
        var codecArgs = settings.TargetCodec.ToLowerInvariant() switch
        {
            "opus" => $"-c:a libopus -b:a {Math.Clamp(settings.TargetBitrateKbps, 64, 512)}k -vbr on -compression_level 10",
            "aac" or "m4a" => $"-c:a aac -b:a {Math.Clamp(settings.TargetBitrateKbps, 96, 320)}k",
            "mp3" => $"-c:a libmp3lame -b:a {Math.Clamp(settings.TargetBitrateKbps, 128, 320)}k",
            "flac" => "-c:a flac",
            _ => $"-c:a libopus -b:a {Math.Clamp(settings.TargetBitrateKbps, 64, 512)}k -vbr on"
        };

        return $"-y -hide_banner -loglevel error -i \"{inputPath}\" -vn {codecArgs} \"{outputPath}\"";
    }

    public static string ResolveExtension(string codec) => codec.ToLowerInvariant() switch
    {
        "opus" => ".opus",
        "flac" => ".flac",
        "mp3" => ".mp3",
        "aac" or "m4a" => ".m4a",
        _ => ".opus"
    };

    public static string SanitizePathSegment(string value)
    {
        var invalid = Path.GetInvalidFileNameChars();
        var cleaned = new string(value.Select(ch => invalid.Contains(ch) ? '_' : ch).ToArray()).Trim();
        return string.IsNullOrWhiteSpace(cleaned) ? "Unknown" : cleaned;
    }

    private static void ApplyTags(string filePath, TrackTagMetadata metadata)
    {
        using var file = TagLib.File.Create(filePath);
        file.Tag.Title = metadata.Title;
        file.Tag.Performers = [metadata.Artist];
        file.Tag.AlbumArtists = [metadata.Artist];
        file.Tag.Album = metadata.Album;
        file.Tag.Disc = metadata.DiscNumber;
        file.Tag.Track = metadata.TrackNumber;
        if (!string.IsNullOrWhiteSpace(metadata.MusicBrainzReleaseGroupId))
            file.Tag.MusicBrainzReleaseGroupId = metadata.MusicBrainzReleaseGroupId;
        if (!string.IsNullOrWhiteSpace(metadata.MusicBrainzRecordingId))
            file.Tag.MusicBrainzTrackId = metadata.MusicBrainzRecordingId;
        file.Save();
    }

    private static async Task RunFfmpegAsync(string arguments, CancellationToken ct)
    {
        using var proc = new Process
        {
            StartInfo = new ProcessStartInfo
            {
                FileName = "ffmpeg",
                Arguments = arguments,
                RedirectStandardError = true,
                RedirectStandardOutput = true,
                UseShellExecute = false,
                CreateNoWindow = true
            }
        };

        proc.Start();
        var stderr = await proc.StandardError.ReadToEndAsync(ct);
        await proc.WaitForExitAsync(ct);

        if (proc.ExitCode != 0)
        {
            throw new InvalidOperationException($"ffmpeg failed (exit {proc.ExitCode}): {stderr}");
        }
    }
}
