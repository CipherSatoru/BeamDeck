# BeamDeck

**One universal Android APK** that automatically adapts into a **Phone Controller** on phones/tablets and a **10-Foot Smart TV Receiver** on Android TVs and TV boxes.

![BeamDeck TV Dashboard & Phone Remote](docs/images/hero-showcase.jpg)

---

## Highlights

| Category | What's Included |
| :--- | :--- |
| **Remote, Trackpad & Gamepad** | Full D-pad, media/volume keys, 1-finger trackpad cursor + scroll, and multi-touch dual-thumb Gamepad mode. |
| **Light & Dark Themes** | Crafted **Warm Ceramic (Light)** and **Warm Obsidian (Dark)** palettes + System auto-sync on both Phone and TV. |
| **Live Screen Mirroring + Sound** | Mirror your phone screen and internal audio (Android 10+) straight to your TV with `Auto`, `360p`, `540p`, `720p`, and `1080p` modes. |
| **Google Drive & Web Cinema Player** | Native fullscreen ExoPlayer for **private** (via your signed-in Drive app or optional Google Account link) and shared Google Drive videos, direct MP4/MKV, HLS (`.m3u8`), and DASH (`.mpd`) streams with quality selection (`Auto`, `Original`, `1080p`, `720p`, `480p`, `360p`), 50s lookahead buffering, and a YouTube-style loaded progress bar. |
| **Zero-Lag 4K Local LAN Cast** | Stream 4K movies, photo slideshows, music, and APK installers directly over local Wi-Fi at original quality. |
| **Fast TV Keyboard & Share Sheet** | Live typing, Review-then-Send drafts, saved quick snippets, and direct Android Share Sheet routing from Chrome, Drive, or Gallery. |
| **Seamless In-App Updates** | Quietly checks GitHub Releases on both Phone and TV, downloads inside the app with live transfer speed, handles install permissions cleanly, and installs immediately. |
| **Smart TV Tools** | Automatic hardware detection unlocks hidden Android Settings shortcuts, Night Dimmer, Sleep Timer, and Developer Options helpers on compatible Smart TVs. |

---

## Light & Dark Modes

Switch effortlessly between **Warm Ceramic Light Mode**, **Warm Obsidian Dark Mode**, or **System** on both your phone and TV.

![BeamDeck Light Mode & Dark Mode](docs/images/light-dark-modes.jpg)

---

## Fullscreen TV Cinema Player

Watch Google Drive links, HLS/DASH streams, or local 4K movies with zero browser bars, deep lookahead buffering, quality switching, and a YouTube-style buffered progress bar.

![BeamDeck TV Cinema Player with Quality Picker](docs/images/tv-cinema-player.jpg)

---

## Quick Start

1. Download the latest `BeamDeck-universal-*.apk` from [**GitHub Releases**](https://github.com/CipherSatoru/BeamDeck/releases/latest).
2. Install the **same universal APK** on both your Android phone and your Android TV (supports Android 5.0–15 across `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`).
3. Open BeamDeck on your TV, then open BeamDeck on your phone on the same Wi-Fi and connect via automatic LAN discovery, QR scan, or the 4-digit PIN.

---

## Building from Source

```bash
./gradlew assembleDebug testDebugUnitTest
```

For signed release builds, supply your signing credentials via environment variables (`BEAMDECK_KS_PASS`, `BEAMDECK_KEY_ALIAS`, `BEAMDECK_KEY_PASS`) with your keystore at `keystore/beamdeck-release.jks` (excluded via `.gitignore`).
