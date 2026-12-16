# Homeserver Deployment Guide — `pana` + `Pana Connect`

This guide sets up the two server components from `https://github.com/ryxxxx/pana` alongside your existing **Jellyfin 12.4** and **`gluetun` + `slskd`** stack:

1. **`Pana Connect`** (`Jellyfin.Plugin.PanaConnect`): Thin Jellyfin 12.4 auth & internal proxy plugin.
2. **`pana`** (`Pana.Server`): Private Docker container on the internal Docker network (**never exposed to the internet**).

---

## Step 1 — Inspect Existing Stack First

Before modifying anything, inspect your existing Docker Compose / containers to discover:
- The Docker network shared by `jellyfin` and `gluetun` (e.g. `media-net`).
- The internal hostname/port of `jellyfin` (usually `http://jellyfin:8096`).
- The internal hostname/port and API key of `slskd` behind `gluetun` (usually `http://gluetun:5030`).
- Host paths mounted into `jellyfin` (`/config`, `/music`) and `slskd` (`/downloads`).
- **Important check**: Does `slskd` ALREADY run an automatic post-download script that converts downloads to `Opus 160` and moves them into Jellyfin's music library?
  - If **YES**: set `PANA__Audio__PostProcessEnabled=false` on the `pana` container so `pana` does not fight your existing script.
  - If **NO**: set `PANA__Audio__PostProcessEnabled=true` so `pana` runs `FFmpeg -> Opus 160`, writes MusicBrainz tags via `TagLibSharp`, and moves files into `/music`.

---

## Step 2 — Install `Pana Connect` Plugin into Jellyfin 12.4

### Option A (Recommended — Automatic GitHub Plugin Repository)
*(Requires the GitHub repo / releases to be public so Jellyfin can fetch `manifest.json` without a GitHub token.)*

1. In Jellyfin, go to **Dashboard -> Plugins -> Repositories -> +**:
   - **Repository Name**: `Pana Connect`
   - **Repository URL**: `https://github.com/ryxxxx/Pana/releases/download/plugin-latest/manifest.json`
2. Open **Catalog -> Music -> Pana Connect -> Install**, then restart Jellyfin. Future pushes to `Jellyfin.Plugin.PanaConnect` on `main` automatically publish a new build version (`1.0.0.<build>`) so Jellyfin updates the plugin in-place.

### Option B (Local Build / Private Repo Fallback)

```bash
git clone https://github.com/ryxxxx/pana.git
cd pana
chmod +x server/scripts/publish-plugin.sh
./server/scripts/publish-plugin.sh
```

*(Works even without `.NET 10` installed on the host—falls back automatically to `mcr.microsoft.com/dotnet/sdk:10.0` in Docker.)*

Copy the published plugin directory into Jellyfin's plugins directory (usually `<jellyfin-config>/plugins/PanaConnect_1.0.0.0/`):

```bash
mkdir -p /path/to/jellyfin/config/plugins/PanaConnect_1.0.0.0
cp -r server/dist/PanaConnect_1.0.0.0/* /path/to/jellyfin/config/plugins/PanaConnect_1.0.0.0/
```

Restart Jellyfin and verify `Pana Connect` appears under **Dashboard -> Plugins -> My Plugins** as **Active**.

---

## Step 3 — Build & Run the Private `pana` Docker Container

Generate a strong random internal secret (e.g. `openssl rand -hex 32`) and add the `pana` service (see `docker-compose.example.yml`) to your existing Compose stack on the **same internal Docker network** as `jellyfin` and `gluetun`—**with NO `ports:` published to the host**:

- `PANA__InternalApiSecret`: `<generated-secret>`
- `PANA__Jellyfin__BaseUrl`: `http://<jellyfin-container>:8096`
- `PANA__Jellyfin__ApiKey`: `<jellyfin-api-key>` *(Dashboard -> API Keys -> +)*
- `PANA__Slskd__BaseUrl`: `http://<gluetun-container>:5030`
- `PANA__Slskd__ApiKey`: `<slskd-api-key>`
- `PANA__Audio__PostProcessEnabled`: `true` *(or `false` if `slskd` already handles Opus 160 post-processing)*
- `PANA__Audio__Codec`: `opus`
- `PANA__Audio__BitrateKbps`: `160`
- Mount volumes (ensure `./data/pana` and `/music` are writable by `$APP_UID` / UID `1654`):
  - `./data/pana:/data:rw` (SQLite cache & job queue)
  - `<slskd-downloads-host-path>:/downloads:rw` *(or `:ro` if `PANA__Audio__CleanupSourceDownloads=false`)*
  - `<jellyfin-music-host-path>:/music:rw`
- Keep the runtime sandbox flags from `docker-compose.example.yml` enabled (`read_only: true`, `tmpfs: [/tmp:rw,noexec,nosuid,nodev,size=256m]`, `cap_drop: [ALL]`, `security_opt: [no-new-privileges:true]`, `pids_limit: 128`, `mem_limit: 1g`) so untrusted P2P media demuxing in `ffmpeg` runs inside an immutable, unprivileged container.

Build and start:
```bash
docker compose up -d --build pana
```

---

## Step 4 — Configure `Pana Connect` Inside Jellyfin

Either via **Jellyfin Dashboard -> Plugins -> Pana Connect** or by editing `<jellyfin-config>/plugins/configurations/Jellyfin.Plugin.PanaConnect.xml`:
- **Internal Pana API Base URL**: `http://pana:8080`
- **Internal Shared Secret**: `<exact same PANA__InternalApiSecret>`
- **Allow non-admin acquisitions**: `true` (or `false` for admin-only)

---

## Step 5 — End-to-End Verification Checks

1. **Verify `pana` internally from inside the `jellyfin` container** (proves internal Docker DNS & secret work):
   ```bash
   docker exec jellyfin curl -sS -H "X-Pana-Internal-Secret: <SECRET>" http://pana:8080/api/v1/health
   ```
   Expected: JSON with `"service":"pana"`, `"slskdReachable":true`, and `"audioDefaults":{"targetCodec":"opus","targetBitrateKbps":160,...}`.

2. **Verify `Pana Connect` bridge through Jellyfin's normal public/LAN URL** (using any Jellyfin user token):
   ```bash
   curl -sS -H 'Authorization: MediaBrowser Token="<JELLYFIN_TOKEN>"' https://<YOUR_JELLYFIN_URL>/PanaConnect/status
   curl -sS -H 'Authorization: MediaBrowser Token="<JELLYFIN_TOKEN>"' "https://<YOUR_JELLYFIN_URL>/PanaConnect/search?q=daft+punk&limit=3"
   ```
   Expected: HTTP `200 OK` with `"plugin":"Pana Connect"` and merged global catalog search results.
