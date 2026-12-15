# Pana — Jellyfin Music Ecosystem

A cohesive self-hosted music stack consisting of three programs:

| Program | Path | Stack | Role |
| :--- | :--- | :--- | :--- |
| **Pana** | [`android/`](android/) | Kotlin, Jetpack Compose, Media3 | Pitch-black AMOLED Android music client (multi-module, ready for Wear OS) with dynamic currently-playing album-art accents, partial album views, Level 1 Share-Sheet playlist import, and atomic whole-unit offline caching. |
| **pana** | [`server/src/Pana.Server/`](server/src/Pana.Server/) | ASP.NET Core (.NET 10), SQLite, FFmpeg | Private Docker daemon for 3-tier global music search, MusicBrainz partial-album tracklist caching, Spotify/Apple Music playlist parsing, `slskd` (`gluetun`) orchestration, and configurable `Opus 160` transcoding + tagging. |
| **Pana Connect** | [`server/src/Jellyfin.Plugin.PanaConnect/`](server/src/Jellyfin.Plugin.PanaConnect/) | Jellyfin `12.4.0` Plugin (.NET 10) | Minimalistic Jellyfin auth & reverse-proxy bridge so **Pana** only authenticates once against Jellyfin and **pana** never needs to be exposed to the internet. |

## Quick Start

### 1. Server (`.NET 10` Plugin + Docker Companion)
```bash
cd server
dotnet build
dotnet test
```
See [`docker-compose.example.yml`](docker-compose.example.yml) to wire `pana` alongside your existing `jellyfin` and `gluetun` / `slskd` containers.

### 2. Android App (`Kotlin / Compose / Media3`)
```bash
cd android
./gradlew :app-mobile:assembleDebug :core:offline:testDebugUnitTest
```
