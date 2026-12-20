---
name: android-compose-zerolag
description: >-
  Zero-lag Android Jetpack Compose, Room SQLite FTS, Paging 3, and Kotlin
  Coroutines guidelines for GameModStudio. Use whenever building or refactoring
  UI screens, ViewModels, Room DAOs, or background file-processing workers to
  keep scrolling at 60-120fps across 100,000+ game entries.
---

# Android Compose Zero-Lag Engineering Skill

Apply these rules across `:app`, `:core-db`, `:feature-translator`, `:feature-modder`, and `:feature-runner`.

## 1. State Management & Recomposition Safety
- Always collect UI state with `collectAsStateWithLifecycle()` (never raw `collectAsState()` on Android).
- Always mutate `MutableStateFlow` atomically via `_uiState.update { it.copy(...) }`.
- Keep Compose UI models immutable (`data class` with `val` primitives or `@Immutable` wrappers); avoid passing mutable collections (`ArrayList`, `HashMap`) directly to composables.
- Always provide stable `key` and `contentType` parameters on every `LazyColumn` / `LazyRow` item:
  ```kotlin
  items(count = pagingItems.itemCount, key = pagingItems.itemKey { it.id }) { index -> ... }
  ```

## 2. Large-Dataset Architecture (100,000+ Strings / Events)
- Never load `List<TranslationEntry>` or `List<GameValueRecord>` entirely into ViewModel memory.
- Stream rows from Room via `PagingSource<Int, Entity>` + `Pager(PagingConfig(pageSize = 60, prefetchDistance = 20, enablePlaceholders = false))`.
- Route text search through the Room `@Fts4` table (`translation_entries_fts MATCH :query`) debounced by 200ms in the ViewModel (`debounce(200).distinctUntilChanged()`).
- Batch database writes inside `database.withTransaction { ... }` in chunks of 500–1,000 rows during game import.

## 3. Storage & Threading (Zero SAF Lag)
- Never run `DocumentFile` traversal or `ZipInputStream` on `Dispatchers.Main`.
- When importing from Android Storage Access Framework (`content://`), copy/unpack the selected PC game folder or APK once into `context.filesDir/workspaces/<projectId>` on `Dispatchers.IO`, then perform all parsing, patching, and WebView serving from fast internal `java.io.File` paths.
- Expose import/parse progress via `StateFlow<ImportProgress>` so the user sees live progress without freezing the UI.
