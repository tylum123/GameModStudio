package com.gamemodstudio.feature.modder

import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.ValueDataType
import java.math.BigDecimal
import java.math.RoundingMode

class DefaultValueModdingEngine : ValueModdingEngine {

    override fun applyMultiplier(records: List<GameValueRecord>, factor: Double): List<GameValueRecord> {
        if (factor <= 0.0 || factor.isNaN() || factor.isInfinite()) return records
        return records.map { record ->
            val currentStr = record.moddedValue ?: record.originalValue
            when (record.dataType) {
                ValueDataType.INT -> {
                    val base = currentStr.toLongOrNull() ?: return@map record
                    val next = kotlin.math.round(base.toDouble() * factor).toLong().toString()
                    overrideValue(record, next)
                }
                ValueDataType.DOUBLE -> {
                    val base = currentStr.toDoubleOrNull() ?: return@map record
                    val next = BigDecimal.valueOf(base * factor)
                        .setScale(2, RoundingMode.HALF_UP)
                        .stripTrailingZeros()
                        .toPlainString()
                    overrideValue(record, next)
                }
                ValueDataType.BOOLEAN, ValueDataType.STRING -> record
            }
        }
    }

    override fun overrideValue(record: GameValueRecord, newValue: String): GameValueRecord {
        val cleaned = newValue.trim()
        val normalized = when (record.dataType) {
            ValueDataType.BOOLEAN -> when (cleaned.lowercase()) {
                "1", "true", "on" -> "true"
                "0", "false", "off" -> "false"
                else -> record.moddedValue ?: record.originalValue
            }
            else -> cleaned
        }
        return record.copy(
            moddedValue = if (normalized == record.originalValue) null else normalized
        )
    }

    fun resetToOriginal(record: GameValueRecord): GameValueRecord =
        record.copy(moddedValue = null)

    fun computeDiffCount(records: List<GameValueRecord>): Int =
        records.count { it.moddedValue != null && it.moddedValue != it.originalValue }
}
