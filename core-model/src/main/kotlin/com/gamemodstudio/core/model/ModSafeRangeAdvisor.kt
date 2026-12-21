package com.gamemodstudio.core.model

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

enum class RangeStatus {
    SAFE,
    CAUTION,
    DANGER,
    INVALID
}

data class SafeNumericRange(
    val minRecommended: Double,
    val maxRecommended: Double,
    val minHard: Double,
    val maxHard: Double,
    val isInteger: Boolean,
    val categoryHint: String,
    val safeRangeLabel: String
)

data class RangeAssessment(
    val status: RangeStatus,
    val message: String,
    val clampedSafeValue: String?,
    val range: SafeNumericRange
)

/**
 * Shared safe-range advisor used across both static Value Modder (Event & Mod) and
 * Universal Save Editor so players can immediately see recommended Min–Max limits
 * and get real-time warnings + 1-tap safe clamping before causing integer overflow,
 * divide-by-zero, or out-of-bounds crashes.
 */
object ModSafeRangeAdvisor {

    private const val INT32_SAFE_HARD_MAX = 2_000_000_000.0
    private const val DEFAULT_RECOMMENDED_MAX = 999_999.0

    private val camelRegex = Regex("""(?<=[a-z])(?=[A-Z])""")
    private val nonAlnumRegex = Regex("""[^a-z0-9]+""")

    private val priceTokens = setOf("price", "cost", "販売価格", "価格")
    private val unlockReqTokens = setOf("unlockreq", "req", "requirement")
    private val moneyTokens = setOf(
        "money", "gold", "coin", "coins", "cash", "wallet", "gem", "gems", "diamond",
        "yen", "okane", "shojikin", "kane", "fund", "funds", "credit", "credits",
        "point", "points", "pt", "pts", "medal", "medals", "ticket", "tickets", "chip", "chips",
        "balance", "bank", "salary", "wage", "pay", "income", "earning", "earnings",
        "reward", "currency", "所持金", "取得金額", "金額"
    )
    private val ratioTokens = setOf(
        "speed", "spd", "rate", "fill", "multiplier", "mult", "chance", "prob",
        "probability", "ratio", "percent", "pct", "scale", "factor",
        "命中率", "回避率", "クリティカル", "入手率"
    )
    private val thresholdTokens = setOf("gaugethreshold", "threshold", "限界値")
    private val levelDayTokens = setOf("level", "lvl", "day", "days", "stage", "chapter", "rank", "tier", "floor", "レベル", "限界レベル")
    private val nonZeroStatTokens = setOf(
        "hp", "health", "maxhp", "mp", "maxmp", "sp", "stamina", "energy",
        "atk", "attack", "def", "defense", "dmg", "damage", "power",
        "effect", "effectbonus", "effectbonus1", "effectbonus2", "bonus", "boost", "duration",
        "最大hp", "最大sp", "hp回復", "sp回復", "回復", "精力", "最大精力", "行動力", "最大行動力",
        "攻撃力", "基本攻撃力", "防御力", "基本防御力", "敏捷性", "取得経験値", "経験値",
        "信頼度", "妹信頼度", "好感度", "感度", "妹感度", "機嫌", "妹機嫌", "快感", "妹快感",
        "スタミナ", "スタミナ消費", "体力", "最大所持数"
    )

