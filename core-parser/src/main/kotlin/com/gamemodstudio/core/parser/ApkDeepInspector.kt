package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Automatically categorizes extracted config/script variables into high-priority
 * gameplay buckets (prefixed with `★` so SQLite sorts them first).
 */
object GameplaySmartCategorizer {
    const val CAT_STATS = "★ Chỉ số (HP/ATK/EXP)"
    const val CAT_ECONOMY = "★ Tiền & Vật phẩm"
    const val CAT_EVENTS = "★ Event & Switch"

    private val camelBoundaryRegex = Regex("""(?<=[a-z])(?=[A-Z])""")
    private val splitNonAlnumRegex = Regex("""[^a-z0-9]+""")

    private val statTokens = setOf(
        "hp", "mp", "sp", "atk", "attack", "def", "defense", "dmg", "damage",
        "crit", "agi", "dex", "str", "spd", "speed", "exp", "level", "lvl",
        "stamina", "mana", "health", "power", "stat", "stats",
        "gauge", "pleasure", "affection", "love", "favor", "intimacy", "energy", "rate", "multiplier"
    )
    private val economyTokens = setOf(
        "gold", "coin", "coins", "money", "cash", "wallet", "gem", "gems", "diamond", "crystal",
        "yen", "okane", "shojikin", "kane", "fund", "funds", "credit", "credits",
        "point", "points", "pt", "pts", "medal", "medals", "ticket", "tickets", "chip", "chips",
        "balance", "bank", "salary", "wage", "pay", "income", "earning", "earnings",
        "price", "cost", "shop", "drop", "loot", "reward", "bonus", "item",
        "items", "potion", "weapon", "armor", "currency", "stock", "qty"
    )
    private val eventTokens = setOf(
        "switch", "switches", "flag", "flags", "event", "events", "quest",
        "quests", "mission", "stage", "chapter", "unlock", "unlocked", "open", "opened",
        "clear", "cleared", "complete", "completed", "achieve", "achieved", "achievement",
        "story", "scene", "route", "ending", "gallery", "trigger", "phase"
    )

    fun categorize(displayName: String, pathKey: String, defaultCategory: String): String {
        val tokens = tokenize("$displayName $pathKey")
        return when {
            tokens.any { it in statTokens } -> CAT_STATS
            tokens.any { it in economyTokens } -> CAT_ECONOMY
            tokens.any { it in eventTokens } -> CAT_EVENTS
            else -> defaultCategory
        }
    }

    internal fun tokenize(raw: String): Set<String> {
        val camelSplit = raw.replace(camelBoundaryRegex, " ").lowercase()
        return camelSplit.split(splitNonAlnumRegex)
            .filter { it.isNotEmpty() }
            .toSet()
    }
}

private object InspectorFilter {
    val noiseTerms = listOf(
        "system.", "unityengine", "mono.", "google", "firebase", "admob",
        "billing", "purchase", "license", "iap", "receipt", "analytics",
        "tmpro", "landroid/", "landroidx/", "ljava/", "ljavax/",
        "lkotlin/", "lkotlinx/", "lcom/google/", "lcom/android/",
        "lorg/apache/", "ldalvik/", "lorg/godotengine/",
        "compat", "colorstatelist", "fragment", "lifecycle", "accessibility",
        "eventloop", "workitem", "egl_", "iana_", "base64", "action_",
        "category_", "call_type_", "int_max_", "low_power", "extra_speed",
        "currency_symbol", "androidx", "android_", "material", "coroutine",
        "recyclerview", "constraintlayout", "godotactivity", "drop_",
        "event_boundary", "event_cancel", "event_end", "event_start"
    )
    private val cleanSymbolRegex = Regex("""^[A-Za-z_][A-Za-z0-9_./;-]{2,79}$""")

    val statKeywords = setOf(
        "hp", "mp", "atk", "attack", "def", "defense", "dmg", "damage",
        "crit", "exp", "level", "stamina", "mana", "health", "power", "stat", "speed"
    )
    val economyKeywords = setOf(
        "gold", "coin", "money", "gem", "price", "cost", "shop", "drop",
        "loot", "reward", "item", "weapon", "armor", "currency", "inventory"
    )
    val eventKeywords = setOf(
        "switch", "flag", "event", "quest", "mission", "stage", "chapter",
        "unlock", "story", "scene", "ending", "gallery", "trigger", "dialogue"
    )
    val actorSaveKeywords = setOf(
        "player", "hero", "enemy", "boss", "skill", "save", "character", "party", "unit"
    )

