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
    val safetyReason: String = "",
    val actionHint: String = ""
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
    private val nonAlnumRegex = Regex("""[^a-z0-9\u3040-\u30ff\u4e00-\u9fff]+""")

    private val moneyTokens = setOf(
        "money", "gold", "coin", "coins", "cash", "wallet", "gem", "gems", "diamond",
        "yen", "okane", "shojikin", "kane", "fund", "funds", "credit", "credits",
        "point", "points", "pt", "pts", "medal", "medals", "ticket", "tickets", "chip", "chips",
        "balance", "bank", "salary", "wage", "pay", "income", "earning", "earnings",
        "reward", "bonus", "currency", "所持金", "取得金額", "金額"
    )
    private val priceTokens = setOf("price", "cost", "shop", "drop", "loot", "stock", "qty", "item", "items", "販売価格", "価格")
    private val statTokens = setOf(
        "hp", "mp", "sp", "atk", "attack", "def", "defense", "dmg", "damage", "exp", "level", "lvl",
        "gauge", "pleasure", "affection", "love", "bond", "trust", "favor", "intimacy",
        "speed", "spd", "rate", "fill", "multiplier",
        "stamina", "mana", "power", "health", "crit", "max", "day", "days", "energy",
        "effect", "effectbonus", "effectbonus1", "effectbonus2", "bonus", "boost",
        "tieroruses", "uses", "duration", "gaugethreshold", "threshold", "leveltier", "heal", "recover",
        "最大hp", "最大sp", "hp回復", "sp回復", "回復", "精力", "最大精力", "行動力", "最大行動力",
        "攻撃力", "基本攻撃力", "防御力", "基本防御力", "精神攻撃", "精神防御", "敏捷性", "取得経験値", "経験値",
        "信頼度", "妹信頼度", "好感度", "感度", "妹感度", "機嫌", "妹機嫌", "快感", "妹快感",
        "スタミナ", "スタミナ消費", "体力", "睡眠深さ", "最大睡眠深さ", "入手率", "レベル", "限界レベル", "最大所持数", "限界値"
    )
    private val safeStatTokens = setOf(
        "hp", "mp", "sp", "atk", "attack", "def", "defense", "dmg", "damage", "exp",
        "gauge", "pleasure", "affection", "love", "bond", "trust", "favor", "intimacy",
        "speed", "spd", "rate", "fill", "multiplier", "stamina", "mana", "power", "health", "crit", "energy",
        "effect", "effectbonus", "effectbonus1", "effectbonus2", "bonus", "boost",
        "duration", "gaugethreshold", "threshold", "heal", "recover",
        "最大hp", "最大sp", "hp回復", "sp回復", "回復", "精力", "最大精力", "行動力", "最大行動力",
        "攻撃力", "基本攻撃力", "防御力", "基本防御力", "精神攻撃", "精神防御", "敏捷性", "取得経験値", "経験値",
        "信頼度", "妹信頼度", "好感度", "感度", "妹感度", "機嫌", "妹機嫌", "快感", "妹快感",
        "スタミナ", "スタミナ消費", "体力", "睡眠深さ", "最大睡眠深さ", "入手率", "最大所持数", "限界値"
    )
    private val explicitUnlockTokens = setOf(
        "unlock", "unlocked", "unlockreq", "gallery", "cg", "achieve", "achievement", "ending", "dlc", "cheat"
    )
    private val unlockTokens = setOf(
        "unlock", "unlocked", "unlockreq", "switch", "switches", "flag", "flags", "event", "events",
        "quest", "gallery", "cg", "ending", "route", "scene", "stage", "chapter",
        "clear", "cleared", "complete", "completed", "achieve", "achievement", "costume"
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
        return tokens.any { it == "price" || it == "cost" || it == "販売価格" || it == "価格" } ||
            record.displayName.contains("販売価格")
    }

    fun isExplicitUnlockLike(record: GameValueRecord): Boolean {
        val tokens = extractSemanticTokens(record)
        return tokens.any { it in explicitUnlockTokens }
    }

    /**
     * Evaluates how safe a variable is to edit statically without risking startup crashes
     * or broken game logic.
     */
    fun isNumericUnlockReq(record: GameValueRecord): Boolean {
        if (record.dataType != ValueDataType.INT) return false
        val tokens = extractSemanticTokens(record)
        return record.displayName.contains("unlockReq", ignoreCase = true) ||
            record.pathKey.contains("field=unlockReq", ignoreCase = true) ||
            ("unlock" in tokens && "req" in tokens)
    }

    fun isGaugeThresholdLike(record: GameValueRecord): Boolean {
        val tokens = extractSemanticTokens(record)
        return record.displayName.contains("gaugeThreshold", ignoreCase = true) ||
            record.pathKey.contains("field=gaugeThreshold", ignoreCase = true) ||
            "threshold" in tokens
    }

    fun isEffectBonusLike(record: GameValueRecord): Boolean {
        val tokens = extractSemanticTokens(record)
        return record.displayName.contains("effectBonus", ignoreCase = true) ||
            record.pathKey.contains("field=effectBonus", ignoreCase = true) ||
            ("effect" in tokens && "bonus" in tokens)
    }

    /**
     * Translates technical variable / ScriptableObject names into natural Vietnamese game terminology
     * so players immediately understand what each card modifies inside the game.
     */
    fun humanizeDisplayName(rawDisplayName: String): String {
        val parts = rawDisplayName.split("•").map { it.trim() }
        val objRaw = parts.firstOrNull().orEmpty()
        val fieldRaw = parts.getOrNull(1).orEmpty()

        // If an in-game title bracket `[...]` was attached (already translated to Vietnamese when available), surface it cleanly!
        val bracketMatch = Regex("""\[([^\]]+)]""").find(objRaw)
        val inGameTitle = bracketMatch?.groupValues?.get(1)?.trim()
        val cleanObjCode = objRaw.replace(Regex("""\s*\[[^\]]+]"""), "").trim()

        val friendlyObj = buildString {
            val translatedTitle = inGameTitle?.let { translateGameObjectCodeToVietnamese(it) }
            val translatedCode = translateGameObjectCodeToVietnamese(cleanObjCode)
            if (!translatedTitle.isNullOrBlank()) {
                append(translatedTitle)
                if (translatedCode != translatedTitle && translatedCode.isNotBlank()) {
                    append(" • ").append(translatedCode)
                }
            } else {
                append(translatedCode)
            }
        }

        val friendlyField = translateFieldNameToVietnamese(fieldRaw)
        return if (friendlyField.isNotBlank()) "$friendlyObj — $friendlyField" else friendlyObj
    }

    private fun translateGameObjectCodeToVietnamese(code: String): String {
        if (code.isBlank()) return code
        var text = code
        val replacements = listOf(
            Regex("""(?i)\bBathSalt_(\d+)_BS_\1\b""") to "Muối tắm #$1",
            Regex("""(?i)\bImportantItem_(\d+)_Item_\1\b""") to "Vật phẩm quan trọng #$1",
            Regex("""(?i)\bBathSalt\b""") to "Muối tắm",
            Regex("""(?i)\bImportantItem\b""") to "Vật phẩm quan trọng",
            Regex("""(?i)\bIngredient\b""") to "Nguyên liệu nấu ăn",
            Regex("""(?i)\bCostume\b""") to "Trang phục",
            Regex("""(?i)\bOsawariLevel\b""") to "Tương tác (Cấp)",
            Regex("""(?i)\bOsawari\b""") to "Tương tác",
            Regex("""(?i)\bHamburg\b""") to "Bít tết Hamburg",
            Regex("""(?i)\bHotCake\b""") to "Bánh kếp",
            Regex("""(?i)\bYShirt\b""") to "Áo sơ mi",
            Regex("""(?i)\bPanty_Red\b""") to "Đồ lót đỏ",
            Regex("""(?i)\bPanty_Blue\b""") to "Đồ lót xanh",
            Regex("""(?i)\bHadaka\b""") to "Mặc định đặc biệt",
            Regex("""(?i)\bDefault\b""") to "Mặc định",
            Regex("""(?i)\bWeapon\b""") to "Vũ khí",
            Regex("""(?i)\bArmor\b""") to "Áo giáp",
            Regex("""(?i)\bAccessory\b""") to "Phụ kiện",
            Regex("""(?i)\bSkill\b""") to "Kỹ năng",
            Regex("""(?i)\bEnemy\b""") to "Kẻ địch",
            Regex("""(?i)\bShop\b""") to "Cửa hàng",
            Regex("""(?i)\bQuest\b""") to "Nhiệm vụ",
            Regex("""(?i)\bCard\b""") to "Thẻ bài",
            Regex("""(?i)\bBS_(\d+)\b""") to "#$1",
            Regex("""(?i)\bItem_(\d+)\b""") to "#$1",
            Regex("""ネットショップ""") to "Cửa hàng Online",
            Regex("""ショップ""") to "Cửa hàng (Shop)",
            Regex("""アイテム""") to "Vật phẩm",
            Regex("""武器""") to "Vũ khí",
            Regex("""防具""") to "Áo giáp",
            Regex("""スキル""") to "Kỹ năng",
            Regex("""夜コマンド""") to "Lệnh ban đêm",
            Regex("""朝コマンド""") to "Lệnh buổi sáng",
            Regex("""昼コマンド""") to "Lệnh buổi trưa",
            Regex("""夕方""") to "Buổi chiều",
            Regex("""バイト""") to "Làm thêm",
            Regex("""仕事""") to "Công việc",
            Regex("""お風呂|風呂""") to "Nhà tắm",
            Regex("""料理|食事""") to "Nấu ăn / Ăn uống",
            Regex("""衣装|服装""") to "Trang phục",
            Regex("""下着""") to "Đồ lót",
            Regex("""部屋""") to "Phòng",
            Regex("""イベント""") to "Sự kiện",
            Regex("""フラグ""") to "Cờ sự kiện",
            Regex("""スイッチ""") to "Công tắc",
            Regex("""解禁|開放""") to "Mở khóa",
            Regex("""回数""") to "Số lần",
            Regex("""日数""") to "Số ngày",
            Regex("""時間""") to "Thời gian",
            Regex("""所持金""") to "Tiền (所持金)",
            Regex("""販売価格""") to "Giá bán Shop",
            Regex("""取得金額""") to "Tiền thưởng (Gold)",
            Regex("""取得経験値""") to "Kinh nghiệm nhận (EXP)",
            Regex("""妹信頼度""") to "Thiện cảm / Tin cậy",
            Regex("""信頼度""") to "Độ tin cậy / Thiện cảm",
            Regex("""好感度""") to "Độ thiện cảm",
            Regex("""親愛度""") to "Độ thân mật",
            Regex("""妹感度""") to "Độ nhạy",
            Regex("""妹機嫌""") to "Tâm trạng",
            Regex("""妹快感""") to "Khoái cảm",
            Regex("""スタミナ消費""") to "Tiêu hao thể lực",
            Regex("""体力""") to "Thể lực",
            Regex("""睡眠深さ""") to "Độ sâu giấc ngủ",
            Regex("""最大HP""") to "Máu tối đa (HP)",
            Regex("""最大SP""") to "SP tối đa",
            Regex("""HP回復""") to "Hồi máu (HP)",
            Regex("""SP回復""") to "Hồi SP",
            Regex("""基本攻撃力""") to "Tấn công cơ bản (ATK)",
            Regex("""基本防御力""") to "Phòng thủ cơ bản (DEF)",
            Regex("""攻撃力""") to "Tấn công (ATK)",
            Regex("""防御力""") to "Phòng thủ (DEF)",
            Regex("""精力""") to "Thể lực / Tinh lực",
            Regex("""行動力""") to "Điểm hành động (AP)"
        )
        for ((rx, vi) in replacements) {
            text = text.replace(rx, vi)
        }
        return text.replace('_', ' ').replace(Regex("""\s{2,}"""), " ").trim()
    }

    private fun translateFieldNameToVietnamese(field: String): String = when (field.lowercase()) {
        "" -> ""
        "price", "cost", "販売価格", "価格" -> "Giá Shop"
        "所持金" -> "Tiền tệ (所持金)"
        "取得金額" -> "Tiền thưởng (Gold)"
        "取得経験値" -> "Kinh nghiệm nhận (EXP)"
        "最大hp" -> "Máu tối đa (HP)"
        "最大sp" -> "SP tối đa"
        "hp回復" -> "Hồi máu (HP)"
        "sp回復" -> "Hồi SP"
        "攻撃力", "基本攻撃力" -> "Tấn công (ATK)"
        "防御力", "基本防御力" -> "Phòng thủ (DEF)"
        "effectbonus", "effectbonus1" -> "Điểm cộng hiệu ứng"
        "effectbonus2" -> "Điểm cộng hiệu ứng 2"
        "tieroruses" -> "Số lần dùng / Cấp hiệu lực"
        "unlockreq" -> "Điều kiện mở khóa (đặt 0 để mở sớm)"
        "gaugethreshold" -> "Ngưỡng thanh đo (giảm nhỏ để lên cấp nhanh)"
        "leveltier" -> "Cấp độ"
        else -> field
    }

    fun assessSafety(record: GameValueRecord): Pair<ModSafetyLevel, String> {
        if (isUnnamedBinaryConstant(record)) {
            return ModSafetyLevel.RISKY to "Hằng số nhị phân không rõ tên — có thể là mã trạng thái hoặc chỉ mục mảng, dễ lỗi khi vào game."
        }
        if (record.displayName.contains("tierOrUses", ignoreCase = true) ||
            record.pathKey.contains("field=tierOrUses", ignoreCase = true)
        ) {
            return ModSafetyLevel.RISKY to "Trường cấu trúc/enum cũ (tierOrUses) — có thể là độ dài mảng Unity, không nên sửa để tránh crash. Hãy bấm Quét biến để làm mới."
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

        val hasMoneyOrPrice = tokens.any { it in moneyTokens || it == "price" || it == "cost" || it == "販売価格" || it == "価格" }
        val hasSafeStat = tokens.any { it in safeStatTokens }
        val hasExplicitUnlock = tokens.any { it in explicitUnlockTokens }

        return when {
            hasMoneyOrPrice -> ModSafetyLevel.SAFE to if (isBinaryGdc) {
                "Biến tiền/giá rõ tên trong script — an toàn (nên sửa vừa phải)."
            } else {
                "Giá bán/tiền tệ rõ ràng — chỉnh về 1 để mua gần như miễn phí."
            }
            isGaugeThresholdLike(record) ->
                ModSafetyLevel.SAFE to "Ngưỡng điểm thanh đo/lên cấp — giảm nhỏ (vd: 5–10) để lên cấp cực nhanh, an toàn không crash."
            hasSafeStat ->
                ModSafetyLevel.SAFE to "Chỉ số hiệu ứng / nhân vật rõ ràng — tăng x5/x10 để lên điểm cực nhanh, an toàn."
            isNumericUnlockReq(record) ->
                ModSafetyLevel.SAFE to "Điều kiện mở khóa Shop — đặt về 0 để mở mua sớm ngay từ đầu game."
            hasExplicitUnlock && record.dataType == ValueDataType.BOOLEAN ->
                ModSafetyLevel.SAFE to "Cờ mở khóa nội dung/thành tựu rõ tên — an toàn để bật."
            tokens.any { it in unlockTokens || it == "day" || it == "days" || it == "level" || it == "lvl" || it == "max" } ||
                catLower.contains("autoload") || catLower == "switches" || catLower == "variables" ->
                ModSafetyLevel.CAUTION to "Ảnh hưởng tiến độ/sự kiện game — nên chỉnh từng biến một và kiểm tra."
            else ->
                ModSafetyLevel.RISKY to "Biến nội bộ chưa rõ vai trò — nên ưu tiên dùng biến An toàn."
        }
    }

    fun classifySingle(record: GameValueRecord): QuickModItem? {
        val tokens = extractSemanticTokens(record)
        val catLower = record.category.lowercase()
        val (safetyLevel, safetyReason) = assessSafety(record)

        val bucket = when {
            isNumericUnlockReq(record) -> QuickModBucket.UNLOCKS
            isGaugeThresholdLike(record) || isEffectBonusLike(record) -> QuickModBucket.STATS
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
        val humanized = humanizeDisplayName(record.displayName).take(78)
        val friendlyTitle = "$labelPrefix • $humanized"
        val subtitle = "${record.sourceFile} (${record.category})"
        val actionHint = buildActionHint(record, tokens)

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
            safetyReason = safetyReason,
            actionHint = actionHint
        )
    }

    /**
     * Generates a plain-Vietnamese direction-aware tip so players know IMMEDIATELY whether to
     * lower a value (cost/threshold/unlock requirement) or raise it (reward/stat/money).
     */
    fun buildActionHint(record: GameValueRecord, tokens: Set<String> = extractSemanticTokens(record)): String {
        val raw = record.displayName
        return when {
            raw.contains("(-=") || raw.contains("(- ") ->
                "Lệnh TRỪ (chi phí / tiêu hao) → Giảm về 0 hoặc 1 để mua/dùng gần như miễn phí."
            raw.contains("(+=") || raw.contains("(+ ") ->
                "Lệnh CỘNG (thưởng / tăng chỉ số) → Tăng số lên cao để nhận nhiều hơn mỗi lần kích hoạt."
            isPriceLike(record) ->
                "Giá bán Shop → Giảm về 1 để mua vật phẩm siêu rẻ."
            isNumericUnlockReq(record) ->
                "Điều kiện mở khóa → Đặt về 0 để mở mua/chơi sớm ngay từ đầu."
            isGaugeThresholdLike(record) ->
                "Ngưỡng đầy thanh đo → Giảm nhỏ (vd: 5–10) để lên cấp nhanh hơn."
            record.dataType == ValueDataType.BOOLEAN ->
                "Công tắc Bật/Tắt → Gạt ON để bật tính năng hoặc mở khóa sự kiện."
            raw.contains("(= ") ->
                "Gán giá trị trực tiếp → Đặt đúng mức bạn mong muốn trong vùng An toàn."
            tokens.any { it in moneyTokens } ->
                "Tiền tệ / phần thưởng → Tăng số lên để có nhiều tiền hơn."
            tokens.any { it in safeStatTokens } ->
                "Chỉ số nhân vật / hiệu ứng → Tăng x2–x5 để mạnh và lên điểm nhanh hơn."
            else ->
                "Biến sự kiện / tiến độ → Sửa nhẹ từng biến và kiểm tra lại trong game."
        }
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
            it in setOf("money", "gold", "coin", "coins", "cash", "wallet", "yen", "okane", "shojikin", "kane", "fund", "funds", "credit", "credits", "balance", "bank", "salary", "wage", "pay", "income", "currency", "所持金", "取得金額", "金額")
        } -> "Tiền tệ / Vàng"
        tokens.any { it in setOf("point", "points", "pt", "pts", "medal", "medals", "ticket", "tickets", "chip", "chips") } -> "Điểm / Xu / Vé"
        tokens.any { it == "price" || it == "cost" || it == "販売価格" || it == "価格" } -> "Giá Shop"
        tokens.any { it == "effectbonus" || it == "effectbonus1" || it == "effectbonus2" || it == "effect" || it == "bonus" || it == "boost" } -> "Hiệu ứng vật phẩm"
        tokens.any { it == "tieroruses" || it == "uses" || it == "duration" } -> "Số lần / Cấp hiệu lực"
        tokens.any { it == "gaugethreshold" || it == "threshold" || it == "限界値" } -> "Ngưỡng lên cấp"
        tokens.any { it == "unlockreq" } -> "Mở khóa Shop"
        tokens.any { it == "reward" || it == "drop" || it == "loot" || it == "入手率" } -> "Phần thưởng / Rơi đồ"
        tokens.any { it == "gauge" || it == "pleasure" || it == "快感" || it == "妹快感" } -> "Thanh đo Gauge"
        tokens.any { it == "affection" || it == "love" || it == "bond" || it == "trust" || it == "favor" || it == "intimacy" || it == "信頼度" || it == "妹信頼度" || it == "好感度" || it == "妹感度" || it == "感度" || it == "妹機嫌" || it == "機嫌" } -> "Thiện cảm"
        tokens.any { it == "hp" || it == "health" || it == "最大hp" || it == "hp回復" || it == "精力" || it == "最大精力" || it == "スタミナ" || it == "スタミナ消費" || it == "体力" } -> "Máu / Thể lực"
        tokens.any { it == "atk" || it == "attack" || it == "dmg" || it == "damage" || it == "攻撃力" || it == "基本攻撃力" } -> "Sát thương / ATK"
        tokens.any { it == "exp" || it == "level" || it == "lvl" || it == "取得経験値" || it == "経験値" || it == "レベル" || it == "限界レベル" } -> "Kinh nghiệm / Cấp"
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
