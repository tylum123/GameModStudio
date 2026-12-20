# GameModStudio

Android Native (Kotlin + Jetpack Compose) studio for **legitimate game translation, asset/config/save modding, Vietnamese font fixing, and APK repacking** directly on-device without lag.

## Supported Engines & Capabilities (`v1.1.0`)
- **Unity (Unity 2019 – Unity 6, Mono & IL2CPP, APK & PC Folders):**
  - Pure-Kotlin `UnityFS` (`data.unity3d` / `.bundle`) LZ4/LZ4HC random-access parser & streaming block-level patcher
  - `I2.Loc` (`I2Languages`) localization parser & patcher
  - `UnityMonoBehaviourCodec` (`MonoBehaviour` / `ScriptableObject` TypeTree & stripped data-table inspector + in-place binary patcher)
  - Automatic **TextMeshPro Dynamic Vietnamese Font Fallback Patcher** (`TMP Settings.m_fallbackFontAssets`)
  - `TextAsset` patching + `XUnity.AutoTranslator` export
- **Universal Save Hub (Shizuku + SAF):**
  - Non-root `Android/data` save discovery via Shizuku (with SAF fallback) + immutable `.bak` original backup & 1-tap restore
  - Supports RPG Maker MV/MZ (`.rpgsave`/`.rmmzsave`), Unity `PlayerPrefs` XML, Easy Save 3/JSON, Base64/GZip/Zlib/Base64+GZip JSON, Godot `.cfg`/INI, and SQLite (`.db`/`.sqlite`)
- **PC-to-Android Standalone APK Port Builder (`:port-shell` + `BinaryAxmlPatcher` + `AndroidPortBuilder`):**
  - Bundles a lightweight standalone WebView/WASM + Virtual Gamepad + NW.js shim template APK (`gms-web-shell.apk`)
  - Ports RPG Maker MV/MZ, WOLF RPG (BYO `woditor.wasm`), HTML5/NW.js/Tyrano/Twine, EasyRPG (BYO WASM), Godot 3/4 PC (`.pck` or embedded `GDPC` in `.exe`, BYO Template), and Ren'Py 7/8 (BYO Template) into uniquely-named, v2-signed standalone Android APKs on-device
- **RPG Maker MV / MZ:** Script/event/choice (`401`/`102`/`402`) parser, `.rpgsave`/`.rmmzsave` codec, `ManualTransFile.json` (MTool) compatibility, `GMS_WordWrap.js` & in-game `[MOD]` menu injector, zero-lag local WebView runner
- **WOLF RPG Editor:** `.wolf` / `.mps` / `.dat` binary parser & BYO `woditor.wasm` runner
- **Godot 3 & 4, Ren'Py, HTML5 / Cordova, Generic APK:** Script/config/save modding, aligned ZIP repack, and `apksig` v1/v2/v3 APK signing

## Architecture
Multi-module Gradle project (Android SDK 35, Min SDK 26, JDK 17):
- `:app` — Jetpack Compose Obsidian Dark UI, SAF import/export, Paging 3 + Room FTS4
- `:core-model`, `:core-ui`, `:core-db` — Domain models, Haze/M3 design system, Room FTS4 database
- `:core-parser` — Multi-engine parsers, `UnityFsBundleCodec`, `UnityI2LocalizationCodec`, `UnityTmpVietnameseFontPatcher`, save codecs
- `:feature-translator` — DeepSeek V4 Flash & Gemini batch translation orchestrator with `ControlCodeProtector` and `TranslatableTextFilter`
- `:feature-modder` — Value/event/save modding engine
- `:feature-exporter` — Non-destructive folder/APK patch exporter, MTool exporter, `ApkRepackSigner`
- `:feature-runner` — Local `NanoHTTPD` zero-lag WebView game runner
- `:port-shell` — Standalone ~829 KB WebView/WASM + Virtual Gamepad template APK auto-bundled into `:app`

## Build & Verify
```powershell
# Run all unit tests
.\gradlew.bat :core-parser:test :feature-translator:testDebugUnitTest :feature-exporter:test :feature-runner:testDebugUnitTest

# Build Debug APK (auto-copies to ./GameModStudio-debug.apk)
.\gradlew.bat :app:assembleDebug

# Optional: 1-click build, push to phone Download/Zalo, and install via ADB
.\scripts\deploy-phone.ps1
```

> **Note:** Local API keys belong in gitignored `local.properties` (`DEEPSEEK_API_KEY=...`) and are never committed to Git.
