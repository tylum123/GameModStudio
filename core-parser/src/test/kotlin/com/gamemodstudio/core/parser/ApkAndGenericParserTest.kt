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

class ApkAndGenericParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesApkWithStringsXmlAndEmbeddedRpgMakerAssets() = runTest {
        val apkFile = tempFolder.newFile("sample_game.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("<manifest package=\"com.demo.game\"/>".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("res/values/strings.xml"))
            zos.write("""<resources><string name="app_name">Dungeon Quest</string></resources>""".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/www/data/System.json"))
            zos.write("""{"gameTitle":"Dungeon Quest MV"}""".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/www/data/Items.json"))
            zos.write("""[null, {"id":1, "name":"Mana Herb", "description":"Restores MP.", "price": 80}]""".toByteArray())
            zos.closeEntry()
        }

        val result = ApkArchiveParser().parse("p_apk", apkFile)

        assertEquals(GameEngine.ANDROID_APK, result.engine)
        assertTrue(result.translations.any { it.originalText == "Dungeon Quest" && it.jsonOrBinaryPath.startsWith("res/") })
        assertTrue(result.translations.any { it.originalText == "Dungeon Quest MV" && it.jsonOrBinaryPath.startsWith("assets/") })
        assertTrue(result.translations.any { it.originalText == "Mana Herb" })
        val price = result.values.first { it.displayName.contains("Mana Herb") }
        assertEquals("80", price.originalValue)
        assertTrue(price.pathKey.startsWith("assets/www/data/"))
    }

    @Test
    fun parsesApkGenericConfigsJsXmlAndSkipsBinaryXml() = runTest {
        val apkFile = tempFolder.newFile("config_game.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            // Compiled Binary AndroidManifest.xml (starts with 0x03 0x00 0x08 0x00)
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x10, 0x00, 0x00, 0x00))
            zos.closeEntry()

            // Compiled binary XML in res/layout/main.xml should be skipped cleanly
            zos.putNextEntry(ZipEntry("res/layout/main.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x20, 0x00, 0x00, 0x00))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("res/values/integers.xml"))
            zos.write(
                """
                <resources>
                    <integer name="max_hp">999</integer>
                    <bool name="god_mode">false</bool>
                </resources>
                """.trimIndent().toByteArray()
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/config/stats.json"))
            zos.write("""{"hero":{"atk":120,"crit":0.25}}""".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/scripts/balance.js"))
            zos.write(
                """
                const startGold = 5000;
                const config = {
                    dropRate: 2.5,
                    debugMode: false
                };
                """.trimIndent().toByteArray()
            )
            zos.closeEntry()
        }

        val result = ApkArchiveParser().parse("p_cfg", apkFile)

        assertEquals(GameEngine.ANDROID_APK, result.engine)
        assertEquals("999", result.values.first { it.pathKey == "res/values/integers.xml::xml_int=max_hp" }.originalValue)
        assertEquals("false", result.values.first { it.pathKey == "res/values/integers.xml::xml_bool=god_mode" }.originalValue)
        assertEquals("120", result.values.first { it.pathKey == "assets/config/stats.json::hero.atk" }.originalValue)
        assertEquals("5000", result.values.first { it.displayName == "startGold" && it.pathKey.startsWith("assets/scripts/balance.js::") }.originalValue)
        assertEquals("2.5", result.values.first { it.displayName == "dropRate" }.originalValue)
        assertTrue(result.events.any { it.sourceFile == "APK Inspector" })
    }

    @Test
    fun generatesApkInspectorAndGuidanceForUnityIl2cppApk() = runTest {
        val apkFile = tempFolder.newFile("unity_game.apk")
        ZipOutputStream(apkFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00, 0x08, 0x00, 0x00, 0x00))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libil2cpp.so"))
            zos.write(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/bin/Data/Managed/Metadata/global-metadata.dat"))
            zos.write(byteArrayOf(0xAF.toByte(), 0x1B, 0xB1.toByte(), 0xFA.toByte()))
            zos.closeEntry()
        }

        val result = ApkArchiveParser().parse("p_unity", apkFile)

        assertEquals(GameEngine.ANDROID_APK, result.engine)
        assertTrue(result.events.any { it.sourceFile == "APK Inspector" && it.rawSummary.contains("Unity IL2CPP") })
        assertTrue(result.events.any { it.sourceFile == "APK Inspector" && it.rawSummary.contains("arm64-v8a") })
        assertTrue(result.warnings.any { it.contains("Unity IL2CPP") && it.contains("File APK/Game") })
    }

    @Test
    fun parsesGenericJsonLuaCsvAndIniScripts() = runTest {
        val dir = tempFolder.newFolder("generic_scripts")
        File(dir, "balance.lua").writeText(
            """
            local config = {
                hero_name = "Knight",
                base_hp = 1200,
                god_mode = false,
            }
            """.trimIndent()
        )
        File(dir, "items.json").writeText("""{"potion": {"title": "Red Potion", "cost": 50}}""")

        val result = GenericScriptParser().parse("p_gen", dir)

        assertEquals(GameEngine.GENERIC_SCRIPT, result.engine)
        assertTrue(result.translations.any { it.originalText == "Knight" })
        assertTrue(result.translations.any { it.originalText == "Red Potion" })
        val hp = result.values.first { it.displayName == "base_hp" }
        assertEquals(ValueDataType.INT, hp.dataType)
        assertEquals("1200", hp.originalValue)
        assertEquals(GameplaySmartCategorizer.CAT_STATS, hp.category)
        val god = result.values.first { it.displayName == "god_mode" }
        assertEquals(ValueDataType.BOOLEAN, god.dataType)
    }

    @Test
    fun categorizesSmartGameplayBucketsAndParsesTextBytesFiles() = runTest {
        assertEquals(
            GameplaySmartCategorizer.CAT_STATS,
            GameplaySmartCategorizer.categorize("max_hp", "stats.json::hero.max_hp", "JsonValues")
        )
        assertEquals(
            GameplaySmartCategorizer.CAT_ECONOMY,
            GameplaySmartCategorizer.categorize("shopPrice", "items.json::shopPrice", "JsonValues")
        )
        assertEquals(
            GameplaySmartCategorizer.CAT_EVENTS,
            GameplaySmartCategorizer.categorize("quest_switch", "flags.ini::quest_switch", "ConfigValues")
        )

        val dir = tempFolder.newFolder("unity_bytes_dir")
        val tables = File(dir, "assets/tables").apply { mkdirs() }
        File(tables, "heroes.bytes").writeText("""{"knight":{"name":"Sir Arthur","atk":185,"gold":900,"quest_switch":true}}""")
        File(tables, "mesh_binary.bytes").writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04))

