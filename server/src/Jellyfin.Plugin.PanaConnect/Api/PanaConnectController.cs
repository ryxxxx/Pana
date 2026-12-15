using System.Net.Http.Headers;
using System.Security.Claims;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Mvc;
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

    public PanaConnectController(
        IHttpClientFactory httpClientFactory,
        ILogger<PanaConnectController> logger)
    {
        _httpClientFactory = httpClientFactory;
        _logger = logger;
    }

    /// <summary>
    /// Lightweight discovery endpoint so the Pana Android app can verify
    /// Pana Connect is installed and configured before signing in.
    /// </summary>
    [AllowAnonymous]
    [HttpGet("status")]
    public IActionResult GetBridgeStatus()
    {
        var config = Plugin.Instance?.Configuration;
        return Ok(new
        {
            plugin = "Pana Connect",
            version = typeof(Plugin).Assembly.GetName().Version?.ToString() ?? "1.0.0",
            configured = !string.IsNullOrWhiteSpace(config?.PanaApiBaseUrl),
            allowNonAdminAcquisitions = config?.AllowNonAdminAcquisitions ?? true
        });
    }

    /// <summary>
    /// Proxies any REST or streaming call to `{PanaApiBaseUrl}/api/v1/{path}`
    /// while attaching verified Jellyfin user identity headers.
    /// </summary>
    [AcceptVerbs("GET", "POST", "PUT", "PATCH", "DELETE")]
    [Route("{**path}")]
    public async Task ProxyAsync(string path, CancellationToken cancellationToken)
    {
        var config = Plugin.Instance?.Configuration;
        if (config is null || string.IsNullOrWhiteSpace(config.PanaApiBaseUrl))
        {
            Response.StatusCode = StatusCodes.Status503ServiceUnavailable;
            await Response.WriteAsJsonAsync(
                new { error = "Pana Connect is not configured with a Pana API Base URL." },
                cancellationToken);
            return;
        }

        var isAdmin = User.IsInRole("Administrator")
            || User.HasClaim(c => c.Type.Equals("Jellyfin-IsAdministrator", StringComparison.OrdinalIgnoreCase)
                && c.Value.Equals("true", StringComparison.OrdinalIgnoreCase));

        if (!config.AllowNonAdminAcquisitions
            && !isAdmin
            && path.StartsWith("acquire", StringComparison.OrdinalIgnoreCase))
        {
            Response.StatusCode = StatusCodes.Status403Forbidden;
            await Response.WriteAsJsonAsync(
                new { error = "Acquisitions are restricted to Jellyfin administrators." },
                cancellationToken);
            return;
        }

        var baseUrl = config.PanaApiBaseUrl.TrimEnd('/');
        var sanitizedPath = path.TrimStart('/');
        var targetUri = new Uri($"{baseUrl}/api/v1/{sanitizedPath}{Request.QueryString}");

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
                || header.Key.StartsWith("X-Pana-", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            if (!upstreamRequest.Headers.TryAddWithoutValidation(header.Key, header.Value.ToArray()))
            {
                upstreamRequest.Content?.Headers.TryAddWithoutValidation(header.Key, header.Value.ToArray());
            }
        }

        // Attach trusted Jellyfin identity and shared internal secret
        var userId = User.FindFirstValue("Jellyfin-UserId")
            ?? User.FindFirstValue(ClaimTypes.NameIdentifier)
            ?? string.Empty;

        upstreamRequest.Headers.TryAddWithoutValidation("X-Jellyfin-User-Id", userId);
        upstreamRequest.Headers.TryAddWithoutValidation("X-Jellyfin-Is-Admin", isAdmin ? "true" : "false");

        if (!string.IsNullOrWhiteSpace(config.InternalApiSecret))
        {
            upstreamRequest.Headers.TryAddWithoutValidation("X-Pana-Internal-Secret", config.InternalApiSecret);
        }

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
            _logger.LogError(ex, "Pana Connect failed to proxy {Method} {Path} to {Target}", Request.Method, path, targetUri);
            if (!Response.HasStarted)
            {
                Response.StatusCode = StatusCodes.Status502BadGateway;
                await Response.WriteAsJsonAsync(
                    new { error = "Unable to reach the private pana container.", detail = ex.Message },
                    cancellationToken);
            }
        }
    }
}
