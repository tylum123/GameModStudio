# GameModStudio

Android Native (Kotlin + Jetpack Compose) studio for **legitimate game translation, asset/config/save modding, Vietnamese font fixing, and APK repacking** directly on-device without lag.

## Supported Engines (`v1.0.0` Stable)
- **Unity (Unity 2019 – Unity 6, Mono & IL2CPP, APK & PC Folders):**
  - Pure-Kotlin `UnityFS` (`data.unity3d` / `.bundle`) LZ4/LZ4HC random-access parser & streaming block-level patcher
  - `I2.Loc` (`I2Languages`) localization parser & patcher
  - Automatic **TextMeshPro Dynamic Vietnamese Font Fallback Patcher** (`TMP Settings.m_fallbackFontAssets`)
  - `TextAsset` & `MonoBehaviour` patching + `XUnity.AutoTranslator` export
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
