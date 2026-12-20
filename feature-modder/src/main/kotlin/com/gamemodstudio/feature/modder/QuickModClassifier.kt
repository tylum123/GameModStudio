package com.gamemodstudio.feature.modder

import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.ValueDataType

enum class QuickModBucket(val title: String, val subtitle: String) {
    ECONOMY(
        title = "Tiền, Giá & Vật phẩm",
        subtitle = "Tiền, phần thưởng, giá bán shop, tỷ lệ rơi đồ"
    ),
    STATS(
        title = "Chỉ số, Thanh đo & Tốc độ",
        subtitle = "HP, ATK, EXP, thanh Gauge, thiện cảm, tốc độ"
    ),
    UNLOCKS(
        title = "Mở khóa, Event & Switch",
        subtitle = "Mở khóa nội dung, Gallery, cờ sự kiện, công tắc"
    )
}

enum class ModSafetyLevel(val label: String, val sortRank: Int) {
    SAFE("An toàn", 0),
    CAUTION("Cẩn thận", 1),
    RISKY("Rủi ro cao", 2)
}

data class QuickModItem(
    val record: GameValueRecord,
    val bucket: QuickModBucket,
    val friendlyTitle: String,
    val subtitle: String,
    val priority: Int,
    val safetyLevel: ModSafetyLevel = ModSafetyLevel.CAUTION,
    val safetyReason: String = ""
)

/**
 * Surfaces the highest-impact gameplay variables from any engine (Godot, RPG Maker,
 * Ren'Py, Wolf RPG, Generic JSON/XML) with clear Vietnamese labels and 3-tier safety
 * assessments so players know exactly which variables are safe to edit without crashing.
 */
object QuickModClassifier {

    const val PRESET_ADD_10K_MONEY = "ADD_10K_MONEY"
    const val PRESET_PRICE_TO_1 = "PRICE_TO_1"
    const val PRESET_STATS_X5 = "STATS_X5"
    const val PRESET_UNLOCK_ALL_ON = "UNLOCK_ALL_ON"

    private val camelRegex = Regex("""(?<=[a-z])(?=[A-Z])""")
    private val nonAlnumRegex = Regex("""[^a-z0-9]+""")

    private val moneyTokens = setOf(
        "money", "gold", "coin", "coins", "cash", "wallet", "gem", "gems", "diamond",
        "yen", "okane", "shojikin", "kane", "fund", "funds", "credit", "credits",
        "point", "points", "pt", "pts", "medal", "medals", "ticket", "tickets", "chip", "chips",
        "balance", "bank", "salary", "wage", "pay", "income", "earning", "earnings",
        "reward", "bonus", "currency"
    )
    private val priceTokens = setOf("price", "cost", "shop", "drop", "loot", "stock", "qty", "item", "items")
    private val statTokens = setOf(
        "hp", "mp", "sp", "atk", "attack", "def", "defense", "dmg", "damage", "exp", "level", "lvl",
        "gauge", "pleasure", "affection", "love", "bond", "trust", "favor", "intimacy",
        "speed", "spd", "rate", "fill", "multiplier",
        "stamina", "mana", "power", "health", "crit", "max", "day", "days", "energy"
    )
    private val safeStatTokens = setOf(
        "hp", "mp", "sp", "atk", "attack", "def", "defense", "dmg", "damage", "exp",
        "gauge", "pleasure", "affection", "love", "bond", "trust", "favor", "intimacy",
        "speed", "spd", "rate", "fill", "multiplier", "stamina", "mana", "power", "health", "crit", "energy"
    )
    private val explicitUnlockTokens = setOf(
        "unlock", "unlocked", "gallery", "cg", "achieve", "achievement", "ending", "dlc", "cheat"
    )
    private val unlockTokens = setOf(
        "unlock", "unlocked", "switch", "switches", "flag", "flags", "event", "events",
        "quest", "gallery", "cg", "ending", "route", "scene", "stage", "chapter",
        "clear", "cleared", "complete", "completed", "achieve", "achievement"
    )
    private val riskyStructuralTokens = setOf(
        "version", "format", "schema", "id", "uid", "index", "idx", "size", "len", "length",
        "count", "slot", "slots", "state", "phase", "mode", "type", "enum", "code", "err", "error",
        "width", "height", "port", "layer", "fps", "step", "stride", "offset", "align", "mask", "bit",
        "init", "initialized", "ready", "loaded", "loading", "paused", "running", "closed",
        "exiting", "destroyed", "valid", "active", "visible", "debug", "test", "hash", "seed",
        "key", "token", "path", "url", "timeout", "interval", "frame", "frames", "tick", "ticks",
        "alpha", "scale", "rotation", "anchor", "margin", "padding", "font", "color", "volume", "pitch", "bus"
    )
    private val safeRpgMakerCategories = setOf("actors", "items", "weapons", "armors", "enemies", "classes")

