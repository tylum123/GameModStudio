# GameModStudio — Architecture, Mindmap & Implementation Plan

> Bản lưu trong repository của kế hoạch triển khai tổng thể. Tham chiếu kèm `AGENTS.md` và `.agents/skills/`.

## 1. Mindmap Sản Phẩm

```mermaid
flowchart LR
    ROOT["GameModStudio Android"]

    ROOT --> IN["1. Nguon Dau Vao"]
    IN --> IN1["APK Game (ZIP/strings.xml/assets)"]
    IN --> IN2["Folder PC: RPG Maker MV/MZ"]
    IN --> IN3["Folder PC: WOLF RPG (.wolf/.mps/.dat)"]
    IN --> IN4["Folder PC: RenPy (.rpy/.rpa)"]
    IN --> IN5["Script Pho Thong (JSON/XML/CSV/Lua)"]

    ROOT --> CORE["2. Tang Loi Zero-Lag"]
    CORE --> C1["EngineDetector + Plugin Parsers"]
    CORE --> C2["Rust NDK JNI (DXArchive & Binary)"]
    CORE --> C3["SQLite Room + FTS4 + Paging 3"]
    CORE --> C4["Internal Workspace Cache (Khong lag SAF)"]

    ROOT --> TRANS["3. Translation Studio"]
    TRANS --> T1["ControlCodeProtector"]
    TRANS --> T2["Dich AI Gemini theo Batch + Glossary"]
    TRANS --> T3["Xuat/Nhap MTool ManualTransFile.json"]
    TRANS --> T4["Font Tieng Viet + Auto Word-Wrap"]

    ROOT --> MOD["4. Event & Value Modder"]
    MOD --> M1["Event Tree (Map -> Event -> Page -> Cmd)"]
    MOD --> M2["Mod Variables & Switches"]
    MOD --> M3["Mod Database (HP/ATK/Gold/Price/Drop)"]
    MOD --> M4["Nhan he so hang loat + Diff Viewer"]
    MOD --> M5["Save File Editor (.rpgsave/.rmmzsave)"]

    ROOT --> RUN["5. Chay Game PC & Live Hook"]
    RUN --> R1["Local NanoHTTPD + WebView GPU/WebGL"]
    RUN --> R2["Save Shim (localStorage/IndexedDB)"]
    RUN --> R3["O1 JS Live Translate Hook"]
    RUN --> R4["Floating Mod Menu (Cheat/Speed/NoClip)"]
    RUN --> R5["BYO Browser Woditor (woditor.wasm)"]

    ROOT --> EXP["6. Dong Goi & Xuat File"]
    EXP --> E1["Patch Folder Game PC"]
    EXP --> E2["Repack APK + zipalign + apksigner v2/v3"]
```

## 2. CodeGraph Module Dependency Architecture

```mermaid
flowchart TD
    APP[":app (MainActivity, Compose Nav, AppContainer)"]

    subgraph FEATURES["Feature Layer"]
        FT[":feature-translator"]
        FM[":feature-modder"]
        FE[":feature-exporter"]
        FR[":feature-runner"]
    end

    subgraph CORE["Core Layer"]
        CP[":core-parser"]
        CD[":core-db"]
        CM[":core-model"]
    end

    subgraph NATIVE["Native Layer (NDK/JNI)"]
        RS["rust-core (libgamemod_core.so)"]
    end

    APP --> FT
    APP --> FM
    APP --> FE
    APP --> FR

    FT --> CP
    FT --> CD
    FT --> CM
    FM --> CD
    FM --> CM
    FE --> CM
    FR --> CD
    FR --> CM

    CP --> CM
    CP -. "JNI (NativeWolfBridge)" .-> RS
    CD --> CM
```

## 3. Lộ Trình 4 Pha
- **Pha 0 (Done):** Multi-module Android scaffold, `AGENTS.md`, 4 Agent Skills, `verify/ledger.tsv`, Git & CodeGraph index (21 files, 165 nodes, 167 edges).
- **Pha 1 (MVP Core):** Gradle Wrapper + TDD `EngineDetector`, `ControlCodeProtector`, `RpgMakerParser` (MV/MZ Events + DB + Variables/Switches), `GenericScriptParser`, Room/FTS4 chunked import, Compose Translation Studio + Event Inspector + Value Modder, MTool `ManualTransFile.json` & Folder Patch Exporter.
- **Pha 2 (AI & APK):** Gemini API Batch Translator + Glossary, Vietnamese Font/Word-Wrap Patch, APK Inspector/Repacker (`zipalign` + `apksigner` v2/v3).
- **Pha 3 (WebView Runner & Live Hook):** `NanoHTTPD` + Hardware-accelerated WebView + Save Shim + O(1) JS Live Translate Hook + Floating Mod Menu + Save Editor.
- **Pha 4 (Rust NDK + Wolf RPG + Ren'Py):** `cargo-ndk` `.wolf` (DXArchive) + `.mps`/`.dat` binary parser/patcher + Ren'Py parser + BYO Browser Woditor (`woditor.wasm`) runtime loader.
