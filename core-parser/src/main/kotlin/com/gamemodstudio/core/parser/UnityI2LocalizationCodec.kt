package com.gamemodstudio.core.parser

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class UnityI2Term(
    val termIndex: Int,
    val termKey: String,
    val termType: Int,
    val languages: List<String>,
    val primaryLangIndex: Int,
    val primaryText: String
)

data class UnityI2Source(
    val pathId: Long,
    val assetName: String,
    val terms: List<UnityI2Term>
)

/**
 * Pure-Kotlin binary reader and exact-alignment patcher for Unity `I2.Loc` (`I2Languages`)
 * `MonoBehaviour` (ClassID 114) localization databases inside `.assets` and `UnityFS` bundles.
 *
 * Preserves every non-text term (`TermType != 0`, e.g., TextMeshPro fonts/sprites), every flag byte,
 * every touch override, and the entire trailing `mLanguages` / Google Sync metadata block verbatim.
 */
object UnityI2LocalizationCodec {

    private const val TERM_TYPE_TEXT = 0

    private data class RawI2Term(
        val term: String,
        val termType: Int,
        val description: String?, // Present in legacy I2 builds that serialize TermData.Description
        val languages: List<String>,
        val flags: ByteArray,
        val languagesTouch: List<String>
    )

    private data class ParsedI2MonoBehaviour(
        val assetName: String,
        val headerPrefix: ByteArray,
        val hasDescriptionField: Boolean,
        val terms: List<RawI2Term>,
        val tailBytes: ByteArray
    )

    fun extractI2Source(pathId: Long, rawMonoBehaviour: ByteArray, order: ByteOrder = ByteOrder.LITTLE_ENDIAN): UnityI2Source? {
        val parsed = parseMonoBehaviour(rawMonoBehaviour, order) ?: return null
        val textTerms = parsed.terms.mapIndexedNotNull { idx, raw ->
            if (raw.termType != TERM_TYPE_TEXT) return@mapIndexedNotNull null
            val primaryIdx = choosePrimaryLanguageIndex(raw.languages) ?: return@mapIndexedNotNull null
            val text = raw.languages[primaryIdx]
            if (text.isBlank()) return@mapIndexedNotNull null
            UnityI2Term(
                termIndex = idx,
                termKey = raw.term,
                termType = raw.termType,
                languages = raw.languages,
                primaryLangIndex = primaryIdx,
                primaryText = text
            )
        }
        if (textTerms.isEmpty()) return null
        return UnityI2Source(pathId = pathId, assetName = parsed.assetName, terms = textTerms)
    }

    /**
     * Patches selected `(termIndex, langIndex) -> translatedText` entries inside an `I2Languages`
     * `MonoBehaviour` payload while preserving all untouched terms, fonts, sprites, and tail metadata.
     */
    fun patchI2MonoBehaviour(
        rawMonoBehaviour: ByteArray,
        patchesByTermAndLang: Map<Pair<Int, Int>, String>,
        order: ByteOrder = ByteOrder.LITTLE_ENDIAN
    ): ByteArray {
        if (patchesByTermAndLang.isEmpty()) return rawMonoBehaviour
        val parsed = parseMonoBehaviour(rawMonoBehaviour, order) ?: return rawMonoBehaviour

        val out = ByteArrayOutputStream(rawMonoBehaviour.size + 8192)
        fun writeI32(v: Int) {
            out.write(ByteBuffer.allocate(4).order(order).putInt(v).array())
        }
        fun writeAlignedString(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeI32(bytes.size)
            out.write(bytes)
            repeat(align4(bytes.size) - bytes.size) { out.write(0) }
        }

        out.write(parsed.headerPrefix)
        writeI32(parsed.terms.size)
        parsed.terms.forEachIndexed { idx, term ->
            writeAlignedString(term.term)
            writeI32(term.termType)
            if (parsed.hasDescriptionField) {
                writeAlignedString(term.description.orEmpty())
            }
            writeI32(term.languages.size)
            term.languages.forEachIndexed { langIdx, origText ->
                val patched = patchesByTermAndLang[idx to langIdx] ?: origText
                writeAlignedString(patched)
            }
            writeI32(term.flags.size)
            out.write(term.flags)
            repeat(align4(term.flags.size) - term.flags.size) { out.write(0) }
            writeI32(term.languagesTouch.size)
            for (touchStr in term.languagesTouch) {
                writeAlignedString(touchStr)
            }
        }
        out.write(parsed.tailBytes)
        return out.toByteArray()
    }

