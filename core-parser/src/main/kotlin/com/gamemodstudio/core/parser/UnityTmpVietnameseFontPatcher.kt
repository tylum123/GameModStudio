package com.gamemodstudio.core.parser

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Automatic Vietnamese font fixer for Unity TextMeshPro (`TMP_FontAsset` + `TMP Settings`).
 *
 * Most Unity games ship a static English/Japanese `TMP_FontAsset` (e.g., `NotoSans-Regular SDF`)
 * whose baked atlas lacks Vietnamese extended diacritics (`Đ/đ, ă, ơ, ư, ệ, ặ, ữ...`), causing
 * missing-glyph boxes (`□`) in-game even though full-Unicode TTF `Font` assets (such as `ARIAL`,
 * `LiberationSans`, or `Roboto-Bold`) and Dynamic `TMP_FontAsset`s are already bundled in
 * `resources.assets`.
 *
 * This patcher inspects embedded TrueType `cmap` tables (ClassID 128) for Vietnamese coverage,
 * finds Dynamic `TMP_FontAsset`s backed by those Vietnamese TTFs (preferring Regular weight),
 * and appends them to `TMP Settings`'s `m_fallbackFontAssets` list so Unity TMP rasterizes
 * every Vietnamese glyph dynamically at runtime with zero `□` boxes.
 */
object UnityTmpVietnameseFontPatcher {

    private const val CLASS_ID_MONO_BEHAVIOUR = 114
    private const val CLASS_ID_FONT = 128
    private const val TMP_RENDER_MODE_SDFAA = 0x1045

    private val requiredVietnameseCodepoints = intArrayOf(
        0x0110, // Đ
        0x0111, // đ
        0x0103, // ă
        0x01A1, // ơ
        0x01B0, // ư
        0x1EC7, // ệ
        0x1EB7, // ặ
        0x1EEF  // ữ
    )

    data class FontPatchSummary(
        val patchedBytes: ByteArray,
        val addedFallbackNames: List<String>
    )

    fun patchSerializedAssetsForVietnameseTmpFallback(originalBytes: ByteArray): FontPatchSummary {
        val objects = UnitySerializedAssetsCodec.listObjectsWithBytes(originalBytes)
        if (objects.isEmpty()) return FontPatchSummary(originalBytes, emptyList())

        // 1. Find all embedded Unity Font (ClassID 128) assets whose TrueType cmap covers Vietnamese
        val vnFontNamesByPathId = LinkedHashMap<Long, String>()
        for (obj in objects) {
            if (obj.classId != CLASS_ID_FONT) continue
            val fontName = readUnityObjectName(obj.bytes, obj.order) ?: continue
            if (embeddedFontSupportsVietnamese(obj.bytes)) {
                vnFontNamesByPathId[obj.pathId] = fontName
            }
        }
        if (vnFontNamesByPathId.isEmpty()) return FontPatchSummary(originalBytes, emptyList())

        // 2. Find Dynamic TMP_FontAssets (m_AtlasPopulationMode == 1) backed by a Vietnamese Font
        data class CandidateTmpFont(val pathId: Long, val name: String, val priority: Int)
        val candidates = mutableListOf<CandidateTmpFont>()
        var tmpSettingsObj: UnitySerializedObjectSlice? = null

        for (obj in objects) {
            if (obj.classId != CLASS_ID_MONO_BEHAVIOUR || obj.bytes.size < 48) continue
            val mbName = readMonoBehaviourName(obj.bytes, obj.order) ?: continue
            if (mbName == "TMP Settings") {
                tmpSettingsObj = obj
                continue
            }
            val linkedFontPathId = inspectDynamicTmpFontSourceFont(obj.bytes, obj.order) ?: continue
            val fontName = vnFontNamesByPathId[linkedFontPathId] ?: continue
            val priority = scoreVietnameseFontPriority(mbName, fontName)
            candidates += CandidateTmpFont(obj.pathId, mbName, priority)
        }

        val settings = tmpSettingsObj ?: return FontPatchSummary(originalBytes, emptyList())
        if (candidates.isEmpty()) return FontPatchSummary(originalBytes, emptyList())

        val chosen = candidates
            .sortedByDescending { it.priority }
            .distinctBy { it.pathId }
            .take(2)

        val patchedSettings = appendFallbackFontAssetsToTmpSettings(
            rawSettings = settings.bytes,
            order = settings.order,
            fallbackPathIds = chosen.map { it.pathId }
        ) ?: return FontPatchSummary(originalBytes, emptyList())

        if (patchedSettings.contentEquals(settings.bytes)) {
            return FontPatchSummary(originalBytes, emptyList())
        }

        val patchedAssets = UnitySerializedAssetsCodec.patchRawObjects(
            originalBytes = originalBytes,
            patchedObjectsByPathId = mapOf(settings.pathId to patchedSettings)
        )
        return FontPatchSummary(patchedAssets, chosen.map { it.name })
    }

