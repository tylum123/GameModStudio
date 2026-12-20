# GameModStudio — Session Progress

## Current Status
- **Release:** `v1.1.0` (`versionCode = 19`)
- **Primary Workspace:** `C:\Users\MyPC\.gemini\antigravity\scratch\GameModStudio`
- **Desktop Mirror:** `C:\Users\MyPC\OneDrive\Desktop\GameModStudio`
- **GitHub Remote:** `https://github.com/tylum123/GameModStudio` (`main`, tags `v1.0.0`, `v1.1.0`)
- **Debug APK (auto-copied on assembleDebug):** `GameModStudio-debug.apk` (bundles `assets/port-templates/gms-web-shell.apk`)
- **Real-Device Verification:** Verified on Realme RMX3472 (Android 14, `arm64-v8a`) — zero crashes on launch, verified full Vietnamese translation + dynamic TMP Vietnamese font fallback on `Nekomimi_1_12_EN.apk` (`Unity 6000.0.60f1 IL2CPP`).

## Completed (`v1.1.0`)
- [x] **Unity `MonoBehaviour` / `ScriptableObject` Data-Table Modder (`UnityMonoBehaviourCodec`):**
  - TypeTree-enabled `SerializedFile` field walker (`int`, `SInt32`, `UInt32`, `float`, `bool`, `string`, nested structs, arrays) + stripped-TypeTree ScriptableObject heuristic scanner
  - In-place fixed-width binary patching preserving exact object size & alignment across both loose `.assets` and `UnityFS` (`data.unity3d`/`.bundle`)
- [x] **Universal Save Hub + Shizuku Android/data Bridge (`UniversalSaveCodec` + `SqliteSaveCodec` + `ShizukuSaveBridge`):**
  - Added `GZip JSON`, `Zlib JSON`, `Base64+GZip JSON`, and Android `SQLite (.db/.sqlite)` save decoding & round-trip editing
  - Added non-root Shizuku `Android/data` save scanner, automatic immutable original `.bak` backup before every write, 1-tap restore, and SAF fallback
- [x] **PC-to-Android Direct Porting (`BinaryAxmlPatcher` + `:port-shell` + `AndroidPortBuilder`):**
  - Pure-Kotlin UTF-8/UTF-16LE `AndroidManifest.xml` Binary AXML patcher (unique `packageName`, Vietnamese `android:label`, Activity DEX class preservation)
  - Built-in ~829 KB standalone `:port-shell` WebView/WASM + NW.js shim + Virtual Gamepad template APK auto-bundled into `assets/port-templates/gms-web-shell.apk`
  - 6 Port Profiles: RPG Maker MV/MZ, WOLF RPG (`woditor.wasm` BYO), HTML5/NW.js/Tyrano/Twine, EasyRPG (`easyrpg-player.wasm` BYO), Godot 3/4 (`.pck` or embedded `GDPC` `.exe` extraction + BYO Template), Ren'Py 7/8 (`game/` + BYO Template)
- [x] All `v1.0.0` features intact (DeepSeek V4 Flash auto-translate, `UnityFsBundleCodec`, `UnityI2LocalizationCodec`, `UnityTmpVietnameseFontPatcher`, `ApkRepackSigner`, MTool/XUnity export, Obsidian Dark UI)

## Verification Summary (`v1.1.0`)
- Unit tests: **23 suites / 60 tests PASSED** (`0` failures, `0` errors, `0` skipped)
- Verify Ledger (`verify/ledger.tsv`): **11 fresh, 0 stale, 0 missing**
- Build & APK Signature (`:app:assembleDebug` + `apksigner verify`): **VERIFIED (v2)** + `gms-web-shell.apk` (848,614 B) bundled
