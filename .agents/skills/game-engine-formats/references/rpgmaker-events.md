# RPG Maker MV & MZ Data & Event Specification

## Directory Layout
- **RPG Maker MV:** `www/data/*.json`, `www/js/`, `www/img/`, `www/audio/`, `www/index.html`
- **RPG Maker MZ:** `data/*.json`, `js/rmmz_core.js`, `img/`, `audio/`, `index.html`

## Key Data Files
- `System.json`: `gameTitle`, `switches[]` (1-indexed names), `variables[]` (1-indexed names), `terms` (UI labels), `currencyUnit`.
- `MapInfos.json`: Array of map metadata (`id`, `name`, `parentId`).
- `MapXXX.json`: `displayName`, `events[]` -> `pages[]` -> `list[]` (Event Commands).
- `CommonEvents.json`: Array of common events -> `list[]` (Event Commands).
- `Actors.json`, `Classes.json`, `Skills.json`, `Items.json`, `Weapons.json`, `Armors.json`, `Enemies.json`, `States.json`: Database records with translatable fields (`name`, `nickname`, `profile`, `description`, `message1..4`, `note`) and moddable numeric stats (`params`, `price`, `exp`, `gold`, `dropItems`, `damage`).

## Critical Event Command Codes (`code` + `parameters`)
| Code | Command | Role | Key Parameters |
| :--- | :--- | :--- | :--- |
| `101` | Show Text Header | Speaker/Face | MV: `[faceName, faceIdx, bg, pos]` / MZ: `[faceName, faceIdx, bg, pos, speakerName]` |
| `401` | Show Text Line | **Translatable** | `[textLine]` (consecutive `401` rows form 1 dialogue block!) |
| `102` | Show Choices | **Translatable** | `[choicesArray, cancelType, defaultType, pos, bg]` |
| `402` | When [Choice] | Branch label | `[choiceIndex, choiceText]` (sync with `102`!) |
| `105` / `405` | Scrolling Text | **Translatable** | `405`: `[scrollTextLine]` |
| `121` | Control Switches | **Moddable Event** | `[startId, endId, value (0=ON, 1=OFF)]` |
| `122` | Control Variables | **Moddable Event** | `[startId, endId, op, operandType, operand...]` |
| `125` | Change Gold | **Moddable Event** | `[op (0=inc,1=dec), operandType, amount]` |
| `126` | Change Items | **Moddable Event** | `[itemId, op, operandType, amount]` |
| `111` | Conditional Branch | Logic / Inspect | Branch on Switch/Variable/Actor/Item |
| `117` | Common Event Call | Logic / Inspect | `[commonEventId]` |
| `355` / `655` | Script Call | Inspect / Caution | Raw JS snippet; DO NOT auto-translate blind JS syntax |

## RPG Maker Control Codes to Protect
`\V[n]`, `\N[n]`, `\P[n]`, `\G`, `\C[n]`, `\I[n]`, `\{`, `\}`, `\$`, `\.`, `\|`, `\!`, `\>`, `\<`, `\^`, `\\`
