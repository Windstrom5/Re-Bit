# Re:Bit for Windows

Compose Desktop app that shares `:core-audio` (decoders, DSP chain, streaming clients) with the
Android app. Audio goes out through `desktop-audio/`'s native `rebit_audio.dll` over JNI:

- **WASAPI exclusive**: bit-perfect, the DAC runs at the track's own rate and bit depth.
- **WASAPI shared**: through the Windows mixer, for when another app needs the device.
- **ASIO**: for DACs with an ASIO driver (e.g. the FiiO ASIO Driver), with its control panel.
- **Media Foundation**: decodes formats the JVM decoders don't cover.

## Requirements

- Windows 10/11 x64
- JDK 17 (Gradle toolchain)
- Visual Studio 2019+ with the **Desktop development with C++** workload (MSVC x64)
- The Steinberg **ASIO SDK 2.3.4**, unpacked to `desktop-audio/third_party/ASIOSDK`
  (so `desktop-audio/third_party/ASIOSDK/common/asio.h` exists).
  Download it from https://www.steinberg.net/developers/

## Build and run

```
gradlew :desktop:run                      # builds the DLL, then starts the app
gradlew :desktop:test                     # output-planner tests + native smoke test
desktop-audio\build.cmd test              # native C++ unit tests
gradlew :desktop:packageMsi               # installer in desktop/build/compose/binaries
```

`:desktop:buildNativeAudio` runs `desktop-audio/build.cmd`, and the DLL is bundled into the
installer through Compose's `appResourcesRootDir` (`windows-x64`).

## ASIO SDK licence

The ASIO SDK is **not** part of this repository and must never be committed:
`/desktop-audio/third_party/` is in `.gitignore`. Steinberg offers the SDK under its own
proprietary licence or under GPLv3, and neither lets it sit inside this MIT-licensed source tree.

Every developer downloads the SDK themselves. Before publishing a build that contains ASIO
support, pick one of Steinberg's two licences and follow it:

- **Steinberg licence**: accept Steinberg's agreement and show the required notice,
  "ASIO is a trademark and software of Steinberg Media Technologies GmbH".
- **GPLv3**: the released binary as a whole is then distributed under GPLv3.

Builds without ASIO (WASAPI only) carry neither obligation.

## Saved logins

Streaming logins (Qobuz, Tidal, Apple Music) are encrypted with Windows DPAPI for the current
Windows user, so the settings file is useless when copied to another account or PC.
