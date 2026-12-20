package com.gamemodstudio.core.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Pure-Kotlin Save File Editor codec for:
 * - RPG Maker MV (`.rpgsave` — LZ-String Base64)
 * - RPG Maker MZ (`.rmmzsave` — Zlib/Deflate binary payload)
 * - Plain JSON saves
 */
object RpgMakerSaveCodec {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = false }

    enum class SaveFormat {
        MV_LZSTRING_BASE64,
        MZ_ZLIB,
        PLAIN_JSON
    }

    data class DecodedSave(
        val format: SaveFormat,
        val jsonText: String,
        val gold: Int?,
        val switches: Map<Int, Boolean>,
        val variables: Map<Int, String>
    )

    fun decodeFile(saveFile: File): DecodedSave {
        val rawBytes = saveFile.readBytes()
        val ext = saveFile.extension.lowercase()
        val (format, jsonText) = when {
            ext == "rmmzsave" -> {
                val inflated = runCatching { inflateZlib(rawBytes) }.getOrNull()
                if (inflated != null && inflated.trimStart().startsWith("{")) {
                    SaveFormat.MZ_ZLIB to inflated
                } else {
                    val asText = rawBytes.toString(Charsets.UTF_8).trim()
                    if (asText.startsWith("{")) SaveFormat.PLAIN_JSON to asText
                    else SaveFormat.MV_LZSTRING_BASE64 to decompressLzBase64(asText)
                }
            }
            rawBytes.toString(Charsets.UTF_8).trimStart().startsWith("{") -> {
                SaveFormat.PLAIN_JSON to rawBytes.toString(Charsets.UTF_8)
            }
            else -> {
                val asText = rawBytes.toString(Charsets.UTF_8).trim()
                val lz = runCatching { decompressLzBase64(asText) }.getOrNull()
                if (lz != null && lz.trimStart().startsWith("{")) {
                    SaveFormat.MV_LZSTRING_BASE64 to lz
                } else {
                    SaveFormat.MZ_ZLIB to inflateZlib(rawBytes)
                }
            }
        }

        val root = json.parseToJsonElement(jsonText) as JsonObject
        val gold = (root["party"] as? JsonObject)?.get("_gold")?.let { (it as? JsonPrimitive)?.intOrNull }

        val switches = linkedMapOf<Int, Boolean>()
        val swArr = ((root["switches"] as? JsonObject)?.get("_data") as? JsonArray)
            ?: ((root["switches"] as? JsonObject)?.get("@a") as? JsonArray)
        swArr?.forEachIndexed { idx, el ->
            if (idx > 0) {
                (el as? JsonPrimitive)?.booleanOrNull?.let { switches[idx] = it }
            }
        }

        val variables = linkedMapOf<Int, String>()
        val varArr = ((root["variables"] as? JsonObject)?.get("_data") as? JsonArray)
            ?: ((root["variables"] as? JsonObject)?.get("@a") as? JsonArray)
        varArr?.forEachIndexed { idx, el ->
            if (idx > 0 && el !is JsonNull) {
                (el as? JsonPrimitive)?.content?.let { variables[idx] = it }
            }
        }

        return DecodedSave(
            format = format,
            jsonText = jsonText,
            gold = gold,
            switches = switches,
            variables = variables
        )
    }

    fun applyEditsAndEncode(
        originalJsonText: String,
        format: SaveFormat,
        newGold: Int? = null,
        updatedSwitches: Map<Int, Boolean> = emptyMap(),
        updatedVariables: Map<Int, String> = emptyMap()
    ): ByteArray {
        val root = (json.parseToJsonElement(originalJsonText) as JsonObject).toMutableMap()

        if (newGold != null) {
            val party = (root["party"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            party["_gold"] = JsonPrimitive(newGold)
            root["party"] = JsonObject(party)
        }

        if (updatedSwitches.isNotEmpty()) {
            val swObj = (root["switches"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            val key = if (swObj.containsKey("@a")) "@a" else "_data"
            val current: MutableList<JsonElement> =
                (swObj[key] as? JsonArray)?.toMutableList() ?: mutableListOf(JsonNull)
            for ((idx, boolVal) in updatedSwitches) {
                while (current.size <= idx) current.add(JsonNull)
                current[idx] = JsonPrimitive(boolVal)
            }
            swObj[key] = JsonArray(current)
            root["switches"] = JsonObject(swObj)
        }

        if (updatedVariables.isNotEmpty()) {
            val varObj = (root["variables"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            val key = if (varObj.containsKey("@a")) "@a" else "_data"
            val current: MutableList<JsonElement> =
                (varObj[key] as? JsonArray)?.toMutableList() ?: mutableListOf(JsonNull)
            for ((idx, rawVal) in updatedVariables) {
                while (current.size <= idx) current.add(JsonNull)
                val prim: JsonElement = rawVal.toIntOrNull()?.let { JsonPrimitive(it) }
                    ?: rawVal.toDoubleOrNull()?.let { JsonPrimitive(it) }
                    ?: rawVal.lowercase().let { if (it == "true" || it == "false") JsonPrimitive(it.toBoolean()) else JsonPrimitive(rawVal) }
                current[idx] = prim
            }
            varObj[key] = JsonArray(current)
            root["variables"] = JsonObject(varObj)
        }

        val updatedJson = JsonObject(root).toString()
        return when (format) {
            SaveFormat.MV_LZSTRING_BASE64 -> compressLzBase64(updatedJson).toByteArray(Charsets.UTF_8)
            SaveFormat.MZ_ZLIB -> deflateZlib(updatedJson)
            SaveFormat.PLAIN_JSON -> updatedJson.toByteArray(Charsets.UTF_8)
        }
    }

    private fun deflateZlib(text: String): ByteArray {
        val input = text.toByteArray(Charsets.UTF_8)
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size)
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun inflateZlib(bytes: ByteArray): String {
        val inflater = Inflater()
        inflater.setInput(bytes)
        val out = ByteArrayOutputStream(bytes.size * 2)
        val buf = ByteArray(4096)
        while (!inflater.finished()) {
            val count = inflater.inflate(buf)
            if (count == 0 && inflater.needsInput()) break
            out.write(buf, 0, count)
        }
        inflater.end()
        return out.toString(Charsets.UTF_8.name())
    }

    // ---- Pure Kotlin LZ-String Base64 Implementation (compatible with pieroxy/lz-string) ----

    private const val KEY_STR_BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="
    private val BASE64_REVERSE = IntArray(128) { -1 }.apply {
        for (i in KEY_STR_BASE64.indices) {
            this[KEY_STR_BASE64[i].code] = i
        }
    }

    fun compressLzBase64(input: String): String {
        if (input.isEmpty()) return ""
        val res = lzCompress(input, 6) { a -> KEY_STR_BASE64[a] }
        return when (res.length % 4) {
            1 -> "$res==="
            2 -> "$res=="
            3 -> "$res="
            else -> res
        }
    }

    fun decompressLzBase64(input: String): String {
        if (input.isEmpty()) return ""
        return lzDecompress(input.length, 32) { idx ->
            val code = input[idx].code
            if (code < BASE64_REVERSE.size) BASE64_REVERSE[code] else 0
        }
    }

    private fun lzCompress(
        uncompressed: String,
        bitsPerChar: Int,
        getCharFromInt: (Int) -> Char
    ): String {
        val dict = HashMap<String, Int>()
        val dictToCreate = HashMap<String, Boolean>()
        var c: String
        var wc: String
        var w = ""
        var enlargeIn = 2
        var dictSize = 3
        var numBits = 2
        val data = StringBuilder()
        var dataVal = 0
        var dataPos = 0

        fun writeBits(nBits: Int, value: Int) {
            var v = value
            for (i in 0 until nBits) {
                dataVal = (dataVal shl 1) or (v and 1)
                if (dataPos == bitsPerChar - 1) {
                    dataPos = 0
                    data.append(getCharFromInt(dataVal))
                    dataVal = 0
                } else {
                    dataPos++
                }
                v = v ushr 1
            }
        }

        for (ii in uncompressed.indices) {
            c = uncompressed[ii].toString()
            if (!dict.containsKey(c)) {
                dict[c] = dictSize++
                dictToCreate[c] = true
            }
            wc = w + c
            if (dict.containsKey(wc)) {
                w = wc
            } else {
                if (dictToCreate.containsKey(w)) {
                    if (w[0].code < 256) {
                        writeBits(numBits, 0)
                        writeBits(8, w[0].code)
                    } else {
                        writeBits(numBits, 1)
                        writeBits(16, w[0].code)
                    }
                    enlargeIn--
                    if (enlargeIn == 0) {
                        enlargeIn = 1 shl numBits
                        numBits++
                    }
                    dictToCreate.remove(w)
                } else {
                    writeBits(numBits, dict.getValue(w))
                }
                enlargeIn--
                if (enlargeIn == 0) {
                    enlargeIn = 1 shl numBits
                    numBits++
                }
                dict[wc] = dictSize++
                w = c
            }
        }

        if (w.isNotEmpty()) {
            if (dictToCreate.containsKey(w)) {
                if (w[0].code < 256) {
                    writeBits(numBits, 0)
                    writeBits(8, w[0].code)
                } else {
                    writeBits(numBits, 1)
                    writeBits(16, w[0].code)
                }
                enlargeIn--
                if (enlargeIn == 0) {
                    enlargeIn = 1 shl numBits
                    numBits++
                }
                dictToCreate.remove(w)
            } else {
                writeBits(numBits, dict.getValue(w))
            }
            enlargeIn--
            if (enlargeIn == 0) {
                enlargeIn = 1 shl numBits
                numBits++
            }
        }

        writeBits(numBits, 2)
        while (true) {
            dataVal = dataVal shl 1
            if (dataPos == bitsPerChar - 1) {
                data.append(getCharFromInt(dataVal))
                break
            } else {
                dataPos++
            }
        }
        return data.toString()
    }

    private fun lzDecompress(
        length: Int,
        resetValue: Int,
        getNextValue: (Int) -> Int
    ): String {
        val dictionary = ArrayList<String>()
        var enlargeIn = 4
        var dictSize = 4
        var numBits = 3
        val result = StringBuilder()
        var dataVal = getNextValue(0)
        var dataPosition = resetValue
        var dataIndex = 1

        for (i in 0..2) dictionary.add(i.toString())

        fun readBits(n: Int): Int {
            var bits = 0
            var maxPower = 1 shl n
            var power = 1
            while (power != maxPower) {
                val resb = dataVal and dataPosition
                dataPosition = dataPosition shr 1
                if (dataPosition == 0) {
                    dataPosition = resetValue
                    dataVal = if (dataIndex < length) getNextValue(dataIndex++) else 0
                }
                bits = bits or ((if (resb > 0) 1 else 0) * power)
                power = power shl 1
            }
            return bits
        }

        val next = readBits(2)
        val firstChar = when (next) {
            0 -> readBits(8).toChar().toString()
            1 -> readBits(16).toChar().toString()
            2 -> return ""
            else -> ""
        }
        dictionary.add(firstChar)
        var w = firstChar
        result.append(firstChar)

        while (true) {
            if (dataIndex > length) return ""
            val cc = readBits(numBits)
            val cStr = when (cc) {
                0 -> {
                    dictionary.add(readBits(8).toChar().toString())
                    enlargeIn--
                    (dictSize++).toString()
                    dictionary[dictSize - 1]
                }
                1 -> {
                    dictionary.add(readBits(16).toChar().toString())
                    enlargeIn--
                    (dictSize++).toString()
                    dictionary[dictSize - 1]
                }
                2 -> return result.toString()
                else -> {
                    if (cc < dictionary.size) dictionary[cc]
                    else if (cc == dictSize) w + w[0]
                    else return result.toString()
                }
            }

            if (enlargeIn == 0) {
                enlargeIn = 1 shl numBits
                numBits++
            }
            result.append(cStr)
            dictionary.add(w + cStr[0])
            dictSize++
            enlargeIn--
            w = cStr
            if (enlargeIn == 0) {
                enlargeIn = 1 shl numBits
                numBits++
            }
        }
    }
}
