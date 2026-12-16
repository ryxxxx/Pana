#!/usr/bin/env bash
set -euo pipefail

# Builds Jellyfin.Plugin.PanaConnect (targeting Jellyfin 12.4 / .NET 10) into:
#   1. server/dist/PanaConnect_1.0.0.0/  (contains Jellyfin.Plugin.PanaConnect.dll + meta.json for direct folder copy)
#   2. server/dist/PanaConnect_1.0.0.0.zip + server/dist/manifest.json (Jellyfin Plugin Repository manifest with MD5 checksum)
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
DIST_DIR="$ROOT_DIR/dist"
VERSION="${PANA_PLUGIN_VERSION:-1.0.0.0}"
OUT_DIR="$DIST_DIR/PanaConnect_${VERSION}"
ZIP_PATH="$DIST_DIR/PanaConnect_${VERSION}.zip"
MANIFEST_PATH="$DIST_DIR/manifest.json"
REPO_DOWNLOAD_BASE="${PANA_PLUGIN_REPO_BASE_URL:-https://github.com/ryxxxx/Pana/releases/download/plugin-latest}"

rm -rf "$OUT_DIR" "$ZIP_PATH" "$MANIFEST_PATH"
mkdir -p "$OUT_DIR"

if command -v dotnet >/dev/null 2>&1 && dotnet --list-sdks | grep -q '^10\.'; then
  echo "Building Pana Connect plugin v${VERSION} with local .NET 10 SDK..."
  dotnet publish "$ROOT_DIR/src/Jellyfin.Plugin.PanaConnect/Jellyfin.Plugin.PanaConnect.csproj" \
    -c Release \
    -p:Version="$VERSION" \
    -p:AssemblyVersion="$VERSION" \
    -p:FileVersion="$VERSION" \
    -o "$OUT_DIR"
else
  echo "Building Pana Connect plugin v${VERSION} via mcr.microsoft.com/dotnet/sdk:10.0 Docker image..."
  docker run --rm \
    -v "$ROOT_DIR:/src" \
    -w /src \
    mcr.microsoft.com/dotnet/sdk:10.0 \
    dotnet publish src/Jellyfin.Plugin.PanaConnect/Jellyfin.Plugin.PanaConnect.csproj \
      -c Release \
      -p:Version="$VERSION" \
      -p:AssemblyVersion="$VERSION" \
      -p:FileVersion="$VERSION" \
      -o "/src/dist/PanaConnect_${VERSION}"
fi

# Stamp output meta.json version, package .zip, and generate Jellyfin Plugin Repository manifest.json (MD5 checksum)
if command -v python3 >/dev/null 2>&1; then
  python3 - "$OUT_DIR" "$ZIP_PATH" "$MANIFEST_PATH" "$VERSION" "$REPO_DOWNLOAD_BASE" <<'PY'
import datetime, hashlib, json, os, sys, zipfile

out_dir, zip_path, manifest_path, version, base_url = sys.argv[1:6]
meta_path = os.path.join(out_dir, "meta.json")
if os.path.isfile(meta_path):
    with open(meta_path, "r", encoding="utf-8") as mf:
        meta = json.load(mf)
    meta["version"] = version
    with open(meta_path, "w", encoding="utf-8") as mf:
        json.dump(meta, mf, indent=2)
        mf.write("\n")

bundle_files = ["Jellyfin.Plugin.PanaConnect.dll", "meta.json"]

with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
    for fname in bundle_files:
        fpath = os.path.join(out_dir, fname)
        if os.path.isfile(fpath):
            zf.write(fpath, arcname=fname)

md5_hex = hashlib.md5(open(zip_path, "rb").read()).hexdigest()
timestamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

manifest = [
    {
        "guid": "8b4e3c51-6d47-4a1a-9f5c-32c8b09a1e42",
        "name": "Pana Connect",
        "overview": "Thin auth & reverse-proxy bridge connecting Pana through Jellyfin 12.4 to your private pana container.",
        "description": "Proxies authenticated Jellyfin music requests to your private pana Docker container so the Pana mobile app only authenticates once.",
        "owner": "ryxxxx",
        "category": "Music",
        "versions": [
            {
                "version": version,
                "changelog": "Security hardening, transport protection, synced lyrics, editions & Soulseek candidate pickers.",
                "targetAbi": "12.4.0.0",
                "sourceUrl": f"{base_url.rstrip('/')}/PanaConnect_{version}.zip",
                "checksum": md5_hex,
                "timestamp": timestamp
            }
        ]
    }
]

with open(manifest_path, "w", encoding="utf-8") as f:
    json.dump(manifest, f, indent=2)
    f.write("\n")
PY
fi

echo "Published plugin ready in $DIST_DIR:"
ls -la "$OUT_DIR" "$DIST_DIR"
