package com.gamemodstudio.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModSafeRangeAdvisorTest {

    @Test
    fun priceVariableRecommendsOneToOriginalAndFlagsZeroAsDanger() {
        val range = ModSafeRangeAdvisor.suggestRange(
            name = "BathSalt_100 • price",
            pathKey = "resources.assets::mb_i32@100:field=price",
            category = "UnityMonoBehaviour",
            dataType = ValueDataType.INT,
            originalValue = "500"
        )
        assertEquals(1.0, range.minRecommended, 0.001)
        assertEquals(500.0, range.maxRecommended, 0.001)
        assertTrue(range.safeRangeLabel.contains("1"))
        assertTrue(range.safeRangeLabel.contains("500"))

        val ok = ModSafeRangeAdvisor.evaluateInput("1", "BathSalt_100 • price", dataType = ValueDataType.INT, originalValue = "500")
        assertEquals(RangeStatus.SAFE, ok.status)

        val zero = ModSafeRangeAdvisor.evaluateInput("0", "BathSalt_100 • price", dataType = ValueDataType.INT, originalValue = "500")
        assertEquals(RangeStatus.DANGER, zero.status)
        assertEquals("1", zero.clampedSafeValue)

        val higher = ModSafeRangeAdvisor.evaluateInput("1500", "BathSalt_100 • price", dataType = ValueDataType.INT, originalValue = "500")
        assertEquals(RangeStatus.CAUTION, higher.status)
        assertEquals("500", higher.clampedSafeValue)
    }

    @Test
    fun moneyVariableFlagsInt32OverflowAndNegativeAsDanger() {
        val ok = ModSafeRangeAdvisor.evaluateInput("50000", "player.gold", dataType = ValueDataType.INT, originalValue = "250")
        assertEquals(RangeStatus.SAFE, ok.status)

        val caution = ModSafeRangeAdvisor.evaluateInput("5000000", "player.gold", dataType = ValueDataType.INT, originalValue = "250")
        assertEquals(RangeStatus.CAUTION, caution.status)
        assertEquals("999999", caution.clampedSafeValue)

        val overflow = ModSafeRangeAdvisor.evaluateInput("3000000000", "player.gold", dataType = ValueDataType.INT, originalValue = "250")
        assertEquals(RangeStatus.DANGER, overflow.status)
        assertEquals("999999", overflow.clampedSafeValue)
        assertTrue(overflow.message.contains("tràn", ignoreCase = true) || overflow.message.contains("int32", ignoreCase = true))

        val negative = ModSafeRangeAdvisor.evaluateInput("-50", "player.gold", dataType = ValueDataType.INT, originalValue = "250")
        assertEquals(RangeStatus.DANGER, negative.status)
        assertEquals("0", negative.clampedSafeValue)
    }

    @Test
    fun ratioAndSpeedDecimalFlagsZeroAsDivideByZeroDanger() {
        val ok = ModSafeRangeAdvisor.evaluateInput("2.5", "pleasureSpeed", dataType = ValueDataType.DOUBLE, originalValue = "0.5")
        assertEquals(RangeStatus.SAFE, ok.status)

        val zero = ModSafeRangeAdvisor.evaluateInput("0", "pleasureSpeed", dataType = ValueDataType.DOUBLE, originalValue = "0.5")
        assertEquals(RangeStatus.DANGER, zero.status)
        assertEquals("0.1", zero.clampedSafeValue)

        val huge = ModSafeRangeAdvisor.evaluateInput("500", "pleasureSpeed", dataType = ValueDataType.DOUBLE, originalValue = "0.5")
        assertEquals(RangeStatus.CAUTION, huge.status)
        assertEquals("10", huge.clampedSafeValue)
    }

    @Test
    fun unlockReqAllowsZeroAndWarnsWhenIncreased() {
        val zero = ModSafeRangeAdvisor.evaluateInput("0", "Ingredient_100 • unlockReq", dataType = ValueDataType.INT, originalValue = "30")
        assertEquals(RangeStatus.SAFE, zero.status)

        val increased = ModSafeRangeAdvisor.evaluateInput("100", "Ingredient_100 • unlockReq", dataType = ValueDataType.INT, originalValue = "30")
        assertEquals(RangeStatus.CAUTION, increased.status)
        assertEquals("30", increased.clampedSafeValue)
    }

    @Test
    fun levelVariableUsesConservativeUpperBound() {
        val ok = ModSafeRangeAdvisor.evaluateInput("20", "player.level", dataType = ValueDataType.INT, originalValue = "5")
        assertEquals(RangeStatus.SAFE, ok.status)

        val tooHigh = ModSafeRangeAdvisor.evaluateInput("500", "player.level", dataType = ValueDataType.INT, originalValue = "5")
        assertEquals(RangeStatus.CAUTION, tooHigh.status)
        assertEquals("99", tooHigh.clampedSafeValue)

        val zero = ModSafeRangeAdvisor.evaluateInput("0", "player.level", dataType = ValueDataType.INT, originalValue = "5")
        assertEquals(RangeStatus.DANGER, zero.status)
        assertEquals("1", zero.clampedSafeValue)
    }

    @Test
    fun nonNumericInputReturnsInvalidWithOriginalFallback() {
        val bad = ModSafeRangeAdvisor.evaluateInput("abc", "effectBonus", dataType = ValueDataType.INT, originalValue = "10")
        assertEquals(RangeStatus.INVALID, bad.status)
        assertEquals("10", bad.clampedSafeValue)
        assertNotNull(bad.message)
    }
}
