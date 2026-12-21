package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.ValueDataType
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin Unity `MonoBehaviour` / `ScriptableObject` (ClassID 114) Data-Table Inspector & Patcher.
 *
 * Supports:
 * 1. TypeTree-enabled `SerializedFile` (Unity PC/Android builds with TypeTree): walks exact field
 *    hierarchies (`int`, `SInt32`, `UInt32`, `float`, `bool`, `string`, nested structs, arrays)
 *    with exact payload-relative byte offsets.
 * 2. Stripped-TypeTree `SerializedFile` (Unity IL2CPP / Unity 6): reads standard `MonoBehaviour`
 *    headers (`m_Name`) on gameplay-named ScriptableObjects and safely detects labeled string+int32
 *    table rows while filtering out internal Unity engine assets (`TMP Settings`, `I2Languages`, URP).
 * 3. Lossless fixed-width in-place primitive patching (`int32`, `float32`, `bool`) preserving exact
 *    object byte size and SerializedFile alignment.
 */
object UnityMonoBehaviourCodec {

    private const val CLASS_ID_MONO_BEHAVIOUR = 114
    private const val MAX_OBJECTS = 4096
    private const val MAX_FIELDS_PER_OBJECT = 64
    private const val MAX_ARRAY_ELEMENTS = 64
    private const val MAX_RECURSION_DEPTH = 12
    private const val ALIGN_BYTES_FLAG = 0x4000

    data class MonoField(
        val fieldPath: String,
        val byteOffset: Int,
        val dataType: ValueDataType,
        val currentValue: String
    )

    data class MonoTable(
        val pathId: Long,
        val objectName: String,
        val hasTypeTree: Boolean,
        val fields: List<MonoField>
    )

    data class FieldEdit(
        val byteOffset: Int,
        val dataType: ValueDataType,
        val newValue: String
    )

    private data class TypeTreeNode(
        val level: Int,
        val typeFlags: Int,
        val typeName: String,
        val fieldName: String,
        val byteSize: Int,
        val metaFlag: Int
    )

    private data class ParsedTypeEntry(
        val classId: Int,
        val typeTree: List<TypeTreeNode>
    )

    private data class ParsedMonoObject(
        val pathId: Long,
        val absStart: Int,
        val byteSize: Int,
        val typeTree: List<TypeTreeNode>
    )

    private data class ParsedMonoHeader(
        val isBigEndianMeta: Boolean,
        val enableTypeTree: Boolean,
        val objects: List<ParsedMonoObject>
    )

    private val internalNoisePrefixes = listOf(
        "tmp ", "tmp_", "i2languages", "universalrenderpipeline", "urp", "postprocess",
        "inputaction", "default", "fallback", "shader", "material", "sprite", "font",
        "liberationsans", "notosans", "arial", "roboto", "lightnovel", "linebreaking",
        "performancetest", "eventsystem", "canvasscaler", "graphicraycaster", "textmeshpro",
        "dropcap", "emojione", "dotween", "globalserialization", "colorcurves", "filmgrain",
        "bloom", "vignette", "tonemapping", "motionblur", "lensdistortion", "whitebalance",
        "chromaticaberration", "paniniprojection", "ui/"
    )

    private val internalNoiseContains = listOf(
        "sdf", "sprite asset", "style sheet", "vertical", "volumeprofile", "inputsystem"
    )

    private val gameplayNameHints = listOf(
        "item", "shop", "store", "price", "cost", "stat", "config", "master", "table",
        "catalog", "data", "weapon", "armor", "equip", "skill", "card", "enemy", "boss",
        "hero", "char", "player", "level", "exp", "reward", "drop", "quest", "event",
        "unlock", "achieve", "gauge", "balance", "param", "setting", "upgrade", "recipe", "craft"
    )

    private val headerSkipFields = setOf("m_GameObject", "m_Enabled", "m_Script", "m_Name")

    // Subset of Unity's built-in CommonString table (offset -> name) for bit-31 string offsets
    private val unityCommonStrings: Map<Int, String> = mapOf(
        0 to "AABB",
        5 to "AnimationClip",
        19 to "AnimationCurve",
        49 to "Array",
        55 to "Base",
        60 to "BitField",
        69 to "bitset",
        76 to "bool",
        81 to "char",
        86 to "ColorRGBA",
        106 to "data",
        122 to "double",
        138 to "first",
        144 to "float",
        150 to "Font",
        155 to "GameObject",
        180 to "int",
        190 to "map",
        204 to "MonoBehaviour",
        218 to "MonoScript",
        229 to "m_ByteSize",
        262 to "m_Enabled",
        282 to "m_FileID",
        291 to "m_GameObject",
        304 to "m_Index",
        326 to "m_Name",
        341 to "m_PathID",
        350 to "m_Script",
        396 to "pair",
        401 to "PPtr<Component>",
        417 to "PPtr<GameObject>",
        451 to "PPtr<MonoScript>",
        468 to "PPtr<Object>",
        527 to "second",
        534 to "set",
        538 to "short",
        544 to "SInt16",
        551 to "SInt32",
        558 to "SInt64",
        565 to "SInt8",
        571 to "size",
        576 to "string",
        583 to "TextAsset",
        619 to "UInt16",
        626 to "UInt32",
        633 to "UInt64",
        640 to "UInt8",
        659 to "vector"
    )

