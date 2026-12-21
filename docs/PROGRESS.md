# GameModStudio — Session Progress

## Current Status
- **Release:** `v1.2.1` (`versionCode = 28`)
- **Primary Workspace:** `C:\Users\MyPC\.gemini\antigravity\scratch\GameModStudio`
- **Desktop Mirror:** `C:\Users\MyPC\OneDrive\Desktop\GameModStudio`
- **GitHub Remote:** `https://github.com/tylum123/GameModStudio` (`main`, tags `v1.0.0` .. `v1.2.1`)
- **Debug APK (auto-copied on assembleDebug):** `GameModStudio-debug.apk` (bundles `assets/port-templates/gms-web-shell.apk`)
- **Real-Device Verification:** Verified on Realme RMX3472 (Android 14, `arm64-v8a`) — zero crashes across `GameModStudio v1.2.1`, Unity `Nekomimi`, and WOLF RPG (`Imouto Life 2.0.1 Eng UC` Browser Woditor).

## Recent Upgrades (`v1.1.1` – `v1.2.1`)
- [x] **WebView Runner Fix for Browser Woditor / WASM & WebGL2 (`v1.2.1`):**
  - Fixed `GameRunnerActivity.resolveEntryError` to run self-contained Browser Woditor projects (`workspaceDir/index.html` + `woditor.wasm`) directly without falsely demanding a separate BYO runtime ZIP.
  - Added mandatory `Cross-Origin-Opener-Policy: same-origin`, `Cross-Origin-Embedder-Policy: require-corp`, `Cross-Origin-Resource-Policy: same-origin`, `HEAD`/`ETag` caching support, and case-insensitive + URL-decoded asset resolution in `LocalGameHttpServer`.
  - Removed forced `View.LAYER_TYPE_HARDWARE` on `WebView` (keeping default `LAYER_TYPE_NONE` under `android:hardwareAccelerated="true"`) to prevent Android 12–14 WebGL2 black-screen compositing, and fixed squeezed `"Dọc"` orientation chip on portrait screens.
- [x] **Full Real WOLF RPG v2/v3 & Browser Woditor Support (`v1.2.0`):**
  - Implemented byte-exact structural parsers in `WolfRpgParser` for `DataBase.dat` + `.project`, `CDataBase.dat` + `.project`, `SysDatabase.project`, `CommonEvent.dat` (`0x8E..0x92` command streams with 6-byte move headers), and `MapData/*.mps` (`WOLFM` + `0x6F` events + `0x79` pages).
  - Extracts ONLY genuine player-facing dialogue/choices/UI text (`101`, `102`, display `122`/`150`, non-path DB strings) while skipping developer comments (`103`), internal Call-CE names (`300`), and asset paths.
  - Extracts safe gameplay `i32` mod values from `CDataBase.dat`/`DataBase.dat` AND named `SysDatabase` T14 normal variables in `code=121` SetVariable commands (`所持金`, `販売価格`, `妹信頼度`, `妹感度`, `妹機嫌`, `妹快感`, `スタミナ消費`, `最大HP`, `攻撃力`, `防御力`, `取得経験値`, `取得金額`).
  - Added `encodeWolfTextSafely` so Shift-JIS (WOLF v2.x) folds unmappable Vietnamese diacritics to clean ASCII instead of emitting `???` while WOLF v3.x UTF-8 preserves full Unicode.
  - Added nested Browser Woditor Capacitor/Cordova APK detection (`assets/public/Data/`, `assets/www/Data/`, `assets/game/Data/`), Japanese WOLF variable recognition/Vietnamese labels in `QuickModClassifier` + `ModSafeRangeAdvisor`, and automatic `asset_manifest.json` byte-size sync + `settings.js` `assetBuild` cache-busting in `FolderPatchExporter`.
