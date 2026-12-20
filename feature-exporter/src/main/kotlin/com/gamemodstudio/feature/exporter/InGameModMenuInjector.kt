package com.gamemodstudio.feature.exporter

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Injects lightweight, self-contained in-game floating `[MOD]` overlay menus
 * directly into exported PC game folders or repacked APKs for:
 * - Godot Engine 3 & 4 (`gms_mod_menu.gd` + `[autoload]` or singleton hook)
 * - RPG Maker MV & MZ (`GMS_InGameModMenu.js` + `plugins.js`)
 * - Ren'Py (`z_gms_mod_menu.rpy` via `config.overlay_screens`)
 */
object InGameModMenuInjector {

    fun injectGodotModMenu(godotRootDir: File): Boolean {
        if (!godotRootDir.isDirectory) return false
        val projectFile = File(godotRootDir, "project.godot")
        val isGodot4 = detectGodot4(godotRootDir, projectFile)

        val menuScript = File(godotRootDir, "gms_mod_menu.gd")
        menuScript.writeText(
            if (isGodot4) generateGodot4MenuScript() else generateGodot3MenuScript(),
            Charsets.UTF_8
        )

        if (projectFile.isFile) {
            val raw = projectFile.readText(Charsets.UTF_8)
            if (raw.contains("GMSModMenu=")) return true
            val entryLine = """GMSModMenu="*res://gms_mod_menu.gd""""
            val updated = if (raw.contains("[autoload]")) {
                raw.replaceFirst("[autoload]", "[autoload]\n$entryLine")
            } else {
                raw.trimEnd() + "\n\n[autoload]\n$entryLine\n"
            }
            projectFile.writeText(updated, Charsets.UTF_8)
            return true
        }

        // Godot exported APKs compile project.godot -> project.binary (ECFG).
        // Safest non-destructive approach: write official Godot `override.cfg` with `[autoload]`
        // so `project.binary` is NEVER mutated and GMSModMenu initializes last after game singletons!
        val projectBinary = File(godotRootDir, "project.binary")
        if (projectBinary.isFile) {
            return injectOverrideCfgAutoload(godotRootDir)
        }

        // Fallback when neither project.godot nor project.binary exists: hook an existing singleton .gd
        return hookFallbackGodotSingleton(godotRootDir)
    }

    /**
     * Registers `GMSModMenu="*res://gms_mod_menu.gd"` in Godot's official plain-text
     * `override.cfg`, which Godot 3 & 4 automatically load after `project.binary` without
     * mutating a single byte of `project.binary`. Idempotent if called repeatedly.
     */
    internal fun injectOverrideCfgAutoload(godotRootDir: File): Boolean {
        val overrideFile = File(godotRootDir, "override.cfg")
        val entryLine = """GMSModMenu="*res://gms_mod_menu.gd""""
        if (overrideFile.isFile) {
            val raw = runCatching { overrideFile.readText(Charsets.UTF_8) }.getOrDefault("")
            if (raw.contains("GMSModMenu=")) return true
            val updated = if (raw.contains("[autoload]")) {
                raw.replaceFirst("[autoload]", "[autoload]\n$entryLine")
            } else {
                raw.trimEnd() + "\n\n[autoload]\n$entryLine\n"
            }
            overrideFile.writeText(updated, Charsets.UTF_8)
            return true
        }
        overrideFile.writeText("[autoload]\n\n$entryLine\n", Charsets.UTF_8)
        return true
    }

    /**
     * Appends `autoload/GMSModMenu = Variant::STRING("*res://gms_mod_menu.gd")` directly into
     * Godot's binary `project.binary` (`ECFG` format from `core/config/project_settings.cpp`).
     * Idempotent: returns `true` without modifying if `autoload/GMSModMenu` already exists.
     */
    internal fun injectProjectBinaryAutoload(projectBinary: File): Boolean {
        val bytes = runCatching { projectBinary.readBytes() }.getOrNull() ?: return false
        if (bytes.size < 8 ||
            bytes[0] != 'E'.code.toByte() ||
            bytes[1] != 'C'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() ||
            bytes[3] != 'G'.code.toByte()
        ) return false

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = buf.getInt(4)
        if (count < 0 || count > 50_000) return false

        // Validate every existing entry to ensure we never corrupt a non-standard file
        var pos = 8
        for (i in 0 until count) {
            if (pos + 4 > bytes.size) return false
            val keyLen = buf.getInt(pos)
            pos += 4
            if (keyLen <= 0 || keyLen > 4096 || pos + keyLen + 4 > bytes.size) return false
            val key = String(bytes, pos, keyLen, Charsets.UTF_8)
            pos += keyLen
            val valLen = buf.getInt(pos)
            pos += 4
            if (valLen < 0 || pos + valLen > bytes.size) return false
            pos += valLen
            if (key == "autoload/GMSModMenu") {
                return true // Already injected
            }
        }

        val newKeyBytes = "autoload/GMSModMenu".toByteArray(Charsets.UTF_8)
        val newValStrBytes = "*res://gms_mod_menu.gd".toByteArray(Charsets.UTF_8)
        val pad = (4 - (newValStrBytes.size % 4)) % 4
        val variantPayloadLen = 4 + 4 + newValStrBytes.size + pad // type(4) + strLen(4) + utf8 + align4

        val out = ByteArrayOutputStream(pos + 4 + newKeyBytes.size + 4 + variantPayloadLen)
        fun writeU32(v: Int) {
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }

        // Write original prefix with count + 1
        val headerAndExisting = bytes.copyOfRange(0, pos)
        ByteBuffer.wrap(headerAndExisting).order(ByteOrder.LITTLE_ENDIAN).putInt(4, count + 1)
        out.write(headerAndExisting)

        // Append autoload/GMSModMenu entry
        writeU32(newKeyBytes.size)
        out.write(newKeyBytes)
        writeU32(variantPayloadLen)
        writeU32(4) // Variant::STRING = 4
        writeU32(newValStrBytes.size)
        out.write(newValStrBytes)
        repeat(pad) { out.write(0) }

        projectBinary.writeBytes(out.toByteArray())
        return true
    }

    private fun detectGodot4(godotRootDir: File, projectFile: File): Boolean {
        if (projectFile.isFile) {
            val text = runCatching { projectFile.readText(Charsets.UTF_8) }.getOrDefault("")
            if (text.contains("config_version=5") || text.contains("""PackedStringArray("4.""")) return true
            if (text.contains("config_version=4")) return false
        }
        if (File(godotRootDir, ".godot").isDirectory) return true
        val sampleGd = godotRootDir.walkTopDown().maxDepth(4)
            .firstOrNull { it.isFile && it.extension.equals("gd", true) && it.name != "gms_mod_menu.gd" }
        if (sampleGd != null) {
            val content = runCatching { sampleGd.readText(Charsets.UTF_8) }.getOrDefault("")
            if (content.contains("@export") || content.contains("@onready")) return true
        }
        return true
    }

    private fun hookFallbackGodotSingleton(godotRootDir: File): Boolean {
        val singletonDir = File(godotRootDir, "singleton")
        val candidates = (if (singletonDir.isDirectory) singletonDir.walkTopDown() else godotRootDir.walkTopDown().maxDepth(3))
            .filter { it.isFile && it.extension.equals("gd", true) && it.name != "gms_mod_menu.gd" }
            .toList()

        val target = candidates.firstOrNull { file ->
            val txt = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
            txt.contains("extends Node")
        } ?: return false

        val original = target.readText(Charsets.UTF_8)
        if (original.contains("_gms_attach_mod_menu")) return true

        val lines = original.lines().toMutableList()
        val readyIdx = lines.indexOfFirst { Regex("""^\s*func\s+_ready\s*\(""").containsMatchIn(it) }
        if (readyIdx >= 0) {
            val nextLine = lines.getOrNull(readyIdx + 1).orEmpty()
            val indent = nextLine.takeWhile { it == '\t' || it == ' ' }.ifEmpty { "\t" }
            lines.add(readyIdx + 1, "${indent}call_deferred(\"_gms_attach_mod_menu\")")
        } else {
            lines.add("")
            lines.add("func _ready():")
            lines.add("\tcall_deferred(\"_gms_attach_mod_menu\")")
        }

        lines.add("")
        lines.add("func _gms_attach_mod_menu():")
        lines.add("\tif get_tree() and get_tree().root and not get_tree().root.has_node(\"GMSModMenu\"):")
        lines.add("\t\tvar s = load(\"res://gms_mod_menu.gd\")")
        lines.add("\t\tif s:")
        lines.add("\t\t\tvar m = s.new()")
        lines.add("\t\t\tm.name = \"GMSModMenu\"")
        lines.add("\t\t\tget_tree().root.add_child(m)")

        target.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        return true
    }