    fun suggestRange(
        name: String,
        pathKey: String = "",
        category: String = "",
        dataType: ValueDataType,
        originalValue: String
    ): SafeNumericRange {
        val isInt = dataType == ValueDataType.INT
        val orig = originalValue.trim().toDoubleOrNull() ?: 0.0
        val tokens = tokenize("$name $pathKey $category")
        val rawLower = "$name $pathKey $category".lowercase()

        val isPrice = tokens.any { it in priceTokens } || rawLower.contains("販売価格") || rawLower.contains("価格")
        val isUnlockReq = tokens.contains("unlockreq") || (tokens.contains("unlock") && tokens.any { it in unlockReqTokens })
        val isMoney = !isPrice && (tokens.any { it in moneyTokens } || rawLower.contains("所持金") || rawLower.contains("取得金額"))
        val isThreshold = tokens.any { it in thresholdTokens } || rawLower.contains("限界値")
        val isRatio = tokens.any { it in ratioTokens } || (!isInt && orig > 0.0 && orig <= 10.0) ||
            rawLower.contains("命中率") || rawLower.contains("回避率") || rawLower.contains("入手率")
        val isLevelOrDay = tokens.any { it in levelDayTokens } || rawLower.contains("レベル")
        val isNonZeroStat = tokens.any { it in nonZeroStatTokens } ||
            listOf("精力", "行動力", "攻撃", "防御", "経験値", "回復", "信頼", "感度", "機嫌", "快感", "スタミナ", "体力").any { rawLower.contains(it) }

        val (minRec, maxRec, minHard, maxHard, hint) = when {
            isPrice -> RangeSpec(
                minRec = 1.0,
                maxRec = max(orig, 1.0).coerceAtMost(DEFAULT_RECOMMENDED_MAX),
                minHard = 1.0,
                maxHard = DEFAULT_RECOMMENDED_MAX,
                hint = "Giá Shop (nên đặt 1, tránh 0 hoặc số âm)"
            )

            isUnlockReq -> RangeSpec(
                minRec = 0.0,
                maxRec = max(orig, 1.0).coerceAtMost(DEFAULT_RECOMMENDED_MAX),
                minHard = 0.0,
                maxHard = DEFAULT_RECOMMENDED_MAX,
                hint = "Điều kiện mở khóa (nên giảm về 0 hoặc 1)"
            )

            isThreshold -> RangeSpec(
                minRec = 1.0,
                maxRec = max(orig, 100.0).coerceAtMost(DEFAULT_RECOMMENDED_MAX),
                minHard = 1.0,
                maxHard = DEFAULT_RECOMMENDED_MAX,
                hint = "Ngưỡng thanh đo (giảm về 1–10 để lên nhanh, tránh 0)"
            )

            isMoney -> RangeSpec(
                minRec = 0.0,
                maxRec = max(orig, DEFAULT_RECOMMENDED_MAX).coerceAtMost(99_999_999.0),
                minHard = 0.0,
                maxHard = INT32_SAFE_HARD_MAX,
                hint = "Tiền / Điểm (an toàn tới 999.999, tránh vượt 2 tỷ)"
            )

            isRatio -> {
                val minR = if (orig > 0.0) (if (isInt) 1.0 else 0.1) else 0.0
                val maxR = max(orig * 10.0, 10.0).coerceAtMost(1_000.0)
                RangeSpec(
                    minRec = minR,
                    maxRec = maxR,
                    minHard = if (orig > 0.0) (if (isInt) 1.0 else 0.01) else 0.0,
                    maxHard = 10_000.0,
                    hint = "Tốc độ / Tỷ lệ (tránh 0 gây chia cho 0)"
                )
            }

            isLevelOrDay -> {
                val minR = if (orig > 0.0) 1.0 else 0.0
                val maxR = max(orig * 2.0, 99.0).coerceAtMost(999.0)
                RangeSpec(
                    minRec = minR,
                    maxRec = maxR,
                    minHard = minR,
                    maxHard = 9_999.0,
                    hint = "Cấp độ / Ngày / Màn (tăng vừa phải để tránh vượt bảng)"
                )
            }

            isNonZeroStat -> {
                val minR = if (orig > 0.0) 1.0 else 0.0
                val maxR = max(orig * 20.0, 9_999.0).coerceAtMost(DEFAULT_RECOMMENDED_MAX)
                RangeSpec(
                    minRec = minR,
                    maxRec = maxR,
                    minHard = minR,
                    maxHard = 99_999_999.0,
                    hint = "Chỉ số / Hiệu ứng (nên giữ trong khoảng gợi ý)"
                )
            }

            else -> {
                val minR = if (orig < 0.0) orig * 2.0 else 0.0
                val maxR = max(abs(orig) * 20.0, 9_999.0).coerceAtMost(DEFAULT_RECOMMENDED_MAX)
                RangeSpec(
                    minRec = minR,
                    maxRec = maxR,
                    minHard = if (orig < 0.0) -INT32_SAFE_HARD_MAX else 0.0,
                    maxHard = INT32_SAFE_HARD_MAX,
                    hint = "Biến số (giữ trong giới hạn int32 để tránh crash)"
                )
            }
        }

        val label = "${formatDisplay(minRec, isInt)} – ${formatDisplay(maxRec, isInt)}"
        return SafeNumericRange(
            minRecommended = minRec,
            maxRecommended = maxRec,
            minHard = minHard,
            maxHard = maxHard,
            isInteger = isInt,
            categoryHint = hint,
            safeRangeLabel = label
        )
    }

    fun evaluateInput(
        input: String,
        name: String,
        pathKey: String = "",
        category: String = "",
        dataType: ValueDataType,
        originalValue: String
    ): RangeAssessment {
        val range = suggestRange(name, pathKey, category, dataType, originalValue)
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            return RangeAssessment(
                status = RangeStatus.INVALID,
                message = "Giá trị đang trống — sẽ giữ nguyên gốc ($originalValue) hoặc bấm Kẹp an toàn.",
                clampedSafeValue = originalValue.trim().ifEmpty { formatRaw(range.minRecommended, range.isInteger) },
                range = range
            )
        }