    private data class StrippedNamedCandidate(
        val pathId: Long,
        val scriptKey: String,
        val objectName: String,
        val bodyStart: Int,
        val payload: ByteArray,
        val buf: ByteBuffer
    )

    fun extractTables(assetsBytes: ByteArray): List<MonoTable> {
        val parsed = parseHeaderWithTypeTrees(assetsBytes) ?: return emptyList()
        val order = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val tables = mutableListOf<MonoTable>()
        val strippedCandidates = mutableListOf<StrippedNamedCandidate>()

        for (obj in parsed.objects) {
            if (obj.byteSize < 32 || obj.byteSize > 2 * 1024 * 1024) continue
            val payload = assetsBytes.copyOfRange(obj.absStart, obj.absStart + obj.byteSize)
            val buf = ByteBuffer.wrap(payload).order(order)

            val headerInfo = readStandardMonoHeader(payload, buf) ?: continue
            val objectName = headerInfo.first.trim()
            val bodyStart = headerInfo.second
            if (isInternalEngineNoise(objectName)) continue

            if (parsed.enableTypeTree && obj.typeTree.isNotEmpty()) {
                val fields = extractWithTypeTree(payload, buf, obj.typeTree)
                if (fields.isNotEmpty()) {
                    tables += MonoTable(
                        pathId = obj.pathId,
                        objectName = objectName.ifBlank { "MonoBehaviour#${obj.pathId}" },
                        hasTypeTree = true,
                        fields = fields.take(MAX_FIELDS_PER_OBJECT)
                    )
                }
            } else if (objectName.isNotBlank()) {
                val scriptFileId = buf.getInt(16)
                val scriptPathId = buf.getLong(20)
                val scriptKey = "$scriptFileId:$scriptPathId"
                if (looksLikeGameplayTableName(objectName)) {
                    val labeledFields = extractStrippedHeuristicFields(payload, buf, bodyStart)
                    if (labeledFields.isNotEmpty()) {
                        tables += MonoTable(
                            pathId = obj.pathId,
                            objectName = objectName,
                            hasTypeTree = false,
                            fields = labeledFields.take(MAX_FIELDS_PER_OBJECT)
                        )
                        continue
                    }
                }
                if (payload.size in 40..512 && scriptPathId != 0L) {
                    strippedCandidates += StrippedNamedCandidate(
                        pathId = obj.pathId,
                        scriptKey = scriptKey,
                        objectName = objectName,
                        bodyStart = bodyStart,
                        payload = payload,
                        buf = buf
                    )
                }
            }
        }

        // Cross-object Sibling ScriptableObject Column Analyzer (works on stripped IL2CPP / Unity 6 builds)
        if (strippedCandidates.isNotEmpty()) {
            tables += extractSiblingScriptableObjectTables(strippedCandidates)
        }
        return tables
    }

    private val numberTokenRegex = Regex("""\d+""")

