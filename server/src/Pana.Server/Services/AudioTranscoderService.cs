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
    string? MusicBrainzRecordingId,
    uint? ReleaseYear = null,
    string? Isrc = null,
    byte[]? CoverArtBytes = null,
    string? CoverArtMimeType = null,
    string? EmbeddedLyrics = null,
    string? SyncedLrcContent = null
);

/// <summary>
/// Configurable FFmpeg transcoding pipeline (default: Opus 160 kbps) + TagLibSharp
/// MusicBrainz/ISRC/Year/CoverArt/Lyrics tagging + atomic placement into Jellyfin's `/music` directory.
/// Hardened against Linux path traversal, symlink escape, and CLI argument injection.
/// </summary>
public sealed class AudioTranscoderService
{
    private static readonly HashSet<char> ForbiddenSegmentChars =
    [
        '/', '\\', ':', '*', '?', '"', '<', '>', '|', '$', '`', '\0'
    ];

    private readonly PathsOptions _paths;
    private readonly AudioOptions _audioOptions;
    private readonly ILogger<AudioTranscoderService> _logger;

    public AudioTranscoderService(IOptions<PanaOptions> options, ILogger<AudioTranscoderService> logger)
    {
        _paths = options.Value.Paths;
        _audioOptions = options.Value.Audio;
        _logger = logger;
    }

    public async Task<string> ProcessAndImportAsync(
        string sourceFilePath,
        TrackTagMetadata metadata,
        PanaAudioSettingsDto audioSettings,
        CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(sourceFilePath) || !File.Exists(sourceFilePath))
        {
            throw new FileNotFoundException("Downloaded audio file could not be located.");
        }

        var sourceAttrs = File.GetAttributes(sourceFilePath);
        if ((sourceAttrs & FileAttributes.ReparsePoint) != 0)
        {
            throw new InvalidOperationException("Refusing to process symbolic link in downloads directory.");
        }

        var primaryAlbumArtist = SplitArtists(metadata.Artist)[0];
        var safeArtist = SanitizePathSegment(primaryAlbumArtist);
        var safeAlbum = SanitizePathSegment(string.IsNullOrWhiteSpace(metadata.Album) ? "Singles" : metadata.Album);
        var safeTitle = SanitizePathSegment(metadata.Title);

        var sourceExt = Path.GetExtension(sourceFilePath).ToLowerInvariant();
        var keepLossless = audioSettings.KeepOriginalLossless && sourceExt is ".flac" or ".alac" or ".wav";
        var targetExt = keepLossless ? sourceExt : ResolveExtension(audioSettings.TargetCodec);
        var alreadyOpus = sourceExt == ".opus" && targetExt == ".opus";

        var libraryRoot = Path.GetFullPath(_paths.MusicLibrary);
        var albumDir = EnsurePathWithinRoot(libraryRoot, Path.Combine(libraryRoot, safeArtist, safeAlbum));
        Directory.CreateDirectory(albumDir);

        var trackPrefix = metadata.TrackNumber > 0 ? $"{metadata.TrackNumber:00} - " : "";
        var finalPath = EnsurePathWithinRoot(libraryRoot, Path.Combine(albumDir, $"{trackPrefix}{safeTitle}{targetExt}"));
        var tempPath = EnsurePathWithinRoot(libraryRoot, finalPath + ".pana.tmp" + targetExt);

        try
        {
            if (keepLossless || alreadyOpus)
            {
                File.Copy(sourceFilePath, tempPath, overwrite: true);
            }
            else
            {
                var argList = BuildFfmpegArgumentList(sourceFilePath, tempPath, audioSettings);
                await RunFfmpegAsync(argList, ct);
            }

            // Preserve source embedded artwork if caller did not supply external cover art
            var enrichedMeta = metadata;
            if (enrichedMeta.CoverArtBytes is null || enrichedMeta.CoverArtBytes.Length == 0)
            {
                var (srcPicBytes, srcMime) = TryExtractSourceCoverArt(sourceFilePath);
                if (srcPicBytes is { Length: > 0 })
                {
                    enrichedMeta = enrichedMeta with { CoverArtBytes = srcPicBytes, CoverArtMimeType = srcMime };
                }
            }

            ApplyTags(tempPath, enrichedMeta);
            File.Move(tempPath, finalPath, overwrite: true);

            if (!string.IsNullOrWhiteSpace(enrichedMeta.SyncedLrcContent))
            {
                var lrcPath = EnsurePathWithinRoot(libraryRoot, Path.ChangeExtension(finalPath, ".lrc"));
                await File.WriteAllTextAsync(lrcPath, enrichedMeta.SyncedLrcContent, ct);
            }
        }
        finally
        {
            if (File.Exists(tempPath))
            {
                try { File.Delete(tempPath); } catch { /* ignore */ }
            }
        }

