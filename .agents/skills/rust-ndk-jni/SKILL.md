---
name: rust-ndk-jni
description: >-
  Rust + Android NDK (cargo-ndk) + JNI bridge patterns for GameModStudio's
  `rust-core` native library (`libgamemod_core.so`). Use when implementing
  DXArchive (.wolf) decryption, .mps/.dat binary parsing, fast archive
  extraction, or Kotlin-to-Rust JNI bindings.
---

# Rust NDK & JNI Bridge Skill

Use this skill when editing `rust-core/` or JNI callers in `:core-parser`.

## 1. Target ABIs & Build Pipeline
- Primary Android ABIs: `arm64-v8a` (modern devices) and `armeabi-v7a` (legacy fallback); `x86_64` for local Android Emulator testing.
- Build command (once Rust + `cargo-ndk` are installed):
  ```bash
  cargo ndk -t arm64-v8a -t x86_64 -o ../app/src/main/jniLibs build --release
  ```
- Kotlin wrapper loads library lazily inside a `runCatching { System.loadLibrary("gamemod_core") }` guard so pure JVM unit tests and non-native engines never crash if `.so` is absent.

## 2. FFI / JNI Safety Rules
- **Never panic across the JNI boundary:** Wrap every `#[no_mangle] pub extern "system" fn Java_...` body inside `std::panic::catch_unwind`. Convert panics/errors into a structured JSON error response or JNI exception.
- **Keep JNI crossings coarse-grained:** Never call JNI once per dialogue line (100k crossings = slow). Pass directory paths or batch payloads across JNI and return bulk JSON / write extracted files directly to disk in Rust.
- **Stream large files:** Use buffered `BufReader` / `BufWriter` in Rust; never `fs::read()` an entire 2GB `.wolf` or `.apk` into RAM.
- **No unsafe shortcuts:** Isolate `unsafe` strictly to FFI boundaries and document invariants.

## 3. Verification
- Always run `cargo test` in `rust-core/` before cross-compiling for Android.
- Benchmark extraction and parse latency on sample fixtures to ensure sub-second parsing for typical maps.
