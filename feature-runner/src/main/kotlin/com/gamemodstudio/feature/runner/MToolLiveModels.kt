package com.gamemodstudio.feature.runner

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class MToolCapabilities(
    val isRpgMaker: Boolean = false,
    val supportsLiveVars: Boolean = false,
    val supportsRamScan: Boolean = false,
    val wolfAnchored: Boolean = false,
    val engineVersion: String = "WEB",
    val gold: Long = 0L,
    val speed: Int = 1,
    val noClip: Boolean = false,
    val godMode: Boolean = false,
    val oneHitKill: Boolean = false,
    val liveTranslate: Boolean = true,
    val dictSize: Int = 0,
    val frozenVarCount: Int = 0,
    val frozenSwitchCount: Int = 0,
    val varCount: Int = 0,
    val switchCount: Int = 0,
    val ramCandidateCount: Int = 0,
    val ramPinnedCount: Int = 0,
    val mapId: Int = 0,
    val playerX: Int = 0,
    val playerY: Int = 0
)

data class LiveRamEntry(
    val addr: Long,
    val value: Int,
    val label: String,
    val pinned: Boolean,
    val frozen: Boolean
)

data class RamScanResult(
    val total: Int = 0,
    val entries: List<LiveRamEntry> = emptyList()
)

data class LiveVariableItem(
    val id: Int,
    val name: String,
    val value: String,
    val prevValue: String,
    val changed: Boolean,
    val frozen: Boolean
)

data class LiveSwitchItem(
    val id: Int,
    val name: String,
    val value: Boolean,
    val frozen: Boolean
)

data class LiveCatalogItem(
    val id: Int,
    val kind: String,
    val name: String,
    val owned: Int,
    val price: Int
)

data class LiveActorItem(
    val id: Int,
    val name: String,
    val level: Int,
    val hp: Int,
    val mhp: Int,
    val mp: Int,
    val mmp: Int,
    val atk: Int,
    val def: Int
)

data class LiveMapItem(
    val id: Int,
    val name: String
)

/**
 * Resilient decoder for JSON payloads returned from `WebView.evaluateJavascript(...)`.
 * Unwraps Android WebView's quoted JSON string wrapping safely and never throws on null/malformed output.
 */
object MToolLiveCodec {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun unwrapWebViewJson(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
        if (trimmed.startsWith('"') && trimmed.endsWith('"')) {
            return runCatching {
                json.parseToJsonElement(trimmed).jsonPrimitive.content
            }.getOrNull()?.takeIf { it.isNotBlank() && it != "null" }
        }
        return trimmed
    }

    fun parseCapabilities(raw: String?): MToolCapabilities {
        val payload = unwrapWebViewJson(raw) ?: return MToolCapabilities()
        val obj = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
            ?: return MToolCapabilities()
        val isRpg = obj.bool("isRpgMaker")
        return MToolCapabilities(
            isRpgMaker = isRpg,
            supportsLiveVars = obj.bool("supportsLiveVars", isRpg),
            supportsRamScan = obj.bool("supportsRamScan", false),
            wolfAnchored = obj.bool("wolfAnchored", false),
            engineVersion = obj.str("engineVersion", "WEB"),
            gold = obj.long("gold"),
            speed = obj.int("speed", 1),
            noClip = obj.bool("noClip"),
            godMode = obj.bool("godMode"),
            oneHitKill = obj.bool("oneHitKill"),
            liveTranslate = obj.bool("liveTranslate", true),
            dictSize = obj.int("dictSize"),
            frozenVarCount = obj.int("frozenVarCount"),
            frozenSwitchCount = obj.int("frozenSwitchCount"),
            varCount = obj.int("varCount"),
            switchCount = obj.int("switchCount"),
            ramCandidateCount = obj.int("ramCandidateCount"),
            ramPinnedCount = obj.int("ramPinnedCount"),
            mapId = obj.int("mapId"),
            playerX = obj.int("playerX"),
            playerY = obj.int("playerY")
        )
    }

    fun parseVariables(raw: String?): List<LiveVariableItem> {
        val arr = parseArray(raw) ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.int("id", -1)
            if (id < 0) return@mapNotNull null
            LiveVariableItem(
                id = id,
                name = obj.str("name", "Variable #$id"),
                value = obj.str("value", "0"),
                prevValue = obj.str("prevValue", "0"),
                changed = obj.bool("changed"),
                frozen = obj.bool("frozen")
            )
        }
    }

    fun parseSwitches(raw: String?): List<LiveSwitchItem> {
        val arr = parseArray(raw) ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.int("id", -1)
            if (id < 0) return@mapNotNull null
            LiveSwitchItem(
                id = id,
                name = obj.str("name", "Switch #$id"),
                value = obj.bool("value"),
                frozen = obj.bool("frozen")
            )
        }
    }

    fun parseRamScanResult(raw: String?): RamScanResult {
        val payload = unwrapWebViewJson(raw) ?: return RamScanResult()
        val obj = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
            ?: return RamScanResult()
        val total = obj.int("total", 0)
        val arr = obj["entries"] as? JsonArray ?: return RamScanResult(total = total)
        val entries = arr.mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            val addr = item.long("addr", -1L)
            if (addr < 0L) return@mapNotNull null
            LiveRamEntry(
                addr = addr,
                value = item.int("value", 0),
                label = item.str("label", "RAM 0x${addr.toString(16)}"),
                pinned = item.bool("pinned"),
                frozen = item.bool("frozen")
            )
        }
        return RamScanResult(total = total, entries = entries)
    }

    fun parseCatalogItems(raw: String?): List<LiveCatalogItem> {
        val arr = parseArray(raw) ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.int("id")
            if (id <= 0) return@mapNotNull null
            LiveCatalogItem(
                id = id,
                kind = obj.str("kind", "item"),
                name = obj.str("name", "Item #$id"),
                owned = obj.int("owned"),
                price = obj.int("price")
            )
        }
    }

    fun parseParty(raw: String?): List<LiveActorItem> {
        val arr = parseArray(raw) ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.int("id")
            if (id <= 0) return@mapNotNull null
            LiveActorItem(
                id = id,
                name = obj.str("name", "Actor #$id"),
                level = obj.int("level", 1),
                hp = obj.int("hp"),
                mhp = obj.int("mhp", 1),
                mp = obj.int("mp"),
                mmp = obj.int("mmp"),
                atk = obj.int("atk"),
                def = obj.int("def")
            )
        }
    }

    fun parseMaps(raw: String?): List<LiveMapItem> {
        val arr = parseArray(raw) ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.int("id")
            if (id <= 0) return@mapNotNull null
            LiveMapItem(
                id = id,
                name = obj.str("name", "Map #$id")
            )
        }
    }

    fun escapeJsString(input: String): String = buildString(input.length + 8) {
        for (ch in input) {
            when (ch) {
                '\\' -> append("\\\\")
                '\'' -> append("\\'")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(ch)
            }
        }
    }

    private fun parseArray(raw: String?): JsonArray? {
        val payload = unwrapWebViewJson(raw) ?: return null
        return runCatching { json.parseToJsonElement(payload) as? JsonArray }.getOrNull()
    }

    private fun JsonObject.str(key: String, default: String = ""): String =
        (this[key] as? JsonPrimitive)?.content ?: default

    private fun JsonObject.int(key: String, default: Int = 0): Int =
        (this[key] as? JsonPrimitive)?.intOrNull ?: default

    private fun JsonObject.long(key: String, default: Long = 0L): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: default

    private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: default
}