    /**
     * Checks whether a Unity `Font` (ClassID 128) object contains a TrueType (`00 01 00 00`)
     * `cmap` Format 4 subtable covering all core Vietnamese extended codepoints.
     */
    fun embeddedFontSupportsVietnamese(fontObjectBytes: ByteArray): Boolean {
        val searchLimit = minOf(fontObjectBytes.size - 16, 16 * 1024)
        var ttfStart = -1
        for (i in 4 until searchLimit) {
            if (fontObjectBytes[i] == 0.toByte() &&
                fontObjectBytes[i + 1] == 1.toByte() &&
                fontObjectBytes[i + 2] == 0.toByte() &&
                fontObjectBytes[i + 3] == 0.toByte()
            ) {
                val numTables = ((fontObjectBytes[i + 4].toInt() and 0xFF) shl 8) or
                    (fontObjectBytes[i + 5].toInt() and 0xFF)
                if (numTables in 8..48 && i + 12 + numTables * 16 <= fontObjectBytes.size) {
                    ttfStart = i
                    break
                }
            }
        }
        if (ttfStart < 0) return false
        return ttfSupportsVietnamese(fontObjectBytes, ttfStart)
    }

    private fun ttfSupportsVietnamese(buf: ByteArray, ttfStart: Int): Boolean {
        fun u16(rel: Int): Int {
            val p = ttfStart + rel
            if (p < 0 || p + 2 > buf.size) return -1
            return ((buf[p].toInt() and 0xFF) shl 8) or (buf[p + 1].toInt() and 0xFF)
        }
        fun u32(rel: Int): Int {
            val p = ttfStart + rel
            if (p < 0 || p + 4 > buf.size) return -1
            return ((buf[p].toInt() and 0xFF) shl 24) or
                ((buf[p + 1].toInt() and 0xFF) shl 16) or
                ((buf[p + 2].toInt() and 0xFF) shl 8) or
                (buf[p + 3].toInt() and 0xFF)
        }

        val numTables = u16(4)
        if (numTables !in 8..48) return false
        var cmapOff = -1
        for (t in 0 until numTables) {
            val rec = 12 + t * 16
            if (ttfStart + rec + 16 > buf.size) break
            if (buf[ttfStart + rec] == 'c'.code.toByte() &&
                buf[ttfStart + rec + 1] == 'm'.code.toByte() &&
                buf[ttfStart + rec + 2] == 'a'.code.toByte() &&
                buf[ttfStart + rec + 3] == 'p'.code.toByte()
            ) {
                cmapOff = u32(rec + 8)
                break
            }
        }
        if (cmapOff <= 0 || ttfStart + cmapOff + 4 > buf.size) return false

        val numSub = u16(cmapOff + 2)
        if (numSub !in 1..64) return false

        for (s in 0 until numSub) {
            val subRel = u32(cmapOff + 8 + s * 8)
            if (subRel <= 0) continue
            val subOff = cmapOff + subRel
            if (u16(subOff) != 4) continue // Format 4 BMP Unicode mapping
            val segCountX2 = u16(subOff + 6)
            val segCount = segCountX2 / 2
            if (segCount !in 1..8192) continue

            val endCodesBase = subOff + 14
            val startCodesBase = endCodesBase + segCountX2 + 2
            if (ttfStart + startCodesBase + segCountX2 > buf.size) continue

            val allFound = requiredVietnameseCodepoints.all { cp ->
                var found = false
                for (k in 0 until segCount) {
                    val end = u16(endCodesBase + k * 2)
                    val start = u16(startCodesBase + k * 2)
                    if (cp in start..end) {
                        found = true
                        break
                    }
                }
                found
            }
            if (allFound) return true
        }
        return false
    }

