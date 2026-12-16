using System.Net.Http.Headers;
using System.Security.Claims;
using Jellyfin.Plugin.PanaConnect.Configuration;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.AspNetCore.Mvc;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;

namespace Jellyfin.Plugin.PanaConnect.Api;

/// <summary>
/// Reverse-proxies authenticated `/PanaConnect/{**path}` requests from Jellyfin
/// to the private `pana` Docker container over the internal Docker network.
/// </summary>
[ApiController]
[Authorize]
[Route("PanaConnect")]
public sealed class PanaConnectController : ControllerBase
{
    private static readonly HashSet<string> HopByHopHeaders = new(StringComparer.OrdinalIgnoreCase)
    {
        "Connection",
        "Keep-Alive",
        "Proxy-Authenticate",
        "Proxy-Authorization",
        "TE",
        "Trailers",
        "Transfer-Encoding",
        "Upgrade",
        "Host"
    };

    private readonly IHttpClientFactory _httpClientFactory;
    private readonly ILogger<PanaConnectController> _logger;
    private readonly Func<PluginConfiguration?> _configProvider;

    [ActivatorUtilitiesConstructor]
    public PanaConnectController(
        IHttpClientFactory httpClientFactory,
        ILogger<PanaConnectController> logger)
        : this(httpClientFactory, logger, static () => Plugin.Instance?.Configuration)
    {
    }

    public PanaConnectController(
        IHttpClientFactory httpClientFactory,
        ILogger<PanaConnectController> logger,
        Func<PluginConfiguration?> configProvider)
    {
        _httpClientFactory = httpClientFactory;
        _logger = logger;
        _configProvider = configProvider;
    }

    /// <summary>
    /// Minimal discovery endpoint so the Pana Android app can verify
    /// Pana Connect is installed and configured before signing in without leaking policy/version metadata.
    /// </summary>
    [AllowAnonymous]
    [HttpGet("status")]
    public IActionResult GetBridgeStatus()
    {
        var config = _configProvider();
        var isConfigured = !string.IsNullOrWhiteSpace(config?.PanaApiBaseUrl)
            && !string.IsNullOrWhiteSpace(config?.InternalApiSecret);

        return Ok(new
        {
            plugin = "Pana Connect",
            configured = isConfigured
        });
    }

