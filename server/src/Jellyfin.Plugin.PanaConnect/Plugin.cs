using Jellyfin.Plugin.PanaConnect.Configuration;
using MediaBrowser.Common.Configuration;
using MediaBrowser.Common.Plugins;
using MediaBrowser.Model.Plugins;
using MediaBrowser.Model.Serialization;

namespace Jellyfin.Plugin.PanaConnect;

/// <summary>
/// Minimalistic Jellyfin 12.4 bridge plugin that authenticates Pana clients
/// using Jellyfin's native session tokens and proxies requests internally to `pana`.
/// </summary>
public sealed class Plugin : BasePlugin<PluginConfiguration>, IHasWebPages
{
    public static readonly Guid PluginGuid = new("8b4e3c51-6d47-4a1a-9f5c-32c8b09a1e42");

    public Plugin(IApplicationPaths applicationPaths, IXmlSerializer xmlSerializer)
        : base(applicationPaths, xmlSerializer)
    {
        Instance = this;
    }

    public static Plugin? Instance { get; private set; }

    public override string Name => "Pana Connect";

    public override Guid Id => PluginGuid;

    public override string Description =>
        "Thin authentication and reverse-proxy bridge connecting the Pana music app through Jellyfin to your private pana container.";

    public IEnumerable<PluginPageInfo> GetPages()
    {
        return
        [
            new PluginPageInfo
            {
                Name = Name,
                EmbeddedResourcePath = $"{GetType().Namespace}.Configuration.configPage.html"
            }
        ];
    }
}