    fun isNoise(symbol: String): Boolean {
        val lower = symbol.lowercase()
        if (symbol.length < 3 || symbol.length > 80) return true
        if (!cleanSymbolRegex.matches(symbol)) return true
        if (lower.endsWith(".java") || lower.endsWith(".kt") || lower.endsWith(".xml") || lower.endsWith(".so")) return true
        return noiseTerms.any { lower.contains(it) }
    }

    fun classifySymbol(symbol: String): String? {
        if (isNoise(symbol)) return null
        val tokens = GameplaySmartCategorizer.tokenize(symbol)
        return when {
            tokens.any { it in statKeywords } -> "Chỉ số & Chiến đấu"
            tokens.any { it in economyKeywords } -> "Tiền & Vật phẩm"
            tokens.any { it in eventKeywords } -> "Event / Quest / Switch"
            tokens.any { it in actorSaveKeywords } -> "Nhân vật & Save"
            else -> null
        }
    }
}

/**
 * Read-only inspector for Unity IL2CPP `global-metadata.dat` string pools.
 * Extracts gameplay symbol hints (HP, Gold, Quest, Save, etc.) into `EventNode`s
 * without modifying any binary executable.
 */
object UnityMetadataInspector {
    private const val MAX_FILE_BYTES = 32L * 1024 * 1024
    private const val METADATA_MAGIC = 0xFAB11BAF.toInt()

    fun inspect(metadataFile: File, maxSymbols: Int = 60): List<EventNode> {
        if (!metadataFile.isFile || metadataFile.length() < 32 || metadataFile.length() > MAX_FILE_BYTES) {
            return emptyList()
        }
        val bytes = runCatching { metadataFile.readBytes() }.getOrNull() ?: return emptyList()
        if (bytes.size < 32) return emptyList()

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val sanity = buf.getInt(0)
        val version = buf.getInt(4)
        if (sanity != METADATA_MAGIC || version < 16) return emptyList()

        val stringOffset = buf.getInt(24)
        val stringSize = buf.getInt(28)
        if (stringOffset < 32 || stringSize <= 0) return emptyList()
        val stringEnd = stringOffset.toLong() + stringSize.toLong()
        if (stringEnd > bytes.size.toLong()) return emptyList()

        val buckets = linkedMapOf<String, LinkedHashSet<String>>(
            "Chỉ số & Chiến đấu" to LinkedHashSet(),
            "Tiền & Vật phẩm" to LinkedHashSet(),
            "Event / Quest / Switch" to LinkedHashSet(),
            "Nhân vật & Save" to LinkedHashSet()
        )

        var totalCollected = 0
        var pos = stringOffset
        val endInt = stringEnd.toInt()
        while (pos < endInt && totalCollected < maxSymbols) {
            var zero = pos
            while (zero < endInt && bytes[zero] != 0.toByte()) {
                zero++
            }
            val len = zero - pos
            if (len in 3..96) {
                val str = String(bytes, pos, len, Charsets.UTF_8)
                if (str.all { it in '\u0020'..'\u007E' }) {
                    val bucketName = InspectorFilter.classifySymbol(str)
                    if (bucketName != null) {
                        val set = buckets[bucketName]!!
                        if (set.size < 18 && set.add(str)) {
                            totalCollected++
                        }
                    }
                }
            }
            pos = zero + 1
        }

        val nodes = mutableListOf<EventNode>()
        var idx = 1
        for ((groupLabel, symbols) in buckets) {
            if (symbols.isEmpty()) continue
            nodes += EventNode(
                id = "unity_meta_${idx}",
                projectId = "",
                sourceFile = "global-metadata.dat",
                mapOrSectionName = "Unity Metadata",
                eventId = idx,
                eventName = groupLabel,
                pageIndex = 0,
                commandIndex = idx,
                commandCode = 0,
                commandType = EventCommandType.SCRIPT_CALL,
                rawSummary = symbols.joinToString(", ")
            )
            idx++
        }
        return nodes
    }
}

/**
 * Read-only inspector for Android Dalvik `.dex` string pools (`string_ids`).
 */
object DexSymbolInspector {
    private const val MAX_FILE_BYTES = 32L * 1024 * 1024
    private const val MAX_STRINGS = 250_000

