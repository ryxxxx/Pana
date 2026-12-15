using MediaBrowser.Model.Plugins;

namespace Jellyfin.Plugin.PanaConnect.Configuration;

/// <summary>
/// Configuration stored inside Jellyfin for the thin Pana Connect bridge plugin.
/// </summary>
public sealed class PluginConfiguration : BasePluginConfiguration
{
    /// <summary>
    /// Internal Docker/LAN URL of the private `pana` companion container.
    /// Never needs to be exposed publicly.
    /// </summary>
    public string PanaApiBaseUrl { get; set; } = "http://pana:8080";

    /// <summary>
    /// Shared secret sent via X-Pana-Internal-Secret to authenticate proxied calls.
    /// </summary>
    public string InternalApiSecret { get; set; } = string.Empty;

    /// <summary>
    /// Whether non-admin Jellyfin users are allowed to request missing music via Soulseek.
    /// </summary>
    public bool AllowNonAdminAcquisitions { get; set; } = true;

    /// <summary>
    /// Request timeout in seconds for upstream calls to the private `pana` container.
    /// </summary>
    public int ProxyTimeoutSeconds { get; set; } = 30;
}
