package com.gamemodstudio.feature.runner

import fi.iki.elonen.NanoHTTPD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/**
 * TDD tests for WOLF WASM Live RAM Modding (MTool Live in WebView):
 * - Formal properties verified:
 *   1. State: WolfSysVarMetadata vectorSizes/moneyVarIndex/vars parsed accurately from SysDatabase.project
 *   2. Preconditions: missing/corrupt SysDatabase.project falls back safely without throwing
 *   3. Postconditions: 0-indexed WOLF variables & switches and RAM scan results decode cleanly via MToolLiveCodec
 *   4. Invariants: zero setInterval polling, 4-byte alignment & heap bounds guard, Browser Woditor index.html untouched
 */
class MToolWasmBridgeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesSysDatabaseProjectVectorSizesNamesMoneyAndSwitchHints() {
        val workspace = tempFolder.newFolder("wolf_game")
        val basicData = File(workspace, "Data/BasicData").apply { mkdirs() }
        val shiftJis = Charset.forName("MS932")

        val t14Vars = listOf(
            "初期変数",         // 0
            "マウス操作",       // 1 (switch hint)
            "ステータス表示",   // 2 (switch hint)
            "ネットショップ表示", // 3 (switch hint)
            "時",              // 4
            "分",              // 5
            "曜日",            // 6
            "所持金",          // 7 (money!)
            "妹信頼度",        // 8
            "経過日数"         // 9
        )
        val projectBytes = buildSyntheticSysProject(
            charset = shiftJis,
            t14RowNames = t14Vars,
            spareCounts = listOf(4, 7, 4, 1, 1, 1, 6, 1, 10)
        )
        File(basicData, "SysDatabase.project").writeBytes(projectBytes)

        val meta = WolfSysVarMetadataReader.extractFromWorkspace(workspace)
        assertEquals(listOf(10, 4, 7, 4, 1, 1, 1, 6, 1, 10), meta.vectorSizes)
        assertEquals(7, meta.moneyVarIndex)
        assertEquals(10, meta.vars.size)
        assertTrue("Money var should have Vietnamese hint: ${meta.vars[7].name}", meta.vars[7].name.contains("Tiền"))
        assertTrue("Shop display flag should be switch hint", meta.vars[3].isSwitchHint)
        assertTrue("Mouse flag should be switch hint", meta.vars[1].isSwitchHint)
        assertFalse("Money should not be switch hint", meta.vars[7].isSwitchHint)

