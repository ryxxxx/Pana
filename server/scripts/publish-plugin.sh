#!/usr/bin/env bash
set -euo pipefail

# Builds Jellyfin.Plugin.PanaConnect (targeting Jellyfin 12.4 / .NET 10) into
# server/dist/PanaConnect_1.0.0.0/ using local `dotnet` if available, or Docker SDK 10.0.
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
OUT_DIR="$ROOT_DIR/dist/PanaConnect_1.0.0.0"

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

if command -v dotnet >/dev/null 2>&1 && dotnet --list-sdks | grep -q '^10\.'; then
  echo "Building Pana Connect plugin with local .NET 10 SDK..."
  dotnet publish "$ROOT_DIR/src/Jellyfin.Plugin.PanaConnect/Jellyfin.Plugin.PanaConnect.csproj" \
    -c Release \
    -o "$OUT_DIR"
else
  echo "Building Pana Connect plugin via mcr.microsoft.com/dotnet/sdk:10.0 Docker image..."
  docker run --rm \
    -v "$ROOT_DIR:/src" \
    -w /src \
    mcr.microsoft.com/dotnet/sdk:10.0 \
    dotnet publish src/Jellyfin.Plugin.PanaConnect/Jellyfin.Plugin.PanaConnect.csproj \
      -c Release \
      -o /src/dist/PanaConnect_1.0.0.0
fi

echo "Published plugin ready to copy into Jellyfin's plugins directory:"
ls -la "$OUT_DIR"
