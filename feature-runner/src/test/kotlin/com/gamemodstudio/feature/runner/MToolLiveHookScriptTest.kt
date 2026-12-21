package com.gamemodstudio.feature.runner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MToolLiveHookScriptTest {

    @Test
    fun hookScriptExposesFullLiveMToolApisWithoutPolling() {
        val script = MToolLiveHookScript.generate(initialLiveTranslate = true)

        // Zero-polling guarantee preserved
        assertFalse("Must not use setInterval polling", script.contains("setInterval("))

        // Full official-MTool live APIs
        assertTrue(script.contains("getCapabilities"))
        assertTrue(script.contains("listVariables"))
        assertTrue(script.contains("captureVarSnapshot"))
        assertTrue(script.contains("toggleFreezeVariable"))
        assertTrue(script.contains("listSwitches"))
        assertTrue(script.contains("toggleFreezeSwitch"))
        assertTrue(script.contains("listCatalog"))
        assertTrue(script.contains("gainCatalogItem"))
        assertTrue(script.contains("listParty"))
        assertTrue(script.contains("setActorStat"))
        assertTrue(script.contains("setGodMode"))
        assertTrue(script.contains("setOneHitKill"))
        assertTrue(script.contains("saveAnywhere"))
        assertTrue(script.contains("listMaps"))
        assertTrue(script.contains("teleport"))
        assertTrue(script.contains("dispatchVirtualKey"))

        // Event-driven freeze hooks on RPG Maker prototypes
        assertTrue(script.contains("Game_Variables.prototype.setValue"))
        assertTrue(script.contains("Game_Switches.prototype.setValue"))
    }

    @Test
    fun hookScriptProvidesSafeNwJsAndNodeShimForPcRpgMakerPlugins() {
        val script = MToolLiveHookScript.generate(initialLiveTranslate = true)

        // Must shim PC-only NW.js/Node globals used by plugins like Wataridori_AddFileSystem & LL_ShutdownAlert
        assertTrue("Must define window.nw shim", script.contains("window.nw"))
        assertTrue("Must define removeAllListeners on nw window", script.contains("removeAllListeners"))
        assertTrue("Must define window.process.mainModule.filename", script.contains("mainModule"))
        assertTrue("Must define window.require shim", script.contains("window.require"))
        assertTrue("Must stub require('fs') existsSync/readdirSync", script.contains("existsSync") && script.contains("readdirSync"))
        assertTrue("Must stub require('path') dirname/join", script.contains("dirname"))
        // Critical invariant: force StorageManager.isLocalMode() -> false so MV/MZ saves use web storage instead of stub fs
        assertTrue("Must force StorageManager.isLocalMode to false", script.contains("StorageManager.isLocalMode"))
        // Performance invariant: auto-enable willReadFrequently on 2D canvases to eliminate Android WebView GPU readback stalls
        assertTrue("Must optimize Canvas2D getContext with willReadFrequently", script.contains("willReadFrequently"))
        // Speed multiplier invariant: MUST hook SceneManager.updateScene (never loop updateMain which multiplies requestUpdate/rAF exponentially!)
        assertTrue("Must hook SceneManager.updateScene for safe speed multiplier", script.contains("SceneManager.updateScene"))
        assertFalse("Must never override SceneManager.updateMain in a loop", script.contains("SceneManager.updateMain = function"))
        // Android audio invariant: override AudioManager.audioFileExt so PC MV games (.ogg/.rpgmvo) play on Android WebView
        assertTrue("Must patch AudioManager.audioFileExt for Android OGG/RPGMVO playback", script.contains("AudioManager.audioFileExt"))
        assertTrue("Must disable Html5Audio fallback for encrypted WebAudio", script.contains("AudioManager.shouldUseHtml5Audio"))
    }

    @Test
    fun codecUnwrapsDoubleEncodedWebViewJsonAndParsesCapabilities() {
        // Android WebView.evaluateJavascript wraps returned JS strings in double-quotes with escaped quotes
        val rawWebViewResult = "\"{\\\"isRpgMaker\\\":true,\\\"engineVersion\\\":\\\"MZ\\\",\\\"gold\\\":12500,\\\"speed\\\":2,\\\"noClip\\\":true,\\\"godMode\\\":true,\\\"oneHitKill\\\":false,\\\"liveTranslate\\\":true,\\\"dictSize\\\":350,\\\"frozenVarCount\\\":2,\\\"frozenSwitchCount\\\":1,\\\"varCount\\\":120,\\\"switchCount\\\":80,\\\"mapId\\\":4,\\\"playerX\\\":12,\\\"playerY\\\":9}\""

        val caps = MToolLiveCodec.parseCapabilities(rawWebViewResult)
        assertTrue(caps.isRpgMaker)
        assertEquals("MZ", caps.engineVersion)
        assertEquals(12500L, caps.gold)
        assertEquals(2, caps.speed)
        assertTrue(caps.noClip)
        assertTrue(caps.godMode)
        assertFalse(caps.oneHitKill)
        assertEquals(350, caps.dictSize)
        assertEquals(2, caps.frozenVarCount)
        assertEquals(1, caps.frozenSwitchCount)
        assertEquals(4, caps.mapId)
    }

    @Test
    fun codecParsesVariablesSwitchesItemsAndMaps() {
        val varsRaw = "\"[{\\\"id\\\":5,\\\"name\\\":\\\"Affection\\\",\\\"value\\\":\\\"42\\\",\\\"prevValue\\\":\\\"40\\\",\\\"changed\\\":true,\\\"frozen\\\":true}]\""
        val vars = MToolLiveCodec.parseVariables(varsRaw)
        assertEquals(1, vars.size)
        assertEquals(5, vars[0].id)
        assertEquals("Affection", vars[0].name)
        assertEquals("42", vars[0].value)
        assertEquals("40", vars[0].prevValue)
        assertTrue(vars[0].changed)
        assertTrue(vars[0].frozen)

        val switchesRaw = "\"[{\\\"id\\\":12,\\\"name\\\":\\\"Event_Unlocked\\\",\\\"value\\\":true,\\\"frozen\\\":false}]\""
        val switches = MToolLiveCodec.parseSwitches(switchesRaw)
        assertEquals(1, switches.size)
        assertEquals(12, switches[0].id)
        assertEquals("Event_Unlocked", switches[0].name)
        assertTrue(switches[0].value)
        assertFalse(switches[0].frozen)

        val itemsRaw = "\"[{\\\"id\\\":3,\\\"kind\\\":\\\"item\\\",\\\"name\\\":\\\"Potion\\\",\\\"owned\\\":5,\\\"price\\\":50}]\""
        val items = MToolLiveCodec.parseCatalogItems(itemsRaw)
        assertEquals(1, items.size)
        assertEquals("Potion", items[0].name)
        assertEquals(5, items[0].owned)

        val mapsRaw = "\"[{\\\"id\\\":7,\\\"name\\\":\\\"Town Square\\\"}]\""
        val maps = MToolLiveCodec.parseMaps(mapsRaw)
        assertEquals(1, maps.size)
        assertEquals(7, maps[0].id)
        assertEquals("Town Square", maps[0].name)
    }

    @Test
    fun codecHandlesNullAndEmptyWebViewResponsesGracefully() {
        assertFalse(MToolLiveCodec.parseCapabilities("null").isRpgMaker)
        assertTrue(MToolLiveCodec.parseVariables("null").isEmpty())
        assertTrue(MToolLiveCodec.parseSwitches("").isEmpty())
        assertTrue(MToolLiveCodec.parseCatalogItems("undefined").isEmpty())
        assertTrue(MToolLiveCodec.parseMaps("null").isEmpty())
        assertTrue(MToolLiveCodec.parseParty("null").isEmpty())
    }
}