    fun inspect(dexFile: File, maxSymbols: Int = 60): List<EventNode> {
        if (!dexFile.isFile || dexFile.length() < 112 || dexFile.length() > MAX_FILE_BYTES) {
            return emptyList()
        }
        val bytes = runCatching { dexFile.readBytes() }.getOrNull() ?: return emptyList()
        if (bytes.size < 112) return emptyList()
        if (bytes[0] != 'd'.code.toByte() ||
            bytes[1] != 'e'.code.toByte() ||
            bytes[2] != 'x'.code.toByte() ||
            bytes[3] != '\n'.code.toByte()
        ) {
            return emptyList()
        }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val stringIdsSize = buf.getInt(0x38)
        val stringIdsOff = buf.getInt(0x3C)
        if (stringIdsSize <= 0 || stringIdsSize > MAX_STRINGS || stringIdsOff < 112) return emptyList()
        val tableEnd = stringIdsOff.toLong() + stringIdsSize.toLong() * 4L
        if (tableEnd > bytes.size.toLong()) return emptyList()

        val buckets = linkedMapOf<String, LinkedHashSet<String>>(
            "Chỉ số & Chiến đấu" to LinkedHashSet(),
            "Tiền & Vật phẩm" to LinkedHashSet(),
            "Event / Quest / Switch" to LinkedHashSet(),
            "Nhân vật & Save" to LinkedHashSet()
        )

        var totalCollected = 0
        for (i in 0 until stringIdsSize) {
            if (totalCollected >= maxSymbols) break
            val dataOff = buf.getInt(stringIdsOff + i * 4)
            if (dataOff < 0 || dataOff >= bytes.size) continue

            var p = dataOff
            // Skip ULEB128 utf16_size (up to 5 bytes)
            var ulebCount = 0
            while (p < bytes.size && ulebCount < 5) {
                val b = bytes[p++].toInt() and 0xFF
                ulebCount++
                if ((b and 0x80) == 0) break
            }
            if (p >= bytes.size) continue

            var end = p
            val limit = minOf(bytes.size, p + 256)
            while (end < limit && bytes[end] != 0.toByte()) {
                end++
            }
            val byteLen = end - p
            if (byteLen in 3..96) {
                val str = String(bytes, p, byteLen, Charsets.UTF_8)
                val bucketName = InspectorFilter.classifySymbol(str)
                if (bucketName != null) {
                    val set = buckets[bucketName]!!
                    if (set.size < 18 && set.add(str)) {
                        totalCollected++
                    }
                }
            }
        }

        val nodes = mutableListOf<EventNode>()
        var idx = 1
        for ((groupLabel, symbols) in buckets) {
            if (symbols.isEmpty()) continue
            nodes += EventNode(
                id = "dex_${dexFile.nameWithoutExtension}_$idx",
                projectId = "",
                sourceFile = dexFile.name,
                mapOrSectionName = "DEX Inspector",
                eventId = idx,
                eventName = groupLabel,
                pageIndex = 0,
                commandIndex = idx,
                commandCode = 0,
                commandType = EventCommandType.SCRIPT_CALL,
                rawSummary = symbols.joinToString(", ")
            )
            idx++
        }
        return nodes
    }
}

/**
 * Read-only scanner for embedded JSON/config ASCII blocks inside binary Unity `.assets` files.
 */
object UnityEmbeddedAssetsScanner {
    private const val MAX_FILE_BYTES = 16L * 1024 * 1024
    private val keyHintRegex = Regex("""["']?(hp|atk|gold|price|damage|quest|event|switch)["']?\s*[:=]""", RegexOption.IGNORE_CASE)

    fun scanBinaryAssetsForJsonBlocks(assetsFile: File): EventNode? {
        if (!assetsFile.isFile || assetsFile.length() == 0L || assetsFile.length() > MAX_FILE_BYTES) {
            return null
        }
        val bytes = runCatching { assetsFile.readBytes() }.getOrNull() ?: return null
        val foundHints = LinkedHashSet<String>()
        val runBuf = StringBuilder()

        fun flushRun() {
            if (runBuf.length >= 24) {
                val text = runBuf.toString()
                if (text.contains('{') || text.contains(':') || text.contains('=')) {
                    for (m in keyHintRegex.findAll(text)) {
                        if (foundHints.size < 12) {
                            foundHints.add(m.groupValues[1].lowercase())
                        }
                    }
                }
            }
            runBuf.clear()
        }

        for (b in bytes) {
            val ch = b.toInt() and 0xFF
            if (ch in 0x20..0x7E) {
                runBuf.append(ch.toChar())
                if (runBuf.length > 4096) flushRun()
            } else {
                flushRun()
                if (foundHints.size >= 12) break
            }
        }
        flushRun()

        if (foundHints.isEmpty()) return null
        return EventNode(
            id = "unity_asset_${assetsFile.name}",
            projectId = "",
            sourceFile = assetsFile.name,
            mapOrSectionName = "Unity Assets",
            eventId = 1,
            eventName = "Dữ liệu nhúng trong ${assetsFile.name}",
            pageIndex = 0,
            commandIndex = 1,
            commandCode = 0,
            commandType = EventCommandType.DATABASE_RECORD,
            rawSummary = "Phát hiện bảng/key nhúng (${foundHints.joinToString(", ")}) trong ${assetsFile.name} — có thể cần trích xuất AssetBundle/TextAsset."
        )
    }
}