    private fun choosePrimaryLanguageIndex(languages: List<String>): Int? {
        if (languages.isEmpty()) return null
        // Slot 0 is I2 Localization's default fallback language (e.g. English on _EN builds, JP on _JP builds)
        if (languages[0].isNotBlank()) return 0
        val firstNonBlank = languages.indexOfFirst { it.isNotBlank() }
        return if (firstNonBlank >= 0) firstNonBlank else null
    }

    private fun parseMonoBehaviour(bytes: ByteArray, order: ByteOrder): ParsedI2MonoBehaviour? {
        if (bytes.size < 64) return null
        val buf = ByteBuffer.wrap(bytes).order(order)

        // Standard Unity MonoBehaviour header:
        // m_GameObject (12B PPtr) + m_Enabled (4B) + m_Script (12B PPtr) + m_Name (aligned string)
        val nameLen = buf.getInt(28)
        if (nameLen <= 0 || nameLen > 128 || 32 + nameLen > bytes.size) return null
        val assetName = String(bytes, 32, nameLen, Charsets.UTF_8)
        if (!assetName.contains("I2Languages", ignoreCase = true) &&
            !assetName.contains("LanguageSource", ignoreCase = true)
        ) {
            return null
        }

        val afterNamePos = 32 + align4(nameLen)
        // LanguageSourceData prefix before mTerms count varies slightly by I2 version (typically 12 bytes = 3x4B flags/bools).
        val candidateOffsets = listOf(afterNamePos + 12, afterNamePos + 8, afterNamePos + 16, afterNamePos + 4, afterNamePos)
        for (termsCountPos in candidateOffsets) {
            if (termsCountPos + 4 > bytes.size) continue
            for (hasDesc in listOf(false, true)) {
                val parsed = tryParseTermsFrom(bytes, buf, assetName, termsCountPos, hasDesc)
                if (parsed != null) return parsed
            }
        }
        return null
    }

    private fun tryParseTermsFrom(
        bytes: ByteArray,
        buf: ByteBuffer,
        assetName: String,
        termsCountPos: Int,
        hasDescription: Boolean
    ): ParsedI2MonoBehaviour? {
        val termCount = buf.getInt(termsCountPos)
        if (termCount !in 1..200_000) return null

        var p = termsCountPos + 4
        fun readAlignedString(): String? {
            if (p + 4 > bytes.size) return null
            val len = buf.getInt(p)
            p += 4
            if (len < 0 || len > 512 * 1024 || p + len > bytes.size) return null
            val s = String(bytes, p, len, Charsets.UTF_8)
            p += align4(len)
            return if (p <= bytes.size) s else null
        }

        val terms = ArrayList<RawI2Term>(termCount.coerceAtMost(4096))
        for (i in 0 until termCount) {
            val termKey = readAlignedString() ?: return null
            if (p + 8 > bytes.size) return null
            val termType = buf.getInt(p); p += 4
            if (termType !in 0..20) return null

            val desc = if (hasDescription) readAlignedString() ?: return null else null

            if (p + 4 > bytes.size) return null
            val langCount = buf.getInt(p); p += 4
            if (langCount !in 0..64) return null
            val langs = ArrayList<String>(langCount)
            for (j in 0 until langCount) {
                langs += readAlignedString() ?: return null
            }

            if (p + 4 > bytes.size) return null
            val flagCount = buf.getInt(p); p += 4
            if (flagCount !in 0..64 || p + align4(flagCount) > bytes.size) return null
            val flags = bytes.copyOfRange(p, p + flagCount)
            p += align4(flagCount)

            if (p + 4 > bytes.size) return null
            val touchCount = buf.getInt(p); p += 4
            if (touchCount !in 0..64) return null
            val touches = ArrayList<String>(touchCount)
            for (j in 0 until touchCount) {
                touches += readAlignedString() ?: return null
            }

            terms += RawI2Term(
                term = termKey,
                termType = termType,
                description = desc,
                languages = langs,
                flags = flags,
                languagesTouch = touches
            )
        }

        // Validate tail: remaining bytes after mTerms must be sane (contains CaseInsensitive, OnMissing, mLanguages, etc.)
        val remaining = bytes.size - p
        if (remaining < 8 || remaining > 128 * 1024) return null

        return ParsedI2MonoBehaviour(
            assetName = assetName,
            headerPrefix = bytes.copyOfRange(0, termsCountPos),
            hasDescriptionField = hasDescription,
            terms = terms,
            tailBytes = bytes.copyOfRange(p, bytes.size)
        )
    }

    private fun align4(n: Int): Int = (n + 3) and 3.inv()
}