    /**
     * Inspects a `TMP_FontAsset` MonoBehaviour payload. Returns its `m_SourceFontFile.m_PathID`
     * ONLY if `m_AtlasPopulationMode == 1` (Dynamic) and `m_SourceFontFile.m_FileID == 0`.
     */
    private fun inspectDynamicTmpFontSourceFont(bytes: ByteArray, order: ByteOrder): Long? {
        val buf = ByteBuffer.wrap(bytes).order(order)
        // Locate m_AtlasRenderMode == 0x1045 (SDFAA) inside header region (0x80..0x300)
        val searchEnd = minOf(bytes.size - 32, 0x380)
        var pos = 0x80
        while (pos + 28 <= searchEnd) {
            if (buf.getInt(pos) == TMP_RENDER_MODE_SDFAA) {
                val fileId = buf.getInt(pos + 8)
                val pathId = buf.getLong(pos + 12)
                val populationMode = buf.getInt(pos + 24)
                if (fileId == 0 && pathId > 0L && populationMode == 1) {
                    return pathId
                }
            }
            pos += 4
        }
        return null
    }

    /**
     * Appends [fallbackPathIds] (PPtr with fileID = 0) into `TMP Settings.m_fallbackFontAssets`.
     *
     * Anchors strictly from `"Fonts & Materials/"` forward:
     *   - `"Fonts & Materials/"` (aligned string)
     *   - 7 floats (`defaultFontSize`, `autoSizeMin/Max`, `textContainerSize` x2, `uiContainerSize` x2) = 28 bytes
     *   - 2 aligned bools (`autoSizeTextContainer`, `isTextObjectScaleStatic`) = 4 bytes
     *   - `m_fallbackFontAssets` (`int32 count` + `count * 12` bytes of PPtr)
     *   - Cross-validated against `"Sprite Assets/"` so unrelated Unity versions are never corrupted.
     */
    fun appendFallbackFontAssetsToTmpSettings(
        rawSettings: ByteArray,
        order: ByteOrder,
        fallbackPathIds: List<Long>
    ): ByteArray? {
        if (fallbackPathIds.isEmpty() || rawSettings.size < 128) return null
        val fontAnchor = "Fonts & Materials/".toByteArray(Charsets.UTF_8)
        val spriteAnchor = "Sprite Assets/".toByteArray(Charsets.UTF_8)
        val fontTextPos = indexOfBytes(rawSettings, fontAnchor)
        val spriteTextPos = indexOfBytes(rawSettings, spriteAnchor)
        if (fontTextPos < 4 || spriteTextPos <= fontTextPos) return null

        val buf = ByteBuffer.wrap(rawSettings).order(order)
        if (buf.getInt(fontTextPos - 4) != fontAnchor.size) return null
        val spriteLenPos = spriteTextPos - 4
        if (buf.getInt(spriteLenPos) != spriteAnchor.size) return null

        val afterFontPath = fontTextPos + ((fontAnchor.size + 3) and 3.inv())
        // Validate defaultFontSize / autoSizeMinRatio floats right after "Fonts & Materials/"
        if (afterFontPath + 40 > spriteLenPos) return null
        val defaultFontSize = buf.getFloat(afterFontPath)
        val autoMin = buf.getFloat(afterFontPath + 4)
        val autoMax = buf.getFloat(afterFontPath + 8)
        if (defaultFontSize !in 4f..300f || autoMin !in 0.01f..2f || autoMax !in 0.5f..10f) return null

        // Layout after "Fonts & Materials/":
        //   +0..+27 (28B): 7 layout floats
        //   +28..+31 (4B): m_autoSizeTextContainer (aligned bool)
        //   +32..+35 (4B): m_IsTextObjectScaleStatic (aligned bool)
        //   +36      (4B): m_fallbackFontAssets.size
        //   followed by m_matchMaterialPreset (4B) + m_HideSubTextObjects (4B) + m_defaultSpriteAsset (12B) = 20B before "Sprite Assets/"
        val listCountPos = afterFontPath + 36
        val existingCount = buf.getInt(listCountPos)
        if (existingCount !in 0..32) return null

        val listEndPos = listCountPos + 4 + existingCount * 12
        val gapToSprite = spriteLenPos - listEndPos
        if (gapToSprite != 20 && gapToSprite != 16) return null

        val existingPathIds = mutableListOf<Long>()
        for (i in 0 until existingCount) {
            val p = listCountPos + 4 + i * 12
            val fId = buf.getInt(p)
            val pId = buf.getLong(p + 4)
            if (fId !in 0..16 || pId <= 0L) return null
            existingPathIds += pId
        }

        val toAppend = fallbackPathIds.filter { it !in existingPathIds }
        if (toAppend.isEmpty()) return rawSettings

        val out = ByteArrayOutputStream(rawSettings.size + toAppend.size * 12)
        // Prefix up to m_fallbackFontAssets.size
        out.write(rawSettings, 0, listCountPos)
        // Updated m_fallbackFontAssets.size
        out.write(ByteBuffer.allocate(4).order(order).putInt(existingCount + toAppend.size).array())
        // Existing fallback PPtr entries
        if (existingCount > 0) {
            out.write(rawSettings, listCountPos + 4, existingCount * 12)
        }
        // Appended Vietnamese Dynamic TMP_FontAsset PPtrs (fileID = 0, pathID = id)
        for (pathId in toAppend) {
            out.write(ByteBuffer.allocate(12).order(order).putInt(0).putLong(pathId).array())
        }
        // Rest of TMP Settings (m_matchMaterialPreset, m_defaultSpriteAsset, "Sprite Assets/", ...) verbatim
        out.write(rawSettings, listEndPos, rawSettings.size - listEndPos)
        return out.toByteArray()
    }

