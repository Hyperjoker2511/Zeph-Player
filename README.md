![Zeph Player](icon.svg)

# Zeph Player

A Material 3 video & music player for Android TV — local files, network shares, and DLNA. No sign-in, no ads, no Google Play Services. Built for the big screen. It works on any size TV — the layout is responsive, never hard-coded to 1920×1080.

- **Package:** `com.playbox.tv` — version 2.1.16 (versionCode 57), minSdk 26, targetSdk 36
- **License:** MIT (see `LICENSE`)

## What it plays

- **Local files:** videos and music on the device, USB drives and folders you add.
- **Network:** SMB / NAS servers, FTP and SFTP, NFS shares, and stream links (HTTP, HTTPS, HLS, DASH, RTSP, RTMP).
- **Formats:** MP4, MKV, AVI, MOV, WMV, FLV, WebM, VOB, RM/RMVB, DIVX, M2V, OGV, F4V and more — including 10-bit HEVC and HDR.

## One engine for video, one for music

- **LibVLC** plays all video. The decoder is automatic — LibVLC uses the TV's hardware decoder by default and falls back to software on its own, exactly like the official VLC app. There is no decoder setting to pick, per file or in Settings.
- **Media3 / ExoPlayer** plays music.
- **HDR:** HDR10, Dolby Vision and HLG files play on LibVLC with tone mapping.

## The app

- **Home** — greeting, clock, hero carousel, Continue watching, quick actions (network stream, local storage, network shares, shuffle all music), recently played albums.
- **Video** — grid/list, filters (All / In progress / Unwatched), sorts (Newest / A–Z / Longest), progress on every card.
- **Audio** — songs, albums and artists; shuffle and play-all; the song you're hearing shows a live equalizer animation.
- **Browse** — local storage with real free space, USB drives, network servers, and one folder view for local and network folders.
- **Playlists** — your playlists with cover collages, total time, play and shuffle.
- **Search** — videos, songs, albums and artists; trending suggestions; an on-screen keyboard built for the remote, plus voice search.
- **Now Playing** — slide-up full screen with a live audio visualizer, sleep timer, queue, repeat and shuffle, and per-track volume.
- **Player** — full-screen video with the transport, speed, subtitles, audio tracks, aspect and the full VLC settings in the gear menu. Resume works per file; subtitles from external `.srt` / `.vtt` / `.ass` files or embedded tracks.

Everything runs on Material 3 motion — fade-through screen changes, rising cards, a compact left rail on TV and phone alike. The UI targets 60 fps: transform/opacity-only animations, no live blur over video.

## Screenshots

![Home](docs/images/m3/home.png)
**Home** — greeting, hero carousel, Continue watching and quick actions.

![Video library](docs/images/m3/video.png)
**Video** — grid/list, filters and sorts, progress on every card.

![Music](docs/images/m3/music.png)
**Music** — songs, albums and artists, with a live equalizer on the song playing.

![Browse](docs/images/m3/browse.png)
**Browse** — local storage, USB drives and network servers in one folder view.

![Playlists](docs/images/m3/playlists.png)
**Playlists** — cover collages, total time, play and shuffle.

![Search](docs/images/m3/search.png)
**Search** — videos, songs, albums and artists; trending suggestions and the on-screen keyboard.

![Settings](docs/images/m3/settings.png)
**Settings** — two-pane settings and themes.

![Player](docs/images/m3/player.png)
**Player** — full-screen video, transport, subtitles, audio tracks and VLC settings.

![Now Playing](docs/images/m3/now-playing.png)
**Now Playing** — live visualizer, sleep timer, queue, repeat and shuffle.

## Install

Get the APK from the [Releases](../../releases) page. Pick the one for your device (most phones are **arm64**):

| APK | For | Size |
| --- | --- | --- |
| `ZephPlayer-2.1.16-arm64-v8a.apk` | 64-bit ARM — most phones | ~57 MB |
| `ZephPlayer-2.1.16-armeabi-v7a.apk` | 32-bit ARM — older phones and the Jio box | ~45 MB |
| `ZephPlayer-2.1.16-x86_64.apk` | 64-bit Intel | ~63 MB |
| `ZephPlayer-2.1.16-x86.apk` | 32-bit Intel | ~51 MB |

All splits are signed, zipaligned and 16 KB page-aligned, so one build works on both 4 KB and 16 KB page-size devices.

## Build on your PC (Android Studio)

1. Clone this repo and open it in Android Studio.
2. Let Gradle sync (needs internet the first time — it downloads Media3 from Google Maven).
3. Run tests: `./gradlew :app:testDebugUnitTest`
4. Debug APK: `./gradlew :app:assembleDebug`

On Linux/macOS, if `./gradlew` says "permission denied", run `chmod +x gradlew` once — files pushed through GitHub's web/API upload lose the executable bit.

## Signed release

1. Create your release keystore **on your PC only** — never commit it or its passwords to GitHub:
   ```
   keytool -genkeypair -v -keystore playbox-release.keystore -alias playbox -keyalg RSA -keysize 2048 -validity 10000
   ```
   Put the `.keystore` file in the project root, and keep a backup somewhere safe.
2. Copy `keystore.properties.example` to `keystore.properties` and fill in your passwords.
3. Build: `./gradlew :app:assembleRelease`
4. The signed APKs are at `app/build/outputs/apk/release/`.

`keystore.properties`, `*.keystore` and `*.jks` are in `.gitignore` — they must never be pushed.

GitHub Actions also builds the signed release: unit tests run on every push, and the release job needs these repo secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## Status

**2.1.16** — copied from official VLC's own code: the decoder is back to official's default (2.1.15's direct-rendering-off made the video black), the video surface is set up the way official does (videoScale), and the ±10s skip and seek bar use VLC's own fast-seek, so a skip jumps to the keyframe and plays at once instead of grinding through the catch-up frames. The seek bar now has an unmistakable focus ring. VLC video is proven on the box (2.1.13 played a 3.1 GB 10-bit HEVC file with working skip and resume); 2.1.14 made the decoder automatic, hid the loading spinner while a video is playing, and opened videos fast on one pre-built engine.

Still open: HDMI audio passthrough.
