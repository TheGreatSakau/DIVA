# DIVA — Android TV Local Media Player

A fast, lightweight, cinema-grade Android TV player built for playing 4K HDR movies and TV shows directly from a connected USB HDD (or optional local Wi-Fi server), optimized for low-RAM Android TVs (tested on Sony BRAVIA 4K Android 9 / 2 GB RAM and Android 14 Google TV).

## Features

- **Direct USB HDD Playback** — Automatically scans `Content/Movies/`, `Content/TV Shows/`, and `Content/Extras/` directly from external USB storage with a 256 KB buffered reader (`BufferedFileDataSource`) for smooth 4K MKV playback.
- **Offline-First Metadata & Artwork** — Scrapes TMDB metadata (posters, backdrops, ClearLogos, genres, ratings, cast portraits) and saves them offline to the movie folder or `Android/data/com.streamvault.tv/files/Content/` with a deduplicated shared `Cast/` directory.
- **Native `.trickplay` & `seek_thumbs` Scrubbing** — Reads Jellyfin `.trickplay` sprite sheets directly using `BitmapRegionDecoder` (`RGB_565`, ~115 KB RAM per tile) for smooth 60 FPS 4-gear D-pad scrubbing without loading full sprite sheets into memory.
- **Resilient MKV Playback** — Powered by AndroidX Media3 (`ExoPlayer 1.3.1`) with automatic Matroska Cues recovery (`FLAG_DISABLE_SEEK_FOR_CUES`) for partial/damaged downloads (`.fdmdownload`, `.crdownload`, `.part`) and safe hardware/software decoder fallback.
- **Multi-Audio & Subtitles Drawer** — Clean side-drawer track switcher with Matroska `FlagOriginal` header probing (`MkvTrackProbe`), surround tags (`5.1`, `7.1`, `Dolby Atmos`), and automatic resume positions.
- **Cinema Dark TV UI** — Distraction-free D-pad navigation with scale-pop focus, ClearLogo hero spotlight banner, `Recently Added` ordering by actual file timestamps, and Continue Watching row.

## USB HDD Folder Structure

```text
<USB_DRIVE>/
└── Content/
    ├── Movies/
    │   └── Movie Name/
    │       ├── Movie Name.mkv
    │       ├── Movie Name.trickplay/   (optional Jellyfin seek thumbnails)
    │       ├── folder.jpg              (auto-downloaded if missing)
    │       ├── backdrop.jpg            (auto-downloaded if missing)
    │       ├── logo.png                (auto-downloaded if missing)
    │       └── metadata.json           (auto-generated offline pack)
    ├── TV Shows/
    │   └── Show Name/
    │       ├── Show S01E01.mkv
    │       └── Show S01E01.trickplay/  (optional)
    └── Cast/                           (auto-generated shared cast photos)
```

## Download & Install (Prebuilt APK)

Download the latest `DIVA.apk` from the **Releases** tab and install via ADB:

```bash
adb connect <TV_IP>:5555
adb install -r DIVA.apk
```

## Building from Source

1. Clone this repository.
2. Copy `local.properties.example` to `local.properties` and set your Android SDK path and free [TMDB v3 API key](https://www.themoviedb.org/settings/api):
   ```properties
   sdk.dir=/path/to/Android/Sdk
   tmdb.api.keys=YOUR_TMDB_V3_API_KEY
   ```
3. Build the APK (requires JDK 17+ and Android SDK 34):
   ```bash
   ./gradlew assembleDebug
   ```
   The APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.
