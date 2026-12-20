package com.gamemodstudio.feature.modder

import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.ValueDataType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DefaultValueModdingEngineTest {

    @Test
    fun multipliesNumericValuesLeavesBooleansUntouchedAndTracksDiffs() {
        val engine = DefaultValueModdingEngine()
        val records = listOf(
            GameValueRecord("v1", "p1", "Items", "Items.json", "[1].price", "Potion", ValueDataType.INT, "100"),
            GameValueRecord("v2", "p1", "Rates", "Skills.json", "[1].rate", "Crit", ValueDataType.DOUBLE, "1.5"),
            GameValueRecord("v3", "p1", "Switches", "System.json", "sw[1]", "Boss", ValueDataType.BOOLEAN, "false")
        )

        val multiplied = engine.applyMultiplier(records, 5.0)
        assertEquals("500", multiplied[0].moddedValue)
        assertEquals("7.5", multiplied[1].moddedValue)
        assertNull(multiplied[2].moddedValue)
        assertEquals(2, engine.computeDiffCount(multiplied))

        val toggled = engine.overrideValue(multiplied[2], "ON")
        assertEquals("true", toggled.moddedValue)

        val reverted = engine.overrideValue(multiplied[0], "100")
        assertNull(reverted.moddedValue)
    }
}
