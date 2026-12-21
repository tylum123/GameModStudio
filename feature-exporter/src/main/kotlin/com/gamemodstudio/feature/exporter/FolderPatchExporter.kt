package com.gamemodstudio.feature.exporter

import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.parser.EngineDetector
import com.gamemodstudio.core.parser.GodotParser
import com.gamemodstudio.core.parser.UnityFsBundleCodec
import com.gamemodstudio.core.parser.UnityI2LocalizationCodec
import com.gamemodstudio.core.parser.UnityMonoBehaviourCodec
import com.gamemodstudio.core.parser.UnitySerializedAssetsCodec
import com.gamemodstudio.core.parser.UnityTmpVietnameseFontPatcher
import com.gamemodstudio.core.parser.WolfIntPatch
import com.gamemodstudio.core.parser.WolfRpgParser
import com.gamemodstudio.core.parser.WolfStringPatch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File

/**
 * Applies translated strings and modded values safely to a copied PC game folder or unpacked APK
 * (never mutating the original source folder in place), plus optional Vietnamese
 * font + auto word-wrap plugin injection for RPG Maker MV/MZ.
 */
class FolderPatchExporter(
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = false }
) : GamePatchExporter {

    override suspend fun exportManualTransJson(entries: List<TranslationEntry>, outputFile: File) {
        MToolManualTransExporter.exportManualTransJson(entries, outputFile)
    }

    override suspend fun applyFolderPatch(
        workspaceDir: File,
        entries: List<TranslationEntry>,
        moddedValues: List<GameValueRecord>,
        outputDir: File
    ) {
        applyFolderPatchWithOptions(
            workspaceDir = workspaceDir,
            entries = entries,
            moddedValues = moddedValues,
            outputDir = outputDir,
            injectVietnameseFont = false
        )
    }

    fun applyFolderPatchWithOptions(
        workspaceDir: File,
        entries: List<TranslationEntry>,
        moddedValues: List<GameValueRecord>,
        outputDir: File,
        injectVietnameseFont: Boolean,
        injectInGameModMenu: Boolean = false
    ) {
        if (workspaceDir.canonicalPath != outputDir.canonicalPath) {
            if (outputDir.exists()) outputDir.deleteRecursively()
            workspaceDir.copyRecursively(outputDir, overwrite = true)
        }

        val engine = EngineDetector().detect(outputDir)
        val activeTranslations = entries.filter { !it.translatedText.isNullOrBlank() }
        val activeMods = moddedValues.filter { it.moddedValue != null && it.moddedValue != it.originalValue }

        when (engine) {
            GameEngine.RPG_MAKER_MV, GameEngine.RPG_MAKER_MZ -> {
                val dataDir = if (File(outputDir, "www/data").isDirectory) {
                    File(outputDir, "www/data")
                } else {
                    File(outputDir, "data")
                }
                patchRpgMakerDataDir(dataDir, activeTranslations, activeMods)
                val isMv = engine == GameEngine.RPG_MAKER_MV
                if (injectVietnameseFont) {
                    injectVietnameseFontAndWordWrap(outputDir, isMv)
                }
                if (injectInGameModMenu) {
                    InGameModMenuInjector.injectRpgMakerModMenu(outputDir, isMv)
                }
            }
            GameEngine.WOLF_RPG -> {
                patchWolfDataFiles(outputDir, activeTranslations, activeMods)
            }
            GameEngine.RENPY -> {
                patchRenPyFiles(outputDir, activeTranslations, activeMods)
                if (injectInGameModMenu) {
                    InGameModMenuInjector.injectRenPyModMenu(outputDir)
                }
            }
            GameEngine.GODOT -> {
                val (godotTrans, restTrans) = partitionGodotTranslations(activeTranslations)
                val (godotMods, restMods) = partitionGodotMods(activeMods)
                patchGodotFiles(outputDir, godotTrans, godotMods)
                patchGenericFiles(outputDir, restTrans, restMods)
                if (injectInGameModMenu) {
                    InGameModMenuInjector.injectGodotModMenu(outputDir)
                }
            }
            GameEngine.UNITY -> {
                val (unityTrans, restTrans) = partitionUnityAssetsTranslations(activeTranslations)
                val (unityMods, restMods) = partitionUnityAssetsMods(activeMods)
                patchUnityAssetsFiles(outputDir, unityTrans, unityMods, injectVietnameseFont)
                patchGenericFiles(outputDir, restTrans, restMods)
                XUnityAutoTranslatorExporter.exportToUnityFolder(outputDir, activeTranslations)
            }
            GameEngine.ANDROID_APK -> {
                patchApkWorkspace(outputDir, activeTranslations, activeMods, injectVietnameseFont, injectInGameModMenu)
            }
            else -> {
                patchGenericFiles(outputDir, activeTranslations, activeMods)
                if (injectInGameModMenu) {
                    InGameModMenuInjector.injectHtml5WebGameModMenu(outputDir)
                }
            }
        }
    }

    /**
     * Safely applies translations & modded values directly to the live WebView Runner workspace
     * while preserving clean originals inside `_gms_orig_backup/`.
     *
     * Guarantees:
     * - First run saves untouched original files into `_gms_orig_backup/` before modifying anything.
     * - Subsequent runs restore clean original bytes from `_gms_orig_backup/` first so binary
     *   offsets (e.g., WOLF `.dat`/`.mps` string length prefixes) NEVER drift or corrupt on re-patch.
     */
    fun applyLiveWorkspacePatchWithBackup(
        workspaceDir: File,
        entries: List<TranslationEntry>,
        moddedValues: List<GameValueRecord>
    ): Boolean {
        if (!workspaceDir.isDirectory) return false
        val activeTranslations = entries.filter { !it.translatedText.isNullOrBlank() }
        val activeMods = moddedValues.filter { it.moddedValue != null && it.moddedValue != it.originalValue }
        if (activeTranslations.isEmpty() && activeMods.isEmpty()) {
            return false
        }

        val backupRoot = File(workspaceDir, LIVE_BACKUP_DIR_NAME)
        val targetRelPaths = buildSet {
            activeTranslations.forEach { e ->
                val rel = e.jsonOrBinaryPath.substringBefore("::").trimStart('/')
                if (rel.isNotEmpty() && !rel.contains("..")) add(rel)
            }
            activeMods.forEach { m ->
                val rel = m.pathKey.substringBefore("::").trimStart('/')
                if (rel.isNotEmpty() && !rel.contains("..")) add(rel)
            }
            // Always back up Browser Woditor manifest & settings if present
            listOf(
                "asset_manifest.json",
                "settings.js",
                "assets/public/asset_manifest.json",
                "assets/public/settings.js",
                "assets/www/asset_manifest.json",
                "assets/www/settings.js",
                "assets/game/asset_manifest.json",
                "assets/game/settings.js"
            ).forEach { metaRel ->
                if (File(workspaceDir, metaRel).isFile) add(metaRel)
            }
        }

        for (rel in targetRelPaths) {
            val liveFile = File(workspaceDir, rel)
            val backupFile = File(backupRoot, rel)
            if (backupFile.isFile) {
                liveFile.parentFile?.mkdirs()
                backupFile.copyTo(liveFile, overwrite = true)
            } else if (liveFile.isFile) {
                backupFile.parentFile?.mkdirs()
                liveFile.copyTo(backupFile, overwrite = false)
            }
        }

        applyFolderPatchWithOptions(
            workspaceDir = workspaceDir,
            entries = activeTranslations,
            moddedValues = activeMods,
            outputDir = workspaceDir,
            injectVietnameseFont = false,
            injectInGameModMenu = false
        )
        return true
    }

    /**
     * Reverts every file previously patched for live WebView playback back to its untouched original.
     */
    fun restoreOriginalWorkspaceFromBackup(workspaceDir: File): Boolean {
        val backupRoot = File(workspaceDir, LIVE_BACKUP_DIR_NAME)
        if (!backupRoot.isDirectory) return false
        var restoredAny = false
        backupRoot.walkTopDown().filter { it.isFile && it.name != ".patch_stamp" }.forEach { bak ->
            val rel = bak.relativeTo(backupRoot).path
            val dest = File(workspaceDir, rel)
            dest.parentFile?.mkdirs()
            bak.copyTo(dest, overwrite = true)
            restoredAny = true
        }
        File(backupRoot, ".patch_stamp").delete()
        return restoredAny
    }

    companion object {
        const val LIVE_BACKUP_DIR_NAME = "_gms_orig_backup"
    }

    private fun patchApkWorkspace(
        outputDir: File,
        activeTranslations: List<TranslationEntry>,
        activeMods: List<GameValueRecord>,
        injectVietnameseFont: Boolean,
        injectInGameModMenu: Boolean
    ) {
        val assetsDir = File(outputDir, "assets")
        var remainingTrans = activeTranslations
        var remainingMods = activeMods

        if (assetsDir.isDirectory) {
            val rpgSystem = assetsDir.walkTopDown().maxDepth(4).firstOrNull {
                it.isFile && it.name.equals("System.json", ignoreCase = true) &&
                    it.parentFile?.name.equals("data", ignoreCase = true)
            }
            if (rpgSystem != null) {
                val dataDir = rpgSystem.parentFile!!
                val dataPrefix = dataDir.relativeTo(outputDir).path.replace('\\', '/')
                val (rpgTrans, restTrans) = remainingTrans.partition { entry ->
                    val filePart = entry.jsonOrBinaryPath.substringBefore("::")
                    filePart.startsWith("$dataPrefix/") || (!filePart.contains('/') && File(dataDir, filePart).isFile)
                }
                val (rpgMods, restMods) = remainingMods.partition { mod ->
                    val filePart = mod.pathKey.substringBefore("::")
                    filePart.startsWith("$dataPrefix/") || (!filePart.contains('/') && File(dataDir, filePart).isFile)
                }
                patchRpgMakerDataDir(dataDir, rpgTrans, rpgMods)
                val isMv = dataDir.parentFile?.name.equals("www", ignoreCase = true)
                val rpgRoot = if (isMv) {
                    dataDir.parentFile?.parentFile ?: outputDir
                } else {
                    dataDir.parentFile ?: outputDir
                }
                if (injectVietnameseFont) {
                    injectVietnameseFontAndWordWrap(rpgRoot, isMv)
                }
                if (injectInGameModMenu) {
                    InGameModMenuInjector.injectRpgMakerModMenu(rpgRoot, isMv)
                }
                remainingTrans = restTrans
                remainingMods = restMods
            } else {
                val assetsEngine = EngineDetector().detect(assetsDir)
                if (assetsEngine == GameEngine.WOLF_RPG) {
                    val (wolfTrans, restTrans) = remainingTrans.partition { it.jsonOrBinaryPath.contains("::str@") }
                    val (wolfMods, restMods) = remainingMods.partition { it.pathKey.contains("::i32@") }
                    patchWolfDataFiles(outputDir, wolfTrans, wolfMods)
                    remainingTrans = restTrans
                    remainingMods = restMods
                } else if (assetsEngine == GameEngine.RENPY) {
                    val (renpyTrans, restTrans) = remainingTrans.partition {
                        it.jsonOrBinaryPath.substringBefore("::").endsWith(".rpy", ignoreCase = true)
                    }
                    val (renpyMods, restMods) = remainingMods.partition {
                        it.pathKey.substringBefore("::").endsWith(".rpy", ignoreCase = true)
                    }
                    patchRenPyFiles(outputDir, renpyTrans, renpyMods)
                    if (injectInGameModMenu) {
                        InGameModMenuInjector.injectRenPyModMenu(assetsDir)
                    }
                    remainingTrans = restTrans
                    remainingMods = restMods
                } else if (assetsEngine == GameEngine.GODOT || hasGodotEntries(remainingTrans, remainingMods)) {
                    val (godotTrans, restTrans) = partitionGodotTranslations(remainingTrans)
                    val (godotMods, restMods) = partitionGodotMods(remainingMods)
                    patchGodotFiles(outputDir, godotTrans, godotMods)
                    if (injectInGameModMenu) {
                        InGameModMenuInjector.injectGodotModMenu(assetsDir)
                    }
                    remainingTrans = restTrans
                    remainingMods = restMods
                } else if (assetsEngine == GameEngine.UNITY || hasUnityAssetsEntries(remainingTrans, remainingMods)) {
                    val (unityTrans, restTrans) = partitionUnityAssetsTranslations(remainingTrans)
                    val (unityMods, restMods) = partitionUnityAssetsMods(remainingMods)
                    patchUnityAssetsFiles(outputDir, unityTrans, unityMods, injectVietnameseFont)
                    remainingTrans = restTrans
                    remainingMods = restMods
                } else if (injectInGameModMenu) {
                    // HTML5 / Cordova / Capacitor / Tyrano / SugarCube / WebView APKs
                    InGameModMenuInjector.injectHtml5WebGameModMenu(assetsDir)
                }
            }
        }

        if (hasGodotEntries(remainingTrans, remainingMods)) {
            val (godotTrans, restTrans) = partitionGodotTranslations(remainingTrans)
            val (godotMods, restMods) = partitionGodotMods(remainingMods)
            patchGodotFiles(outputDir, godotTrans, godotMods)
            remainingTrans = restTrans
            remainingMods = restMods
        }

        patchGenericFiles(outputDir, remainingTrans, remainingMods)
    }

    private fun isUnityAssetPatchPath(path: String): Boolean =
        path.contains("::uasset_text@") ||
            path.contains("::uasset_i2@") ||
            path.contains("::uasset_mb@") ||
            path.contains("::unityfs@node=")

    private fun hasUnityAssetsEntries(
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ): Boolean = translations.any { isUnityAssetPatchPath(it.jsonOrBinaryPath) } ||
        mods.any { isUnityAssetPatchPath(it.pathKey) }

    private fun partitionUnityAssetsTranslations(
        translations: List<TranslationEntry>
    ): Pair<List<TranslationEntry>, List<TranslationEntry>> =
        translations.partition { isUnityAssetPatchPath(it.jsonOrBinaryPath) }

    private fun partitionUnityAssetsMods(
        mods: List<GameValueRecord>
    ): Pair<List<GameValueRecord>, List<GameValueRecord>> =
        mods.partition { isUnityAssetPatchPath(it.pathKey) }

    private fun patchUnityAssetsFiles(
        outputDir: File,
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>,
        injectVietnameseFont: Boolean = true
    ) {
        val transByFile = translations.groupBy { it.jsonOrBinaryPath.substringBefore("::") }
        val modsByFile = mods.groupBy { it.pathKey.substringBefore("::") }
        val files = (transByFile.keys + modsByFile.keys).distinct()

        for (relPath in files) {
            val target = File(outputDir, relPath)
            if (!target.isFile) continue
            val fileTrans = transByFile[relPath].orEmpty()
            val fileMods = modsByFile[relPath].orEmpty()
            val isBundle = fileTrans.any { it.jsonOrBinaryPath.contains("::unityfs@node=") } ||
                fileMods.any { it.pathKey.contains("::unityfs@node=") }

            if (isBundle) {
                val header = UnityFsBundleCodec.inspectBundle(target) ?: continue
                val transByNode = fileTrans.groupBy {
                    it.jsonOrBinaryPath.substringAfter("::unityfs@node=").substringBefore("|")
                }
                val modsByNode = fileMods.groupBy {
                    it.pathKey.substringAfter("::unityfs@node=").substringBefore("|")
                }
                val touchedNodeNames = (transByNode.keys + modsByNode.keys).filter { it.isNotBlank() }.distinct()
                val patchedNodes = LinkedHashMap<String, ByteArray>()
                for (nodeName in touchedNodeNames) {
                    val node = header.nodes.firstOrNull { it.name == nodeName } ?: continue
                    val origNodeBytes = UnityFsBundleCodec.readNodeBytes(target, header, node) ?: continue
                    val patchedBytes = patchSingleSerializedAssetBytes(
                        originalBytes = origNodeBytes,
                        fileTrans = transByNode[nodeName].orEmpty(),
                        fileMods = modsByNode[nodeName].orEmpty(),
                        injectVietnameseFont = injectVietnameseFont
                    )
                    if (patchedBytes != null) {
                        patchedNodes[nodeName] = patchedBytes
                    }
                }
                if (patchedNodes.isNotEmpty()) {
                    UnityFsBundleCodec.patchBundleNodes(target, patchedNodes)
                }
                continue
            }

            val originalBytes = target.readBytes()
            val patchedBytes = patchSingleSerializedAssetBytes(originalBytes, fileTrans, fileMods, injectVietnameseFont)
            if (patchedBytes != null) {
                target.writeBytes(patchedBytes)
            }
        }
    }

    private fun patchSingleSerializedAssetBytes(
        originalBytes: ByteArray,
        fileTrans: List<TranslationEntry>,
        fileMods: List<GameValueRecord>,
        injectVietnameseFont: Boolean = true
    ): ByteArray? {
        val (i2Trans, textAssetTrans) = fileTrans.partition { it.jsonOrBinaryPath.contains("uasset_i2@") }
        val (mbMods, textAssetMods) = fileMods.partition { it.pathKey.contains("uasset_mb@") }
        var workingBytes = originalBytes
        var modified = false

        // 1. Patch TextAsset (ClassID 49) entries
        if (textAssetTrans.isNotEmpty() || textAssetMods.isNotEmpty()) {
            val textAssetsByPathId = UnitySerializedAssetsCodec.extractTextAssets(workingBytes)
                .associateBy { it.pathId }
            if (textAssetsByPathId.isNotEmpty()) {
                val transByPathId = textAssetTrans.groupBy {
                    it.jsonOrBinaryPath.substringAfter("pathId=").substringBefore("|").toLongOrNull() ?: -1L
                }
                val modsByPathId = textAssetMods.groupBy {
                    it.pathKey.substringAfter("pathId=").substringBefore("|").toLongOrNull() ?: -1L
                }

                val patchedScripts = LinkedHashMap<Long, String>()
                val touchedIds = (transByPathId.keys + modsByPathId.keys).filter { it in textAssetsByPathId }
                for (pathId in touchedIds) {
                    val origContent = textAssetsByPathId.getValue(pathId).textContent
                    val pTrans = transByPathId[pathId].orEmpty()
                    val pMods = modsByPathId[pathId].orEmpty()
                    val updatedScript = applyUnityTextAssetEdits(origContent, pTrans, pMods)
                    if (updatedScript != origContent) {
                        patchedScripts[pathId] = updatedScript
                    }
                }
                if (patchedScripts.isNotEmpty()) {
                    workingBytes = UnitySerializedAssetsCodec.patchTextAssets(workingBytes, patchedScripts)
                    modified = true
                }
            }
        }

        // 2. Patch I2 Localization (I2Languages MonoBehaviour ClassID 114) entries
        if (i2Trans.isNotEmpty()) {
            val i2ByPathId = i2Trans.groupBy {
                it.jsonOrBinaryPath.substringAfter("uasset_i2@pathId=").substringBefore("|").toLongOrNull() ?: -1L
            }
            val patchedObjects = LinkedHashMap<Long, ByteArray>()
            for ((pathId, entries) in i2ByPathId) {
                if (pathId < 0L) continue
                val (rawMb, order) = UnitySerializedAssetsCodec.extractRawObjectBytes(workingBytes, pathId) ?: continue
                val termPatches = LinkedHashMap<Pair<Int, Int>, String>()
                for (entry in entries) {
                    val newText = entry.translatedText?.takeIf { it.isNotBlank() } ?: continue
                    val termIdx = entry.jsonOrBinaryPath.substringAfter("termIdx=").substringBefore("|").toIntOrNull() ?: continue
                    val langIdx = entry.jsonOrBinaryPath.substringAfter("langIdx=").substringBefore("|").toIntOrNull() ?: continue
                    termPatches[termIdx to langIdx] = newText
                }
                if (termPatches.isNotEmpty()) {
                    val patchedMb = UnityI2LocalizationCodec.patchI2MonoBehaviour(rawMb, termPatches, order)
                    if (!patchedMb.contentEquals(rawMb)) {
                        patchedObjects[pathId] = patchedMb
                    }
                }
            }
            if (patchedObjects.isNotEmpty()) {
                workingBytes = UnitySerializedAssetsCodec.patchRawObjects(workingBytes, patchedObjects)
                modified = true
            }
        }

        // 2b. Patch MonoBehaviour / ScriptableObject (ClassID 114) Data-Table primitive fields in-place
        if (mbMods.isNotEmpty()) {
            val editsByPathId = LinkedHashMap<Long, MutableList<UnityMonoBehaviourCodec.FieldEdit>>()
            for (mod in mbMods) {
                val newVal = mod.moddedValue?.takeIf { it.isNotBlank() } ?: continue
                val mbPart = mod.pathKey.substringAfter("uasset_mb@")
                val pathId = mbPart.substringAfter("pathId=").substringBefore("|").toLongOrNull() ?: continue
                val offset = mbPart.substringAfter("off=").substringBefore("|").toIntOrNull() ?: continue
                val typeName = mbPart.substringAfter("type=").substringBefore("|")
                val dataType = runCatching { com.gamemodstudio.core.model.ValueDataType.valueOf(typeName) }
                    .getOrDefault(mod.dataType)
                editsByPathId.getOrPut(pathId) { mutableListOf() } +=
                    UnityMonoBehaviourCodec.FieldEdit(offset, dataType, newVal)
            }
            if (editsByPathId.isNotEmpty()) {
                val patchedMbAssets = UnityMonoBehaviourCodec.patchAssetsFields(workingBytes, editsByPathId)
                if (patchedMbAssets != null) {
                    workingBytes = patchedMbAssets
                    modified = true
                }
            }
        }

        // 3. Inject Dynamic Vietnamese TextMeshPro fallback font into TMP Settings (fixes □ missing diacritic boxes)
        if (injectVietnameseFont && fileTrans.isNotEmpty()) {
            val fontFix = UnityTmpVietnameseFontPatcher.patchSerializedAssetsForVietnameseTmpFallback(workingBytes)
            if (fontFix.addedFallbackNames.isNotEmpty()) {
                workingBytes = fontFix.patchedBytes
                modified = true
            }
        }

        return if (modified) workingBytes else null
    }

    private fun applyUnityTextAssetEdits(
        originalText: String,
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ): String {
        val trimmed = originalText.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            var el = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return originalText
            for (t in translations) {
                val inner = t.jsonOrBinaryPath.substringAfterLast("|", "")
                if (inner.startsWith("json=")) {
                    el = mutateAtJsonPath(el, inner.removePrefix("json=")) { JsonPrimitive(t.translatedText ?: "") }
                }
            }
            for (m in mods) {
                val inner = m.pathKey.substringAfterLast("|", "")
                val newVal = m.moddedValue ?: continue
                if (inner.startsWith("json=")) {
                    el = applyRpgValueMod(el, inner.removePrefix("json="), newVal)
                }
            }
            return json.encodeToString(el)
        }

        val lines = originalText.lines().toMutableList()
        for (t in translations) {
            val inner = t.jsonOrBinaryPath.substringAfterLast("|", "")
            if (inner.startsWith("line=")) {
                val lineNum = inner.removePrefix("line=").substringBefore(":").toIntOrNull() ?: continue
                val idx = lineNum - 1
                if (idx in lines.indices) lines[idx] = t.translatedText ?: continue
            }
        }
        for (m in mods) {
            val inner = m.pathKey.substringAfterLast("|", "")
            val newVal = m.moddedValue ?: continue
            if (inner.startsWith("line=") && inner.contains(":key=")) {
                val lineNum = inner.substringAfter("line=").substringBefore(":key=").toIntOrNull() ?: continue
                val key = inner.substringAfter(":key=")
                val idx = lineNum - 1
                if (idx in lines.indices) {
                    val rx = Regex("""(^\s*${Regex.escape(key)}\s*=\s*)(-?\d+(?:\.\d+)?|true|false)(.*)$""", RegexOption.IGNORE_CASE)
                    lines[idx] = replaceFirstMatch(lines[idx], rx) { "${it.groupValues[1]}$newVal${it.groupValues[3]}" }
                }
            }
        }
        return lines.joinToString("\n")
    }

    private fun hasGodotEntries(
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ): Boolean = translations.any {
        val sub = it.jsonOrBinaryPath.substringAfter("::", "")
        sub.startsWith("gd_") || sub.startsWith("po_line=")
    } || mods.any {
        val sub = it.pathKey.substringAfter("::", "")
        sub.startsWith("gd_")
    }

    private fun partitionGodotTranslations(
        translations: List<TranslationEntry>
    ): Pair<List<TranslationEntry>, List<TranslationEntry>> = translations.partition {
        val sub = it.jsonOrBinaryPath.substringAfter("::", "")
        sub.startsWith("gd_") || sub.startsWith("po_line=")
    }

    private fun partitionGodotMods(
        mods: List<GameValueRecord>
    ): Pair<List<GameValueRecord>, List<GameValueRecord>> = mods.partition {
        val sub = it.pathKey.substringAfter("::", "")
        sub.startsWith("gd_")
    }

    private fun patchGodotFiles(
        outputDir: File,
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ) {
        val transByFile = translations.groupBy { it.jsonOrBinaryPath.substringBefore("::") }
        val modsByFile = mods.groupBy { it.pathKey.substringBefore("::") }
        val files = (transByFile.keys + modsByFile.keys).distinct()

        for (relPath in files) {
            val target = File(outputDir, relPath)
            if (!target.isFile) continue
            val fileMods = modsByFile[relPath].orEmpty()
            val binaryGdcPatches = fileMods.mapNotNull { mod ->
                val sub = mod.pathKey.substringAfter("::", "")
                val newVal = mod.moddedValue ?: return@mapNotNull null
                if (sub.startsWith("gd_bin_")) sub to newVal else null
            }
            if (binaryGdcPatches.isNotEmpty() || target.extension.equals("gdc", ignoreCase = true)) {
                if (binaryGdcPatches.isNotEmpty()) {
                    target.writeBytes(GodotParser.patchGdcBinaryBytes(target.readBytes(), binaryGdcPatches))
                }
                continue
            }

            val lines = target.readLines(Charsets.UTF_8).toMutableList()

            for (entry in transByFile[relPath].orEmpty()) {
                val sub = entry.jsonOrBinaryPath.substringAfter("::", "")
                val newText = entry.translatedText ?: continue
                val escaped = newText.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                when {
                    sub.startsWith("po_line=") -> {
                        val lineNum = sub.removePrefix("po_line=").toIntOrNull() ?: continue
                        val idx = lineNum - 1
                        if (idx !in lines.indices) continue
                        val poRegex = Regex("""(^\s*msgstr\s+)"((?:[^"\\]|\\.)*)"(.*)$""")
                        lines[idx] = replaceFirstMatch(lines[idx], poRegex) {
                            "${it.groupValues[1]}\"$escaped\"${it.groupValues[3]}"
                        }
                    }
                    sub.startsWith("gd_str=") -> {
                        val lineNum = sub.substringAfter("gd_str=").substringBefore(":key=").toIntOrNull() ?: continue
                        val key = sub.substringAfter(":key=")
                        val idx = lineNum - 1
                        if (idx !in lines.indices) continue
                        val dictStrRegex = Regex("""("${Regex.escape(key)}"\s*:\s*)"((?:[^"\\]|\\.)*)"""")
                        val assignStrRegex = Regex("""(^\s*.*${Regex.escape(key)}[^"]*)"((?:[^"\\]|\\.)*)"(.*)$""")
                        val simpleAssignRegex = Regex("""(^\s*${Regex.escape(key)}\s*(?::\s*String\s*)?(?::=|=)\s*)"((?:[^"\\]|\\.)*)"(.*)$""")
                        lines[idx] = when {
                            dictStrRegex.containsMatchIn(lines[idx]) ->
                                replaceFirstMatch(lines[idx], dictStrRegex) { "${it.groupValues[1]}\"$escaped\"" }
                            simpleAssignRegex.containsMatchIn(lines[idx]) ->
                                replaceFirstMatch(lines[idx], simpleAssignRegex) { "${it.groupValues[1]}\"$escaped\"${it.groupValues[3]}" }
                            else ->
                                replaceFirstMatch(lines[idx], assignStrRegex) { "${it.groupValues[1]}\"$escaped\"${it.groupValues[3]}" }
                        }
                    }
                }
            }

            for (mod in modsByFile[relPath].orEmpty()) {
                val sub = mod.pathKey.substringAfter("::", "")
                val newVal = mod.moddedValue ?: continue
                val normalizedVal = when (newVal.lowercase()) {
                    "true" -> "true"
                    "false" -> "false"
                    else -> newVal
                }
                when {
                    sub.startsWith("gd_line=") -> {
                        val lineNum = sub.substringAfter("gd_line=").substringBefore(":var=").toIntOrNull() ?: continue
                        val varName = sub.substringAfter(":var=")
                        val idx = lineNum - 1
                        if (idx !in lines.indices) continue
                        val varRegex = Regex(
                            """(^\s*.*\b${Regex.escape(varName)}\b\s*(?::\s*[A-Za-z_][A-Za-z0-9_.]*\s*)?(?::=|=)(?!=)\s*)(-?\d+(?:\.\d+)?|true|false)(.*)$"""
                        )
                        lines[idx] = replaceFirstMatch(lines[idx], varRegex) {
                            "${it.groupValues[1]}$normalizedVal${it.groupValues[3]}"
                        }
                    }
                    sub.startsWith("gd_dict=") -> {
                        val lineNum = sub.substringAfter("gd_dict=").substringBefore(":key=").toIntOrNull() ?: continue
                        val key = sub.substringAfter(":key=")
                        val idx = lineNum - 1
                        if (idx !in lines.indices) continue
                        val dictRegex = Regex(
                            """((?:"${Regex.escape(key)}"\s*:\s*|\b${Regex.escape(key)}\s*=\s*))(-?\d+(?:\.\d+)?|true|false)\b"""
                        )
                        lines[idx] = replaceFirstMatch(lines[idx], dictRegex) {
                            "${it.groupValues[1]}$normalizedVal"
                        }
                    }
                    sub.startsWith("gd_prop=") -> {
                        val lineNum = sub.substringAfter("gd_prop=").substringBefore(":key=").toIntOrNull() ?: continue
                        val key = sub.substringAfter(":key=")
                        val idx = lineNum - 1
                        if (idx !in lines.indices) continue
                        val propRegex = Regex("""(^\s*${Regex.escape(key)}\s*=\s*)(-?\d+(?:\.\d+)?|true|false)(.*)$""")
                        lines[idx] = replaceFirstMatch(lines[idx], propRegex) {
                            "${it.groupValues[1]}$normalizedVal${it.groupValues[3]}"
                        }
                    }
                }
            }

            target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        }
    }

    fun injectVietnameseFontAndWordWrap(gameRootDir: File, isMv: Boolean) {
        val jsDir = if (isMv) File(gameRootDir, "www/js") else File(gameRootDir, "js")
        val pluginsDir = File(jsDir, "plugins").apply { mkdirs() }
        val pluginFile = File(pluginsDir, "GMS_WordWrap.js")
        pluginFile.writeText(
            """
            /*:
             * @target MV MZ
             * @plugindesc GameModStudio Vietnamese UTF-8 Font Fallback & Auto Word-Wrap
             */
            (() => {
                const _standardFontFace = Window_Base.prototype.standardFontFace;
                if (_standardFontFace) {
                    Window_Base.prototype.standardFontFace = function() {
                        return '"Noto Sans", "Roboto", "Arial", ' + _standardFontFace.call(this);
                    };
                }
                const _convertEscape = Window_Base.prototype.convertEscapeCharacters;
                Window_Base.prototype.convertEscapeCharacters = function(text) {
                    let result = _convertEscape.call(this, text);
                    const maxChars = 46;
                    if (!result || result.includes('\n') || result.length <= maxChars) return result;
                    const words = result.split(' ');
                    const lines = [];
                    let current = '';
                    for (const word of words) {
                        if ((current + ' ' + word).trim().length > maxChars) {
                            if (current) lines.push(current);
                            current = word;
                        } else {
                            current = current ? current + ' ' + word : word;
                        }
                    }
                    if (current) lines.push(current);
                    return lines.join('\n');
                };
            })();
            """.trimIndent(),
            Charsets.UTF_8
        )

        val pluginsJs = File(jsDir, "plugins.js")
        val entryJson = """{"name":"GMS_WordWrap","status":true,"description":"GameModStudio Vietnamese Font & WordWrap","parameters":{}}"""
        if (!pluginsJs.isFile) {
            pluginsJs.writeText("var \$plugins = [\n$entryJson\n];\n", Charsets.UTF_8)
            return
        }
        val raw = pluginsJs.readText(Charsets.UTF_8)
        if (!raw.contains("GMS_WordWrap")) {
            val insertIdx = raw.lastIndexOf(']')
            if (insertIdx > 0) {
                val before = raw.substring(0, insertIdx).trimEnd()
                val separator = if (before.endsWith("[") || before.endsWith(",")) "\n" else ",\n"
                val updated = before + separator + entryJson + "\n" + raw.substring(insertIdx)
                pluginsJs.writeText(updated, Charsets.UTF_8)
            }
        }
    }

    private fun patchRpgMakerDataDir(
        dataDir: File,
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ) {
        val transByFile = translations.groupBy { it.jsonOrBinaryPath.substringBefore("::").substringAfterLast('/') }
        val modsByFile = mods.groupBy { it.pathKey.substringBefore("::").substringAfterLast('/') }
        val allFileNames = (transByFile.keys + modsByFile.keys).distinct()

        for (fileName in allFileNames) {
            val file = File(dataDir, fileName)
            if (!file.isFile) continue
            val rootEl = runCatching { json.parseToJsonElement(file.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            var updated: JsonElement = rootEl

            for (entry in transByFile[fileName].orEmpty()) {
                val subPath = entry.jsonOrBinaryPath.substringAfter("::", "")
                val newText = entry.translatedText ?: continue
                updated = applyRpgTranslation(updated, subPath, newText)
            }

            for (mod in modsByFile[fileName].orEmpty()) {
                val subPath = mod.pathKey.substringAfter("::", "")
                val newVal = mod.moddedValue ?: continue
                updated = applyRpgValueMod(updated, subPath, newVal)
            }

            file.writeText(json.encodeToString(updated), Charsets.UTF_8)
        }
    }

    private fun applyRpgTranslation(root: JsonElement, subPath: String, newText: String): JsonElement {
        // 1. Multi-line ShowText / ScrollText: events[id].pages[p].list[start..end] or [id].list[start..end]
        val listRangeRegex = Regex("""^(.*)\.list\[(\d+)\.\.(\d+)\]$""")
        listRangeRegex.find(subPath)?.let { m ->
            val containerPath = m.groupValues[1]
            val start = m.groupValues[2].toInt()
            val end = m.groupValues[3].toInt()
            val newLines = newText.split("\n")
            return mutateAtJsonPath(root, "$containerPath.list") { listEl ->
                val arr = (listEl as? JsonArray)?.toMutableList() ?: return@mutateAtJsonPath listEl
                if (start !in arr.indices) return@mutateAtJsonPath listEl
                val templateObj = (arr[start] as? JsonObject)?.toMutableMap() ?: return@mutateAtJsonPath listEl
                val lineCount = (end - start + 1).coerceAtLeast(1)
                for (offset in 0 until lineCount) {
                    val idx = start + offset
                    if (idx !in arr.indices) break
                    val cmd = (arr[idx] as? JsonObject)?.toMutableMap() ?: continue
                    val lineVal = when {
                        offset < lineCount - 1 -> newLines.getOrElse(offset) { "" }
                        newLines.size > lineCount -> newLines.drop(offset).joinToString("\n")
                        else -> newLines.getOrElse(offset) { "" }
                    }
                    cmd["parameters"] = JsonArray(listOf(JsonPrimitive(lineVal)))
                    arr[idx] = JsonObject(cmd)
                }
                if (templateObj.isEmpty()) JsonArray(arr) else JsonArray(arr)
            }
        }

        // 2. Choices: events[id].pages[p].list[i].choices[cIdx]
        val choiceRegex = Regex("""^(.*)\.list\[(\d+)\]\.choices\[(\d+)\]$""")
        choiceRegex.find(subPath)?.let { m ->
            val containerPath = m.groupValues[1]
            val cmdIdx = m.groupValues[2].toInt()
            val choiceIdx = m.groupValues[3].toInt()
            return mutateAtJsonPath(root, "$containerPath.list") { listEl ->
                val arr = (listEl as? JsonArray)?.toMutableList() ?: return@mutateAtJsonPath listEl
                val cmdObj = (arr.getOrNull(cmdIdx) as? JsonObject)?.toMutableMap() ?: return@mutateAtJsonPath listEl
                val params = (cmdObj["parameters"] as? JsonArray)?.toMutableList() ?: return@mutateAtJsonPath listEl
                val choicesArr = (params.getOrNull(0) as? JsonArray)?.toMutableList() ?: return@mutateAtJsonPath listEl
                if (choiceIdx in choicesArr.indices) {
                    choicesArr[choiceIdx] = JsonPrimitive(newText)
                    params[0] = JsonArray(choicesArr)
                    cmdObj["parameters"] = JsonArray(params)
                    arr[cmdIdx] = JsonObject(cmdObj)
                }
                // Also sync matching 402 branch header if present downstream at same indent
                val indent = (cmdObj["indent"] as? JsonPrimitive)?.intOrNull
                for (k in (cmdIdx + 1) until arr.size) {
                    val branchObj = (arr[k] as? JsonObject)?.toMutableMap() ?: continue
                    val bCode = (branchObj["code"] as? JsonPrimitive)?.intOrNull ?: continue
                    val bIndent = (branchObj["indent"] as? JsonPrimitive)?.intOrNull
                    if (bCode == 404 && bIndent == indent) break
                    if (bCode == 402 && bIndent == indent) {
                        val bParams = (branchObj["parameters"] as? JsonArray)?.toMutableList() ?: continue
                        if ((bParams.getOrNull(0) as? JsonPrimitive)?.intOrNull == choiceIdx && bParams.size >= 2) {
                            bParams[1] = JsonPrimitive(newText)
                            branchObj["parameters"] = JsonArray(bParams)
                            arr[k] = JsonObject(branchObj)
                            break
                        }
                    }
                }
                JsonArray(arr)
            }
        }

        // 3. Direct field path (System.json::gameTitle, [1].name, etc.)
        return mutateAtJsonPath(root, subPath) { JsonPrimitive(newText) }
    }

    private fun applyRpgValueMod(root: JsonElement, subPath: String, newValue: String): JsonElement {
        val replacement = newValue.toIntOrNull()?.let { JsonPrimitive(it) }
            ?: newValue.toDoubleOrNull()?.let { JsonPrimitive(it) }
            ?: newValue.lowercase().let {
                if (it == "true" || it == "false") JsonPrimitive(it.toBoolean()) else JsonPrimitive(newValue)
            }
        return mutateAtJsonPath(root, subPath) { replacement }
    }

    /**
     * Mutates a nested JSON node addressed by dotted/bracketed path like
     * `events[1].pages[0].list[4].params[4]` or `[1].price` (note: RPG Maker `params` in
     * commands is stored under JSON key `"parameters"`, so `params[` maps to `parameters[` when
     * inside a `.list[...]` command!).
     */
    private fun mutateAtJsonPath(
        root: JsonElement,
        rawPath: String,
        transform: (JsonElement) -> JsonElement
    ): JsonElement {
        val normalizedPath = if (rawPath.contains(".list[")) {
            rawPath.replace(".params[", ".parameters[")
        } else {
            rawPath
        }
        val tokens = tokenizeJsonPath(normalizedPath)
        if (tokens.isEmpty()) return root

        fun updateRecursive(node: JsonElement, tokenIdx: Int): JsonElement {
            if (tokenIdx >= tokens.size) return transform(node)
            val token = tokens[tokenIdx]
            return when (token) {
                is PathToken.Key -> {
                    val obj = (node as? JsonObject)?.toMutableMap() ?: return node
                    val existing = obj[token.name] ?: return node
                    obj[token.name] = updateRecursive(existing, tokenIdx + 1)
                    JsonObject(obj)
                }
                is PathToken.Index -> {
                    val arr = (node as? JsonArray)?.toMutableList() ?: return node
                    if (token.idx !in arr.indices) return node
                    arr[token.idx] = updateRecursive(arr[token.idx], tokenIdx + 1)
                    JsonArray(arr)
                }
            }
        }
        return updateRecursive(root, 0)
    }

    private sealed interface PathToken {
        data class Key(val name: String) : PathToken
        data class Index(val idx: Int) : PathToken
    }

    private fun tokenizeJsonPath(path: String): List<PathToken> {
        val result = mutableListOf<PathToken>()
        val tokenRegex = Regex("""([A-Za-z0-9_]+)|\[(\d+)\]""")
        for (match in tokenRegex.findAll(path)) {
            val key = match.groupValues[1]
            val idxStr = match.groupValues[2]
            if (key.isNotEmpty()) result += PathToken.Key(key)
            else if (idxStr.isNotEmpty()) result += PathToken.Index(idxStr.toInt())
        }
        return result
    }

    private fun patchWolfDataFiles(
        outputDir: File,
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ) {
        val transByFile = translations.groupBy { it.jsonOrBinaryPath.substringBefore("::") }
        val modsByFile = mods.groupBy { it.pathKey.substringBefore("::") }
        val files = (transByFile.keys + modsByFile.keys).distinct()

        val patchedFiles = mutableListOf<File>()
        for (relPath in files) {
            val target = File(outputDir, relPath)
            if (!target.isFile) continue
            val stringPatches = transByFile[relPath].orEmpty().mapNotNull { entry ->
                val meta = entry.jsonOrBinaryPath.substringAfter("::str@", "")
                if (meta.isEmpty()) return@mapNotNull null
                val offset = meta.substringBefore(":len=").toIntOrNull() ?: return@mapNotNull null
                val len = meta.substringAfter(":len=").substringBefore(":enc=").toIntOrNull() ?: return@mapNotNull null
                val enc = meta.substringAfter(":enc=", "MS932")
                WolfStringPatch(offset, len, enc, entry.translatedText ?: return@mapNotNull null)
            }
            val intPatches = modsByFile[relPath].orEmpty().mapNotNull { mod ->
                val offset = mod.pathKey.substringAfter("::i32@", "").toIntOrNull() ?: return@mapNotNull null
                val intVal = mod.moddedValue?.toIntOrNull() ?: return@mapNotNull null
                WolfIntPatch(offset, intVal)
            }
            if (stringPatches.isNotEmpty() || intPatches.isNotEmpty()) {
                target.writeBytes(WolfRpgParser.patchWolfBinaryBytes(target.readBytes(), stringPatches, intPatches))
                patchedFiles += target
            }
        }
        if (patchedFiles.isNotEmpty()) {
            syncBrowserWoditorManifestAndBuild(outputDir, patchedFiles)
        }
    }

    /**
     * Keeps Browser Woditor (`asset_manifest.json` + `settings.js` `assetBuild`) synchronized
     * after patching `Data/` binaries so IndexedDB asset caches invalidate cleanly on Android/Web.
     */
    private fun syncBrowserWoditorManifestAndBuild(outputDir: File, patchedFiles: List<File>) {
        val candidateRoots = listOf(
            outputDir,
            File(outputDir, "assets"),
            File(outputDir, "assets/public"),
            File(outputDir, "assets/www"),
            File(outputDir, "assets/game")
        ).filter { it.isDirectory }

        val buildStamp = "gms${System.currentTimeMillis() % 100_000_000L}"
        for (root in candidateRoots) {
            val manifestFile = File(root, "asset_manifest.json")
            if (manifestFile.isFile) {
                val initialText = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull()
                if (initialText != null) {
                    var manifestText: String = initialText
                    var changed = false
                    for (pf in patchedFiles) {
                        val rel = runCatching { pf.relativeTo(root).path.replace('\\', '/') }.getOrNull() ?: continue
                        if (rel.startsWith("..")) continue
                        val rx = Regex("""("path"\s*:\s*"${Regex.escape(rel)}"\s*,\s*"bytes"\s*:\s*)(\d+)""")
                        manifestText = rx.replace(manifestText) { m ->
                            changed = true
                            "${m.groupValues[1]}${pf.length()}"
                        }
                    }
                    if (changed) {
                        manifestFile.writeText(manifestText, Charsets.UTF_8)
                    }
                }
            }

            val settingsFile = File(root, "settings.js")
            if (settingsFile.isFile) {
                val settingsText = runCatching { settingsFile.readText(Charsets.UTF_8) }.getOrNull()
                if (settingsText != null && settingsText.contains("assetBuild")) {
                    val rx = Regex("""(assetBuild\s*:\s*["'])([^"']*)(["'])""")
                    val updated = rx.replace(settingsText) { m ->
                        val base = m.groupValues[2].substringBefore("_gms")
                        "${m.groupValues[1]}${base}_$buildStamp${m.groupValues[3]}"
                    }
                    if (updated != settingsText) {
                        settingsFile.writeText(updated, Charsets.UTF_8)
                    }
                }
            }
        }
    }

    private fun patchRenPyFiles(
        outputDir: File,
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ) {
        val transByFile = translations.groupBy { it.jsonOrBinaryPath.substringBefore("::") }
        val modsByFile = mods.groupBy { it.pathKey.substringBefore("::") }
        val files = (transByFile.keys + modsByFile.keys).distinct()

        for (relPath in files) {
            val target = File(outputDir, relPath)
            if (!target.isFile) continue
            val fileMods = modsByFile[relPath].orEmpty()
            val binaryGdcPatches = fileMods.mapNotNull { mod ->
                val sub = mod.pathKey.substringAfter("::", "")
                val newVal = mod.moddedValue ?: return@mapNotNull null
                if (sub.startsWith("gd_bin_")) sub to newVal else null
            }
            if (binaryGdcPatches.isNotEmpty() || target.extension.equals("gdc", ignoreCase = true)) {
                if (binaryGdcPatches.isNotEmpty()) {
                    target.writeBytes(GodotParser.patchGdcBinaryBytes(target.readBytes(), binaryGdcPatches))
                }
                continue
            }

            val lines = target.readLines(Charsets.UTF_8).toMutableList()

            for (entry in transByFile[relPath].orEmpty()) {
                val meta = entry.jsonOrBinaryPath.substringAfter("::line=", "")
                val lineNum = meta.substringBefore(":kind=").toIntOrNull() ?: continue
                val idx = lineNum - 1
                if (idx !in lines.indices) continue
                val newEscaped = (entry.translatedText ?: continue).replace("\"", "\\\"").replace("\n", "\\n")
                val quotedRegex = Regex(""""((?:[^"\\]|\\.)*)"""")
                lines[idx] = replaceFirstMatch(lines[idx], quotedRegex) { "\"$newEscaped\"" }
            }

            for (mod in modsByFile[relPath].orEmpty()) {
                val meta = mod.pathKey.substringAfter("::line=", "")
                val lineNum = meta.substringBefore(":var=").toIntOrNull() ?: continue
                val idx = lineNum - 1
                if (idx !in lines.indices) continue
                val valStr = mod.moddedValue ?: continue
                val replacement = when (valStr.lowercase()) {
                    "true" -> "True"
                    "false" -> "False"
                    else -> valStr
                }
                val assignRegex = Regex("""(=\s*)(-?\d+(?:\.\d+)?|True|False|true|false)""")
                lines[idx] = replaceFirstMatch(lines[idx], assignRegex) { "${it.groupValues[1]}$replacement" }
            }

            target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        }
    }

    private fun patchGenericFiles(
        outputDir: File,
        translations: List<TranslationEntry>,
        mods: List<GameValueRecord>
    ) {
        val transByFile = translations.groupBy { it.jsonOrBinaryPath.substringBefore("::") }
        val modsByFile = mods.groupBy { it.pathKey.substringBefore("::") }
        val files = (transByFile.keys + modsByFile.keys).distinct()

        for (relPath in files) {
            val target = File(outputDir, relPath)
            if (!target.isFile) continue
            val transForFile = transByFile[relPath].orEmpty()
            val modsForFile = modsByFile[relPath].orEmpty()
            val rawExt = target.extension.lowercase()
            val effectiveFormat = if (rawExt == "bytes" || rawExt == "asset") {
                val head = runCatching { target.readText(Charsets.UTF_8).trimStart() }.getOrDefault("")
                val firstSub = transForFile.firstOrNull()?.jsonOrBinaryPath?.substringAfter("::", "")
                    ?: modsForFile.firstOrNull()?.pathKey?.substringAfter("::", "")
                    ?: ""
                when {
                    head.startsWith("{") || head.startsWith("[") -> "json"
                    head.startsWith("<") -> "xml"
                    firstSub.startsWith("row=") -> "csv"
                    head.contains('=') -> "ini"
                    else -> "yaml"
                }
            } else {
                rawExt
            }
            when (effectiveFormat) {
                "json" -> {
                    var el = runCatching { json.parseToJsonElement(target.readText(Charsets.UTF_8)) }.getOrNull()
                        ?: continue
                    for (t in transForFile) {
                        val sub = t.jsonOrBinaryPath.substringAfter("::", "")
                        el = mutateAtJsonPath(el, sub) { JsonPrimitive(t.translatedText ?: "") }
                    }
                    for (m in modsForFile) {
                        val sub = m.pathKey.substringAfter("::", "")
                        val v = m.moddedValue ?: continue
                        el = applyRpgValueMod(el, sub, v)
                    }
                    target.writeText(json.encodeToString(el), Charsets.UTF_8)
                }
                "xml", "plist" -> {
                    var xml = target.readText(Charsets.UTF_8)
                    for (t in transForFile) {
                        val key = t.jsonOrBinaryPath.substringAfter("::xml=", "")
                        if (key.isEmpty()) continue
                        val newText = escapeXml(t.translatedText ?: continue)
                        val regex = Regex("""(<string\s+name="${Regex.escape(key)}"[^>]*>)([\s\S]*?)(</string>)""")
                        xml = replaceFirstMatch(xml, regex) { "${it.groupValues[1]}$newText${it.groupValues[3]}" }
                    }
                    for (m in modsForFile) {
                        val sub = m.pathKey.substringAfter("::", "")
                        val newVal = m.moddedValue ?: continue
                        when {
                            sub.startsWith("xml_int=") -> {
                                val key = sub.removePrefix("xml_int=")
                                val regex = Regex("""(<integer\s+name="${Regex.escape(key)}"[^>]*>\s*)(-?\d+)(\s*</integer>)""")
                                xml = replaceFirstMatch(xml, regex) { "${it.groupValues[1]}$newVal${it.groupValues[3]}" }
                            }
                            sub.startsWith("xml_bool=") -> {
                                val key = sub.removePrefix("xml_bool=")
                                val regex = Regex("""(<bool\s+name="${Regex.escape(key)}"[^>]*>\s*)(true|false)(\s*</bool>)""", RegexOption.IGNORE_CASE)
                                xml = replaceFirstMatch(xml, regex) { "${it.groupValues[1]}${newVal.lowercase()}${it.groupValues[3]}" }
                            }
                            sub.startsWith("plist_int=") -> {
                                val key = sub.removePrefix("plist_int=")
                                val regex = Regex("""(<key>${Regex.escape(key)}</key>\s*<integer>\s*)(-?\d+)(\s*</integer>)""")
                                xml = replaceFirstMatch(xml, regex) { "${it.groupValues[1]}$newVal${it.groupValues[3]}" }
                            }
                            sub.startsWith("plist_real=") -> {
                                val key = sub.removePrefix("plist_real=")
                                val regex = Regex("""(<key>${Regex.escape(key)}</key>\s*<real>\s*)(-?\d+(?:\.\d+)?)(\s*</real>)""")
                                xml = replaceFirstMatch(xml, regex) { "${it.groupValues[1]}$newVal${it.groupValues[3]}" }
                            }
                            sub.startsWith("line=") && sub.contains(":attr=") -> {
                                val lineNum = sub.substringAfter("line=").substringBefore(":attr=").toIntOrNull() ?: continue
                                val attrName = sub.substringAfter(":attr=")
                                val lines = xml.lines().toMutableList()
                                val idx = lineNum - 1
                                if (idx in lines.indices) {
                                    val attrRegex = Regex("""(\b${Regex.escape(attrName)}=")([^"]*)(")""")
                                    lines[idx] = replaceFirstMatch(lines[idx], attrRegex) {
                                        "${it.groupValues[1]}$newVal${it.groupValues[3]}"
                                    }
                                    xml = lines.joinToString("\n")
                                }
                            }
                        }
                    }
                    target.writeText(xml, Charsets.UTF_8)
                }
                "csv" -> {
                    val lines = target.readLines(Charsets.UTF_8).toMutableList()
                    for (t in transForFile) {
                        val sub = t.jsonOrBinaryPath.substringAfter("::", "")
                        val rowNum = sub.substringAfter("row=", "").substringBefore(":col=").toIntOrNull() ?: continue
                        val colIdx = sub.substringAfter(":col=", "").toIntOrNull() ?: continue
                        val idx = rowNum - 1
                        if (idx !in lines.indices) continue
                        val cols = lines[idx].split(',').toMutableList()
                        if (colIdx in cols.indices) {
                            val escaped = (t.translatedText ?: continue).let { if (it.contains(',')) "\"$it\"" else it }
                            cols[colIdx] = escaped
                            lines[idx] = cols.joinToString(",")
                        }
                    }
                    for (m in modsForFile) {
                        val sub = m.pathKey.substringAfter("::", "")
                        val rowNum = sub.substringAfter("row=", "").substringBefore(":col=").toIntOrNull() ?: continue
                        val colIdx = sub.substringAfter(":col=", "").toIntOrNull() ?: continue
                        val idx = rowNum - 1
                        if (idx !in lines.indices) continue
                        val cols = lines[idx].split(',').toMutableList()
                        if (colIdx in cols.indices) {
                            cols[colIdx] = m.moddedValue ?: continue
                            lines[idx] = cols.joinToString(",")
                        }
                    }
                    target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
                }
                "lua", "ini", "txt", "cfg", "properties", "yaml", "yml", "js" -> {
                    val lines = target.readLines(Charsets.UTF_8).toMutableList()
                    for (t in transForFile) {
                        val sub = t.jsonOrBinaryPath.substringAfter("::line=", "")
                        val lineNum = sub.substringBefore(":").toIntOrNull() ?: continue
                        val idx = lineNum - 1
                        if (idx !in lines.indices) continue
                        val newVal = t.translatedText ?: continue
                        when {
                            effectiveFormat == "lua" -> {
                                val qRegex = Regex("""(["'])((?:[^"'\\]|\\.)*)\1""")
                                lines[idx] = replaceFirstMatch(lines[idx], qRegex) { "\"${newVal.replace("\"", "\\\"")}\"" }
                            }
                            effectiveFormat == "yaml" || effectiveFormat == "yml" -> {
                                val yRegex = Regex("""(^\s*[A-Za-z0-9_.-]+\s*:\s*)(.+)$""")
                                lines[idx] = replaceFirstMatch(lines[idx], yRegex) { "${it.groupValues[1]}\"${newVal.replace("\"", "\\\"")}\"" }
                            }
                            lines[idx].contains('=') -> {
                                val prefix = lines[idx].substringBefore('=')
                                lines[idx] = "$prefix= $newVal"
                            }
                            else -> lines[idx] = newVal
                        }
                    }
                    for (m in modsForFile) {
                        val sub = m.pathKey.substringAfter("::line=", "")
                        val lineNum = sub.substringBefore(":").toIntOrNull() ?: continue
                        val key = sub.substringAfter(":key=", "")
                        val idx = lineNum - 1
                        if (idx !in lines.indices) continue
                        val newVal = m.moddedValue ?: continue
                        when (effectiveFormat) {
                            "yaml", "yml" -> {
                                val yRegex = Regex("""(^\s*${Regex.escape(key)}\s*:\s*)(-?\d+(?:\.\d+)?|true|false|True|False)""")
                                lines[idx] = replaceFirstMatch(lines[idx], yRegex) { "${it.groupValues[1]}$newVal" }
                            }
                            "js" -> {
                                val jsDeclRegex = Regex("""(^\s*(?:export\s+)?(?:const|let|var)\s+${Regex.escape(key)}\s*=\s*)(-?\d+(?:\.\d+)?|true|false)""")
                                val jsObjRegex = Regex("""(^\s*["']?${Regex.escape(key)}["']?\s*:\s*)(-?\d+(?:\.\d+)?|true|false)""")
                                lines[idx] = if (jsDeclRegex.containsMatchIn(lines[idx])) {
                                    replaceFirstMatch(lines[idx], jsDeclRegex) { "${it.groupValues[1]}$newVal" }
                                } else {
                                    replaceFirstMatch(lines[idx], jsObjRegex) { "${it.groupValues[1]}$newVal" }
                                }
                            }
                            else -> {
                                val keyedRegex = if (key.isNotEmpty()) {
                                    Regex("""(${Regex.escape(key)}\s*=\s*)(-?\d+(?:\.\d+)?|true|false|True|False)""")
                                } else {
                                    Regex("""(=\s*)(-?\d+(?:\.\d+)?|true|false|True|False)""")
                                }
                                lines[idx] = replaceFirstMatch(lines[idx], keyedRegex) { "${it.groupValues[1]}$newVal" }
                            }
                        }
                    }
                    target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
                }
            }
        }
    }

    private fun replaceFirstMatch(
        input: String,
        regex: Regex,
        transform: (MatchResult) -> String
    ): String {
        val match = regex.find(input) ?: return input
        return input.replaceRange(match.range, transform(match))
    }

    private fun escapeXml(input: String): String =
        input.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
