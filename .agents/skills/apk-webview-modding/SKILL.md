---
name: apk-webview-modding
description: >-
  Guidelines for Android APK unpacking/repacking/signing, hardware-accelerated
  WebView game hosting (RPG Maker MV/MZ and BYO Browser Woditor), local HTTP
  serving, save-data shimming, and O(1) MTool-style live JS hooks without FPS
  drops. Use when working on `:feature-exporter` or `:feature-runner`.
---

# APK Modding & Zero-Lag WebView Game Runner Skill

Use this skill for `:feature-exporter` (APK repack/sign) and `:feature-runner` (PC game playback + live translation/cheat overlay).

## 1. Hardware-Accelerated WebView Runner (RPG Maker MV/MZ)
- Serve game files from `filesDir/workspaces/<projectId>` through a local multi-threaded HTTP server (`NanoHTTPD` bound to `127.0.0.1:<ephemeralPort>`) — NEVER `file://` (breaks CORS, XHR `data/*.json`, and WebAssembly loading).
- Configure WebView for PixiJS / WebGL speed:
  - `javaScriptEnabled = true`
  - `domStorageEnabled = true`
  - `mediaPlaybackRequiresUserGesture = false`
  - `webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)`
- **Save-Data Shim:** Inject a lightweight startup shim routing RPG Maker save storage (`StorageManager`) cleanly to `localStorage` / `IndexedDB` or a dedicated writable `saves/` endpoint on the local HTTP server so saves never fail on Android scoped storage.
- **Asset Packaging Rule:** Keep `noCompress += listOf("json", "png", "jpg", "ogg", "m4a", "wasm", "wolf")` in `app/build.gradle.kts`.

## 2. MTool-Style Live Hook (Zero FPS Drop)
- **FORBIDDEN:** Polling DOM/Canvas text via `setInterval` or `requestAnimationFrame` string scans.
- **REQUIRED:** Load the project's translation dictionary once into a JS `Map<string, string>` (O(1) lookup) and monkey-patch only the rendering/text entry points:
  - RPG Maker MV/MZ: `Window_Base.prototype.convertEscapeCharacters`, `Bitmap.prototype.drawText`, `Game_Message.prototype.add`, `Game_Message.prototype.setChoices`.
- **Floating Mod Overlay:** Expose a `@JavascriptInterface` bridge (`GameModBridge`) invoked **on demand only** when the user opens the Floating Mod Menu to inspect/edit `$gameVariables`, `$gameSwitches`, `$gameParty._gold`, actor stats, speed multiplier, or walk-through-walls (`$gamePlayer.setThrough(true)`).

## 3. WOLF RPG Playback (BYO Browser Woditor Policy)
- Do NOT bundle proprietary `Browser Woditor` (`woditor.wasm`) files inside the repository or APK.
- Implement a **Runtime Importer** where the user supplies their own Browser Woditor package into `filesDir/runtimes/browser-woditor/`.
- Serve the user's runtime + unpacked/patched Wolf game data over the same local HTTP server with proper `application/wasm` MIME type and CORS/COOP headers if needed.

## 4. APK Repacking & Signing
- Unpack APK as standard ZIP; preserve uncompressed alignment for `.so` and `resources.arsc` (`ZipEntry.STORED` with 4-byte/page alignment via `zipalign` rules).
- Always re-sign modified APKs with APK Signature Scheme v2/v3 (`apksig` library or debug/user-supplied keystore) before offering installation via `FileProvider` + `ACTION_INSTALL_PACKAGE`.
