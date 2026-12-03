<div align="center">

<img src="docs/assets/screens/player.png" width="230" alt="Re:Bit Now Playing screen">

# Re:Bit

**Bit-perfect audio for Android and Windows. No root.**

Android resamples everything to 48 kHz on the way out. Re:Bit ships its own USB audio driver,<br>so your DAC plays the file exactly as it was recorded, and a live checksum proves it.<br>On Windows it plays through WASAPI exclusive or ASIO, straight to the DAC.

[**Download APK**](https://github.com/Windstrom5/Re-Bit/releases) · [**Website**](https://rebit-audio.netlify.app) · [Build from source](#build)

![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Windows 10/11](https://img.shields.io/badge/Windows-10%2F11-0078D4)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-45E0C0)
![Status: beta](https://img.shields.io/badge/status-beta-F2B866)

</div>

<p align="center">
  <img src="docs/assets/screens/library.png" width="19%" alt="Library">
  <img src="docs/assets/screens/analyzer.png" width="19%" alt="Real-time analyzer">
  <img src="docs/assets/screens/eq.png" width="19%" alt="Equalizer with Harman preset">
  <img src="docs/assets/screens/usb.png" width="19%" alt="Signal path showing purity 100 over USB Direct">
</p>

<p align="center"><b><a href="https://rebit-audio.netlify.app">▶ Try the app in your browser</a></b> · an interactive replica on the website</p>

## Why

```
Other players   FLAC 24/96 → MediaCodec → AudioFlinger (resample, mix) → HAL → DAC   = 48 kHz / 16-bit
Re:Bit          FLAC 24/96 → native decoder → C++ USB driver ───────────────→ DAC   = 96 kHz / 24-bit
                                   └── CRC32 decoded ══ CRC32 on the wire ──┘
```

Re:Bit claims the DAC's USB audio interface, switches it to the track's exact rate and bit depth, and streams the samples itself through the kernel's usbfs. No AudioFlinger, no HAL and no mixer touch the audio.

## Features

| | |
| :--- | :--- |
| **Its own USB driver** | UAC1 and UAC2, PCM up to 768 kHz, DSD over DoP. It follows the DAC's own clock, so playback never drifts. |
| **Proof, not promises** | A signal-path card with a purity score, a 31-band analyzer, LED meters, EBU R128 loudness and a CRC32 check. |
| **AutoEQ** | 5,000+ headphone and IEM profiles, a 10-band EQ, parametric filters and convolution. |
| **Clean 32-bit float DSP** | Sinc resampler, dither, look-ahead limiter, gapless playback and ReplayGain. With every effect off, audio passes through untouched. |
| **Karaoke and lyrics** *(beta)* | On-device vocal removal (Spleeter), key shift, synced lyrics with romaji, romaja and pinyin. |
| **Ear training** | ABX blind tests with real statistics, and an EQ frequency trainer. |
| **Living Now Playing** | The background drifts slowly in the album art's colours while music plays, and holds still when paused or when system animations are off. |

Formats: FLAC, WAV, AIFF, ALAC, DSF/DFF (DSD64 to DSD512), MP3, AAC, Opus, Vorbis, plus CUE sheets.

### Windows *(new, beta)*

The desktop app shares the decoders and DSP with Android and adds its own native output (`rebit_audio.dll`):

- **WASAPI exclusive** switches the DAC to the track's rate and bit depth. **WASAPI shared** goes through the Windows mixer when another app needs the device.
- **ASIO** for DACs that ship a driver (FiiO, Topping, RME and similar), with the driver's control panel one click away.
- **Signal view**: the file, every processing step, what the output actually opened and the device, a plain bit-perfect / processed verdict with the reason, and peak and RMS meters in dBFS.
- Native DSD or DoP where the DAC supports it. Library folders, Qobuz, Tidal and Apple Music search, 10-band EQ, resampler and dither.

## Download

Get the APK or the Windows build from [**Releases**](https://github.com/Windstrom5/Re-Bit/releases). The two Android editions are the same app, so install only one.

| Edition | What's inside |
| :--- | :--- |
| **Full** | Everything, including the on-device neural vocal separator. |
| **Lite** | About 30 MB smaller. Karaoke uses the built-in DSP path instead. |
| **Windows** | A zip: unpack it anywhere and run `Re-Bit.exe`. Windows 10/11, 64-bit. Java is bundled. |

Needs Android 8.0+ on a 64-bit phone. For USB Direct you also need USB OTG and a class-compliant DAC (USB-C dongles, Apple dongle, FiiO, Moondrop, Topping, iFi, Chord and similar).

## Build

Needs Android SDK 36, NDK 27.0.12077973, CMake 3.22.1 and JDK 17 or 21. Test on a real phone, since emulators have no USB host.

```bash
git clone https://github.com/Windstrom5/Re-Bit.git && cd Re-Bit
./gradlew testLiteDebugUnitTest   # 300+ unit tests
./gradlew installFullDebug        # or installLiteDebug
```

Release signing is covered in [`RELEASING.md`](RELEASING.md).

The Windows app also needs Visual Studio's C++ tools and the Steinberg ASIO SDK, which is never committed. See [`desktop/README.md`](desktop/README.md).

```bash
./gradlew :desktop:test     # output planner, signal view, native smoke test
./gradlew :desktop:run
```

<details>
<summary><b>How the USB engine works</b></summary>

<br>

1. Claims the USB audio interface and parses its descriptors.
2. Picks the alternate setting that matches the track's rate, bit depth and channel count (`SET_INTERFACE`).
3. Sets the DAC clock with `SET_CUR` on its clock entity.
4. Packs PCM into the DAC's subframe size (for example 24-in-32) and streams ~1 ms isochronous URBs through usbfs (`USBDEVFS_SUBMITURB`) from native C++ (`core-usb/src/main/cpp`). Android's Java USB API can't do isochronous transfers.
5. Reads the DAC's asynchronous feedback endpoint (10.14 or 16.16) to pace the stream to the DAC's own clock.
6. Hashes decoded audio and the bytes sent to the wire with CRC32, then compares them.

Driver profiles: **DAC-clocked** (recommended), **Fixed rate** (ignores feedback) and **Low latency** (8 ms queue). The portable core (`uac_stream_core.h`) has desktop tests in `core-usb/src/main/cpp/tests`.

</details>

<details>
<summary><b>DSP chain</b></summary>

<br>

On the Android-mixer path every stage runs in 32-bit float, in this order:

`decode → sinc resampler → karaoke → ReplayGain → EQ → crossfeed → width → reverb → tube → limiter → meter → dithered quantizer`

With every stage off, a source that fits the output depth passes through sample for sample.

</details>

<details>
<summary><b>Architecture</b></summary>

<br>

| Module | Type | What it does |
| :--- | :--- | :--- |
| `:app` | Android app | Compose UI, view models, Room, decoders, Koin DI |
| `:core-model` | Pure JVM | Plain data classes and enums |
| `:core-analysis` | Pure JVM | Integrity checks, statistics (t-test, ANOVA), DR meter |
| `:core-usb` | Android library | USB enumeration, descriptor parsing, native isochronous streaming |
| `:core-audio` | Pure JVM | Decoders, DSP chain, level meter and streaming clients, shared by Android and Windows |
| `:desktop` | Compose Desktop | The Windows app |
| `desktop-audio` | C++ (MSVC) | `rebit_audio.dll`: WASAPI, ASIO and Media Foundation over JNI |

Kotlin 2.2, Coroutines, Jetpack Compose with Material 3, Koin, Room, TensorFlow Lite (full edition), NDK/CMake.

</details>

<details>
<summary><b>Research</b></summary>

<br>

Re:Bit is the reference implementation for the thesis *"Adaptive Bit-Perfect USB Audio Playback on Android: Architectures, Integrity Verification, and Performance Tradeoffs"* (see [`thesis/`](thesis)). The app runs four experiments on the phone and exports the results to CSV:

- **A.** Bit-perfect integrity vs AudioTrack
- **B.** Latency across buffer sizes and sample rates
- **C.** CPU and memory cost
- **D.** Adaptive buffer tuning, analysed with Welch's t-test and one-way ANOVA

</details>

## Roadmap

- [x] Spleeter 2-stem vocal separation on-device
- [x] Windows app with WASAPI exclusive and ASIO
- [ ] 4-stem separation (vocals, bass, drums) on NNAPI or GPU
- [ ] UAC3 support
- [ ] DLNA / UPnP bit-perfect renderer

## License

MIT.