        val json = WolfSysVarMetadataReader.toJson(meta)
        assertTrue(json.contains("\"vectorSizes\":[10,4,7,4,1,1,1,6,1,10]"))
        assertTrue(json.contains("\"moneyVarIndex\":7"))
    }

    @Test
    fun missingSysDatabaseProjectReturnsSafeEmptyMetadata() {
        val emptyDir = tempFolder.newFolder("empty_game")
        val meta = WolfSysVarMetadataReader.extractFromWorkspace(emptyDir)
        assertTrue(meta.vectorSizes.isEmpty())
        assertEquals(-1, meta.moneyVarIndex)
        assertTrue(meta.vars.isEmpty())
    }

    @Test
    fun wasmBridgeScriptExposesLiveVarsSwitchesAndRamScannerWithoutSetInterval() {
        val script = MToolWasmBridgeScript.generate()

        assertFalse("Must never use setInterval polling", script.contains("setInterval("))
        assertTrue(script.contains("__GMS_MOD__"))
        assertTrue(script.contains("getCapabilities"))
        assertTrue(script.contains("listVariables"))
        assertTrue(script.contains("setVariable"))
        assertTrue(script.contains("toggleFreezeVariable"))
        assertTrue(script.contains("captureVarSnapshot"))
        assertTrue(script.contains("listSwitches"))
        assertTrue(script.contains("setSwitch"))
        assertTrue(script.contains("toggleFreezeSwitch"))
        assertTrue(script.contains("setGold"))
        assertTrue(script.contains("reanchorWolf"))
        assertTrue(script.contains("ramScan"))
        assertTrue(script.contains("ramNarrow"))
        assertTrue(script.contains("ramReadAll"))
        assertTrue(script.contains("ramWrite"))
        assertTrue(script.contains("ramPin"))
        assertTrue(script.contains("ramUnpin"))
        assertTrue(script.contains("ramToggleFreeze"))
        assertTrue(script.contains("ramReset"))
        assertTrue("Must enforce 4-byte alignment check", script.contains("& 3"))
        assertTrue("Must fetch /__gms/wolf_meta.json", script.contains("/__gms/wolf_meta.json"))
        assertTrue("Must cache Int32Array view to avoid per-frame allocations", script.contains("__cachedHeapI32"))
    }

    @Test
    fun codecParsesZeroIndexedWolfVarsSwitchesWasmCapabilitiesAndRamScanResults() {
        val capsRaw = "\"{\\\"isRpgMaker\\\":false,\\\"supportsLiveVars\\\":true,\\\"supportsRamScan\\\":true,\\\"wolfAnchored\\\":true,\\\"engineVersion\\\":\\\"WOLF WASM\\\",\\\"gold\\\":951999,\\\"varCount\\\":302,\\\"switchCount\\\":85,\\\"frozenVarCount\\\":1,\\\"frozenSwitchCount\\\":2,\\\"ramCandidateCount\\\":4,\\\"ramPinnedCount\\\":1}\""
        val caps = MToolLiveCodec.parseCapabilities(capsRaw)
        assertFalse(caps.isRpgMaker)
        assertTrue(caps.supportsLiveVars)
        assertTrue(caps.supportsRamScan)
        assertTrue(caps.wolfAnchored)
        assertEquals("WOLF WASM", caps.engineVersion)
        assertEquals(951999L, caps.gold)
        assertEquals(302, caps.varCount)
        assertEquals(85, caps.switchCount)
        assertEquals(4, caps.ramCandidateCount)
        assertEquals(1, caps.ramPinnedCount)

        // 0-indexed WOLF variables & switches MUST be preserved!
        val varsRaw = "\"[{\\\"id\\\":0,\\\"name\\\":\\\"V#0 Init\\\",\\\"value\\\":\\\"1\\\",\\\"prevValue\\\":\\\"1\\\",\\\"changed\\\":false,\\\"frozen\\\":false},{\\\"id\\\":7,\\\"name\\\":\\\"Tiền (所持金)\\\",\\\"value\\\":\\\"951999\\\",\\\"prevValue\\\":\\\"950000\\\",\\\"changed\\\":true,\\\"frozen\\\":true}]\""
        val vars = MToolLiveCodec.parseVariables(varsRaw)
        assertEquals(2, vars.size)
        assertEquals(0, vars[0].id)
        assertEquals(7, vars[1].id)

        val switchesRaw = "\"[{\\\"id\\\":0,\\\"name\\\":\\\"Init Flag\\\",\\\"value\\\":true,\\\"frozen\\\":false}]\""
        val switches = MToolLiveCodec.parseSwitches(switchesRaw)
        assertEquals(1, switches.size)
        assertEquals(0, switches[0].id)
        assertTrue(switches[0].value)

        val ramRaw = "\"{\\\"total\\\":2,\\\"entries\\\":[{\\\"addr\\\":63692108,\\\"value\\\":951999,\\\"label\\\":\\\"Tiền\\\",\\\"pinned\\\":true,\\\"frozen\\\":true}]}\""
        val ram = MToolLiveCodec.parseRamScanResult(ramRaw)
        assertEquals(2, ram.total)
        assertEquals(1, ram.entries.size)
        assertEquals(63692108L, ram.entries[0].addr)
        assertEquals(951999, ram.entries[0].value)
        assertTrue(ram.entries[0].pinned)
        assertTrue(ram.entries[0].frozen)
    }

    @Test
    fun localServerServesWolfMetaJsonWithoutInjectingIntoIndexHtml() {
        val dir = tempFolder.newFolder("wolf_server_meta")
        File(dir, "index.html").writeText("<html><head></head><body>Woditor</body></html>")
        val server = LocalGameHttpServer(
            gameRootDir = dir,
            wolfMetaJsonProvider = { """{"vectorSizes":[302,4,7],"moneyVarIndex":7,"vars":[]}""" },
            enableHookInjection = false
        )
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        try {
            val base = server.baseUrl()
            val html = URL("$base/index.html").readText()
            assertFalse("WOLF index.html must remain untouched", html.contains("__gms/hook.js"))
            val meta = URL("$base/__gms/wolf_meta.json").readText()
            assertTrue(meta.contains("\"vectorSizes\":[302,4,7]"))
            assertTrue(meta.contains("\"moneyVarIndex\":7"))
        } finally {
            server.stop()
        }
    }

    private fun buildSyntheticSysProject(
        charset: Charset,
        t14RowNames: List<String>,
        spareCounts: List<Int>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeI32(v: Int) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
            out.write(b)
        }
        fun writeWolfStr(s: String) {
            val encoded = s.toByteArray(charset)
            writeI32(encoded.size + 1)
            out.write(encoded)
            out.write(0)
        }
        val totalTypes = 14 + 1 + spareCounts.size
        writeI32(totalTypes)
        for (t in 0 until totalTypes) {
            val rows = when {
                t == 14 -> t14RowNames
                t > 14 -> List(spareCounts[t - 15]) { "" }
                else -> List(2) { "Row$it" }
            }
            writeWolfStr(if (t == 14) "通常変数名" else "Type$t")
            writeI32(1) // fieldCount
            writeWolfStr("Name")
            writeI32(rows.size)
            rows.forEach { writeWolfStr(it) }
            writeWolfStr("") // desc
            writeI32(0) // fieldTypesCount
            writeI32(0) // fdescCount
            writeI32(0) // selStrCount
            writeI32(0) // selValCount
            writeI32(0) // initCount
        }
        return out.toByteArray()
    }
}