    /**
     * Groups small named ScriptableObjects that share the exact same `m_Script` (C# class)
     * and analyzes each 4-byte column across siblings to distinguish real gameplay numbers
     * (shop prices, stat bonuses, levels) from serialized `Array.size` counts, small enums,
     * object IDs, foreign-key IDs, and Asset PPtrs.
     */
    private fun extractSiblingScriptableObjectTables(
        candidates: List<StrippedNamedCandidate>
    ): List<MonoTable> {
        val result = mutableListOf<MonoTable>()
        val byScript = candidates.groupBy { it.scriptKey }

        for ((_, group) in byScript) {
            if (group.size < 3) continue
            val maxRelCols = group.maxOf { ((it.payload.size - it.bodyStart) / 4).coerceAtMost(24) }
            if (maxRelCols <= 0) continue

            // Collect values per relative column index across siblings
            val colValues = Array(maxRelCols) { colIdx ->
                group.mapNotNull { c ->
                    val off = c.bodyStart + colIdx * 4
                    if (off + 4 <= c.payload.size) c.buf.getInt(off) else null
                }
            }

            // 1. Detect PPtr columns: (fileID == 0..4 && next column looks like large/internal pathID > 2000)
            val pptrCols = HashSet<Int>()
            for (col in 0 until maxRelCols - 1) {
                val cur = colValues[col]
                val nxt = colValues[col + 1]
                if (cur.size >= 3 && cur.all { it in 0..4 } &&
                    nxt.size >= 3 && nxt.count { it > 2000 && it % 10 != 0 } >= nxt.size * 2 / 3
                ) {
                    pptrCols.add(col)
                    pptrCols.add(col + 1)
                }
            }

            // 2. Detect ID columns across ALL columns (values matching numeric tokens in each sibling's m_Name)
            val siblingNameNumbers = group.associateWith { c ->
                numberTokenRegex.findAll(c.objectName).mapNotNull { it.value.toIntOrNull() }.toSet()
            }
            val idCols = HashSet<Int>()
            for (col in 0 until maxRelCols) {
                if (col in pptrCols) continue
                val matchesName = group.count { c ->
                    val off = c.bodyStart + col * 4
                    if (off + 4 <= c.payload.size) {
                        val v = c.buf.getInt(off)
                        v > 0 && v in siblingNameNumbers[c].orEmpty()
                    } else false
                }
                if (matchesName >= (group.size + 1) / 2) {
                    idCols.add(col)
                }
            }

            // 3. Exact Serialized Trailing Array-Length Detector (`List<T>.Count` / `Array.size`):
            //    If for EVERY sibling, remainingBytesAfter(col) == colValue * stride (stride in 4,8,12,16,20,24),
            //    this column is a Unity C++ Array length header and MUST NEVER be modified (prevents EndOfStream crash!).
            var arrayLenCol = -1
            var arrayStride = 0
            val candidateStrides = intArrayOf(8, 4, 12, 16, 20, 24)
            for (col in 0 until maxRelCols) {
                if (col in pptrCols || col in idCols) continue
                var foundStride = 0
                for (stride in candidateStrides) {
                    var validAll = true
                    var anyPositive = false
                    val counts = HashSet<Int>()
                    for (c in group) {
                        val off = c.bodyStart + col * 4
                        if (off + 4 > c.payload.size) {
                            validAll = false
                            break
                        }
                        val cnt = c.buf.getInt(off)
                        val rem = c.payload.size - (off + 4)
                        if (cnt !in 0..64 || rem != cnt * stride) {
                            validAll = false
                            break
                        }
                        if (cnt > 0) anyPositive = true
                        counts += cnt
                    }
                    if (validAll && anyPositive && counts.size >= 2) {
                        foundStride = stride
                        break
                    }
                }
                if (foundStride > 0) {
                    arrayLenCol = col
                    arrayStride = foundStride
                    break
                }
            }

            // 4. Detect Shop Price column before any trailing array: varying round integers >= 10
            val fixedColLimit = if (arrayLenCol >= 0) arrayLenCol else maxRelCols
            var priceCol = -1
            for (col in 0 until minOf(fixedColLimit, 5)) {
                if (col in pptrCols || col in idCols) continue
                val vals = colValues[col].filter { it > 0 }
                if (vals.size >= 3 && vals.distinct().size >= 2) {
                    val roundCount = vals.count { it in 10..1_000_000 && (it % 10 == 0 || it % 5 == 0) }
                    val maxVal = vals.maxOrNull() ?: 0
                    if (roundCount == vals.size && maxVal >= 100) {
                        priceCol = col
                        break
                    }
                }
            }

            // 5. Analyze fixed columns BEFORE arrayLenCol with strict safety guards (no enums, no FK IDs, no non-monotonic flags)
            val statCols = mutableListOf<Pair<Int, String>>()
            val groupIsLevelLike = group.any {
                val n = it.objectName.lowercase()
                n.contains("level") || n.contains("stage") || n.contains("osawari") || n.contains("rank")
            }
            var bonusIdx = 0
            for (col in 0 until fixedColLimit) {
                if (col == priceCol || col in pptrCols || col in idCols) continue
                val vals = colValues[col]
                if (vals.size < 2 || vals.distinct().size < 2) continue
                val positiveVals = vals.filter { it > 0 }
                if (positiveVals.isEmpty()) continue
                val allPlausible = vals.all { it in 0..500_000 }
                val maxV = positiveVals.maxOrNull() ?: 0
                val minPos = positiveVals.minOrNull() ?: 0
                if (!allPlausible || maxV < 2) continue

                val fieldLabel = when {
                    // Column immediately after shop price with {0, repeated unlock code like 170/171} -> unlockReq
                    priceCol >= 0 && col == priceCol + 1 && vals.any { it == 0 } && vals.distinct().size <= 4 ->
                        "unlockReq"
                    // Small low-cardinality integers (e.g. {0,1,2}, {2,4}, {3,5}) are C# enums / shop tabs / rarities -> NEVER expose!
                    maxV <= 15 && vals.distinct().size <= 4 ->
                        null
                    // Level-like tables: ONLY expose gaugeThreshold when strictly non-decreasing with object level ID
                    groupIsLevelLike -> {
                        if (minPos >= 10 && maxV >= 50 && isMonotonicWithObjectNumber(group, col)) {
                            "gaugeThreshold"
                        } else {
                            null
                        }
                    }
                    // Standalone sequential foreign-key IDs (e.g. Costume 100, 100, 101, 102, 103) -> NEVER expose!
                    priceCol < 0 && arrayLenCol < 0 && looksLikeSequentialForeignKey(positiveVals) ->
                        null
                    // Only expose non-array fixed stat bonuses when paired with a verified shop price table
                    priceCol >= 0 && maxV >= 10 -> {
                        val nextVals = if (col + 1 < fixedColLimit) colValues[col + 1] else emptyList()
                        val looksLikeEffectTypeId = vals.all { it in 100..299 } &&
                            nextVals.isNotEmpty() &&
                            nextVals.distinct().size > vals.distinct().size
                        if (looksLikeEffectTypeId) null else {
                            bonusIdx++
                            if (bonusIdx == 1) "effectBonus" else "effectBonus$bonusIdx"
                        }
                    }
                    else -> null
                }
                if (fieldLabel != null) {
                    statCols += col to fieldLabel
                }
            }

            // 6. Analyze trailing serialized array elements (stride == 8 -> pairs of (int32 effectType, int32 effectValue))
            val arrayValueSubSlot = if (arrayLenCol >= 0 && arrayStride == 8) {
                detectSafePairValueSubSlot(group, arrayLenCol)
            } else -1

            if (priceCol < 0 && statCols.isEmpty() && arrayValueSubSlot < 0) continue

            for (c in group) {
                val fields = mutableListOf<MonoField>()
                if (priceCol >= 0) {
                    val off = c.bodyStart + priceCol * 4
                    if (off + 4 <= c.payload.size) {
                        val v = c.buf.getInt(off)
                        if (v > 0) {
                            fields += MonoField(
                                fieldPath = "price",
                                byteOffset = off,
                                dataType = ValueDataType.INT,
                                currentValue = v.toString()
                            )
                        }
                    }
                }
                for ((col, label) in statCols.take(4)) {
                    val off = c.bodyStart + col * 4
                    if (off + 4 <= c.payload.size) {
                        val v = c.buf.getInt(off)
                        if (v > 0) {
                            fields += MonoField(
                                fieldPath = label,
                                byteOffset = off,
                                dataType = ValueDataType.INT,
                                currentValue = v.toString()
                            )
                        }
                    }
                }
                if (arrayLenCol >= 0 && arrayValueSubSlot in 0..1) {
                    val lenOff = c.bodyStart + arrayLenCol * 4
                    val count = c.buf.getInt(lenOff).coerceIn(0, 4)
                    for (elemIdx in 0 until count) {
                        val valOff = lenOff + 4 + elemIdx * 8 + arrayValueSubSlot * 4
                        if (valOff + 4 <= c.payload.size) {
                            val v = c.buf.getInt(valOff)
                            if (v in 1..500_000) {
                                val label = if (elemIdx == 0) "effectBonus" else "effectBonus${elemIdx + 1}"
                                fields += MonoField(
                                    fieldPath = label,
                                    byteOffset = valOff,
                                    dataType = ValueDataType.INT,
                                    currentValue = v.toString()
                                )
                            }
                        }
                    }
                }
                if (fields.isNotEmpty()) {
                    result += MonoTable(
                        pathId = c.pathId,
                        objectName = c.objectName,
                        hasTypeTree = false,
                        fields = fields
                    )
                }
            }
        }
        return result
    }