    fun isUnnamedBinaryConstant(record: GameValueRecord): Boolean {
        val lower = record.displayName.lowercase()
        return lower.contains(".const_int#") ||
            lower.contains(".const_float#") ||
            lower.contains(".const_bool#") ||
            lower.contains(".const#")
    }

    fun isMoneyLike(record: GameValueRecord): Boolean {
        val tokens = extractSemanticTokens(record)
        return tokens.any { it in moneyTokens }
    }

    fun isPriceLike(record: GameValueRecord): Boolean {
        val tokens = extractSemanticTokens(record)
        return tokens.any { it == "price" || it == "cost" }
    }

    fun isExplicitUnlockLike(record: GameValueRecord): Boolean {
        val tokens = extractSemanticTokens(record)
        return tokens.any { it in explicitUnlockTokens }
    }

    /**
     * Evaluates how safe a variable is to edit statically without risking startup crashes
     * or broken game logic.
     */
    fun assessSafety(record: GameValueRecord): Pair<ModSafetyLevel, String> {
        if (isUnnamedBinaryConstant(record)) {
            return ModSafetyLevel.RISKY to "Hằng số nhị phân không rõ tên — có thể là mã trạng thái hoặc chỉ mục mảng, dễ lỗi khi vào game."
        }
        val varNameTokens = extractVariableNameTokens(record)
        val tokens = extractSemanticTokens(record)
        val catLower = record.category.lowercase()
        val isBinaryGdc = record.pathKey.contains("::gd_bin_")

        val matchedRisky = varNameTokens.firstOrNull { it in riskyStructuralTokens }
        if (matchedRisky != null && !varNameTokens.any { it in moneyTokens || it in priceTokens || it in explicitUnlockTokens }) {
            return ModSafetyLevel.RISKY to "Biến kỹ thuật/cấu trúc ($matchedRisky) — sửa bừa có thể làm treo hoặc không vào được game."
        }

        if (catLower in safeRpgMakerCategories) {
            return ModSafetyLevel.SAFE to "Chỉ số/giá cơ sở dữ liệu RPG Maker — an toàn để chỉnh."
        }

        val hasMoneyOrPrice = tokens.any { it in moneyTokens || it == "price" || it == "cost" }
        val hasSafeStat = tokens.any { it in safeStatTokens }
        val hasExplicitUnlock = tokens.any { it in explicitUnlockTokens }

        return when {
            hasMoneyOrPrice -> ModSafetyLevel.SAFE to if (isBinaryGdc) {
                "Biến tiền/giá rõ tên trong script — an toàn (nên sửa vừa phải)."
            } else {
                "Biến tiền/giá vật phẩm rõ ràng — chỉnh thoải mái."
            }
            hasSafeStat -> ModSafetyLevel.SAFE to "Chỉ số gameplay/thanh đo/thiện cảm rõ tên — an toàn để chỉnh."
            hasExplicitUnlock && record.dataType == ValueDataType.BOOLEAN ->
                ModSafetyLevel.SAFE to "Cờ mở khóa nội dung/thành tựu rõ tên — an toàn để bật."
            tokens.any { it in unlockTokens || it == "day" || it == "days" || it == "level" || it == "lvl" || it == "max" } ||
                catLower.contains("autoload") || catLower == "switches" || catLower == "variables" ->
                ModSafetyLevel.CAUTION to "Ảnh hưởng tiến độ/sự kiện game — nên chỉnh từng biến một và kiểm tra."
            else ->
                ModSafetyLevel.RISKY to "Biến nội bộ chưa rõ vai trò — nên ưu tiên dùng Menu [MOD] nổi trong lúc chơi."
        }
    }

    fun classifySingle(record: GameValueRecord): QuickModItem? {
        val tokens = extractSemanticTokens(record)
        val catLower = record.category.lowercase()
        val (safetyLevel, safetyReason) = assessSafety(record)

        val bucket = when {
            tokens.any { it in moneyTokens || it in priceTokens } ||
                catLower.contains("tiền") || catLower == "items" -> QuickModBucket.ECONOMY
            tokens.any { it in unlockTokens } ||
                catLower.contains("event") || catLower == "switches" -> QuickModBucket.UNLOCKS
            tokens.any { it in statTokens } ||
                catLower.contains("chỉ số") || catLower.contains("autoload") ||
                catLower == "actors" || catLower == "enemies" || catLower == "variables" -> QuickModBucket.STATS
            else -> return null
        }

        val labelPrefix = buildFriendlyPrefix(tokens, record.dataType, bucket)
        val cleanName = record.displayName.take(48)
        val friendlyTitle = "$labelPrefix • $cleanName"
        val subtitle = "${record.sourceFile} (${record.category})"

        var priority = 10
        if (safetyLevel == ModSafetyLevel.SAFE) priority += 50
        else if (safetyLevel == ModSafetyLevel.CAUTION) priority += 20
        if (record.category.startsWith("★")) priority += 25
        if (catLower.contains("autoload") || record.sourceFile.contains("singleton", true)) priority += 20
        if (tokens.any { it in moneyTokens }) priority += 20
        if (tokens.any { it == "unlock" || it == "unlocked" || it == "affection" || it == "gauge" || it == "pleasure" }) priority += 18
        if (record.moddedValue != null && record.moddedValue != record.originalValue) priority += 15

        return QuickModItem(
            record = record,
            bucket = bucket,
            friendlyTitle = friendlyTitle,
            subtitle = subtitle,
            priority = priority,
            safetyLevel = safetyLevel,
            safetyReason = safetyReason
        )
    }