        if (_audioOptions.CleanupSourceDownloads)
        {
            TryCleanupSourceDownload(sourceFilePath);
        }

        _logger.LogInformation("Imported track to {FinalPath} ({Codec} {Bitrate}k)", finalPath, audioSettings.TargetCodec, audioSettings.TargetBitrateKbps);
        return finalPath;
    }

    public static IReadOnlyList<string> BuildFfmpegArgumentList(
        string inputPath,
        string outputPath,
        PanaAudioSettingsDto settings)
    {
        var args = new List<string>
        {
            "-nostdin",
            "-y",
            "-hide_banner",
            "-loglevel",
            "error",
            "-protocol_whitelist",
            "file,pipe",
            "-i",
            $"file:{inputPath}",
            "-vn"
        };

        switch (settings.TargetCodec.Trim().ToLowerInvariant())
        {
            case "opus":
                args.AddRange(["-c:a", "libopus", "-b:a", $"{Math.Clamp(settings.TargetBitrateKbps, 64, 512)}k", "-vbr", "on", "-compression_level", "10"]);
                break;
            case "aac":
            case "m4a":
                args.AddRange(["-c:a", "aac", "-b:a", $"{Math.Clamp(settings.TargetBitrateKbps, 96, 320)}k"]);
                break;
            case "mp3":
                args.AddRange(["-c:a", "libmp3lame", "-b:a", $"{Math.Clamp(settings.TargetBitrateKbps, 128, 320)}k"]);
                break;
            case "flac":
                args.AddRange(["-c:a", "flac"]);
                break;
            default:
                args.AddRange(["-c:a", "libopus", "-b:a", $"{Math.Clamp(settings.TargetBitrateKbps, 64, 512)}k", "-vbr", "on"]);
                break;
        }

        args.Add($"file:{outputPath}");
        return args;
    }

    public static string BuildFfmpegArgs(string inputPath, string outputPath, PanaAudioSettingsDto settings) =>
        string.Join(' ', BuildFfmpegArgumentList(inputPath, outputPath, settings));

    public static string ResolveExtension(string codec) => codec.Trim().ToLowerInvariant() switch
    {
        "opus" => ".opus",
        "flac" => ".flac",
        "mp3" => ".mp3",
        "aac" or "m4a" => ".m4a",
        _ => ".opus"
    };

    public static string SanitizePathSegment(string? value)
    {
        if (string.IsNullOrWhiteSpace(value)) return "Unknown";

        var invalidOs = Path.GetInvalidFileNameChars();
        var chars = new List<char>(Math.Min(value.Length, 120));
        foreach (var ch in value)
        {
            if (char.IsControl(ch) || ForbiddenSegmentChars.Contains(ch) || invalidOs.Contains(ch))
            {
                chars.Add('_');
            }
            else
            {
                chars.Add(ch);
            }
        }

        var cleaned = new string(chars.ToArray()).Trim().Trim('.');
        if (cleaned.Length > 120)
        {
            cleaned = cleaned[..120].Trim().Trim('.');
        }

        if (string.IsNullOrWhiteSpace(cleaned) || cleaned is "." or "..")
        {
            return "Unknown";
        }

        return cleaned;
    }

    public static string EnsurePathWithinRoot(string rootDirectory, string candidatePath)
    {
        var fullRoot = Path.GetFullPath(rootDirectory).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar)
            + Path.DirectorySeparatorChar;
        var fullCandidate = Path.GetFullPath(candidatePath);

        if (!fullCandidate.StartsWith(fullRoot, StringComparison.Ordinal))
        {
            throw new InvalidOperationException("Resolved path escapes configured root directory.");
        }

        return fullCandidate;
    }

    private void TryCleanupSourceDownload(string sourceFilePath)
    {
        try
        {
            if (string.IsNullOrWhiteSpace(_paths.SlskdDownloads) || !Directory.Exists(_paths.SlskdDownloads)) return;
            var safePath = EnsurePathWithinRoot(_paths.SlskdDownloads, sourceFilePath);
            if (File.Exists(safePath))
            {
                File.Delete(safePath);
            }
        }
        catch (Exception ex)
        {
            _logger.LogDebug(ex, "Non-fatal cleanup skipped for {SourceFile}", sourceFilePath);
        }
    }

    private static (byte[]? Bytes, string? MimeType) TryExtractSourceCoverArt(string sourcePath)
    {
        try
        {
            using var src = TagLib.File.Create(sourcePath);
            var pic = src.Tag.Pictures?.FirstOrDefault(p => p.Data is { Count: > 0 });
            return pic is null ? (null, null) : (pic.Data.Data, pic.MimeType);
        }
        catch
        {
            return (null, null);
        }
    }

    internal static void ApplyTags(string filePath, TrackTagMetadata metadata)
    {
        using var file = TagLib.File.Create(filePath);
        file.Tag.Title = metadata.Title;
        var splitArtists = SplitArtists(metadata.Artist);
        file.Tag.Performers = splitArtists;
        file.Tag.AlbumArtists = [splitArtists[0]];
        file.Tag.Album = metadata.Album;
        file.Tag.Disc = metadata.DiscNumber;
        file.Tag.Track = metadata.TrackNumber;

        if (metadata.ReleaseYear is > 1800 and < 2200)
        {
            file.Tag.Year = metadata.ReleaseYear.Value;
        }

        if (!string.IsNullOrWhiteSpace(metadata.MusicBrainzReleaseGroupId))
            file.Tag.MusicBrainzReleaseGroupId = metadata.MusicBrainzReleaseGroupId;
        if (!string.IsNullOrWhiteSpace(metadata.MusicBrainzRecordingId))
            file.Tag.MusicBrainzTrackId = metadata.MusicBrainzRecordingId;

        if (!string.IsNullOrWhiteSpace(metadata.EmbeddedLyrics))
        {
            file.Tag.Lyrics = metadata.EmbeddedLyrics;
        }

        if (!string.IsNullOrWhiteSpace(metadata.Isrc))
        {
            var cleanIsrc = metadata.Isrc.Trim();
            if (file.GetTag(TagLib.TagTypes.Xiph, false) is TagLib.Ogg.XiphComment xiph)
            {
                xiph.SetField("ISRC", cleanIsrc);
            }
            if (file.GetTag(TagLib.TagTypes.Id3v2, false) is TagLib.Id3v2.Tag id3)
            {
                id3.SetTextFrame("TSRC", cleanIsrc);
            }
        }

        if (metadata.CoverArtBytes is { Length: > 0 })
        {
            var pic = new TagLib.Picture(new TagLib.ByteVector(metadata.CoverArtBytes))
            {
                Type = TagLib.PictureType.FrontCover,
                MimeType = string.IsNullOrWhiteSpace(metadata.CoverArtMimeType) ? "image/jpeg" : metadata.CoverArtMimeType,
                Description = "Front Cover"
            };
            file.Tag.Pictures = [pic];
        }

        file.Save();
    }

    private static string[] SplitArtists(string rawArtist)
    {
        if (string.IsNullOrWhiteSpace(rawArtist)) return ["Unknown Artist"];
        var parts = rawArtist
            .Split([", ", " & ", " feat. ", " ft. ", " / ", "; "], StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        return parts.Length > 0 ? parts : [rawArtist.Trim()];
    }

    private static async Task RunFfmpegAsync(IReadOnlyList<string> argumentList, CancellationToken ct)
    {
        var startInfo = new ProcessStartInfo
        {
            FileName = "ffmpeg",
            RedirectStandardError = true,
            RedirectStandardOutput = true,
            UseShellExecute = false,
            CreateNoWindow = true
        };

        foreach (var arg in argumentList)
        {
            startInfo.ArgumentList.Add(arg);
        }

        using var proc = new Process { StartInfo = startInfo };
        proc.Start();
        var stderr = await proc.StandardError.ReadToEndAsync(ct);
        await proc.WaitForExitAsync(ct);

        if (proc.ExitCode != 0)
        {
            throw new InvalidOperationException($"Audio transcoding failed (exit {proc.ExitCode}): {stderr}");
        }
    }
}