    /**
     * For a verified serialized trailing array of 8-byte `(int32, int32)` pairs (e.g. `EffectEntry(typeId, value)`),
     * determines which 4-byte sub-slot (0 or 1) holds the scaling gameplay value vs. the enum/type ID.
     */
    private fun detectSafePairValueSubSlot(group: List<StrippedNamedCandidate>, arrayLenCol: Int): Int {
        val slot0 = mutableListOf<Int>()
        val slot1 = mutableListOf<Int>()
        for (c in group) {
            val lenOff = c.bodyStart + arrayLenCol * 4
            val count = c.buf.getInt(lenOff).coerceIn(0, 16)
            for (i in 0 until count) {
                val base = lenOff + 4 + i * 8
                if (base + 8 <= c.payload.size) {
                    slot0 += c.buf.getInt(base)
                    slot1 += c.buf.getInt(base + 4)
                }
            }
        }
        if (slot0.size < 2) return -1
        val s0Plausible = slot0.all { it in 1..500_000 }
        val s1Plausible = slot1.all { it in 1..500_000 }
        val s0Distinct = slot0.distinct().size
        val s1Distinct = slot1.distinct().size
        return when {
            s1Plausible && s1Distinct >= 2 && s1Distinct >= s0Distinct -> 1
            s0Plausible && s0Distinct >= 2 && s0Distinct > s1Distinct -> 0
            else -> -1
        }
    }