    /// <summary>
    /// Proxies any REST or streaming call to `{PanaApiBaseUrl}/api/v1/{path}`
    /// while stripping spoofable identity headers and attaching verified Jellyfin user claims.
    /// </summary>
    [AcceptVerbs("GET", "POST", "PUT", "PATCH", "DELETE")]
    [Route("{**path}")]
    public async Task ProxyAsync(string path, CancellationToken cancellationToken)
    {
        var config = _configProvider();
        if (config is null
            || string.IsNullOrWhiteSpace(config.PanaApiBaseUrl)
            || string.IsNullOrWhiteSpace(config.InternalApiSecret))
        {
            Response.StatusCode = StatusCodes.Status503ServiceUnavailable;
            await Response.WriteAsJsonAsync(
                new { error = "Pana Connect is not fully configured (base URL and shared secret are required)." },
                cancellationToken);
            return;
        }

        var rawTarget = HttpContext.Features.Get<IHttpRequestFeature>()?.RawTarget;
        var rawWirePath = rawTarget?.Split('?', 2)[0];
        if (!TryNormalizeApiSubpath(path, rawWirePath ?? Request.Path.Value, out var normalizedSubpath)
            || (!string.IsNullOrEmpty(Request.Path.Value) && !TryNormalizeApiSubpath(path, Request.Path.Value, out _)))
        {
            Response.StatusCode = StatusCodes.Status400BadRequest;
            await Response.WriteAsJsonAsync(
                new { error = "Invalid Pana Connect route path." },
                cancellationToken);
            return;
        }

        var isAdmin = User.IsInRole("Administrator")
            || User.HasClaim(c => c.Type.Equals("Jellyfin-IsAdministrator", StringComparison.OrdinalIgnoreCase)
                && c.Value.Equals("true", StringComparison.OrdinalIgnoreCase));

        var isAcquireProtectedRoute = normalizedSubpath.StartsWith("acquire", StringComparison.OrdinalIgnoreCase)
            && (!HttpMethods.IsGet(Request.Method)
                || normalizedSubpath.Equals("acquire/candidates", StringComparison.OrdinalIgnoreCase));

        if (!config.AllowNonAdminAcquisitions
            && !isAdmin
            && isAcquireProtectedRoute)
        {
            Response.StatusCode = StatusCodes.Status403Forbidden;
            await Response.WriteAsJsonAsync(
                new { error = "Acquisitions are restricted to Jellyfin administrators." },
                cancellationToken);
            return;
        }

        if (!Uri.TryCreate(config.PanaApiBaseUrl.TrimEnd('/') + "/api/v1/", UriKind.Absolute, out var apiRootUri))
        {
            Response.StatusCode = StatusCodes.Status503ServiceUnavailable;
            await Response.WriteAsJsonAsync(
                new { error = "Configured Pana API Base URL is invalid." },
                cancellationToken);
            return;
        }

        var targetUri = new Uri(apiRootUri, $"{normalizedSubpath}{Request.QueryString}");
        if (!targetUri.AbsolutePath.StartsWith(apiRootUri.AbsolutePath, StringComparison.OrdinalIgnoreCase))
        {
            Response.StatusCode = StatusCodes.Status400BadRequest;
            await Response.WriteAsJsonAsync(
                new { error = "Path traversal is not permitted." },
                cancellationToken);
            return;
        }

        using var upstreamRequest = new HttpRequestMessage(new HttpMethod(Request.Method), targetUri);

        var hasBody = Request.ContentLength is > 0
            || Request.Headers.ContainsKey("Transfer-Encoding")
            || HttpMethods.IsPost(Request.Method)
            || HttpMethods.IsPut(Request.Method)
            || HttpMethods.IsPatch(Request.Method);

        if (hasBody)
        {
            upstreamRequest.Content = new StreamContent(Request.Body);
            if (!string.IsNullOrWhiteSpace(Request.ContentType)
                && MediaTypeHeaderValue.TryParse(Request.ContentType, out var contentType))
            {
                upstreamRequest.Content.Headers.ContentType = contentType;
            }
        }

        foreach (var header in Request.Headers)
        {
            if (HopByHopHeaders.Contains(header.Key)
                || header.Key.Equals("Content-Type", StringComparison.OrdinalIgnoreCase)
                || header.Key.Equals("Content-Length", StringComparison.OrdinalIgnoreCase)
                || header.Key.Equals("Authorization", StringComparison.OrdinalIgnoreCase)
                || header.Key.Equals("X-Emby-Token", StringComparison.OrdinalIgnoreCase)
                || header.Key.Equals("X-Emby-Authorization", StringComparison.OrdinalIgnoreCase)
                || header.Key.StartsWith("X-Pana-", StringComparison.OrdinalIgnoreCase)
                || header.Key.StartsWith("X-Jellyfin-", StringComparison.OrdinalIgnoreCase)
                || header.Key.StartsWith("X-Forwarded-", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            if (!upstreamRequest.Headers.TryAddWithoutValidation(header.Key, header.Value.ToArray()))
            {
                upstreamRequest.Content?.Headers.TryAddWithoutValidation(header.Key, header.Value.ToArray());
            }
        }

        // Attach trusted Jellyfin identity, acquisition policy, and shared internal secret
        var userId = User.FindFirstValue("Jellyfin-UserId")
            ?? User.FindFirstValue(ClaimTypes.NameIdentifier)
            ?? string.Empty;

        upstreamRequest.Headers.Remove("X-Jellyfin-User-Id");
        upstreamRequest.Headers.Remove("X-Jellyfin-Is-Admin");
        upstreamRequest.Headers.Remove("X-Pana-Allow-NonAdmin-Acquire");
        upstreamRequest.Headers.Remove("X-Pana-Internal-Secret");

        upstreamRequest.Headers.TryAddWithoutValidation("X-Jellyfin-User-Id", userId);
        upstreamRequest.Headers.TryAddWithoutValidation("X-Jellyfin-Is-Admin", isAdmin ? "true" : "false");
        upstreamRequest.Headers.TryAddWithoutValidation(
            "X-Pana-Allow-NonAdmin-Acquire",
            config.AllowNonAdminAcquisitions ? "true" : "false");
        upstreamRequest.Headers.TryAddWithoutValidation("X-Pana-Internal-Secret", config.InternalApiSecret);

        var client = _httpClientFactory.CreateClient(nameof(PanaConnectController));
        client.Timeout = TimeSpan.FromSeconds(Math.Clamp(config.ProxyTimeoutSeconds, 5, 120));

        try
        {
            using var upstreamResponse = await client.SendAsync(
                upstreamRequest,
                HttpCompletionOption.ResponseHeadersRead,
                cancellationToken);

            Response.StatusCode = (int)upstreamResponse.StatusCode;

            foreach (var header in upstreamResponse.Headers)
            {
                if (!HopByHopHeaders.Contains(header.Key))
                {
                    Response.Headers[header.Key] = header.Value.ToArray();
                }
            }

            foreach (var header in upstreamResponse.Content.Headers)
            {
                if (!HopByHopHeaders.Contains(header.Key))
                {
                    Response.Headers[header.Key] = header.Value.ToArray();
                }
            }

            await upstreamResponse.Content.CopyToAsync(Response.Body, cancellationToken);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            // Client disconnected cleanly
        }
        catch (Exception ex)
        {
            _logger.LogError(ex, "Pana Connect failed to proxy {Method} {Path} to upstream pana service", Request.Method, normalizedSubpath);
            if (!Response.HasStarted)
            {
                Response.StatusCode = StatusCodes.Status502BadGateway;
                await Response.WriteAsJsonAsync(
                    new { error = "Unable to reach the private pana container." },
                    cancellationToken);
            }
        }
    }

    public static bool TryNormalizeApiSubpath(string? rawRoutePath, string? rawRequestPath, out string normalized)
    {
        normalized = string.Empty;
        if (string.IsNullOrWhiteSpace(rawRoutePath)) return false;

        // Reject raw or double-encoded dot segments, slashes, or backslashes before normalization
        foreach (var candidate in new[] { rawRequestPath, rawRoutePath })
        {
            if (string.IsNullOrEmpty(candidate)) continue;
            if (candidate.Contains('\\')
                || candidate.Contains("%2e", StringComparison.OrdinalIgnoreCase)
                || candidate.Contains("%2f", StringComparison.OrdinalIgnoreCase)
                || candidate.Contains("%5c", StringComparison.OrdinalIgnoreCase)
                || candidate.Contains("%25", StringComparison.OrdinalIgnoreCase))
            {
                return false;
            }
        }

        if (rawRoutePath.Any(ch => char.IsControl(ch) || ch == '\\' || ch == '%'))
        {
            return false;
        }

        var segments = rawRoutePath.Split('/', StringSplitOptions.RemoveEmptyEntries);
        if (segments.Length == 0) return false;

        foreach (var seg in segments)
        {
            if (seg is "." or "..") return false;
        }

        normalized = string.Join('/', segments.Select(Uri.EscapeDataString));
        return true;
    }
}