    fun injectRpgMakerModMenu(gameRootDir: File, isMv: Boolean): Boolean {
        val jsDir = if (isMv) File(gameRootDir, "www/js") else File(gameRootDir, "js")
        val pluginsDir = File(jsDir, "plugins").apply { mkdirs() }
        val pluginFile = File(pluginsDir, "GMS_InGameModMenu.js")
        pluginFile.writeText(generateRpgMakerModPluginJs(), Charsets.UTF_8)

        val pluginsJs = File(jsDir, "plugins.js")
        val entryJson = """{"name":"GMS_InGameModMenu","status":true,"description":"GameModStudio Floating In-Game Mod Menu","parameters":{}}"""
        if (!pluginsJs.isFile) {
            pluginsJs.writeText("var \$plugins = [\n$entryJson\n];\n", Charsets.UTF_8)
            return true
        }
        val raw = pluginsJs.readText(Charsets.UTF_8)
        if (!raw.contains("GMS_InGameModMenu")) {
            val insertIdx = raw.lastIndexOf(']')
            if (insertIdx > 0) {
                val before = raw.substring(0, insertIdx).trimEnd()
                val separator = if (before.endsWith("[") || before.endsWith(",")) "\n" else ",\n"
                val updated = before + separator + entryJson + "\n" + raw.substring(insertIdx)
                pluginsJs.writeText(updated, Charsets.UTF_8)
            }
        }
        return true
    }

    fun injectRenPyModMenu(renPyRootDir: File): Boolean {
        if (!renPyRootDir.isDirectory) return false
        val targetGameDir = when {
            File(renPyRootDir, "game").isDirectory -> File(renPyRootDir, "game")
            File(renPyRootDir, "x-game").isDirectory -> File(renPyRootDir, "x-game")
            else -> renPyRootDir
        }
        val modFile = File(targetGameDir, "z_gms_mod_menu.rpy")
        modFile.writeText(generateRenPyModMenuRpy(), Charsets.UTF_8)
        return true
    }