        val result = GenericScriptParser().parse("p_bytes", dir)
        assertTrue(result.translations.any { it.originalText == "Sir Arthur" })
        val atk = result.values.first { it.displayName == "atk" }
        assertEquals("185", atk.originalValue)
        assertEquals(GameplaySmartCategorizer.CAT_STATS, atk.category)
        val gold = result.values.first { it.displayName == "gold" }
        assertEquals(GameplaySmartCategorizer.CAT_ECONOMY, gold.category)
        val qSwitch = result.values.first { it.displayName == "quest_switch" }
        assertEquals(GameplaySmartCategorizer.CAT_EVENTS, qSwitch.category)
    }

    @Test
    fun inspectsSyntheticUnityMetadataAndDexStringPoolsReadOnly() {
        // 1. Synthetic global-metadata.dat with stringOffset=64
        val metaStrings = listOf(
            "UnityEngine.GameObject",
            "Firebase.Analytics",
            "PlayerStats_GetMaxHp",
            "Shop_GoldBalance",
            "Quest_ClearSwitch"
        ).joinToString("\u0000") + "\u0000"
        val metaStrBytes = metaStrings.toByteArray(Charsets.UTF_8)
        val metaBuf = ByteBuffer.allocate(64 + metaStrBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        metaBuf.putInt(0, 0xFAB11BAF.toInt())
        metaBuf.putInt(4, 29)
        metaBuf.putInt(24, 64)
        metaBuf.putInt(28, metaStrBytes.size)
        metaBuf.position(64)
        metaBuf.put(metaStrBytes)
        val metaFile = tempFolder.newFile("global-metadata.dat")
        metaFile.writeBytes(metaBuf.array())

        val metaNodes = UnityMetadataInspector.inspect(metaFile)
        val metaCombined = metaNodes.joinToString("\n") { "${it.eventName}: ${it.rawSummary}" }
        assertTrue(metaCombined.contains("PlayerStats_GetMaxHp"))
        assertTrue(metaCombined.contains("Shop_GoldBalance"))
        assertTrue(metaCombined.contains("Quest_ClearSwitch"))
        assertTrue(!metaCombined.contains("UnityEngine.GameObject"))
        assertTrue(!metaCombined.contains("Firebase.Analytics"))

        // 2. Synthetic classes.dex with string_ids_size at 0x38 and string_ids_off at 0x3C
        val dexStrings = listOf(
            "Ljava/lang/Object;",
            "Landroid/app/Activity;",
            "getPlayerAttackDamage",
            "addCoinReward",
            "unlockStoryEvent"
        )
        val headerSize = 112
        val stringIdsOff = headerSize
        val stringDataBase = stringIdsOff + dexStrings.size * 4
        val dataOut = ByteArrayOutputStream()
        val offsets = IntArray(dexStrings.size)
        dexStrings.forEachIndexed { i, s ->
            offsets[i] = stringDataBase + dataOut.size()
            dataOut.write(s.length) // ULEB128 < 128
            dataOut.write(s.toByteArray(Charsets.UTF_8))
            dataOut.write(0)
        }
        val dataBytes = dataOut.toByteArray()
        val dexBuf = ByteBuffer.allocate(stringDataBase + dataBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        dexBuf.put("dex\n035\u0000".toByteArray(Charsets.US_ASCII))
        dexBuf.putInt(0x38, dexStrings.size)
        dexBuf.putInt(0x3C, stringIdsOff)
        offsets.forEachIndexed { i, off -> dexBuf.putInt(stringIdsOff + i * 4, off) }
        dexBuf.position(stringDataBase)
        dexBuf.put(dataBytes)
        val dexFile = tempFolder.newFile("classes.dex")
        dexFile.writeBytes(dexBuf.array())

        val dexNodes = DexSymbolInspector.inspect(dexFile)
        val dexCombined = dexNodes.joinToString("\n") { "${it.eventName}: ${it.rawSummary}" }
        assertTrue(dexCombined.contains("getPlayerAttackDamage"))
        assertTrue(dexCombined.contains("addCoinReward"))
        assertTrue(dexCombined.contains("unlockStoryEvent"))
        assertTrue(!dexCombined.contains("Ljava/lang/Object;"))
        assertTrue(!dexCombined.contains("Landroid/app/Activity;"))
    }
}
