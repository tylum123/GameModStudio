---
name: game-engine-formats
description: >-
  Technical specifications and parsing/patching rules for game engines supported
  by GameModStudio: RPG Maker MV/MZ JSON events & database, WOLF RPG Editor
  (Woditor) .wolf/.mps/.dat binary formats, Ren'Py scripts, Android APK strings,
  MTool ManualTransFile.json, and control code protection. Use whenever
  implementing or debugging parsers, event inspectors, value modders, or
  exporters.
---

# Game Engine Formats & MTool Compatibility Skill

Use this skill when building or modifying anything inside `:core-parser`, `:feature-modder`, `:feature-exporter`, or `rust-core/`.

## Detailed Engine References
Read the matching reference before writing binary or JSON parsing code:
- RPG Maker MV/MZ Event Codes & Database Schema: [references/rpgmaker-events.md](./references/rpgmaker-events.md)
- WOLF RPG Editor (Woditor) DXArchive & Binary Layout: [references/wolfrpg-binary.md](./references/wolfrpg-binary.md)

## Universal Parser Invariants
1. **Round-Trip Safety:** Parsing and re-serializing an unmodified file MUST preserve all non-translated fields, command ordering, and binary padding/encoding.
2. **Control Code Protection:** Always pass extracted strings through `ControlCodeProtector.mask()` before AI translation and `unmask()` afterward. Verify placeholder count and exact token preservation in unit tests.
3. **MTool `ManualTransFile.json` Format:**
   - Flat JSON object `{ "<original_string>": "<translated_string>" }`, UTF-8 without BOM.
   - Deduplicate identical source strings while keeping per-event context in SQLite (`TranslationEntry.eventNodeId`).
4. **Encoding Handling:**
   - RPG Maker MV/MZ, Ren'Py, Android XML: UTF-8.
   - Wolf RPG v2.x: Shift-JIS (CP932) by default; Wolf RPG v3.x: UTF-8 or Shift-JIS depending on `Game.dat` flag. Always detect encoding explicitly instead of assuming UTF-8.

## Verification Checklist
- Run `./gradlew :core-parser:test :feature-exporter:test`.
- Add fixture tests with edge-case control codes (`\C[1]\N[1]`, `\cself[10]`, `%1$s`, escaped quotes, multiline `\n`).
