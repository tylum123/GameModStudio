package com.gamemodstudio.feature.exporter

import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.TranslationStatus
import com.gamemodstudio.core.model.ValueDataType
import com.gamemodstudio.core.parser.ApkArchiveParser
import com.gamemodstudio.core.parser.RpgMakerParser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MToolAndFolderPatchTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportsAndImportsMToolManualTransFileCleanly() {
        val entries = listOf(
            TranslationEntry(
                id = "1",
                projectId = "p1",
                sourceFile = "Map001.json",
                jsonOrBinaryPath = "Map001.json::events[1].pages[0].list[1..1]",
                originalText = "こんにちは",
                translatedText = "Xin chào",
                status = TranslationStatus.REVIEWED
            ),
            TranslationEntry(
                id = "2",
                projectId = "p1",
                sourceFile = "Map001.json",
                jsonOrBinaryPath = "Map001.json::events[1].pages[0].list[2..2]",
                originalText = "Untranslated line",
                translatedText = null,
                status = TranslationStatus.UNTRANSLATED
            )
        )

        val outFile = tempFolder.newFile("ManualTransFile.json")
        val exportedCount = MToolManualTransExporter.exportManualTransJson(entries, outFile)
        assertEquals(1, exportedCount)

        val imported = MToolManualTransExporter.importManualTransJson(outFile)
        assertEquals(mapOf("こんにちは" to "Xin chào"), imported)
    }

    @Test
    fun patchesRpgMakerFolderAndInjectsVietnameseWordWrapWithoutTouchingOriginal() = runTest {
        val sourceGame = tempFolder.newFolder("pc_mz_source")
        val dataDir = File(sourceGame, "data").apply { mkdirs() }
        val jsDir = File(sourceGame, "js").apply { mkdirs() }
        File(jsDir, "rmmz_core.js").writeText("// core")
        File(jsDir, "plugins.js").writeText("""var ${'$'}plugins = [{"name":"Existing","status":true}];""")
        File(dataDir, "System.json").writeText("""{"gameTitle":"Original Title","currencyUnit":"G"}""")
        File(dataDir, "Map001.json").writeText(
            """
            {
              "events": [
                null,
                {
                  "id": 1,
                  "name": "NPC",
                  "pages": [
                    {
                      "list": [
                        {"code": 101, "indent": 0, "parameters": ["", 0, 0, 2, "Hero"]},
                        {"code": 401, "indent": 0, "parameters": ["Line 1"]},
                        {"code": 401, "indent": 0, "parameters": ["Line 2"]},
                        {"code": 102, "indent": 0, "parameters": [["Yes", "No"], 1, 0, 2, 0]},
                        {"code": 402, "indent": 0, "parameters": [0, "Yes"]},
                        {"code": 404, "indent": 0, "parameters": []},
                        {"code": 122, "indent": 0, "parameters": [1, 1, 0, 0, 10]}
                      ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        )
        File(dataDir, "Items.json").writeText("""[null, {"id": 1, "name": "Potion", "price": 100}]""")

        val parsed = RpgMakerParser().parse("p_mz", sourceGame)
        val patchedEntries = parsed.translations.map { entry ->
            when {
                entry.originalText == "Line 1\nLine 2" -> entry.copy(translatedText = "Dòng 1\nDòng 2")
                entry.originalText == "Yes" -> entry.copy(translatedText = "Đồng ý")
                entry.originalText == "Potion" -> entry.copy(translatedText = "Bình Máu")
                else -> entry
            }
        }
        val moddedValues = parsed.values.map { v ->
            when (v.pathKey) {
                "Items.json::[1].price" -> v.copy(moddedValue = "10")
                "Map001.json::events[1].pages[0].list[6].params[4]" -> v.copy(moddedValue = "999")
                else -> v
            }
        }

        val outputGame = tempFolder.newFolder("pc_mz_patched")
        val exporter = FolderPatchExporter()
        exporter.applyFolderPatchWithOptions(
            workspaceDir = sourceGame,
            entries = patchedEntries,
            moddedValues = moddedValues,
            outputDir = outputGame,
            injectVietnameseFont = true
        )

        // Original remains untouched
        assertTrue(File(sourceGame, "data/Items.json").readText().contains("\"price\": 100"))

        // Patched copy reflects translations, choices, 402 branch, modded values & Vietnamese plugin
        val reparsed = RpgMakerParser().parse("p_mz_out", outputGame)
        assertTrue(reparsed.translations.any { it.originalText == "Dòng 1\nDòng 2" })
        assertTrue(reparsed.translations.any { it.originalText == "Đồng ý" })
        assertTrue(reparsed.translations.any { it.originalText == "Bình Máu" })
        assertEquals("10", reparsed.values.first { it.pathKey == "Items.json::[1].price" }.originalValue)
        assertEquals("999", reparsed.values.first { it.pathKey == "Map001.json::events[1].pages[0].list[6].params[4]" }.originalValue)

        assertTrue(File(outputGame, "data/Map001.json").readText().contains("[0,\"Đồng ý\"]"))
        assertTrue(File(outputGame, "js/plugins/GMS_WordWrap.js").isFile)
        assertTrue(File(outputGame, "js/plugins.js").readText().contains("GMS_WordWrap"))
    }

    @Test
    fun patchesUnpackedApkWithEmbeddedRpgMakerAndGenericConfigs() = runTest {
        val unpackedSource = tempFolder.newFolder("apk_unpacked_src")
        File(unpackedSource, "AndroidManifest.xml").writeText("<manifest package=\"com.demo.apk\"/>")
        val resValues = File(unpackedSource, "res/values").apply { mkdirs() }
        File(resValues, "integers.xml").writeText("""<resources><integer name="max_hp">500</integer></resources>""")
        val mvData = File(unpackedSource, "assets/www/data").apply { mkdirs() }
        File(unpackedSource, "assets/www/js").apply { mkdirs() }
        File(mvData, "System.json").writeText("""{"gameTitle":"APK Demo"}""")
        File(mvData, "Items.json").writeText("""[null,{"id":1,"name":"Potion","price":100}]""")
        val cfgDir = File(unpackedSource, "assets/config").apply { mkdirs() }
        File(cfgDir, "stats.json").writeText("""{"hero":{"atk":50}}""")
        val scriptDir = File(unpackedSource, "assets/scripts").apply { mkdirs() }
        File(scriptDir, "balance.js").writeText("const startGold = 250;")
        val tablesDir = File(unpackedSource, "assets/tables").apply { mkdirs() }
        File(tablesDir, "heroes.bytes").writeText("""{"knight":{"atk":120}}""")

        val parsed = ApkArchiveParser().parse("p_apk", unpackedSource)
        val patchedEntries = parsed.translations.map { e ->
            if (e.originalText == "Potion") e.copy(translatedText = "Thuốc Hồi") else e
        }
        val moddedValues = parsed.values.map { v ->
            when {
                v.pathKey.endsWith("[1].price") -> v.copy(moddedValue = "5")
                v.pathKey == "assets/config/stats.json::hero.atk" -> v.copy(moddedValue = "999")
                v.pathKey == "assets/tables/heroes.bytes::knight.atk" -> v.copy(moddedValue = "777")
                v.pathKey.startsWith("assets/scripts/balance.js::") -> v.copy(moddedValue = "88888")
                v.pathKey == "res/values/integers.xml::xml_int=max_hp" -> v.copy(moddedValue = "9999")
                else -> v
            }
        }

        val patchedOut = tempFolder.newFolder("apk_unpacked_out")
        FolderPatchExporter().applyFolderPatchWithOptions(
            workspaceDir = unpackedSource,
            entries = patchedEntries,
            moddedValues = moddedValues,
            outputDir = patchedOut,
            injectVietnameseFont = true
        )

        // Original remains untouched
        assertTrue(File(unpackedSource, "assets/config/stats.json").readText().contains("50"))

        // Patched APK dir reflects all mods + Vietnamese plugin inside assets/www/js
        assertTrue(File(patchedOut, "assets/www/data/Items.json").readText().contains("Thuốc Hồi"))
        assertTrue(File(patchedOut, "assets/www/data/Items.json").readText().contains("5"))
        assertTrue(File(patchedOut, "assets/config/stats.json").readText().contains("999"))
        assertTrue(File(patchedOut, "assets/tables/heroes.bytes").readText().contains("777"))
        assertTrue(File(patchedOut, "assets/scripts/balance.js").readText().contains("88888"))
        assertTrue(File(patchedOut, "res/values/integers.xml").readText().contains(">9999</integer>"))
        assertTrue(File(patchedOut, "assets/www/js/plugins/GMS_WordWrap.js").isFile)
    }

    @Test
    fun patchesGodotApkScriptsAndDictionariesPreservingSyntax() = runTest {
        val unpackedSource = tempFolder.newFolder("godot_apk_src")
        File(unpackedSource, "AndroidManifest.xml").writeText("<manifest package=\"com.demo.godot\"/>")
        File(unpackedSource, "assets").apply { mkdirs() }
        File(unpackedSource, "assets/project.godot").writeText("[autoload]\nGameState=\"*res://singleton/game_state.gd\"\n")

        val singletonDir = File(unpackedSource, "assets/singleton").apply { mkdirs() }
        File(singletonDir, "game_state.gd").writeText("var money: int = 1000 # player gold\n")

        val commonDir = File(unpackedSource, "assets/scene/common").apply { mkdirs() }
        File(commonDir, "pleasure_gauge.gd").writeText("const MAX_GAUGE = 100.0\n@export var fill_rate: float = 1.5\n")

        val dataDir = File(unpackedSource, "assets/data").apply { mkdirs() }
        File(dataDir, "item_catalog.gd").writeText(
            """
            const ITEMS = [
            	{ "name": "Energy Drink", "price": 500, "unlocked": false },
            ]
            """.trimIndent()
        )

        val parsed = ApkArchiveParser().parse("p_godot_patch", unpackedSource)
        val patchedEntries = parsed.translations.map { e ->
            if (e.originalText == "Energy Drink") e.copy(translatedText = "Nước Tăng Lực") else e
        }
        val moddedValues = parsed.values.map { v ->
            when {
                v.displayName == "GameState.money" -> v.copy(moddedValue = "999999")
                v.displayName.endsWith("MAX_GAUGE") -> v.copy(moddedValue = "500.0")
                v.displayName.endsWith("fill_rate") -> v.copy(moddedValue = "5.0")
                v.displayName.contains("price") -> v.copy(moddedValue = "1")
                v.displayName.contains("unlocked") -> v.copy(moddedValue = "true")
                else -> v
            }
        }

        val patchedOut = tempFolder.newFolder("godot_apk_out")
        FolderPatchExporter().applyFolderPatchWithOptions(
            workspaceDir = unpackedSource,
            entries = patchedEntries,
            moddedValues = moddedValues,
            outputDir = patchedOut,
            injectVietnameseFont = false
        )

        // Original remains untouched
        assertTrue(File(unpackedSource, "assets/singleton/game_state.gd").readText().contains("1000"))

        val patchedState = File(patchedOut, "assets/singleton/game_state.gd").readText()
        assertEquals("var money: int = 999999 # player gold", patchedState.trim())

        val patchedGauge = File(patchedOut, "assets/scene/common/pleasure_gauge.gd").readText()
        assertTrue(patchedGauge.contains("const MAX_GAUGE = 500.0"))
        assertTrue(patchedGauge.contains("@export var fill_rate: float = 5.0"))

        val patchedCatalog = File(patchedOut, "assets/data/item_catalog.gd").readText()
        assertTrue(patchedCatalog.contains("\"name\": \"Nước Tăng Lực\","))
        assertTrue(patchedCatalog.contains("\"price\": 1,"))
        assertTrue(patchedCatalog.contains("\"unlocked\": true }"))
    }

    @Test
    fun patchesBrowserWoditorWolfFolderAndUpdatesAssetManifestAndBuildVersion() = runTest {
        val srcDir = tempFolder.newFolder("bw_wolf_src")
        val basicDir = File(srcDir, "Data/BasicData").apply { mkdirs() }
        val sjis = java.nio.charset.Charset.forName("MS932")

        // Real WOLF DataBase.project + DataBase.dat
        val projBytes = java.io.ByteArrayOutputStream().apply {
            fun i32(v: Int) { write(v and 0xFF); write((v ushr 8) and 0xFF); write((v ushr 16) and 0xFF); write((v ushr 24) and 0xFF) }
            fun str(s: String) { val b = s.toByteArray(sjis); i32(b.size + 1); write(b); write(0) }
            i32(1); str("アイテム"); i32(2); str("アイテム名"); str("販売価格"); i32(1); str("薬草"); str("")
            i32(0); i32(0); i32(0); i32(0); i32(0)
        }.toByteArray()
        val datBytes = java.io.ByteArrayOutputStream().apply {
            fun i32(v: Int) { write(v and 0xFF); write((v ushr 8) and 0xFF); write((v ushr 16) and 0xFF); write((v ushr 24) and 0xFF) }
            fun str(s: String) { val b = s.toByteArray(sjis); i32(b.size + 1); write(b); write(0) }
            write(byteArrayOf(0x00, 0x57, 0x00, 0x00, 0x4F, 0x4C, 0x00, 0x46, 0x4D, 0x00, 0xC1.toByte()))
            i32(1); i32(-2); i32(1); i32(2); i32(2000); i32(1000); i32(1); i32(500); str("薬草"); write(0xC1)
        }.toByteArray()
        File(basicDir, "DataBase.project").writeBytes(projBytes)
        File(basicDir, "DataBase.dat").writeBytes(datBytes)
        File(srcDir, "settings.js").writeText("""const WoditorGameSettings = { assetBuild: "20261110b" };""")
        File(srcDir, "asset_manifest.json").writeText(
            """{"version":1,"files":[{"path":"Data/BasicData/DataBase.dat","bytes":${datBytes.size}}]}"""
        )

        val parsed = com.gamemodstudio.core.parser.WolfRpgParser().parse("p_bw", srcDir)
        val trans = parsed.translations.map { e ->
            if (e.originalText == "薬草") e.copy(translatedText = "Thảo dược hồi máu") else e
        }
        val mods = parsed.values.map { v ->
            if (v.displayName.contains("販売価格")) v.copy(moddedValue = "1") else v
        }

        val outDir = tempFolder.newFolder("bw_wolf_out")
        FolderPatchExporter().applyFolderPatchWithOptions(srcDir, trans, mods, outDir, injectVietnameseFont = false)

        val patchedDat = File(outDir, "Data/BasicData/DataBase.dat")
        val updatedManifest = File(outDir, "asset_manifest.json").readText()
        val updatedSettings = File(outDir, "settings.js").readText()

        assertTrue("Manifest must reflect new byte length ${patchedDat.length()}: $updatedManifest", updatedManifest.contains("\"bytes\":${patchedDat.length()}"))
        assertTrue("settings.js assetBuild must be bumped: $updatedSettings", !updatedSettings.contains("\"20261110b\""))
    }

    @Test
    fun liveWorkspacePatchBacksUpOriginalsSupportsIdempotentRepatchAndCleanRestore() = runTest {
        val wsDir = tempFolder.newFolder("bw_live_ws")
        val basicDir = File(wsDir, "Data/BasicData").apply { mkdirs() }
        val sjis = java.nio.charset.Charset.forName("MS932")

        val projBytes = java.io.ByteArrayOutputStream().apply {
            fun i32(v: Int) { write(v and 0xFF); write((v ushr 8) and 0xFF); write((v ushr 16) and 0xFF); write((v ushr 24) and 0xFF) }
            fun str(s: String) { val b = s.toByteArray(sjis); i32(b.size + 1); write(b); write(0) }
            i32(1); str("アイテム"); i32(2); str("アイテム名"); str("販売価格"); i32(1); str("薬草"); str("")
            i32(0); i32(0); i32(0); i32(0); i32(0)
        }.toByteArray()
        val datBytes = java.io.ByteArrayOutputStream().apply {
            fun i32(v: Int) { write(v and 0xFF); write((v ushr 8) and 0xFF); write((v ushr 16) and 0xFF); write((v ushr 24) and 0xFF) }
            fun str(s: String) { val b = s.toByteArray(sjis); i32(b.size + 1); write(b); write(0) }
            write(byteArrayOf(0x00, 0x57, 0x00, 0x00, 0x4F, 0x4C, 0x00, 0x46, 0x4D, 0x00, 0xC1.toByte()))
            i32(1); i32(-2); i32(1); i32(2); i32(2000); i32(1000); i32(1); i32(500); str("薬草"); write(0xC1)
        }.toByteArray()
        val datFile = File(basicDir, "DataBase.dat").apply { writeBytes(datBytes) }
        File(basicDir, "DataBase.project").writeBytes(projBytes)
        File(wsDir, "settings.js").writeText("""const WoditorGameSettings = { assetBuild: "20261110b" };""")
        File(wsDir, "asset_manifest.json").writeText(
            """{"version":1,"files":[{"path":"Data/BasicData/DataBase.dat","bytes":${datBytes.size}}]}"""
        )

        val parsed = com.gamemodstudio.core.parser.WolfRpgParser().parse("p_live", wsDir)
        val exporter = FolderPatchExporter()

        // Pass 1: apply first translation
        val trans1 = parsed.translations.map { e ->
            if (e.originalText == "薬草") e.copy(translatedText = "Thảo dược cấp 1") else e
        }
        val applied1 = exporter.applyLiveWorkspacePatchWithBackup(wsDir, trans1, emptyList())
        assertTrue(applied1)
        assertTrue(File(wsDir, "_gms_orig_backup/Data/BasicData/DataBase.dat").isFile)
        val reparsed1 = com.gamemodstudio.core.parser.WolfRpgParser().parse("p_live", wsDir)
        assertTrue(reparsed1.translations.any { it.originalText == "Thao duoc cap 1" })

        // Pass 2: re-apply a DIFFERENT length translation using original offsets -> must restore backup first, zero corruption!
        val trans2 = parsed.translations.map { e ->
            if (e.originalText == "薬草") e.copy(translatedText = "Thuốc hồi phục siêu cấp Pro Max") else e
        }
        val applied2 = exporter.applyLiveWorkspacePatchWithBackup(wsDir, trans2, emptyList())
        assertTrue(applied2)
        val reparsed2 = com.gamemodstudio.core.parser.WolfRpgParser().parse("p_live", wsDir)
        assertTrue(reparsed2.translations.any { it.originalText == "Thuoc hoi phuc sieu cap Pro Max" })
        assertTrue(File(wsDir, "asset_manifest.json").readText().contains(""""bytes":${datFile.length()}"""))

        // Restore original reverts DataBase.dat byte-for-byte
        val restored = exporter.restoreOriginalWorkspaceFromBackup(wsDir)
        assertTrue(restored)
        assertEquals(datBytes.toList(), datFile.readBytes().toList())
    }
}