    /**
     * Injects a large, mobile-friendly floating `[MOD]` menu into HTML5 / Cordova /
     * Capacitor / TyranoBuilder / Twine / SugarCube / WebView game folders or APKs.
     * Idempotent: does not duplicate the `<script>` tag on repeated calls.
     */
    fun injectHtml5WebGameModMenu(webRootDir: File): Boolean {
        if (!webRootDir.isDirectory) return false
        val indexFile = listOf(
            File(webRootDir, "www/index.html"),
            File(webRootDir, "index.html")
        ).firstOrNull { it.isFile } ?: return false

        val scriptFile = File(indexFile.parentFile, "gms_web_mod_menu.js")
        scriptFile.writeText(generateHtml5WebModMenuJs(), Charsets.UTF_8)

        val html = runCatching { indexFile.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        if (html.contains("gms_web_mod_menu.js")) return true
        val scriptTag = """<script src="gms_web_mod_menu.js"></script>"""
        val updated = when {
            html.contains("</body>", ignoreCase = true) -> {
                val idx = html.lastIndexOf("</body>", ignoreCase = true)
                html.substring(0, idx) + "\n$scriptTag\n" + html.substring(idx)
            }
            html.contains("</html>", ignoreCase = true) -> {
                val idx = html.lastIndexOf("</html>", ignoreCase = true)
                html.substring(0, idx) + "\n$scriptTag\n" + html.substring(idx)
            }
            else -> html + "\n$scriptTag\n"
        }
        indexFile.writeText(updated, Charsets.UTF_8)
        return true
    }

    private fun generateGodot4MenuScript(): String = """
        extends CanvasLayer
        # Auto-generated by GameModStudio (Godot 4 In-Game Floating Mod Menu + Smart Guide + Live Scanner)

        var _toggle_btn: Button
        var _panel: PanelContainer
        var _search_edit: LineEdit
        var _num_edit: LineEdit
        var _status_lbl: Label
        var _list_box: VBoxContainer
        var _is_open: bool = false
        var _mode: String = "EASY" # EASY (An toan/De hieu), VALUE_SCAN (Tim theo so), ALL (Tat ca)
        var _scan_candidates: Array = []
        var _orig_values: Dictionary = {}

        # Keyword groups for plain-language Vietnamese explanation & safety classification (ASCII-safe for JP/EN fonts)
        var _kw_money: Array = [
        	"money", "gold", "coin", "cash", "yen", "okane", "shojikin", "kane",
        	"wallet", "bank", "balance", "fund", "credit", "currency"
        ]
        var _kw_price: Array = ["price", "cost", "shop", "fee"]
        var _kw_reward: Array = ["reward", "bonus", "salary", "wage", "pay", "income", "earning", "drop", "loot"]
        var _kw_point: Array = ["point", "pt", "medal", "ticket", "chip", "star"]
        var _kw_affection: Array = ["affection", "love", "bond", "trust", "favor", "intimacy", "heart", "likability"]
        var _kw_gauge: Array = ["pleasure", "gauge", "excite", "arousal", "mood", "feel", "meter", "fill"]
        var _kw_hp: Array = ["hp", "health", "life", "vitality"]
        var _kw_stamina: Array = ["mp", "mana", "sp", "stamina", "energy", "fatigue", "tired"]
        var _kw_atk: Array = ["atk", "attack", "dmg", "damage", "power", "crit"]
        var _kw_def: Array = ["def", "defense", "armor", "guard"]
        var _kw_exp: Array = ["exp", "xp"]
        var _kw_speed: Array = ["speed", "spd", "rate", "mult", "multiplier"]
        var _kw_unlock: Array = ["unlock", "gallery", "cg", "achieve", "trophy", "dlc"]
        var _kw_time: Array = ["day", "date", "time", "hour", "minute", "turn", "week"]
        var _kw_progress: Array = ["level", "lvl", "rank", "stage", "chapter", "event", "quest", "story", "route", "scene", "ending", "flag", "switch", "clear", "complete"]
        var _kw_risky: Array = [
        	"timer", "delay", "delta", "width", "height", "pos", "offset", "scale", "alpha",
        	"color", "rot", "angle", "fps", "layer", "index", "idx", "uid", "state", "mode",
        	"type", "size", "count", "len", "slot", "version", "frame", "tick", "anim", "tween",
        	"volume", "pitch", "visible", "ready", "loaded", "loading", "paused", "running",
        	"closed", "init", "valid", "active", "debug", "margin", "padding", "scroll",
        	"zoom", "drag", "hover", "focus", "pressed", "shader", "texture", "font", "rect", "anchor"
        ]

        func _ready() -> void:
        	layer = 128
        	process_mode = Node.PROCESS_MODE_ALWAYS
        	call_deferred("_build_ui")

        func _make_btn(label: String, bg: Color, min_size: Vector2 = Vector2(100, 56), font_sz: int = 20) -> Button:
        	var b := Button.new()
        	b.text = label
        	b.custom_minimum_size = min_size
        	b.add_theme_font_size_override("font_size", font_sz)
        	var st := StyleBoxFlat.new()
        	st.bg_color = bg
        	st.set_corner_radius_all(14)
        	st.set_content_margin_all(10)
        	b.add_theme_stylebox_override("normal", st)
        	var st_p := st.duplicate()
        	st_p.bg_color = bg.lightened(0.15)
        	b.add_theme_stylebox_override("pressed", st_p)
        	b.add_theme_stylebox_override("hover", st_p)
        	return b

        func _build_ui() -> void:
        	_toggle_btn = _make_btn("MOD", Color(0.35, 0.38, 0.96, 0.95), Vector2(136, 64), 24)
        	_toggle_btn.set_anchors_preset(Control.PRESET_TOP_RIGHT)
        	_toggle_btn.offset_left = -152
        	_toggle_btn.offset_top = 20
        	_toggle_btn.offset_right = -16
        	_toggle_btn.offset_bottom = 84
        	var btn_style: StyleBoxFlat = _toggle_btn.get_theme_stylebox("normal").duplicate()
        	btn_style.border_color = Color(0.82, 0.85, 1.0, 0.95)
        	btn_style.set_border_width_all(2)
        	_toggle_btn.add_theme_stylebox_override("normal", btn_style)
        	_toggle_btn.pressed.connect(_on_toggle_pressed)
        	add_child(_toggle_btn)

        	_panel = PanelContainer.new()
        	_panel.visible = false
        	_panel.anchor_left = 0.04
        	_panel.anchor_top = 0.06
        	_panel.anchor_right = 0.96
        	_panel.anchor_bottom = 0.94
        	_panel.offset_left = 0
        	_panel.offset_top = 0
        	_panel.offset_right = 0
        	_panel.offset_bottom = 0
        	var style := StyleBoxFlat.new()
        	style.bg_color = Color(0.06, 0.08, 0.13, 0.97)
        	style.border_color = Color(0.42, 0.45, 0.98, 0.95)
        	style.set_border_width_all(3)
        	style.set_corner_radius_all(18)
        	style.set_content_margin_all(16)
        	_panel.add_theme_stylebox_override("panel", style)
        	add_child(_panel)

        	var root_box := VBoxContainer.new()
        	root_box.add_theme_constant_override("separation", 12)
        	_panel.add_child(root_box)

        	var top_bar := HBoxContainer.new()
        	top_bar.add_theme_constant_override("separation", 12)
        	var title := Label.new()
        	title.text = "MENU MOD"
        	title.add_theme_font_size_override("font_size", 24)
        	title.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        	top_bar.add_child(title)

        	var refresh_btn := _make_btn("Quet lai", Color(0.18, 0.24, 0.36), Vector2(126, 56), 19)
        	refresh_btn.pressed.connect(_refresh_vars)
        	top_bar.add_child(refresh_btn)

        	var close_btn := _make_btn("X Dong", Color(0.76, 0.20, 0.24), Vector2(126, 56), 20)
        	close_btn.pressed.connect(_on_toggle_pressed)
        	top_bar.add_child(close_btn)
        	root_box.add_child(top_bar)

        	# Simple 3 large tabs with generous spacing (prevents accidental mis-taps)
        	var mode_bar := HBoxContainer.new()
        	mode_bar.add_theme_constant_override("separation", 10)

        	var easy_btn := _make_btn("De hieu", Color(0.12, 0.54, 0.34), Vector2(120, 58), 20)
        	easy_btn.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        	easy_btn.pressed.connect(func():
        		_mode = "EASY"
        		_scan_candidates.clear()
        		_refresh_vars()
        	)
        	mode_bar.add_child(easy_btn)

        	var scan_mode_btn := _make_btn("Tim so", Color(0.14, 0.44, 0.72), Vector2(120, 58), 20)
        	scan_mode_btn.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        	scan_mode_btn.pressed.connect(func():
        		_mode = "VALUE_SCAN"
        		_render_scan_results()
        	)
        	mode_bar.add_child(scan_mode_btn)

        	var all_btn := _make_btn("Tat ca", Color(0.24, 0.27, 0.38), Vector2(110, 58), 20)
        	all_btn.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        	all_btn.pressed.connect(func():
        		_mode = "ALL"
        		_scan_candidates.clear()
        		_refresh_vars()
        	)
        	mode_bar.add_child(all_btn)
        	root_box.add_child(mode_bar)

        	# Large number scanner bar (2 clean rows on narrow screens -> input + 2 big buttons)
        	var scan_bar := HBoxContainer.new()
        	scan_bar.add_theme_constant_override("separation", 10)
        	_num_edit = LineEdit.new()
        	_num_edit.placeholder_text = "Nhap so tien dang thay..."
        	_num_edit.custom_minimum_size = Vector2(160, 58)
        	_num_edit.add_theme_font_size_override("font_size", 21)
        	_num_edit.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        	scan_bar.add_child(_num_edit)

        	var new_scan_btn := _make_btn("Tim moi", Color(0.24, 0.48, 0.88), Vector2(124, 58), 19)
        	new_scan_btn.pressed.connect(_on_new_value_scan)
        	scan_bar.add_child(new_scan_btn)

        	var narrow_btn := _make_btn("Loc lai", Color(0.76, 0.48, 0.12), Vector2(116, 58), 19)
        	narrow_btn.pressed.connect(_on_narrow_value_scan)
        	scan_bar.add_child(narrow_btn)
        	root_box.add_child(scan_bar)

        	_search_edit = LineEdit.new()
        	_search_edit.placeholder_text = "Loc nhanh: tien, thien cam, mo khoa..."
        	_search_edit.custom_minimum_size = Vector2(200, 54)
        	_search_edit.add_theme_font_size_override("font_size", 20)
        	_search_edit.text_changed.connect(func(_t):
        		if _mode != "VALUE_SCAN":
        			_refresh_vars()
        	)
        	root_box.add_child(_search_edit)

        	_status_lbl = Label.new()
        	_status_lbl.text = "XANH = An toan | VANG = Can than. Bam 'Goc' neu muon tra ve nhu cu."
        	_status_lbl.add_theme_font_size_override("font_size", 17)
        	_status_lbl.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
        	root_box.add_child(_status_lbl)

        	var scroll := ScrollContainer.new()
        	scroll.size_flags_vertical = Control.SIZE_EXPAND_FILL
        	scroll.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        	root_box.add_child(scroll)

        	_list_box = VBoxContainer.new()
        	_list_box.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        	_list_box.add_theme_constant_override("separation", 14)
        	scroll.add_child(_list_box)

        func _on_toggle_pressed() -> void:
        	_is_open = not _is_open
        	_panel.visible = _is_open
        	if _is_open:
        		if _mode == "VALUE_SCAN":
        			_render_scan_results()
        		else:
        			_refresh_vars()

        func _has_any(text: String, words: Array) -> bool:
        	for w in words:
        		if text.contains(str(w)):
        			return true
        	return false

        func _describe_entry(label_text: String, v_type: int) -> Dictionary:
        	var low := label_text.to_lower()
        	var leaf := low
        	if low.contains("["):
        		leaf = low.get_slice("[", 1).get_slice("]", 0)
        	elif low.contains("."):
        		var parts := low.split(".")
        		leaf = parts[parts.size() - 1]

        	if _has_any(leaf, _kw_money):
        		return {"title": "[AN TOAN] Tien te / Vang", "hint": "Tien trong game - tang thoai mai", "safety": 0, "score": 120}
        	if _has_any(leaf, _kw_price):
        		return {"title": "[AN TOAN] Gia shop / Chi phi", "hint": "Gia mua do - giam ve 1 de mua re", "safety": 0, "score": 115}
        	if _has_any(leaf, _kw_reward):
        		return {"title": "[AN TOAN] Tien thuong / Luong", "hint": "Thuong khi lam viec / hoan thanh", "safety": 0, "score": 110}
        	if _has_any(leaf, _kw_point):
        		return {"title": "[AN TOAN] Diem / Xu / Ve", "hint": "Diem tich luy hoac xu su kien", "safety": 0, "score": 105}
        	if _has_any(leaf, _kw_affection):
        		return {"title": "[AN TOAN] Thien cam / Than mat", "hint": "Diem yeu thich cua nhan vat", "safety": 0, "score": 108}
        	if _has_any(leaf, _kw_gauge):
        		return {"title": "[AN TOAN] Thanh do / Gauge", "hint": "Muc hoac toc do tang thanh chi so", "safety": 0, "score": 104}
        	if _has_any(leaf, _kw_hp):
        		return {"title": "[AN TOAN] Mau (HP)", "hint": "Chi so mau / sinh luc", "safety": 0, "score": 100}
        	if _has_any(leaf, _kw_stamina):
        		return {"title": "[AN TOAN] The luc / Nang luong", "hint": "The luc / MP / do met moi", "safety": 0, "score": 98}
        	if _has_any(leaf, _kw_atk):
        		return {"title": "[AN TOAN] Sat thuong / Suc manh", "hint": "Chi so tan cong / luc danh", "safety": 0, "score": 96}
        	if _has_any(leaf, _kw_def):
        		return {"title": "[AN TOAN] Phong thu", "hint": "Chi so giap / phong thu", "safety": 0, "score": 94}
        	if _has_any(leaf, _kw_exp):
        		return {"title": "[AN TOAN] Kinh nghiem (EXP)", "hint": "Diem EXP len cap", "safety": 0, "score": 95}
        	if _has_any(leaf, _kw_speed):
        		return {"title": "[AN TOAN] Toc do / He so nhan", "hint": "Chinh toc do tang hoac di chuyen", "safety": 0, "score": 90}
        	if _has_any(leaf, _kw_unlock):
        		return {"title": "[AN TOAN] Mo khoa / Thanh tuu", "hint": "Bat ON de mo khoa canh hoac tinh nang", "safety": 0, "score": 102}

        	if _has_any(leaf, _kw_risky):
        		return {"title": "[RUI RO] Bien ky thuat / Giao dien", "hint": "Khong nen sua - co the loi hinh hoac treo", "safety": 2, "score": 5}
        	if _has_any(leaf, _kw_time):
        		return {"title": "[CAN THAN] Ngay / Thoi gian", "hint": "Anh huong lich su kien - chinh tung chut", "safety": 1, "score": 65}
        	if _has_any(leaf, _kw_progress):
        		return {"title": "[CAN THAN] Tien do / Su kien", "hint": "Co su kien / man choi - can than khi doi", "safety": 1, "score": 60}

        	# Secondary check on full path (e.g. Wallet.amount, PleasureGauge.value)
        	if _has_any(low, _kw_money):
        		return {"title": "[AN TOAN] Lien quan Tien te", "hint": "Nam trong bo quan ly tien cua game", "safety": 0, "score": 85}
        	if _has_any(low, _kw_gauge) or _has_any(low, _kw_affection):
        		return {"title": "[AN TOAN] Lien quan Chi so / Thanh do", "hint": "Nam trong script chi so gameplay", "safety": 0, "score": 80}
        	if _has_any(low, _kw_unlock):
        		return {"title": "[CAN THAN] Lien quan Mo khoa", "hint": "Nam trong bang mo khoa", "safety": 1, "score": 70}

        	if v_type == TYPE_BOOL:
        		return {"title": "[RUI RO] Co Bat/Tat noi bo", "hint": "Chua ro tac dung - thu can than, sai bam 'Goc'", "safety": 2, "score": 10}
        	return {"title": "[RUI RO] So noi bo chua ro ten", "hint": "Dung 'Tim theo so' de xac dinh dung bien tien/chi so", "safety": 2, "score": 15}

        func _collect_target_nodes() -> Array:
        	var nodes: Array = []
        	if get_tree() == null or get_tree().root == null:
        		return nodes
        	var queue: Array = []
        	for child in get_tree().root.get_children():
        		if child != self:
        			queue.append(child)
        	var scene := get_tree().current_scene
        	if scene != null and not queue.has(scene):
        		queue.append(scene)
        	var seen: Dictionary = {}
        	while queue.size() > 0 and nodes.size() < 90:
        		var n: Node = queue.pop_front()
        		if not is_instance_valid(n) or n == self:
        			continue
        		var iid := n.get_instance_id()
        		if seen.has(iid):
        			continue
        		seen[iid] = true
        		nodes.append(n)
        		for sub in n.get_children():
        			if sub != self and nodes.size() + queue.size() < 120:
        				queue.append(sub)
        	return nodes

        func _collect_all_entries() -> Array:
        	var entries: Array = []
        	var visited: Dictionary = {}
        	for node in _collect_target_nodes():
        		if not is_instance_valid(node):
        			continue
        		_scan_object_deep(node, node.name, entries, visited, 0)
        		if entries.size() >= 1200:
        			break
        	return entries

        func _scan_object_deep(obj: Object, prefix: String, entries: Array, visited: Dictionary, depth: int) -> void:
        	if obj == null or not is_instance_valid(obj) or depth > 4 or entries.size() >= 1200:
        		return
        	var iid := obj.get_instance_id()
        	if visited.has(iid):
        		return
        	visited[iid] = true
        	for p in obj.get_property_list():
        		var usage: int = int(p.get("usage", 0))
        		if (usage & PROPERTY_USAGE_SCRIPT_VARIABLE) == 0:
        			continue
        		var p_name: String = str(p.get("name", ""))
        		if p_name == "" or p_name == "script" or p_name.begins_with("__"):
        			continue
        		var cur_val = obj.get(p_name)
        		var v_type: int = typeof(cur_val)
        		var label_text := "%s.%s" % [prefix, p_name]
        		if v_type == TYPE_INT or v_type == TYPE_FLOAT or v_type == TYPE_BOOL:
        			var info := _describe_entry(label_text, v_type)
        			entries.append({
        				"kind": "obj",
        				"target": obj,
        				"prop": p_name,
        				"type": v_type,
        				"label": label_text,
        				"title": info["title"],
        				"hint": info["hint"],
        				"safety": int(info["safety"]),
        				"score": int(info["score"])
        			})
        		elif v_type == TYPE_DICTIONARY and depth < 4:
        			_scan_dict_deep(cur_val, label_text, entries, visited, depth + 1)
        		elif v_type == TYPE_OBJECT and depth < 4 and cur_val != null and is_instance_valid(cur_val):
        			if cur_val is Resource or (cur_val is RefCounted and not (cur_val is Script)):
        				_scan_object_deep(cur_val, label_text, entries, visited, depth + 1)
        		if entries.size() >= 1200:
        			return

        func _scan_dict_deep(dict_val: Dictionary, prefix: String, entries: Array, visited: Dictionary, depth: int) -> void:
        	if depth > 4 or entries.size() >= 1200:
        		return
        	var keys_scanned := 0
        	for dk in dict_val.keys():
        		keys_scanned += 1
        		if keys_scanned > 80 or entries.size() >= 1200:
        			return
        		var dv = dict_val[dk]
        		var dt: int = typeof(dv)
        		var d_label := "%s[%s]" % [prefix, str(dk)]
        		if dt == TYPE_INT or dt == TYPE_FLOAT or dt == TYPE_BOOL:
        			var info := _describe_entry(d_label, dt)
        			entries.append({
        				"kind": "dict",
        				"target": dict_val,
        				"prop": dk,
        				"type": dt,
        				"label": d_label,
        				"title": info["title"],
        				"hint": info["hint"],
        				"safety": int(info["safety"]),
        				"score": int(info["score"])
        			})
        		elif dt == TYPE_DICTIONARY and depth < 4:
        			_scan_dict_deep(dv, d_label, entries, visited, depth + 1)
        		elif dt == TYPE_OBJECT and depth < 4 and dv != null and is_instance_valid(dv):
        			if dv is Resource or (dv is RefCounted and not (dv is Script)):
        				_scan_object_deep(dv, d_label, entries, visited, depth + 1)

        func _read_entry_value(entry: Dictionary):
        	if entry["kind"] == "obj":
        		var o: Object = entry["target"]
        		if is_instance_valid(o):
        			return o.get(entry["prop"])
        		return null
        	else:
        		var d: Dictionary = entry["target"]
        		return d.get(entry["prop"])

        func _matches_number(val, target_num: float) -> bool:
        	var t := typeof(val)
        	if t == TYPE_INT:
        		return abs(float(int(val)) - target_num) < 0.001
        	if t == TYPE_FLOAT:
        		return abs(float(val) - target_num) < 0.01
        	return false

        func _on_new_value_scan() -> void:
        	var txt := _num_edit.text.strip_edges()
        	if not txt.is_valid_float() and not txt.is_valid_int():
        		_status_lbl.text = "Hay nhap mot so hop le (vd: 500 hoac 1200)."
        		return
        	var target_num := float(txt)
        	_mode = "VALUE_SCAN"
        	var all_entries := _collect_all_entries()
        	_scan_candidates.clear()
        	for e in all_entries:
        		var cur = _read_entry_value(e)
        		if _matches_number(cur, target_num):
        			_scan_candidates.append(e)
        	_scan_candidates.sort_custom(func(a, b): return int(a["score"]) > int(b["score"]))
        	_status_lbl.text = "Tim thay %d bien = %s. Neu nhieu, hay tieu/kiem them tien roi nhap so moi -> bam Loc lai!" % [_scan_candidates.size(), txt]
        	_render_scan_results()

        func _on_narrow_value_scan() -> void:
        	var txt := _num_edit.text.strip_edges()
        	if not txt.is_valid_float() and not txt.is_valid_int():
        		_status_lbl.text = "Hay nhap so tien moi sau khi thay doi."
        		return
        	if _scan_candidates.is_empty():
        		_on_new_value_scan()
        		return
        	var target_num := float(txt)
        	var narrowed: Array = []
        	for e in _scan_candidates:
        		var cur = _read_entry_value(e)
        		if _matches_number(cur, target_num):
        			narrowed.append(e)
        	_scan_candidates = narrowed
        	_mode = "VALUE_SCAN"
        	_status_lbl.text = "Loc con %d bien khop %s! Uu tien sua bien mau XANH." % [_scan_candidates.size(), txt]
        	_render_scan_results()

        func _render_scan_results() -> void:
        	for c in _list_box.get_children():
        		c.queue_free()
        	if _scan_candidates.is_empty():
        		var empty_lbl := Label.new()
        		empty_lbl.text = "Chua co ket qua. Nhap dung so tien dang thay trong game o o tren -> bam Tim moi."
        		empty_lbl.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
        		_list_box.add_child(empty_lbl)
        		return
        	var shown := 0
        	for e in _scan_candidates:
        		_add_entry_row(e)
        		shown += 1
        		if shown >= 60:
        			return

        func _refresh_vars() -> void:
        	for c in _list_box.get_children():
        		c.queue_free()
        	var q := _search_edit.text.strip_edges().to_lower()
        	var all_entries := _collect_all_entries()
        	var filtered: Array = []
        	for e in all_entries:
        		var lbl: String = str(e["label"])
        		var ttl: String = str(e["title"])
        		var hnt: String = str(e["hint"])
        		if q != "" and not lbl.to_lower().contains(q) and not ttl.to_lower().contains(q) and not hnt.to_lower().contains(q):
        			continue
        		if _mode == "EASY" and q == "" and int(e["safety"]) >= 2:
        			continue
        		filtered.append(e)
        	filtered.sort_custom(func(a, b): return int(a["score"]) > int(b["score"]))
        	_status_lbl.text = "Hien %d/%d bien (XANH = An toan | VANG = Can than). Khong biet ten bien? Dung 'Tim theo so'!" % [mini(filtered.size(), 80), all_entries.size()]
        	if filtered.is_empty():
        		var empty_lbl := Label.new()
        		empty_lbl.text = "Khong co bien de hieu nao o man hinh nay. Hay vao trong game roi bam 'Quet lai', hoac dung 'Tim theo so'!"
        		empty_lbl.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
        		_list_box.add_child(empty_lbl)
        		return
        	var shown := 0
        	for e in filtered:
        		_add_entry_row(e)
        		shown += 1
        		if shown >= 80:
        			return

        func _safety_color(safety: int) -> Color:
        	if safety == 0:
        		return Color(0.35, 0.95, 0.55)
        	if safety == 1:
        		return Color(0.98, 0.78, 0.28)
        	return Color(0.96, 0.45, 0.45)

        func _remember_orig(label_text: String, val) -> void:
        	if not _orig_values.has(label_text):
        		_orig_values[label_text] = val

        func _add_entry_row(entry: Dictionary) -> void:
        	if entry["kind"] == "obj":
        		_add_var_row(entry["target"], str(entry["prop"]), int(entry["type"]), str(entry["label"]), str(entry["title"]), str(entry["hint"]), int(entry["safety"]))
        	else:
        		_add_dict_row(entry["target"], entry["prop"], int(entry["type"]), str(entry["label"]), str(entry["title"]), str(entry["hint"]), int(entry["safety"]))

        func _make_card(safety: int) -> PanelContainer:
        	var card := PanelContainer.new()
        	var cs := StyleBoxFlat.new()
        	cs.bg_color = Color(0.11, 0.14, 0.21, 0.96)
        	cs.border_color = _safety_color(safety) * Color(1, 1, 1, 0.55)
        	cs.set_border_width_all(2)
        	cs.set_corner_radius_all(14)
        	cs.set_content_margin_all(14)
        	card.add_theme_stylebox_override("panel", cs)
        	return card

        func _add_var_row(obj: Object, prop: String, p_type: int, label_text: String, title_text: String, hint_text: String, safety: int) -> void:
        	if not is_instance_valid(obj):
        		return
        	var cur_val = obj.get(prop)
        	_remember_orig(label_text, cur_val)
        	var card := _make_card(safety)
        	var row := VBoxContainer.new()
        	row.add_theme_constant_override("separation", 10)
        	card.add_child(row)

        	var title_lbl := Label.new()
        	title_lbl.text = "%s = %s" % [title_text, str(cur_val)]
        	title_lbl.add_theme_font_size_override("font_size", 22)
        	title_lbl.add_theme_color_override("font_color", _safety_color(safety))
        	title_lbl.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
        	row.add_child(title_lbl)

        	var sub_lbl := Label.new()
        	sub_lbl.text = "%s (%s)" % [hint_text, label_text]
        	sub_lbl.add_theme_font_size_override("font_size", 16)
        	sub_lbl.add_theme_color_override("font_color", Color(0.75, 0.80, 0.90))
        	sub_lbl.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
        	row.add_child(sub_lbl)

        	if p_type == TYPE_BOOL:
        		var controls := HBoxContainer.new()
        		controls.add_theme_constant_override("separation", 12)
        		var is_on := bool(cur_val)
        		var toggle_b := _make_btn("DANG BAT (ON)" if is_on else "DANG TAT (OFF)", Color(0.13, 0.62, 0.36) if is_on else Color(0.25, 0.29, 0.38), Vector2(180, 56), 20)
        		toggle_b.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		toggle_b.pressed.connect(func():
        			if is_instance_valid(obj):
        				var nv := not bool(obj.get(prop))
        				obj.set(prop, nv)
        				toggle_b.text = "DANG BAT (ON)" if nv else "DANG TAT (OFF)"
        				title_lbl.text = "%s = %s" % [title_text, str(nv)]
        		)
        		controls.add_child(toggle_b)

        		var reset_b := _make_btn("Goc", Color(0.32, 0.34, 0.44), Vector2(110, 56), 19)
        		reset_b.pressed.connect(func():
        			if is_instance_valid(obj) and _orig_values.has(label_text):
        				var ov := bool(_orig_values[label_text])
        				obj.set(prop, ov)
        				toggle_b.text = "DANG BAT (ON)" if ov else "DANG TAT (OFF)"
        				title_lbl.text = "%s = %s" % [title_text, str(ov)]
        		)
        		controls.add_child(reset_b)
        		row.add_child(controls)
        	else:
        		var row1 := HBoxContainer.new()
        		row1.add_theme_constant_override("separation", 12)
        		var edit := LineEdit.new()
        		edit.text = str(cur_val)
        		edit.custom_minimum_size = Vector2(140, 56)
        		edit.add_theme_font_size_override("font_size", 22)
        		edit.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		row1.add_child(edit)

        		var set_btn := _make_btn("Luu", Color(0.14, 0.62, 0.38), Vector2(124, 56), 20)
        		set_btn.pressed.connect(func():
        			if is_instance_valid(obj):
        				var v = int(edit.text) if p_type == TYPE_INT else float(edit.text)
        				obj.set(prop, v)
        				title_lbl.text = "%s = %s" % [title_text, str(v)]
        		)
        		row1.add_child(set_btn)
        		row.add_child(row1)

        		var row2 := HBoxContainer.new()
        		row2.add_theme_constant_override("separation", 12)
        		var add10k := _make_btn("+10k", Color(0.22, 0.46, 0.86), Vector2(100, 52), 19)
        		add10k.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		add10k.pressed.connect(func():
        			if is_instance_valid(obj):
        				var nv = (int(obj.get(prop)) + 10000) if p_type == TYPE_INT else (float(obj.get(prop)) + 10000.0)
        				obj.set(prop, nv)
        				edit.text = str(nv)
        				title_lbl.text = "%s = %s" % [title_text, str(nv)]
        		)
        		row2.add_child(add10k)

        		var add100k := _make_btn("+100k", Color(0.46, 0.34, 0.88), Vector2(100, 52), 19)
        		add100k.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		add100k.pressed.connect(func():
        			if is_instance_valid(obj):
        				var nv = (int(obj.get(prop)) + 100000) if p_type == TYPE_INT else (float(obj.get(prop)) + 100000.0)
        				obj.set(prop, nv)
        				edit.text = str(nv)
        				title_lbl.text = "%s = %s" % [title_text, str(nv)]
        		)
        		row2.add_child(add100k)

        		var reset_btn := _make_btn("Goc", Color(0.32, 0.34, 0.44), Vector2(96, 52), 19)
        		reset_btn.pressed.connect(func():
        			if is_instance_valid(obj) and _orig_values.has(label_text):
        				var ov = _orig_values[label_text]
        				obj.set(prop, ov)
        				edit.text = str(ov)
        				title_lbl.text = "%s = %s" % [title_text, str(ov)]
        		)
        		row2.add_child(reset_btn)
        		row.add_child(row2)

        	_list_box.add_child(card)

        func _add_dict_row(dict_ref: Dictionary, key: Variant, p_type: int, label_text: String, title_text: String, hint_text: String, safety: int) -> void:
        	var cur_val = dict_ref.get(key)
        	_remember_orig(label_text, cur_val)
        	var card := _make_card(safety)
        	var row := VBoxContainer.new()
        	row.add_theme_constant_override("separation", 10)
        	card.add_child(row)

        	var title_lbl := Label.new()
        	title_lbl.text = "%s = %s" % [title_text, str(cur_val)]
        	title_lbl.add_theme_font_size_override("font_size", 22)
        	title_lbl.add_theme_color_override("font_color", _safety_color(safety))
        	title_lbl.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
        	row.add_child(title_lbl)

        	var sub_lbl := Label.new()
        	sub_lbl.text = "%s (%s)" % [hint_text, label_text]
        	sub_lbl.add_theme_font_size_override("font_size", 16)
        	sub_lbl.add_theme_color_override("font_color", Color(0.75, 0.80, 0.90))
        	sub_lbl.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
        	row.add_child(sub_lbl)

        	if p_type == TYPE_BOOL:
        		var controls := HBoxContainer.new()
        		controls.add_theme_constant_override("separation", 12)
        		var is_on := bool(cur_val)
        		var toggle_b := _make_btn("DANG BAT (ON)" if is_on else "DANG TAT (OFF)", Color(0.13, 0.62, 0.36) if is_on else Color(0.25, 0.29, 0.38), Vector2(180, 56), 20)
        		toggle_b.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		toggle_b.pressed.connect(func():
        			var nv := not bool(dict_ref.get(key, false))
        			dict_ref[key] = nv
        			toggle_b.text = "DANG BAT (ON)" if nv else "DANG TAT (OFF)"
        			title_lbl.text = "%s = %s" % [title_text, str(nv)]
        		)
        		controls.add_child(toggle_b)

        		var reset_b := _make_btn("Goc", Color(0.32, 0.34, 0.44), Vector2(110, 56), 19)
        		reset_b.pressed.connect(func():
        			if _orig_values.has(label_text):
        				var ov := bool(_orig_values[label_text])
        				dict_ref[key] = ov
        				toggle_b.text = "DANG BAT (ON)" if ov else "DANG TAT (OFF)"
        				title_lbl.text = "%s = %s" % [title_text, str(ov)]
        		)
        		controls.add_child(reset_b)
        		row.add_child(controls)
        	else:
        		var row1 := HBoxContainer.new()
        		row1.add_theme_constant_override("separation", 12)
        		var edit := LineEdit.new()
        		edit.text = str(cur_val)
        		edit.custom_minimum_size = Vector2(140, 56)
        		edit.add_theme_font_size_override("font_size", 22)
        		edit.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		row1.add_child(edit)

        		var set_btn := _make_btn("Luu", Color(0.14, 0.62, 0.38), Vector2(124, 56), 20)
        		set_btn.pressed.connect(func():
        			var v = int(edit.text) if p_type == TYPE_INT else float(edit.text)
        			dict_ref[key] = v
        			title_lbl.text = "%s = %s" % [title_text, str(v)]
        		)
        		row1.add_child(set_btn)
        		row.add_child(row1)

        		var row2 := HBoxContainer.new()
        		row2.add_theme_constant_override("separation", 12)
        		var add10k := _make_btn("+10k", Color(0.22, 0.46, 0.86), Vector2(100, 52), 19)
        		add10k.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		add10k.pressed.connect(func():
        			var nv = (int(dict_ref.get(key, 0)) + 10000) if p_type == TYPE_INT else (float(dict_ref.get(key, 0.0)) + 10000.0)
        			dict_ref[key] = nv
        			edit.text = str(nv)
        			title_lbl.text = "%s = %s" % [title_text, str(nv)]
        		)
        		row2.add_child(add10k)

        		var add100k := _make_btn("+100k", Color(0.46, 0.34, 0.88), Vector2(100, 52), 19)
        		add100k.size_flags_horizontal = Control.SIZE_EXPAND_FILL
        		add100k.pressed.connect(func():
        			var nv = (int(dict_ref.get(key, 0)) + 100000) if p_type == TYPE_INT else (float(dict_ref.get(key, 0.0)) + 100000.0)
        			dict_ref[key] = nv
        			edit.text = str(nv)
        			title_lbl.text = "%s = %s" % [title_text, str(nv)]
        		)
        		row2.add_child(add100k)

        		var reset_btn := _make_btn("Goc", Color(0.32, 0.34, 0.44), Vector2(96, 52), 19)
        		reset_btn.pressed.connect(func():
        			if _orig_values.has(label_text):
        				var ov = _orig_values[label_text]
        				dict_ref[key] = ov
        				edit.text = str(ov)
        				title_lbl.text = "%s = %s" % [title_text, str(ov)]
        		)
        		row2.add_child(reset_btn)
        		row.add_child(row2)

        	_list_box.add_child(card)
    """.trimIndent()

    private fun generateGodot3MenuScript(): String = """
        extends CanvasLayer
        # Auto-generated by GameModStudio (Godot 3 In-Game Floating Mod Menu)

        var _toggle_btn
        var _panel
        var _search_edit
        var _list_box
        var _is_open = false

        func _ready():
        	layer = 128
        	pause_mode = Node.PAUSE_MODE_PROCESS
        	_build_ui()

        func _build_ui():
        	_toggle_btn = Button.new()
        	_toggle_btn.text = "MOD"
        	_toggle_btn.rect_position = Vector2(16, 16)
        	_toggle_btn.rect_min_size = Vector2(72, 36)
        	_toggle_btn.connect("pressed", self, "_on_toggle_pressed")
        	add_child(_toggle_btn)

        	_panel = PanelContainer.new()
        	_panel.visible = false
        	_panel.rect_position = Vector2(16, 60)
        	_panel.rect_min_size = Vector2(330, 440)
        	add_child(_panel)

        	var root_box = VBoxContainer.new()
        	_panel.add_child(root_box)

        	var refresh_btn = Button.new()
        	refresh_btn.text = "Quet lai bien (Refresh)"
        	refresh_btn.connect("pressed", self, "_refresh_vars")
        	root_box.add_child(refresh_btn)

        	_search_edit = LineEdit.new()
        	_search_edit.placeholder_text = "Tim bien..."
        	_search_edit.connect("text_changed", self, "_on_search_changed")
        	root_box.add_child(_search_edit)

        	var scroll = ScrollContainer.new()
        	scroll.rect_min_size = Vector2(310, 350)
        	root_box.add_child(scroll)

        	_list_box = VBoxContainer.new()
        	scroll.add_child(_list_box)

        func _on_toggle_pressed():
        	_is_open = not _is_open
        	_panel.visible = _is_open
        	if _is_open:
        		_refresh_vars()

        func _on_search_changed(_text):
        	_refresh_vars()

        func _refresh_vars():
        	for c in _list_box.get_children():
        		c.queue_free()
        	var q = _search_edit.text.strip_edges().to_lower()
        	var count = 0
        	for node in get_tree().get_root().get_children():
        		if node == self:
        			continue
        		for p in node.get_property_list():
        			if (int(p["usage"]) & PROPERTY_USAGE_SCRIPT_VARIABLE) == 0:
        				continue
        			var t = int(p["type"])
        			if t != TYPE_INT and t != TYPE_REAL and t != TYPE_BOOL:
        				continue
        			var p_name = str(p["name"])
        			if p_name.begins_with("_"):
        				continue
        			var label_text = node.name + "." + p_name
        			if q != "" and label_text.to_lower().find(q) == -1:
        				continue
        			var btn = Button.new()
        			btn.text = label_text + " = " + str(node.get(p_name)) + (" [Toggle]" if t == TYPE_BOOL else " [+1000]")
        			btn.connect("pressed", self, "_on_quick_mod", [node, p_name, t, btn, label_text])
        			_list_box.add_child(btn)
        			count += 1
        			if count >= 60:
        				return

        func _on_quick_mod(node, prop, t, btn, label_text):
        	if not is_instance_valid(node):
        		return
        	var cur = node.get(prop)
        	var nv = (not bool(cur)) if t == TYPE_BOOL else ((int(cur) + 1000) if t == TYPE_INT else (float(cur) + 1000.0))
        	node.set(prop, nv)
        	btn.text = label_text + " = " + str(nv) + (" [Toggle]" if t == TYPE_BOOL else " [+1000]")
    """.trimIndent()

    private fun generateRpgMakerModPluginJs(): String = """
        /*:
         * @target MV MZ
         * @plugindesc GameModStudio Floating In-Game Mod Menu (Gold, Variables, Switches, Speed, No-Clip)
         */
        (() => {
          if (window.__GMS_INGAME_MENU__) return;
          window.__GMS_INGAME_MENU__ = true;

          let speedMult = 1;
          let open = false;

          function installSpeedPatch() {
            if (typeof SceneManager !== 'undefined' && SceneManager.updateMain && !SceneManager.__gmsPatched) {
              const _orig = SceneManager.updateMain;
              SceneManager.updateMain = function() {
                for (let i = 0; i < speedMult; i++) { _orig.call(this); }
              };
              SceneManager.__gmsPatched = true;
            }
          }

          function buildUi() {
            if (!document.body || document.getElementById('gms-mod-btn')) return;
            installSpeedPatch();

            const btn = document.createElement('button');
            btn.id = 'gms-mod-btn';
            btn.textContent = 'MOD';
            btn.style.cssText = 'position:fixed;top:14px;right:14px;z-index:99999;min-width:86px;min-height:48px;background:#6366f1;color:#fff;border:2px solid #c7d2fe;border-radius:14px;padding:10px 18px;font:700 18px sans-serif;box-shadow:0 4px 14px rgba(0,0,0,0.45);';

            const panel = document.createElement('div');
            panel.id = 'gms-mod-panel';
            panel.style.cssText = 'display:none;position:fixed;top:50%;left:50%;transform:translate(-50%,-50%);width:92vw;max-width:440px;max-height:84vh;overflow-y:auto;z-index:99999;background:rgba(15,19,28,0.97);color:#f1f5f9;border:2px solid #6366f1;border-radius:18px;padding:18px;font:16px sans-serif;box-shadow:0 12px 36px rgba(0,0,0,0.75);';

            const btnCss = 'min-height:48px;padding:10px 14px;border-radius:12px;border:none;font:700 16px sans-serif;color:#fff;background:#334155;';

            function render() {
              const gold = (window.${'$'}gameParty && ${'$'}gameParty.gold) ? ${'$'}gameParty.gold() : 0;
              const noclip = !!(window.${'$'}gamePlayer && ${'$'}gamePlayer._through);
              panel.innerHTML =
                '<div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:14px;">' +
                  '<div style="font-weight:700;font-size:20px;color:#38bdf8;">MENU MOD (RPG Maker)</div>' +
                  '<button id="gms-close" style="' + btnCss + 'background:#dc2626;min-width:84px;">X Dong</button>' +
                '</div>' +
                '<div style="font-size:18px;margin-bottom:12px;padding:10px 12px;background:#1e293b;border-radius:12px;">Tien hien co: <b id="gms-g" style="color:#4ade80;">' + gold + '</b></div>' +
                '<div style="display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-bottom:16px;">' +
                  '<button id="gms-g10k" style="' + btnCss + 'background:#16a34a;">+10.000 Tien</button>' +
                  '<button id="gms-g100k" style="' + btnCss + 'background:#0284c7;">+100.000 Tien</button>' +
                  '<button id="gms-heal" style="' + btnCss + 'background:#7c3aed;">Hoi day mau</button>' +
                  '<button id="gms-spd" style="' + btnCss + 'background:#d97706;">Toc do: ' + speedMult + 'x</button>' +
                  '<button id="gms-nc" style="' + btnCss + 'grid-column:span 2;background:' + (noclip ? '#16a34a' : '#475569') + ';">Xuyen tuong (NoClip): ' + (noclip ? 'BAT' : 'TAT') + '</button>' +
                '</div>' +
                '<div style="margin-bottom:8px;font-weight:700;color:#cbd5e1;">Chinh Bien (Variable):</div>' +
                '<div style="display:flex;gap:8px;margin-bottom:12px;">' +
                  '<input id="gms-vid" type="number" value="1" style="width:78px;min-height:48px;font-size:16px;padding:6px 10px;border-radius:10px;" placeholder="ID"/>' +
                  '<input id="gms-vval" type="text" value="999" style="flex:1;min-height:48px;font-size:16px;padding:6px 10px;border-radius:10px;" placeholder="Gia tri"/>' +
                  '<button id="gms-vset" style="' + btnCss + 'background:#16a34a;">Luu</button>' +
                '</div>' +
                '<div style="margin-bottom:8px;font-weight:700;color:#cbd5e1;">Cong tac (Switch):</div>' +
                '<div style="display:flex;gap:8px;">' +
                  '<input id="gms-sid" type="number" value="1" style="width:78px;min-height:48px;font-size:16px;padding:6px 10px;border-radius:10px;" placeholder="ID"/>' +
                  '<button id="gms-son" style="' + btnCss + 'flex:1;background:#16a34a;">BAT (ON)</button>' +
                  '<button id="gms-soff" style="' + btnCss + 'flex:1;background:#dc2626;">TAT (OFF)</button>' +
                '</div>';

              panel.querySelector('#gms-close').onclick = () => { open = false; panel.style.display = 'none'; };
              panel.querySelector('#gms-g10k').onclick = () => { try { if (window.${'$'}gameParty) { ${'$'}gameParty.gainGold(10000); render(); } } catch(e){} };
              panel.querySelector('#gms-g100k').onclick = () => { try { if (window.${'$'}gameParty) { ${'$'}gameParty.gainGold(100000); render(); } } catch(e){} };
              panel.querySelector('#gms-heal').onclick = () => { try { if (window.${'$'}gameParty) ${'$'}gameParty.members().forEach(m => m.recoverAll && m.recoverAll()); } catch(e){} };
              panel.querySelector('#gms-nc').onclick = () => { try { if (window.${'$'}gamePlayer) { ${'$'}gamePlayer.setThrough(!${'$'}gamePlayer._through); render(); } } catch(e){} };
              panel.querySelector('#gms-spd').onclick = () => { speedMult = speedMult === 1 ? 2 : (speedMult === 2 ? 4 : 1); installSpeedPatch(); render(); };
              panel.querySelector('#gms-vset').onclick = () => {
                try {
                  const id = parseInt(panel.querySelector('#gms-vid').value, 10);
                  const raw = panel.querySelector('#gms-vval').value;
                  const val = isNaN(Number(raw)) ? raw : Number(raw);
                  if (window.${'$'}gameVariables && id > 0) ${'$'}gameVariables.setValue(id, val);
                } catch(e){}
              };
              panel.querySelector('#gms-son').onclick = () => { try { const id = parseInt(panel.querySelector('#gms-sid').value, 10); if (window.${'$'}gameSwitches && id > 0) ${'$'}gameSwitches.setValue(id, true); } catch(e){} };
              panel.querySelector('#gms-soff').onclick = () => { try { const id = parseInt(panel.querySelector('#gms-sid').value, 10); if (window.${'$'}gameSwitches && id > 0) ${'$'}gameSwitches.setValue(id, false); } catch(e){} };
            }

            btn.onclick = () => {
              open = !open;
              panel.style.display = open ? 'block' : 'none';
              if (open) render();
            };

            document.body.appendChild(btn);
            document.body.appendChild(panel);
          }

          window.addEventListener('load', () => setTimeout(buildUi, 500));
        })();
    """.trimIndent()

    private fun generateRenPyModMenuRpy(): String = """
        # Auto-generated by GameModStudio (Ren'Py Floating In-Game Mod Menu)

        init 999 python:
            if "gms_mod_button" not in config.overlay_screens:
                config.overlay_screens.append("gms_mod_button")

            def _gms_list_moddable_vars():
                items = []
                for k, v in sorted(store.__dict__.items()):
                    if k.startswith("_"):
                        continue
                    if isinstance(v, (bool, int, float)):
                        items.append((k, v))
                return items[:80]

            def _gms_toggle_bool(name):
                try:
                    setattr(store, name, not bool(getattr(store, name, False)))
                except Exception:
                    pass

            def _gms_add_num(name, delta):
                try:
                    cur = getattr(store, name, 0)
                    if isinstance(cur, bool):
                        return
                    setattr(store, name, cur + delta)
                except Exception:
                    pass

            def _gms_mul_num(name, factor):
                try:
                    cur = getattr(store, name, 0)
                    if isinstance(cur, bool):
                        return
                    setattr(store, name, int(cur * factor) if isinstance(cur, int) else (cur * factor))
                except Exception:
                    pass

        screen gms_mod_button():
            zorder 190
            textbutton "MOD":
                xalign 0.98
                yalign 0.02
                padding (24, 14)
                background "#6366f1ee"
                text_color "#ffffff"
                text_size 28
                action ToggleScreen("gms_mod_panel")

        screen gms_mod_panel():
            zorder 195
            frame:
                xalign 0.5
                yalign 0.5
                xsize 680
                ysize 640
                background "#0f131cf5"
                padding (20, 20)
                vbox:
                    spacing 14
                    hbox:
                        xfill True
                        text "MENU MOD (Ren'Py)" color "#38bdf8" size 28
                        textbutton "X Dong" xalign 1.0 padding (18, 10) background "#dc2626" text_color "#ffffff" text_size 22 action Hide("gms_mod_panel")
                    viewport:
                        scrollbars "vertical"
                        mousewheel True
                        draggable True
                        ysize 520
                        vbox:
                            spacing 12
                            for var_name, var_val in _gms_list_moddable_vars():
                                frame:
                                    xfill True
                                    background "#1e293b"
                                    padding (14, 12)
                                    vbox:
                                        spacing 8
                                        text "[var_name] = [var_val]" size 22 color "#4ade80"
                                        hbox:
                                            spacing 12
                                            if isinstance(var_val, bool):
                                                textbutton ("DANG BAT (ON)" if var_val else "DANG TAT (OFF)") padding (18, 10) background ("#16a34a" if var_val else "#475569") text_color "#ffffff" text_size 20 action Function(_gms_toggle_bool, var_name)
                                            else:
                                                textbutton "+1k" padding (18, 10) background "#2563eb" text_color "#ffffff" text_size 20 action Function(_gms_add_num, var_name, 1000)
                                                textbutton "+10k" padding (18, 10) background "#16a34a" text_color "#ffffff" text_size 20 action Function(_gms_add_num, var_name, 10000)
                                                textbutton "x2" padding (18, 10) background "#7c3aed" text_color "#ffffff" text_size 20 action Function(_gms_mul_num, var_name, 2)
    """.trimIndent()

    private fun generateHtml5WebModMenuJs(): String = """
        /* GameModStudio Universal HTML5 / Cordova / Tyrano / SugarCube Floating Mod Menu */
        (() => {
          if (window.__GMS_WEB_MOD_MENU__) return;
          window.__GMS_WEB_MOD_MENU__ = true;

          let open = false;
          let tab = 'EASY';
          let candidates = [];
          const origMap = new Map();
          const kwGood = ['money','gold','coin','cash','yen','okane','shojikin','point','pt','credit','price','cost','reward','hp','mp','atk','def','exp','love','affection','pleasure','gauge','stamina','energy','unlock','day'];

          function isGoodName(lbl) {
            const low = lbl.toLowerCase();
            return kwGood.some(k => low.includes(k));
          }

          function collectTargets() {
            const out = [];
            try {
              if (window.SugarCube && SugarCube.State && SugarCube.State.variables) {
                for (const [k, v] of Object.entries(SugarCube.State.variables)) {
                  if (typeof v === 'number' || typeof v === 'boolean') {
                    out.push({ label: 'SugarCube.' + k, get: () => SugarCube.State.variables[k], set: (nv) => { SugarCube.State.variables[k] = nv; }, type: typeof v });
                  }
                }
              }
            } catch (e) {}
            try {
              if (window.TYRANO && TYRANO.kag && TYRANO.kag.stat && TYRANO.kag.stat.f) {
                for (const [k, v] of Object.entries(TYRANO.kag.stat.f)) {
                  if (typeof v === 'number' || typeof v === 'boolean') {
                    out.push({ label: 'Tyrano.f.' + k, get: () => TYRANO.kag.stat.f[k], set: (nv) => { TYRANO.kag.stat.f[k] = nv; }, type: typeof v });
                  }
                }
              }
            } catch (e) {}
            try {
              for (let i = 0; i < localStorage.length; i++) {
                const k = localStorage.key(i);
                const raw = localStorage.getItem(k);
                if (raw == null) continue;
                const num = Number(raw);
                if (raw.trim() !== '' && !isNaN(num)) {
                  out.push({ label: 'Save.' + k, get: () => Number(localStorage.getItem(k)), set: (nv) => localStorage.setItem(k, String(nv)), type: 'number' });
                } else if (raw.startsWith('{')) {
                  try {
                    const obj = JSON.parse(raw);
                    for (const [fk, fv] of Object.entries(obj)) {
                      if (typeof fv === 'number' || typeof fv === 'boolean') {
                        out.push({
                          label: 'Save[' + k + '].' + fk,
                          get: () => { try { return JSON.parse(localStorage.getItem(k))[fk]; } catch(e){ return fv; } },
                          set: (nv) => { try { const o = JSON.parse(localStorage.getItem(k)); o[fk] = nv; localStorage.setItem(k, JSON.stringify(o)); } catch(e){} },
                          type: typeof fv
                        });
                      }
                    }
                  } catch (e) {}
                }
              }
            } catch (e) {}
            return out;
          }

          function buildUi() {
            if (!document.body || document.getElementById('gms-web-btn')) return;
            const btn = document.createElement('button');
            btn.id = 'gms-web-btn';
            btn.textContent = 'MOD';
            btn.style.cssText = 'position:fixed;top:14px;right:14px;z-index:999999;min-width:88px;min-height:48px;background:#6366f1;color:#fff;border:2px solid #c7d2fe;border-radius:14px;padding:10px 18px;font:700 18px sans-serif;box-shadow:0 4px 14px rgba(0,0,0,0.45);';

            const panel = document.createElement('div');
            panel.id = 'gms-web-panel';
            panel.style.cssText = 'display:none;position:fixed;top:50%;left:50%;transform:translate(-50%,-50%);width:92vw;max-width:460px;max-height:84vh;overflow-y:auto;z-index:999999;background:rgba(15,19,28,0.97);color:#f1f5f9;border:2px solid #6366f1;border-radius:18px;padding:16px;font:16px sans-serif;';

            function render() {
              const all = collectTargets();
              const list = tab === 'SCAN' ? candidates : (tab === 'EASY' ? all.filter(x => isGoodName(x.label)) : all);
              panel.innerHTML =
                '<div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;">' +
                  '<b style="font-size:20px;color:#38bdf8;">MENU MOD (HTML5)</b>' +
                  '<button id="gms-w-close" style="min-height:46px;padding:8px 16px;border:none;border-radius:12px;background:#dc2626;color:#fff;font:700 16px sans-serif;">X Dong</button>' +
                '</div>' +
                '<div style="display:flex;gap:8px;margin-bottom:12px;">' +
                  '<button id="gms-t-easy" style="flex:1;min-height:46px;border:none;border-radius:12px;background:#16a34a;color:#fff;font:700 16px sans-serif;">De hieu</button>' +
                  '<button id="gms-t-scan" style="flex:1;min-height:46px;border:none;border-radius:12px;background:#2563eb;color:#fff;font:700 16px sans-serif;">Tim so</button>' +
                  '<button id="gms-t-all" style="flex:1;min-height:46px;border:none;border-radius:12px;background:#475569;color:#fff;font:700 16px sans-serif;">Tat ca</button>' +
                '</div>' +
                '<div style="display:flex;gap:8px;margin-bottom:12px;">' +
                  '<input id="gms-w-num" type="number" placeholder="Nhap so tien dang thay..." style="flex:1;min-height:46px;font-size:16px;padding:6px 10px;border-radius:10px;"/>' +
                  '<button id="gms-w-find" style="min-height:46px;padding:8px 14px;border:none;border-radius:10px;background:#2563eb;color:#fff;font:700 15px sans-serif;">Tim moi</button>' +
                  '<button id="gms-w-narrow" style="min-height:46px;padding:8px 14px;border:none;border-radius:10px;background:#d97706;color:#fff;font:700 15px sans-serif;">Loc lai</button>' +
                '</div>' +
                '<div id="gms-w-list"></div>';

              panel.querySelector('#gms-w-close').onclick = () => { open = false; panel.style.display = 'none'; };
              panel.querySelector('#gms-t-easy').onclick = () => { tab = 'EASY'; render(); };
              panel.querySelector('#gms-t-scan').onclick = () => { tab = 'SCAN'; render(); };
              panel.querySelector('#gms-t-all').onclick = () => { tab = 'ALL'; render(); };
              panel.querySelector('#gms-w-find').onclick = () => {
                const target = Number(panel.querySelector('#gms-w-num').value);
                if (!isNaN(target)) { candidates = collectTargets().filter(x => x.type === 'number' && Math.abs(Number(x.get()) - target) < 0.01); tab = 'SCAN'; render(); }
              };
              panel.querySelector('#gms-w-narrow').onclick = () => {
                const target = Number(panel.querySelector('#gms-w-num').value);
                if (!isNaN(target)) { candidates = (candidates.length ? candidates : collectTargets()).filter(x => x.type === 'number' && Math.abs(Number(x.get()) - target) < 0.01); tab = 'SCAN'; render(); }
              };

              const box = panel.querySelector('#gms-w-list');
              if (!list.length) {
                box.innerHTML = '<div style="padding:14px;background:#1e293b;border-radius:12px;color:#cbd5e1;">Chua co bien nao khop. Hay vao game roi bam Tim moi hoac chuyen tab Tat ca.</div>';
                return;
              }
              list.slice(0, 60).forEach(item => {
                const cur = item.get();
                if (!origMap.has(item.label)) origMap.set(item.label, cur);
                const card = document.createElement('div');
                card.style.cssText = 'background:#1e293b;border:1px solid #334155;border-radius:14px;padding:12px;margin-bottom:10px;';
                const title = document.createElement('div');
                title.style.cssText = 'font-weight:700;font-size:17px;color:#4ade80;margin-bottom:8px;word-break:break-all;';
                title.textContent = item.label + ' = ' + cur;
                card.appendChild(title);
                const actions = document.createElement('div');
                actions.style.cssText = 'display:flex;gap:8px;flex-wrap:wrap;';
                if (item.type === 'boolean') {
                  const tb = document.createElement('button');
                  tb.textContent = cur ? 'DANG BAT (ON)' : 'DANG TAT (OFF)';
                  tb.style.cssText = 'flex:1;min-height:46px;border:none;border-radius:10px;background:' + (cur ? '#16a34a' : '#475569') + ';color:#fff;font:700 15px sans-serif;';
                  tb.onclick = () => { item.set(!item.get()); render(); };
                  actions.appendChild(tb);
                } else {
                  const inp = document.createElement('input');
                  inp.type = 'number';
                  inp.value = String(cur);
                  inp.style.cssText = 'flex:1;min-height:46px;font-size:16px;padding:6px 10px;border-radius:10px;min-width:110px;';
                  const saveB = document.createElement('button');
                  saveB.textContent = 'Luu';
                  saveB.style.cssText = 'min-height:46px;padding:8px 16px;border:none;border-radius:10px;background:#16a34a;color:#fff;font:700 15px sans-serif;';
                  saveB.onclick = () => { item.set(Number(inp.value)); render(); };
                  const addB = document.createElement('button');
                  addB.textContent = '+10k';
                  addB.style.cssText = 'min-height:46px;padding:8px 14px;border:none;border-radius:10px;background:#2563eb;color:#fff;font:700 15px sans-serif;';
                  addB.onclick = () => { item.set(Number(item.get()) + 10000); render(); };
                  const undoB = document.createElement('button');
                  undoB.textContent = 'Goc';
                  undoB.style.cssText = 'min-height:46px;padding:8px 14px;border:none;border-radius:10px;background:#475569;color:#fff;font:700 15px sans-serif;';
                  undoB.onclick = () => { item.set(origMap.get(item.label)); render(); };
                  actions.appendChild(inp); actions.appendChild(saveB); actions.appendChild(addB); actions.appendChild(undoB);
                }
                card.appendChild(actions);
                box.appendChild(card);
              });
            }

            btn.onclick = () => { open = !open; panel.style.display = open ? 'block' : 'none'; if (open) render(); };
            document.body.appendChild(btn);
            document.body.appendChild(panel);
          }

          window.addEventListener('load', () => setTimeout(buildUi, 500));
        })();
    """.trimIndent()
}
