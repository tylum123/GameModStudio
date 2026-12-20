package com.gamemodstudio.core.parser

import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.ValueDataType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GodotParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesGodotProjectWithAutoloadClassCacheGdScriptsAndTres() = runTest {
        val dir = tempFolder.newFolder("godot_pc_game")
        File(dir, "project.godot").writeText(
            """
            [application]
            config/name="Mii Life Godot"

            [autoload]
            GameState="*res://singleton/game_state.gd"
            """.trimIndent()
        )
        val dotGodot = File(dir, ".godot").apply { mkdirs() }
        File(dotGodot, "global_script_class_cache.cfg").writeText(
            """
            list=[{
            "base": &"Node",
            "class": &"PleasureGauge",
            "path": "res://scene/common/pleasure_gauge.gd"
            }, {
            "base": &"RefCounted",
            "class": &"ItemCatalog",
            "path": "res://data/item_catalog.gd"
            }]
            """.trimIndent()
        )

        val singletonDir = File(dir, "singleton").apply { mkdirs() }
        File(singletonDir, "game_state.gd").writeText(
            """
            extends Node
            var money: int = 1000 # player money
            var affection: float = 10.0
            var day_count := 1
            """.trimIndent()
        )

        val commonDir = File(dir, "scene/common").apply { mkdirs() }
        File(commonDir, "pleasure_gauge.gd").writeText(
            """
            class_name PleasureGauge
            const MAX_GAUGE = 100.0
            @export var fill_rate: float = 1.5
            func add_gauge(amount: float) -> void:
            	pass
            """.trimIndent()
        )

        val dataDir = File(dir, "data").apply { mkdirs() }
        File(dataDir, "item_catalog.gd").writeText(
            """
            const ITEMS = {
            	"energy_drink": {
            		"name": "Energy Drink",
            		"price": 500,
            		"unlocked": true,
            	}
            }
            """.trimIndent()
        )

        val eventsDir = File(dataDir, "events").apply { mkdirs() }
        File(eventsDir, "event_table.gd").writeText(
            """
            const EVENTS = {
            	"ev_01": {
            		"unlocked": false,
            	}
            }
            """.trimIndent()
        )

        val uiDir = File(dir, "scene/ui").apply { mkdirs() }
        File(uiDir, "hud.tres").writeText(
            """
            [gd_resource type="Theme" format=3]
            [resource]
            title = "Main HUD"
            default_speed = 2.0
            """.trimIndent()
        )

        assertEquals(GameEngine.GODOT, EngineDetector().detect(dir))

        val result = CompositeGameParser().parseWorkspace("p_godot", dir)
        assertEquals(GameEngine.GODOT, result.engine)

        // Translations
        assertTrue(result.translations.any { it.originalText == "Mii Life Godot" })
        assertTrue(result.translations.any { it.originalText == "Energy Drink" })
        assertTrue(result.translations.any { it.originalText == "Main HUD" })

        // Autoload & ClassCache variables
        val money = result.values.first { it.displayName == "GameState.money" }
        assertEquals("1000", money.originalValue)
        assertEquals(ValueDataType.INT, money.dataType)

        val affection = result.values.first { it.displayName == "GameState.affection" }
        assertEquals(GameplaySmartCategorizer.CAT_STATS, affection.category)

        val dayCount = result.values.first { it.displayName == "GameState.day_count" }
        assertEquals("★ Godot Autoload", dayCount.category)

        val maxGauge = result.values.first { it.displayName == "PleasureGauge.MAX_GAUGE" }
        assertEquals("100.0", maxGauge.originalValue)
        assertEquals(ValueDataType.DOUBLE, maxGauge.dataType)

        val fillRate = result.values.first { it.displayName == "PleasureGauge.fill_rate" }
        assertEquals("1.5", fillRate.originalValue)

        val price = result.values.first { it.displayName.contains("price") && it.sourceFile == "item_catalog.gd" }
        assertEquals("500", price.originalValue)
        assertEquals(GameplaySmartCategorizer.CAT_ECONOMY, price.category)

        val unlocked = result.values.first { it.sourceFile == "event_table.gd" && it.displayName.contains("unlocked") }
        assertEquals("false", unlocked.originalValue)
        assertEquals(ValueDataType.BOOLEAN, unlocked.dataType)
        assertEquals(GameplaySmartCategorizer.CAT_EVENTS, unlocked.category)

        val hudSpeed = result.values.first { it.sourceFile == "hud.tres" && it.displayName.contains("default_speed") }
        assertEquals("2.0", hudSpeed.originalValue)

        // Events include Godot Autoload
        assertTrue(result.events.any { it.mapOrSectionName == "Godot Autoload" && it.eventName == "GameState" })
    }

    @Test
    fun parsesGodotAndroidApkWithAssetsPrefixAndInspector() = runTest {
        val apkFile = tempFolder.newFile("godot_game.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x08, 0x00, 0x00, 0x00))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libgodot_android.so"))
            zos.write(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/project.godot"))
            zos.write(
                """
                [autoload]
                Global="*res://singleton/global.gd"
                """.trimIndent().toByteArray()
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/singleton/global.gd"))
            zos.write("var money: int = 2500\n".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/data/item_catalog.gd"))
            zos.write("const ITEMS = {\n  \"name\": \"Milk\",\n  \"price\": 120,\n}\n".toByteArray())
            zos.closeEntry()
        }

        val result = ApkArchiveParser().parse("p_godot_apk", apkFile)
        assertEquals(GameEngine.ANDROID_APK, result.engine)

        val money = result.values.first { it.displayName == "Global.money" }
        assertTrue(money.pathKey.startsWith("assets/singleton/global.gd::gd_line="))
        assertEquals("2500", money.originalValue)

        val price = result.values.first { it.pathKey.startsWith("assets/data/item_catalog.gd::gd_dict=") }
        assertEquals("120", price.originalValue)
        assertEquals(GameplaySmartCategorizer.CAT_ECONOMY, price.category)

        assertTrue(result.translations.any { it.originalText == "Milk" && it.jsonOrBinaryPath.startsWith("assets/data/item_catalog.gd::") })
        assertTrue(result.events.any { it.sourceFile == "APK Inspector" && it.rawSummary.contains("Godot Engine") })
    }

    @Test
    fun parsesProjectBinaryOneLineGdDictGdcBytecodeAndFiltersKotlinNoise() = runTest {
        val apkDir = tempFolder.newFolder("godot_binary_apk")
        File(apkDir, "AndroidManifest.xml").writeText("<manifest/>")
        File(apkDir, "kotlin-tooling-metadata.json").writeText("""{"isHmppEnabled": true, "isKPMEnabled": false}""")

        val assets = File(apkDir, "assets").apply { mkdirs() }
        // 1. Synthetic project.binary (ECFG) with autoload/GameState -> *res://singleton/game_state.gd
        File(assets, "project.binary").writeBytes(buildSyntheticEcfg("autoload/GameState", "*res://singleton/game_state.gd"))

        // 2. 1-line GDScript dictionary in data/item_catalog.gd
        val dataDir = File(assets, "data").apply { mkdirs() }
        File(dataDir, "item_catalog.gd").writeText(
            """
            const ITEMS = [
            	{ "id": "drink", "name": "Energy Drink", "price": 500, "reward": 100, "unlocked": false },
            ]
            """.trimIndent()
        )

        // 3. Synthetic uncompressed Godot 3 .gdc (GDSC v13) containing INT=7777 and BOOL=false
        val singletonDir = File(assets, "singleton").apply { mkdirs() }
        File(singletonDir, "game_state.gdc").writeBytes(buildSyntheticGdcV3(7777, false))

        // 4. Synthetic Godot 4 Zstd-compressed .gdc (GDSC v101) with UTF-32 XOR 0xB6 identifiers,
        //    Vector2 constant (verifies non-scalar skip), INT/FLOAT/BOOL/STRING + token name correlation
        File(dataDir, "shop_data.gdc").writeBytes(buildSyntheticGdcV4Zstd())

        val result = ApkArchiveParser().parse("p_gbin", apkDir)

        // Kotlin build metadata noise MUST be filtered out
        assertTrue(result.values.none { it.sourceFile == "kotlin-tooling-metadata.json" })

        // project.binary autoload extracted (real ECFG header: count at offset 4)
        assertTrue(result.events.any { it.mapOrSectionName == "Godot Autoload" && it.eventName == "GameState" })

        // 1-line dict extracted all 3 numeric/bool keys AND string name
        assertEquals("500", result.values.first { it.pathKey.endsWith(":key=price") }.originalValue)
        assertEquals("100", result.values.first { it.pathKey.endsWith(":key=reward") }.originalValue)
        assertEquals("false", result.values.first { it.pathKey.endsWith(":key=unlocked") }.originalValue)
        assertTrue(result.translations.any { it.originalText == "Energy Drink" })

        // .gdc v3 uncompressed constants extracted with exact offsets
        val gdcInt = result.values.first { it.sourceFile == "game_state.gdc" && it.dataType == ValueDataType.INT }
        assertEquals("7777", gdcInt.originalValue)
        assertTrue(gdcInt.pathKey.contains("::gd_bin_i32@"))

        // .gdc v4 Zstd-compressed constants decoded AND correlated to real variable names!
        val zstdMoney = result.values.first { it.sourceFile == "shop_data.gdc" && it.displayName == "shop_data.money" }
        assertEquals("5000", zstdMoney.originalValue)
        assertEquals(GameplaySmartCategorizer.CAT_ECONOMY, zstdMoney.category)

        val zstdGauge = result.values.first { it.sourceFile == "shop_data.gdc" && it.displayName == "shop_data.MAX_GAUGE" }
        assertEquals("100.0", zstdGauge.originalValue)

        val zstdUnlock = result.values.first { it.sourceFile == "shop_data.gdc" && it.displayName == "shop_data.unlocked" }
        assertEquals("false", zstdUnlock.originalValue)
        assertEquals(GameplaySmartCategorizer.CAT_EVENTS, zstdUnlock.category)
        assertTrue(result.translations.any { it.sourceFile == "shop_data.gdc" && it.originalText == "Super Potion" })
        assertTrue(result.events.any { it.mapOrSectionName == "Godot Bytecode" && it.eventName.contains("Đã giải mã") })

        // In-place binary patch round-trip on BOTH v3 uncompressed AND v4 Zstd-compressed .gdc
        val subPath = gdcInt.pathKey.substringAfter("::")
        val patchedBytes = GodotParser.patchGdcBinaryBytes(
            File(singletonDir, "game_state.gdc").readBytes(),
            listOf(subPath to "99999")
        )
        File(singletonDir, "game_state.gdc").writeBytes(patchedBytes)

        val patchedV4Bytes = GodotParser.patchGdcBinaryBytes(
            File(dataDir, "shop_data.gdc").readBytes(),
            listOf(
                zstdMoney.pathKey.substringAfter("::") to "88888",
                zstdUnlock.pathKey.substringAfter("::") to "true"
            )
        )
        // Re-compressed with Zstd (decompressedSize > 0 at offset 8)
        assertTrue(ByteBuffer.wrap(patchedV4Bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(8) > 0)
        File(dataDir, "shop_data.gdc").writeBytes(patchedV4Bytes)

        val reparsed = ApkArchiveParser().parse("p_gbin2", apkDir)
        assertEquals("99999", reparsed.values.first { it.sourceFile == "game_state.gdc" && it.dataType == ValueDataType.INT }.originalValue)
        assertEquals("88888", reparsed.values.first { it.sourceFile == "shop_data.gdc" && it.displayName == "shop_data.money" }.originalValue)
        assertEquals("true", reparsed.values.first { it.sourceFile == "shop_data.gdc" && it.displayName == "shop_data.unlocked" }.originalValue)
    }

    private fun buildSyntheticEcfg(key: String, strVal: String): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeInt(v: Int) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        out.write("ECFG".toByteArray(Charsets.US_ASCII))
        writeInt(1) // count at offset 4 (real Godot ECFG format)
        val kBytes = key.toByteArray(Charsets.UTF_8)
        writeInt(kBytes.size)
        out.write(kBytes)
        val vBytes = strVal.toByteArray(Charsets.UTF_8)
        val pad = (4 - (vBytes.size % 4)) % 4
        val variantLen = 8 + vBytes.size + pad
        writeInt(variantLen)
        writeInt(4) // Variant.STRING
        writeInt(vBytes.size)
        out.write(vBytes)
        repeat(pad) { out.write(0) }
        return out.toByteArray()
    }

    private fun buildSyntheticGdcV4Zstd(): ByteArray {
        val payload = ByteArrayOutputStream()
        fun writeU32(v: Int) {
            payload.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        fun writeF32(v: Float) {
            payload.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array())
        }
        fun writeUtf32XorId(name: String) {
            writeU32(name.length)
            for (ch in name) {
                val cp = ch.code
                payload.write((cp and 0xFF) xor 0xB6)
                payload.write(((cp ushr 8) and 0xFF) xor 0xB6)
                payload.write(((cp ushr 16) and 0xFF) xor 0xB6)
                payload.write(((cp ushr 24) and 0xFF) xor 0xB6)
            }
        }
        fun writeToken4(type: Int, data: Int) {
            writeU32((type and 0x7F) or 0x80 or (data shl 8))
        }

        // 20-byte Godot 4 v101 payload header
        writeU32(3) // identifier_count
        writeU32(5) // constant_count
        writeU32(1) // token_line_count
        writeU32(1) // token_column_count
        writeU32(9) // token_count

        // Identifiers (UTF-32 LE XOR 0xB6)
        writeUtf32XorId("money")
        writeUtf32XorId("MAX_GAUGE")
        writeUtf32XorId("unlocked")

        // Constant 0: Vector2 (type=5, 8 bytes -> ensures non-scalar constants don't break parser!)
        writeU32(5)
        writeF32(1.0f)
        writeF32(2.0f)

        // Constant 1: INT = 5000
        writeU32(2)
        writeU32(5000)

        // Constant 2: FLOAT = 100.0
        writeU32(3)
        writeF32(100.0f)

        // Constant 3: BOOL = false
        writeU32(1)
        writeU32(0)

        // Constant 4: STRING = "Super Potion"
        writeU32(4)
        val sBytes = "Super Potion".toByteArray(Charsets.UTF_8)
        val pad = (4 - (sBytes.size % 4)) % 4
        writeU32(sBytes.size)
        payload.write(sBytes)
        repeat(pad) { payload.write(0) }

        // Line table (1 entry = 8 bytes) & Column table (1 entry = 8 bytes)
        writeU32(0); writeU32(1)
        writeU32(0); writeU32(1)

        // Token stream (9 tokens):
        // money = 5000
        writeToken4(2, 0); payload.write(45); writeToken4(3, 1)
        // MAX_GAUGE = 100.0
        writeToken4(2, 1); payload.write(45); writeToken4(3, 2)
        // unlocked = false
        writeToken4(2, 2); payload.write(45); writeToken4(3, 3)

        val rawPayload = payload.toByteArray()
        val compressed = ZstdCodec.compress(rawPayload)!!

        val out = ByteArrayOutputStream()
        out.write("GDSC".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(101).array())
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(rawPayload.size).array())
        out.write(compressed)
        return out.toByteArray()
    }

    private fun buildSyntheticGdcV3(intVal: Int, boolVal: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeInt(v: Int) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        out.write("GDSC".toByteArray(Charsets.US_ASCII))
        writeInt(13) // Godot 3 bytecode version
        writeInt(0) // identifierCount
        writeInt(2) // constantCount
        writeInt(0) // lineCount
        writeInt(0) // tokenCount
        // Constant 0: INT (type=2)
        writeInt(2)
        writeInt(intVal)
        // Constant 1: BOOL (type=1)
        writeInt(1)
        writeInt(if (boolVal) 1 else 0)
        return out.toByteArray()
    }
}
