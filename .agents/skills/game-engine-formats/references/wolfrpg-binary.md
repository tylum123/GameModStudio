# WOLF RPG Editor (Woditor) Binary & Archive Reference

## Archive Layer (`.wolf` / DXArchive)
- Packed game archives (`Data.wolf`, `BasicData.wolf`, `CharaChip.wolf`, etc.) use DxLib's **DXArchive** format (`.dxa`).
- Versions vary by Wolf RPG Editor release (v2.0x, v2.10, v2.2x, v3.x) with version-specific XOR key derivation and optional Pro-version key protection.
- Open-source reference implementations:
  - `KATBlackCoder/unwolf` (Rust)
  - `Sinflower/WolfDec` & `Sinflower/UberWolf` (C++)
  - `popupie/wolftools` (pack/unpack + Browser Woditor prep)
- Implement archive extraction in `rust-core/` so mobile extraction runs natively at full ARM64 speed.

## Unpacked Data Structure (`Data/`)
- `MapData/*.mps`: Map tiles + Map Events (Event -> Page -> Command list).
- `BasicData/CommonEvent.dat`: Common Events (reusable scripts, dialogues, UI menus, variable logic).
- `BasicData/DataBase.dat` / `DataBase.project`: User Database (characters, items, skills, enemies, numeric stats).
- `BasicData/SysDatabase.dat`: System Database (system strings, variable/string names).
- `BasicData/CDataBase.dat`: Changeable Database (runtime mutable stats).
- `BasicData/Game.dat`: Title, version, font, encoding metadata.

## Binary Schema Reference
- Follow Kaitai Struct definitions from `github.com/wolf-rpg-formats`.
- Strings are length-prefixed (`u32` little-endian byte length including null terminator).
- **Important:** When patching strings back into `.mps` or `.dat`, ALWAYS recalculate and write the updated byte length prefix; never overwrite fixed offsets blindly.

## Common Wolf RPG Event Command IDs
- `101`: Message (Show Text) — Translatable
- `102`: Show Choices — Translatable
- `121`: Set Variable (`V[...]`, `CSelf[...]`, `Sys[...]`) — Moddable
- `122`: Set String (`S[...]`) — Translatable / Moddable
- `150`: Picture / Text Picture (can contain `\\s[...]` text strings!)
- `210`: Common Event Call

## Wolf RPG Control Codes to Protect
`\cself[n]`, `\cdb[a:b:c]`, `\udb[a:b:c]`, `\sdb[a:b:c]`, `\s[n]`, `\v[n]`, `\c[n]`, `\f[n]`, `\font[...]`, `\E`, `\@`, `\n`, `\r`