    private fun looksLikeSequentialForeignKey(positiveVals: List<Int>): Boolean {
        val sorted = positiveVals.distinct().sorted()
        if (sorted.size < 3) return false
        return (sorted.last() - sorted.first()) <= sorted.size + 1
    }

    private fun isMonotonicWithObjectNumber(group: List<StrippedNamedCandidate>, col: Int): Boolean {
        val paired = group.mapNotNull { c ->
            val off = c.bodyStart + col * 4
            val num = numberTokenRegex.find(c.objectName)?.value?.toIntOrNull()
            if (num != null && off + 4 <= c.payload.size) num to c.buf.getInt(off) else null
        }.sortedBy { it.first }
        if (paired.size < 3) return false
        var prev = paired.first().second
        var hasIncrease = false
        for (i in 1 until paired.size) {
            val cur = paired[i].second
            if (cur < prev) return false
            if (cur > prev) hasIncrease = true
            prev = cur
        }
        return hasIncrease
    }

    /**
     * Patches fixed-width primitive fields (`int32`, `float32`, `bool`) inside targeted
     * `MonoBehaviour` objects in-place, preserving exact payload byte size and alignment.
     */
    fun patchAssetsFields(
        originalAssetsBytes: ByteArray,
        editsByPathId: Map<Long, List<FieldEdit>>
    ): ByteArray? {
        if (editsByPathId.isEmpty()) return null
        val parsed = parseHeaderWithTypeTrees(originalAssetsBytes) ?: return null
        val order = if (parsed.isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val byPathId = parsed.objects.associateBy { it.pathId }
        val replacements = LinkedHashMap<Long, ByteArray>()

        for ((pathId, edits) in editsByPathId) {
            val obj = byPathId[pathId] ?: continue
            if (edits.isEmpty()) continue
            val patched = originalAssetsBytes.copyOfRange(obj.absStart, obj.absStart + obj.byteSize)
            val buf = ByteBuffer.wrap(patched).order(order)
            var changed = false

            for (edit in edits) {
                val off = edit.byteOffset
                when (edit.dataType) {
                    ValueDataType.INT -> {
                        if (off < 28 || off + 4 > patched.size) continue
                        val parsedInt = edit.newValue.trim().toIntOrNull()
                            ?: edit.newValue.trim().toDoubleOrNull()?.toInt()
                            ?: continue
                        buf.putInt(off, parsedInt)
                        changed = true
                    }
                    ValueDataType.DOUBLE -> {
                        if (off < 28 || off + 4 > patched.size) continue
                        val parsedFloat = edit.newValue.trim().toFloatOrNull() ?: continue
                        if (!parsedFloat.isFinite()) continue
                        buf.putFloat(off, parsedFloat)
                        changed = true
                    }
                    ValueDataType.BOOLEAN -> {
                        if (off < 28 || off + 1 > patched.size) continue
                        val normalized = edit.newValue.trim().lowercase()
                        val b: Byte = when (normalized) {
                            "true", "1", "on", "yes" -> 1
                            "false", "0", "off", "no" -> 0
                            else -> continue
                        }
                        patched[off] = b
                        changed = true
                    }
                    else -> Unit
                }
            }

            if (changed) {
                replacements[pathId] = patched
            }
        }

        if (replacements.isEmpty()) return null
        return UnitySerializedAssetsCodec.patchRawObjects(originalAssetsBytes, replacements)
    }

    private fun extractWithTypeTree(
        payload: ByteArray,
        buf: ByteBuffer,
        nodes: List<TypeTreeNode>
    ): List<MonoField> {
        if (nodes.isEmpty()) return emptyList()
        val fields = mutableListOf<MonoField>()

        class Cursor(var pos: Int = 0)

        fun collectDirectChildren(parentIdx: Int): List<Int> {
            val parentLevel = nodes[parentIdx].level
            val children = mutableListOf<Int>()
            var i = parentIdx + 1
            while (i < nodes.size && nodes[i].level > parentLevel) {
                if (nodes[i].level == parentLevel + 1) {
                    children += i
                }
                i++
            }
            return children
        }

        fun readNode(nodeIdx: Int, pathPrefix: String, cursor: Cursor, depth: Int): Boolean {
            if (depth > MAX_RECURSION_DEPTH || cursor.pos < 0 || cursor.pos > payload.size) return false
            if (fields.size >= MAX_FIELDS_PER_OBJECT) return true
            val node = nodes[nodeIdx]
            val fieldPath = if (pathPrefix.isEmpty()) node.fieldName else "$pathPrefix.${node.fieldName}"
            val skipRecord = depth == 1 && node.fieldName in headerSkipFields
            val typeLower = node.typeName.lowercase()

            when {
                typeLower == "string" -> {
                    if (cursor.pos + 4 > payload.size) return false
                    val len = buf.getInt(cursor.pos)
                    cursor.pos += 4
                    if (len < 0 || cursor.pos + len > payload.size) return false
                    cursor.pos += align4(len)
                }
                typeLower == "array" || (node.typeFlags and 1) != 0 -> {
                    val children = collectDirectChildren(nodeIdx)
                    if (children.size < 2 || cursor.pos + 4 > payload.size) return false
                    val count = buf.getInt(cursor.pos)
                    cursor.pos += 4
                    if (count < 0 || count > 100_000) return false
                    val elemIdx = children[1]
                    val elemNode = nodes[elemIdx]
                    if (elemNode.byteSize > 0 && collectDirectChildren(elemIdx).isEmpty() && elemNode.typeName.lowercase() in setOf("char", "uint8", "sint8")) {
                        val totalBytes = count.toLong() * elemNode.byteSize.toLong()
                        if (totalBytes > payload.size - cursor.pos) return false
                        cursor.pos += totalBytes.toInt()
                    } else {
                        val capped = minOf(count, MAX_ARRAY_ELEMENTS)
                        for (e in 0 until capped) {
                            if (!readNode(elemIdx, "$pathPrefix[$e]", cursor, depth + 1)) return false
                        }
                        if (count > capped) return false
                    }
                }
                typeLower == "int" || typeLower == "sint32" || typeLower == "uint32" -> {
                    if (cursor.pos + 4 > payload.size) return false
                    val v = buf.getInt(cursor.pos)
                    if (!skipRecord) {
                        fields += MonoField(fieldPath, cursor.pos, ValueDataType.INT, v.toString())
                    }
                    cursor.pos += 4
                }
                typeLower == "float" -> {
                    if (cursor.pos + 4 > payload.size) return false
                    val v = buf.getFloat(cursor.pos)
                    if (!skipRecord && v.isFinite()) {
                        fields += MonoField(fieldPath, cursor.pos, ValueDataType.DOUBLE, formatFloat(v))
                    }
                    cursor.pos += 4
                }
                typeLower == "bool" -> {
                    if (cursor.pos + 1 > payload.size) return false
                    val b = (payload[cursor.pos].toInt() and 0xFF) != 0
                    if (!skipRecord) {
                        fields += MonoField(fieldPath, cursor.pos, ValueDataType.BOOLEAN, b.toString())
                    }
                    cursor.pos += 1
                }
                typeLower == "double" || typeLower == "sint64" || typeLower == "uint64" -> {
                    if (cursor.pos + 8 > payload.size) return false
                    cursor.pos += 8
                }
                typeLower == "sint16" || typeLower == "uint16" || typeLower == "short" -> {
                    if (cursor.pos + 2 > payload.size) return false
                    cursor.pos += 2
                }
                typeLower == "sint8" || typeLower == "uint8" || typeLower == "char" -> {
                    if (cursor.pos + 1 > payload.size) return false
                    cursor.pos += 1
                }
                else -> {
                    val children = collectDirectChildren(nodeIdx)
                    if (children.isEmpty()) {
                        if (node.byteSize <= 0 || cursor.pos + node.byteSize > payload.size) return false
                        cursor.pos += node.byteSize
                    } else {
                        val nextPrefix = if (depth == 0) "" else fieldPath
                        for (childIdx in children) {
                            if (!readNode(childIdx, nextPrefix, cursor, depth + 1)) return false
                        }
                    }
                }
            }

            if ((node.metaFlag and ALIGN_BYTES_FLAG) != 0) {
                cursor.pos = align4(cursor.pos)
            }
            return true
        }

        readNode(0, "", Cursor(0), 0)
        return fields
    }

    private fun extractStrippedHeuristicFields(
        payload: ByteArray,
        buf: ByteBuffer,
        bodyStart: Int
    ): List<MonoField> {
        val fields = mutableListOf<MonoField>()
        var pos = align4(bodyStart)
        val limit = minOf(payload.size, bodyStart + 16_384)
        var scannedRows = 0

        while (pos + 8 <= limit && fields.size < MAX_FIELDS_PER_OBJECT && scannedRows < 128) {
            val strLen = buf.getInt(pos)
            if (strLen in 2..48 && pos + 4 + align4(strLen) + 4 <= limit) {
                val candidate = readCleanAsciiOrUtf8Label(payload, pos + 4, strLen)
                if (candidate != null) {
                    var afterStr = pos + 4 + align4(strLen)
                    var statIdx = 0
                    while (afterStr + 4 <= limit && statIdx < 4 && fields.size < MAX_FIELDS_PER_OBJECT) {
                        // Stop if next bytes look like the start of another aligned label string
                        val maybeNextLen = buf.getInt(afterStr)
                        if (statIdx > 0 && maybeNextLen in 2..48 &&
                            afterStr + 4 + maybeNextLen <= limit &&
                            readCleanAsciiOrUtf8Label(payload, afterStr + 4, maybeNextLen) != null
                        ) {
                            break
                        }
                        val intVal = buf.getInt(afterStr)
                        if (intVal in 1..10_000_000) {
                            val label = if (statIdx == 0) candidate else "$candidate.v${statIdx + 1}"
                            fields += MonoField(
                                fieldPath = label,
                                byteOffset = afterStr,
                                dataType = ValueDataType.INT,
                                currentValue = intVal.toString()
                            )
                            statIdx++
                            afterStr += 4
                        } else {
                            break
                        }
                    }
                    if (statIdx > 0) {
                        scannedRows++
                        pos = afterStr
                        continue
                    }
                }
            }
            pos += 4
        }
        return fields
    }

    private fun readStandardMonoHeader(payload: ByteArray, buf: ByteBuffer): Pair<String, Int>? {
        // m_GameObject (12B) + m_Enabled (4B) + m_Script (12B) = 28 bytes
        if (payload.size < 32) return null
        val nameLen = buf.getInt(28)
        if (nameLen < 0 || nameLen > 512 || 32 + align4(nameLen) > payload.size) return null
        val name = if (nameLen == 0) "" else String(payload, 32, nameLen, Charsets.UTF_8)
        if (name.any { it.code < 0x20 }) return null
        return name to (32 + align4(nameLen))
    }

    private fun readCleanAsciiOrUtf8Label(bytes: ByteArray, start: Int, len: Int): String? {
        if (start < 0 || start + len > bytes.size || len < 2) return null
        var letters = 0
        for (i in start until start + len) {
            val b = bytes[i].toInt() and 0xFF
            if (b < 0x20 || b == 0x7F) return null
            if ((b in 'A'.code..'Z'.code) || (b in 'a'.code..'z'.code)) letters++
        }
        if (letters < 2) return null
        val str = String(bytes, start, len, Charsets.UTF_8).trim()
        if (str.length < 2 || str.startsWith("http") || str.contains("/") || str.contains("\\")) return null
        return str
    }

    private fun isInternalEngineNoise(name: String): Boolean {
        if (name.isBlank()) return false
        val lower = name.lowercase()
        return internalNoisePrefixes.any { lower.startsWith(it) } ||
            internalNoiseContains.any { lower.contains(it) }
    }

    private fun looksLikeGameplayTableName(name: String): Boolean {
        val lower = name.lowercase()
        return gameplayNameHints.any { lower.contains(it) }
    }

    private fun formatFloat(v: Float): String {
        val asInt = v.toInt()
        return if (v == asInt.toFloat()) "$asInt.0" else v.toString()
    }

    private fun parseHeaderWithTypeTrees(bytes: ByteArray): ParsedMonoHeader? {
        if (bytes.size < 48) return null
        val be = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val version = be.getInt(8)
        if (version !in 17..25) return null

        val endianByte = bytes[16].toInt() and 0xFF
        if (endianByte != 0 && endianByte != 1) return null
        val isBigEndianMeta = endianByte == 1

        val fileSize: Long
        val dataOffset: Long
        var pos: Int
        if (version >= 22) {
            fileSize = be.getLong(24)
            dataOffset = be.getLong(32)
            pos = 48
        } else {
            fileSize = be.getInt(4).toLong() and 0xFFFFFFFFL
            dataOffset = be.getInt(12).toLong() and 0xFFFFFFFFL
            pos = 20
        }
        if (fileSize <= 0 || fileSize > bytes.size.toLong() + 16 || dataOffset <= pos || dataOffset >= bytes.size) {
            return null
        }

        val buf = ByteBuffer.wrap(bytes).order(if (isBigEndianMeta) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        val verEnd = (pos until minOf(bytes.size, pos + 64)).firstOrNull { bytes[it] == 0.toByte() } ?: return null
        pos = verEnd + 1
        if (pos + 9 > bytes.size) return null
        pos += 4 // targetPlatform
        val enableTypeTree = bytes[pos++].toInt() != 0
        val typeCount = buf.getInt(pos)
        pos += 4
        if (typeCount < 0 || typeCount > 50_000) return null

        val types = ArrayList<ParsedTypeEntry>(typeCount)
        for (i in 0 until typeCount) {
            if (pos + 7 > bytes.size) return null
            val classId = buf.getInt(pos)
            pos += 4
            pos += 1 // isStrippedType
            val scriptTypeIndex = buf.getShort(pos).toInt()
            pos += 2
            if (classId == CLASS_ID_MONO_BEHAVIOUR || scriptTypeIndex >= 0) {
                pos += 16 // scriptId
            }
            pos += 16 // oldTypeHash
            if (pos > bytes.size) return null

            var parsedNodes: List<TypeTreeNode> = emptyList()
            if (enableTypeTree) {
                if (pos + 8 > bytes.size) return null
                val nodeCount = buf.getInt(pos)
                val strBufSize = buf.getInt(pos + 4)
                pos += 8
                val nodeByteSize = if (version >= 19) 32 else 24
                if (nodeCount < 0 || strBufSize < 0) return null
                val nodesStart = pos
                val strBufStart = nodesStart + nodeCount * nodeByteSize
                val afterTree = strBufStart + strBufSize
                if (afterTree > bytes.size) return null

                if (classId == CLASS_ID_MONO_BEHAVIOUR && nodeCount in 1..2048) {
                    val list = ArrayList<TypeTreeNode>(nodeCount)
                    for (n in 0 until nodeCount) {
                        val nOff = nodesStart + n * nodeByteSize
                        val level = bytes[nOff + 2].toInt() and 0xFF
                        val typeFlags = bytes[nOff + 3].toInt() and 0xFF
                        val typeStrOff = buf.getInt(nOff + 4)
                        val nameStrOff = buf.getInt(nOff + 8)
                        val bSize = buf.getInt(nOff + 12)
                        val metaFlag = buf.getInt(nOff + 20)
                        list += TypeTreeNode(
                            level = level,
                            typeFlags = typeFlags,
                            typeName = readTypeTreeString(bytes, strBufStart, strBufSize, typeStrOff),
                            fieldName = readTypeTreeString(bytes, strBufStart, strBufSize, nameStrOff),
                            byteSize = bSize,
                            metaFlag = metaFlag
                        )
                    }
                    parsedNodes = list
                }

                pos = afterTree
                if (version >= 21) {
                    if (pos + 4 > bytes.size) return null
                    val depCount = buf.getInt(pos)
                    pos += 4 + depCount * 4
                }
            }
            if (pos > bytes.size) return null
            types += ParsedTypeEntry(classId, parsedNodes)
        }

        if (pos + 4 > bytes.size) return null
        val objectCount = buf.getInt(pos)
        pos += 4
        if (objectCount < 0 || objectCount > 250_000) return null

        val monoObjects = mutableListOf<ParsedMonoObject>()
        for (i in 0 until objectCount) {
            pos = align4(pos)
            val entryLen = if (version >= 22) 24 else 20
            if (pos + entryLen > bytes.size) return null
            val pathId = buf.getLong(pos)
            pos += 8
            val byteStart: Long = if (version >= 22) {
                val v = buf.getLong(pos); pos += 8; v
            } else {
                val v = buf.getInt(pos).toLong() and 0xFFFFFFFFL; pos += 4; v
            }
            val byteSize = buf.getInt(pos)
            pos += 4
            val typeId = buf.getInt(pos)
            pos += 4
            val typeEntry = types.getOrNull(typeId)
            if (typeEntry != null && typeEntry.classId == CLASS_ID_MONO_BEHAVIOUR && monoObjects.size < MAX_OBJECTS) {
                val absStart = (dataOffset + byteStart).toInt()
                if (absStart >= 0 && byteSize > 0 && absStart + byteSize <= bytes.size) {
                    monoObjects += ParsedMonoObject(pathId, absStart, byteSize, typeEntry.typeTree)
                }
            }
        }
        return ParsedMonoHeader(isBigEndianMeta, enableTypeTree, monoObjects)
    }

    private fun readTypeTreeString(
        bytes: ByteArray,
        strBufStart: Int,
        strBufSize: Int,
        rawOffset: Int
    ): String {
        val isCommon = (rawOffset and Int.MIN_VALUE) != 0
        val offset = rawOffset and 0x7FFFFFFF
        if (isCommon) {
            return unityCommonStrings[offset] ?: "Common#$offset"
        }
        if (offset < 0 || offset >= strBufSize) return ""
        val start = strBufStart + offset
        val limit = strBufStart + strBufSize
        var end = start
        while (end < limit && bytes[end] != 0.toByte()) end++
        return String(bytes, start, end - start, Charsets.UTF_8)
    }

    private fun align4(n: Int): Int = (n + 3) and 3.inv()
}