    fun extractQuickMods(allValues: List<GameValueRecord>, maxPerBucket: Int = 40): List<QuickModItem> {
        val classified = allValues.mapNotNull { classifySingle(it) }
        val grouped = classified.groupBy { it.bucket }
        return buildList {
            for (bucket in QuickModBucket.entries) {
                addAll(
                    grouped[bucket].orEmpty()
                        .sortedWith(
                            compareBy<QuickModItem> { it.safetyLevel.sortRank }
                                .thenByDescending { it.priority }
                                .thenBy { it.record.displayName }
                        )
                        .take(maxPerBucket)
                )
            }
        }
    }

    private fun extractVariableNameTokens(record: GameValueRecord): Set<String> {
        val raw = record.displayName
        val memberPart = when {
            raw.contains('[') && raw.contains(']') -> raw.substringAfter('[').substringBefore(']')
            raw.contains('.') -> raw.substringAfterLast('.')
            else -> raw
        }
        return tokenize(memberPart)
    }

    private fun extractSemanticTokens(record: GameValueRecord): Set<String> {
        val sub = record.pathKey.substringAfter("::", "")
            .replace(Regex("""gd_bin_(?:i32|i64|f32|f64|bool)@\d+"""), "")
        return tokenize("${record.displayName} $sub")
    }

    private fun buildFriendlyPrefix(
        tokens: Set<String>,
        dataType: ValueDataType,
        bucket: QuickModBucket
    ): String = when {
        tokens.any {
            it in setOf("money", "gold", "coin", "coins", "cash", "wallet", "yen", "okane", "shojikin", "kane", "fund", "funds", "credit", "credits", "balance", "bank", "salary", "wage", "pay", "income", "currency")
        } -> "Tiền tệ / Vàng"
        tokens.any { it in setOf("point", "points", "pt", "pts", "medal", "medals", "ticket", "tickets", "chip", "chips") } -> "Điểm / Xu / Vé"
        tokens.any { it == "price" || it == "cost" } -> "Giá vật phẩm"
        tokens.any { it == "reward" || it == "bonus" || it == "drop" || it == "loot" } -> "Phần thưởng / Rơi đồ"
        tokens.any { it == "gauge" || it == "pleasure" } -> "Thanh đo Gauge"
        tokens.any { it == "affection" || it == "love" || it == "bond" || it == "trust" || it == "favor" || it == "intimacy" } -> "Thiện cảm"
        tokens.any { it == "hp" || it == "health" } -> "Máu (HP)"
        tokens.any { it == "atk" || it == "attack" || it == "dmg" || it == "damage" } -> "Sát thương / ATK"
        tokens.any { it == "exp" || it == "level" || it == "lvl" } -> "Kinh nghiệm / Cấp"
        tokens.any { it == "speed" || it == "spd" || it == "rate" || it == "fill" || it == "multiplier" } -> "Tốc độ / Tỷ lệ"
        tokens.any { it == "day" || it == "days" } -> "Ngày / Tiến độ"
        tokens.any { it == "unlock" || it == "unlocked" || it == "gallery" || it == "cg" || it == "achieve" || it == "achievement" } -> "Mở khóa nội dung"
        tokens.any { it == "switch" || it == "switches" || it == "flag" } -> "Công tắc / Switch"
        tokens.any { it == "event" || it == "events" || it == "quest" } -> "Sự kiện / Quest"
        dataType == ValueDataType.BOOLEAN -> "Cờ Bật/Tắt"
        bucket == QuickModBucket.ECONOMY -> "Tài nguyên"
        bucket == QuickModBucket.STATS -> "Chỉ số"
        else -> "Mở khóa / Biến"
    }

    private fun tokenize(raw: String): Set<String> {
        val split = raw.replace(camelRegex, " ").lowercase()
        return split.split(nonAlnumRegex).filter { it.isNotEmpty() }.toSet()
    }
}
