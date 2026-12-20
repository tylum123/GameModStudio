package com.gamemodstudio.feature.exporter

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

class InGameModMenuInjectorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun injectsGodot4AndGodot3ModMenusCleanly() {
        // Godot 4 with project.godot text
        val g4Dir = tempFolder.newFolder("godot4_proj")
        File(g4Dir, "project.godot").writeText(
            """
            config_version=5
            [autoload]
            GameState="*res://singleton/game_state.gd"
            """.trimIndent()
        )
        assertTrue(InGameModMenuInjector.injectGodotModMenu(g4Dir))
        val g4Menu = File(g4Dir, "gms_mod_menu.gd").readText()
        assertTrue(g4Menu.contains("TYPE_FLOAT"))
        assertTrue(g4Menu.contains("pressed.connect"))
        val g4Proj = File(g4Dir, "project.godot").readText()
        assertTrue(g4Proj.contains("""GMSModMenu="*res://gms_mod_menu.gd""""))

        // Idempotent second call does not duplicate autoload line
        assertTrue(InGameModMenuInjector.injectGodotModMenu(g4Dir))
        val occurrences = File(g4Dir, "project.godot").readText().split("GMSModMenu=").size - 1
        assertTrue(occurrences == 1)

        // Godot 3 with config_version=4
        val g3Dir = tempFolder.newFolder("godot3_proj")
        File(g3Dir, "project.godot").writeText("config_version=4\n")
        assertTrue(InGameModMenuInjector.injectGodotModMenu(g3Dir))
        val g3Menu = File(g3Dir, "gms_mod_menu.gd").readText()
        assertTrue(g3Menu.contains("TYPE_REAL"))
        assertTrue(g3Menu.contains("""connect("pressed""""))
    }

    @Test
    fun injectsGodotOverrideCfgWhenProjectBinaryIsUsedWithoutMutatingBinary() = runTest {
        // Real Godot 4 Android APK layout: project.binary + zero .gd files
        val dir = tempFolder.newFolder("godot4_binary_only")
        val binFile = File(dir, "project.binary")
        val originalBinary = buildValidEcfg("autoload/GameState", "*res://singleton/game_state.gd")
        binFile.writeBytes(originalBinary)

        assertTrue(InGameModMenuInjector.injectGodotModMenu(dir))
        val menuText = File(dir, "gms_mod_menu.gd").readText()
        assertTrue(menuText.contains("TYPE_DICTIONARY"))
        assertTrue(menuText.contains("TYPE_OBJECT"))
        assertTrue(menuText.contains("""call_deferred("_build_ui")"""))
        assertTrue(menuText.contains("_on_new_value_scan"))
        assertTrue(menuText.contains("_on_narrow_value_scan"))
        assertTrue(menuText.contains("shojikin"))
        assertTrue(menuText.contains("_describe_entry"))
        assertTrue(menuText.contains("[AN TOAN] Tien te / Vang"))
        assertTrue(menuText.contains("_orig_values"))
        // Large mobile touch-friendly layout assertions
        assertTrue(menuText.contains("Vector2(136, 64)"))
        assertTrue(menuText.contains("X Dong"))
        assertTrue(menuText.contains("_make_card"))
        // Must NOT skip single-underscore backing fields like _money / _yen
        assertTrue(!menuText.contains("""p_name.begins_with("_")"""))

        // project.binary MUST remain 100% untouched (zero risk of ECFG corruption!)
        assertTrue(originalBinary.contentEquals(binFile.readBytes()))

        // Official Godot override.cfg MUST contain [autoload] GMSModMenu
        val overrideFile = File(dir, "override.cfg")
        assertTrue(overrideFile.isFile)
        val cfgText = overrideFile.readText()
        assertTrue(cfgText.contains("[autoload]"))
        assertTrue(cfgText.contains("""GMSModMenu="*res://gms_mod_menu.gd""""))

        // Idempotent second call must not duplicate GMSModMenu entry
        assertTrue(InGameModMenuInjector.injectGodotModMenu(dir))
        val occurrences = overrideFile.readText().split("GMSModMenu=").size - 1
        assertEquals(1, occurrences)
    }

    @Test
    fun injectsFallbackHookWhenNeitherProjectGodotNorProjectBinaryExists() {
        val dir = tempFolder.newFolder("godot_loose_only_proj")
        val singletonDir = File(dir, "singleton").apply { mkdirs() }
        File(singletonDir, "game_state.gd").writeText(
            """
            extends Node
            var money: int = 500
            func _ready():
            	print("ready")
            """.trimIndent()
        )

        assertTrue(InGameModMenuInjector.injectGodotModMenu(dir))
        assertTrue(File(dir, "gms_mod_menu.gd").isFile)
        val hooked = File(singletonDir, "game_state.gd").readText()
        assertTrue(hooked.contains("""call_deferred("_gms_attach_mod_menu")"""))
        assertTrue(hooked.contains("func _gms_attach_mod_menu():"))
    }

    @Test
    fun injectsRpgMakerAndRenPyModMenusAndEndToEndGodotApk() = runTest {
        // RPG Maker MZ
        val mzDir = tempFolder.newFolder("mz_mod")
        File(mzDir, "js").apply { mkdirs() }
        File(mzDir, "js/plugins.js").writeText("""var ${'$'}plugins = [];""")
        assertTrue(InGameModMenuInjector.injectRpgMakerModMenu(mzDir, isMv = false))
        assertTrue(File(mzDir, "js/plugins/GMS_InGameModMenu.js").isFile)
        assertTrue(File(mzDir, "js/plugins.js").readText().contains("GMS_InGameModMenu"))

        // Ren'Py
        val renpyDir = tempFolder.newFolder("renpy_mod")
        File(renpyDir, "game").apply { mkdirs() }
        assertTrue(InGameModMenuInjector.injectRenPyModMenu(renpyDir))
        val rpyText = File(renpyDir, "game/z_gms_mod_menu.rpy").readText()
        assertTrue(rpyText.contains("screen gms_mod_button()"))
        assertTrue(rpyText.contains("screen gms_mod_panel()"))

        // End-to-end FolderPatchExporter on Godot APK with injectInGameModMenu = true
        val apkSrc = tempFolder.newFolder("godot_apk_menu_src")
        File(apkSrc, "AndroidManifest.xml").writeText("<manifest/>")
        val assets = File(apkSrc, "assets").apply { mkdirs() }
        File(assets, "project.godot").writeText("config_version=5\n[autoload]\nGlobal=\"*res://global.gd\"\n")
        File(assets, "global.gd").writeText("var gold: int = 100\n")

        val apkOut = tempFolder.newFolder("godot_apk_menu_out")
        FolderPatchExporter().applyFolderPatchWithOptions(
            workspaceDir = apkSrc,
            entries = emptyList(),
            moddedValues = emptyList(),
            outputDir = apkOut,
            injectVietnameseFont = false,
            injectInGameModMenu = true
        )
        assertTrue(File(apkOut, "assets/gms_mod_menu.gd").isFile)
        assertTrue(File(apkOut, "assets/project.godot").readText().contains("GMSModMenu="))

        // HTML5 / Cordova / Tyrano / SugarCube web game APK injection (idempotent)
        val webDir = tempFolder.newFolder("html5_apk_assets")
        File(webDir, "www").apply { mkdirs() }
        File(webDir, "www/index.html").writeText("<html><body><div id='game'></div></body></html>")
        assertTrue(InGameModMenuInjector.injectHtml5WebGameModMenu(webDir))
        assertTrue(File(webDir, "www/gms_web_mod_menu.js").isFile)
        val html1 = File(webDir, "www/index.html").readText()
        assertTrue(html1.contains("""<script src="gms_web_mod_menu.js"></script>"""))
        assertTrue(InGameModMenuInjector.injectHtml5WebGameModMenu(webDir))
        assertEquals(1, File(webDir, "www/index.html").readText().split("gms_web_mod_menu.js").size - 1)
    }

    private fun buildValidEcfg(key: String, strVal: String): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeU32(v: Int) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        out.write("ECFG".toByteArray(Charsets.US_ASCII))
        writeU32(1)
        val kBytes = key.toByteArray(Charsets.UTF_8)
        writeU32(kBytes.size)
        out.write(kBytes)
        val vBytes = strVal.toByteArray(Charsets.UTF_8)
        val pad = (4 - (vBytes.size % 4)) % 4
        writeU32(8 + vBytes.size + pad)
        writeU32(4)
        writeU32(vBytes.size)
        out.write(vBytes)
        repeat(pad) { out.write(0) }
        return out.toByteArray()
    }
}