- [x] **Unified Safe Range Advisor & Save Integrity Guard (`v1.1.7`):**
  - Added `ModSafeRangeAdvisor` in `core-model` shared across both **Event & Mod** (`QuickModItemCard` / `ValueModRecordCard`) and **Universal Save Editor** (`SaveEditorBottomSheet`): displays per-variable recommended safe Min–Max limits (`An toàn: min – max`), live amber/red warnings for int32 overflow (`> 2B`), negative/divide-by-zero risks, and 1-tap **"Kẹp về <val>"** safe clamping.
  - Upgraded `UniversalSaveCodec` to detect save integrity/anti-tamper fields (`checksum`, `hash`, `crc32`, `md5`, `sha256`, `hmac`, `signature`) and cleanly diagnose unsupported encrypted/binary saves (WOLF RPG `.sav`, Ren'Py Python pickle `.save`, Unity `BinaryFormatter`, Godot binary `RSRC`/`GDSC`) with clear Vietnamese guidance instead of falling through to `RpgMakerSaveCodec`.
  - Added automatic Save Vault mirroring on every `Android/data` save edit, automatic `.orig.bak` backup for manual SAF saves, and workspace `Save/` folder discovery (PC/WOLF/RPG Maker) in `SaveHubBottomSheet`.
- [x] **Anti-Save-Loss Vault & Dashboard `%` Progress (`v1.1.6`):**
  - Added **Save Vault** in `ShizukuSaveBridge`, `SaveHubBottomSheet`, and `PlayAndExportScreen`: 1-tap full-package save backup (persisted in internal `save_vault/` + mirrored to `Download/GameModStudio_Saves/`) and UID-safe in-place restore (`tee` / direct overwrite) so reinstalling/updating APKs never loses saves.
  - Updated `ProjectsDashboardScreen` so overall `Đã dịch` metric and per-project translation progress show clean `%` while keeping the `54 biến đã Mod` badge crisp and uncrowded; Room DB remains at `version = 1`.
- [x] **Exact Serialized Array-Length & Enum Safety (`v1.1.5`, `UnityMonoBehaviourCodec` + `QuickModClassifier` + `GameModRepository`):**
  - Detects and strictly blocks Unity C++ `List<T>.Count` / `Array.size` columns (`remBytes == count * stride`) on stripped IL2CPP ScriptableObjects so `x5 Chỉ số` can never cause `EndOfStream` crashes on launch.
  - Parses trailing 8-byte `(effectTypeId, effectValue)` arrays cleanly to expose only verified scaling `effectBonus` / `effectBonus2` fields.
  - Blocks small category/tab enums (`tierOrUses`), full-width name-matched IDs, sequential foreign-key IDs (`Costume`), and non-monotonic flag IDs (`OsawariLevel`); clamps `x5` / `+1k` edits to `<= 999,999`.
- [x] **Anti-Miss Auto-Translation & English UI Coverage (`v1.1.5`, `DeepSeekBatchTranslationService` + `AutoGameTranslationOrchestrator` + `StudioViewModel`):**
  - Corrupted placeholder outputs are omitted (staying `UNTRANSLATED` for retry) instead of being falsely persisted as `MACHINE_TRANSLATED`.
  - Added automatic cleanup retry pass (smaller batches) for dropped IDs, failed batches, or echoed English UI strings (`Option`, `Data`, `Information`, `Go Shopping`, `Done`, etc.).
  - Updated system prompt to explicitly cover English/CJK + short UI labels and auto-disables `cjkOnly` in Preflight when an English/Latin game has 0 CJK lines left.
- [x] **Portrait-First UI Overhaul & Immersive WebView Runner (`v1.1.3` – `v1.1.4`):**
  - Locked `MainActivity` to portrait, 2×2 thumb-friendly 1-tap mod grid, Vietnamese variable humanizer (`[InGameTitle]`), `rescanProject` translation preservation, and `GameRunnerActivity` immersive fullscreen + touch gamepad + 1-tap rotate HUD.
- [x] **Core Platform (`v1.0.0` – `v1.1.0`):**
  - Unity `MonoBehaviour` / `I2Languages` / `TMP` Vietnamese font fallback patcher, Universal Save Hub + Shizuku bridge, PC-to-Android standalone APK Port Builder (`:port-shell`, 6 profiles), RPG Maker MV/MZ/WOLF/Godot/Ren'Py parsers & exporters.

## Verification Summary (`v1.2.1`)
- Unit tests: **27 suites / 86 tests PASSED** (`0` failures, `0` errors, `0` skipped)
- Verify Ledger (`verify/ledger.tsv`): **11 fresh, 0 stale, 0 missing**
- Build & APK Signature (`:app:assembleDebug` + `apksigner verify`): **VERIFIED (v2)** + `gms-web-shell.apk` bundled