        val parsed = trimmed.toDoubleOrNull()
        if (parsed == null || parsed.isNaN() || parsed.isInfinite()) {
            return RangeAssessment(
                status = RangeStatus.INVALID,
                message = "Không phải số hợp lệ — vui lòng chỉ nhập chữ số.",
                clampedSafeValue = originalValue.trim().ifEmpty { formatRaw(range.minRecommended, range.isInteger) },
                range = range
            )
        }

        if (range.isInteger && trimmed.contains('.')) {
            val rounded = parsed.coerceIn(range.minRecommended, range.maxRecommended).roundToLong().toString()
            return RangeAssessment(
                status = RangeStatus.INVALID,
                message = "Biến này yêu cầu số nguyên (không dùng dấu thập phân).",
                clampedSafeValue = rounded,
                range = range
            )
        }

        // Hard overflow / underflow / divide-by-zero checks -> DANGER
        if (range.isInteger && (parsed > INT32_SAFE_HARD_MAX || parsed < -INT32_SAFE_HARD_MAX)) {
            val clamped = formatRaw(parsed.coerceIn(range.minRecommended, range.maxRecommended), true)
            return RangeAssessment(
                status = RangeStatus.DANGER,
                message = "Nguy cơ tràn kiểu số int32 (> 2 tỷ) gây văng game hoặc biến thành số âm!",
                clampedSafeValue = clamped,
                range = range
            )
        }

        if (parsed < range.minHard) {
            val clamped = formatRaw(range.minRecommended, range.isInteger)
            val reason = when {
                parsed < 0.0 -> "Số âm có thể làm hỏng logic hoặc văng game!"
                else -> "Giá trị 0 có nguy cơ lỗi chia cho 0 hoặc ẩn vật phẩm trong game!"
            }
            return RangeAssessment(
                status = RangeStatus.DANGER,
                message = reason,
                clampedSafeValue = clamped,
                range = range
            )
        }

        if (parsed > range.maxHard) {
            val clamped = formatRaw(range.maxRecommended, range.isInteger)
            return RangeAssessment(
                status = RangeStatus.DANGER,
                message = "Vượt quá giới hạn an toàn tối đa (${formatDisplay(range.maxHard, range.isInteger)}) — dễ crash hoặc treo game!",
                clampedSafeValue = clamped,
                range = range
            )
        }

        // Soft recommended bounds -> CAUTION
        if (parsed < range.minRecommended || parsed > range.maxRecommended) {
            val clamped = formatRaw(parsed.coerceIn(range.minRecommended, range.maxRecommended), range.isInteger)
            val msg = if (parsed > range.maxRecommended) {
                "Vượt mức khuyên dùng (${range.safeRangeLabel}) — có thể làm lệch cân bằng hoặc treo vòng lặp."
            } else {
                "Thấp hơn mức khuyên dùng (${range.safeRangeLabel})."
            }
            return RangeAssessment(
                status = RangeStatus.CAUTION,
                message = msg,
                clampedSafeValue = clamped,
                range = range
            )
        }

        return RangeAssessment(
            status = RangeStatus.SAFE,
            message = "Trong ngưỡng an toàn (${range.safeRangeLabel}).",
            clampedSafeValue = null,
            range = range
        )
    }

    fun clampStepDelta(
        currentValue: String,
        delta: Double,
        range: SafeNumericRange
    ): String? {
        val cur = currentValue.trim().toDoubleOrNull() ?: return null
        val target = min(max(cur + delta, range.minRecommended), range.maxRecommended)
        return formatRaw(target, range.isInteger)
    }

    fun clampMultiply(
        currentValue: String,
        factor: Double,
        range: SafeNumericRange
    ): String? {
        val cur = currentValue.trim().toDoubleOrNull() ?: return null
        val target = min(max(cur * factor, range.minRecommended), range.maxRecommended)
        return formatRaw(target, range.isInteger)
    }

    fun formatRaw(value: Double, isInteger: Boolean): String {
        if (isInteger) return value.roundToLong().toString()
        val formatted = String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
        return if (formatted == "-0") "0" else formatted
    }

    fun formatDisplay(value: Double, isInteger: Boolean): String {
        val symbols = DecimalFormatSymbols(Locale.US).apply {
            groupingSeparator = '.'
            decimalSeparator = ','
        }
        return if (isInteger) {
            DecimalFormat("#,###", symbols).format(value.roundToLong())
        } else {
            val raw = formatRaw(value, false)
            if (raw.contains('.')) raw.replace('.', ',') else DecimalFormat("#,###", symbols).format(value.roundToLong())
        }
    }

    private fun tokenize(raw: String): Set<String> {
        val split = raw.replace(camelRegex, " ").lowercase()
        return split.split(nonAlnumRegex).filter { it.isNotEmpty() }.toSet()
    }

    private data class RangeSpec(
        val minRec: Double,
        val maxRec: Double,
        val minHard: Double,
        val maxHard: Double,
        val hint: String
    )
}