    private fun scoreVietnameseFontPriority(tmpName: String, fontName: String): Int {
        val lower = "$tmpName $fontName".lowercase()
        var score = 10
        if (lower.contains("noto") || lower.contains("arial") || lower.contains("liberation") || lower.contains("roboto")) {
            score += 30
        }
        if (lower.contains("regular") || (!lower.contains("bold") && !lower.contains("italic"))) {
            score += 20 // Prefer clean Regular weight to match UI/dialogue fonts
        }
        if (lower.contains("banger") || lower.contains("anton") || lower.contains("oswald") || lower.contains("sign")) {
            score -= 25 // Avoid display/headline fonts for dialogue fallback
        }
        return score
    }

    private fun readUnityObjectName(bytes: ByteArray, order: ByteOrder): String? {
        if (bytes.size < 8) return null
        val len = ByteBuffer.wrap(bytes, 0, 4).order(order).int
        if (len !in 1..128 || 4 + len > bytes.size) return null
        return String(bytes, 4, len, Charsets.UTF_8)
    }

    private fun readMonoBehaviourName(bytes: ByteArray, order: ByteOrder): String? {
        if (bytes.size < 36) return null
        val len = ByteBuffer.wrap(bytes, 28, 4).order(order).int
        if (len !in 1..128 || 32 + len > bytes.size) return null
        return String(bytes, 32, len, Charsets.UTF_8)
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
