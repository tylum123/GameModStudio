package com.gamemodstudio.feature.modder

import com.gamemodstudio.core.model.GameValueRecord

/**
 * Batch modifier operations for MTool-style value modding (e.g., multiply HP/Gold/EXP, toggle Switches).
 */
interface ValueModdingEngine {
    fun applyMultiplier(records: List<GameValueRecord>, factor: Double): List<GameValueRecord>
    fun overrideValue(record: GameValueRecord, newValue: String): GameValueRecord
}
