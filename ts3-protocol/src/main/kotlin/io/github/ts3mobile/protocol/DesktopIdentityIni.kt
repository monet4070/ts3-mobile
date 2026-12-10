package io.github.ts3mobile.protocol

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

enum class DesktopIniError {
    BACKUP_FILE_SELECTED,
    MULTIPLE_IDENTITIES,
    MISSING_IDENTITY,
    TOO_LARGE,
    INVALID_FORMAT,
}

internal object DesktopIdentityIni {
    private val displayKeys = setOf("id", "nickname", "phonetic_nickname", "description", "name")
    private val quotedIdentityValue = Regex("\"([0-9]{1,19}V[A-Za-z0-9+/]+={0,2})\"")
    private val rawIdentityValue = Regex("([0-9]{1,19}V[A-Za-z0-9+/]+={0,2})")
    private val backupMagic = "TS3M-ID-BACKUP\u0000\u0000".toByteArray(Charsets.US_ASCII)
    private val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    fun normalize(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
        if (bytes.size > Ts3IdentityCodec.MAX_MATERIAL_BYTES) throw InvalidIdentityMaterial(DesktopIniError.TOO_LARGE)
        if (startsWith(bytes, 0, backupMagic)) throw InvalidIdentityMaterial(DesktopIniError.BACKUP_FILE_SELECTED)
        if (hasUtf16Bom(bytes) || bytes.any { it == 0.toByte() }) {
            throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
        }

        val startOffset = if (startsWith(bytes, 0, utf8Bom)) utf8Bom.size else 0
        if (containsSequence(bytes, startOffset, utf8Bom)) {
            throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
        }

        var inIdentitySection = false
        var canonicalPayload: String? = null
        var cursor = startOffset
        while (cursor < bytes.size) {
            var lineEnd = cursor
            while (lineEnd < bytes.size && bytes[lineEnd] != '\n'.code.toByte()) {
                if (bytes[lineEnd] == '\r'.code.toByte()) {
                    if (lineEnd + 1 >= bytes.size || bytes[lineEnd + 1] != '\n'.code.toByte()) {
                        throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
                    }
                    break
                }
                lineEnd++
            }
            val nextCursor =
                when {
                    lineEnd >= bytes.size -> bytes.size
                    bytes[lineEnd] == '\r'.code.toByte() -> lineEnd + 2
                    else -> lineEnd + 1
                }
            val trimmedStart = skipHorizontalSpace(bytes, cursor, lineEnd)
            val trimmedEnd = skipTrailingHorizontalSpace(bytes, trimmedStart, lineEnd)
            cursor = nextCursor
            if (trimmedStart >= trimmedEnd) continue

            val first = bytes[trimmedStart].toInt() and 0xFF
            if (first == ';'.code || first == '#'.code) {
                rejectControlBytes(bytes, trimmedStart, trimmedEnd)
                continue
            }
            if (first == '['.code) {
                val section = decodeStrictUtf8(bytes, trimmedStart, trimmedEnd)
                if (section == "[Identity]") {
                    if (inIdentitySection) throw InvalidIdentityMaterial(DesktopIniError.MULTIPLE_IDENTITIES)
                    inIdentitySection = true
                    continue
                }
                throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
            }
            if (!inIdentitySection) throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)

            val equalsIndex = indexOfByte(bytes, trimmedStart, trimmedEnd, '='.code.toByte())
            if (equalsIndex < 0) throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
            val keyEnd = skipTrailingHorizontalSpace(bytes, trimmedStart, equalsIndex)
            val key = decodeStrictUtf8(bytes, trimmedStart, keyEnd)
            val valueStart = skipHorizontalSpace(bytes, equalsIndex + 1, trimmedEnd)
            when (key) {
                "identity" -> {
                    val field = decodeStrictUtf8(bytes, valueStart, trimmedEnd)
                    val matched =
                        quotedIdentityValue.matchEntire(field)?.groupValues?.get(1)
                            ?: rawIdentityValue.matchEntire(field)?.groupValues?.get(1)
                            ?: throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
                    if (canonicalPayload != null) throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
                    canonicalPayload = "\"$matched\""
                }
                in displayKeys -> {
                    // Display fields may carry local encodings (e.g. GBK nicknames on Windows);
                    // drop them after checking for illegal control characters.
                    rejectControlBytes(bytes, valueStart, trimmedEnd)
                }
                else -> throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
            }
        }
        val finalValue = canonicalPayload ?: throw InvalidIdentityMaterial(DesktopIniError.MISSING_IDENTITY)
        return "[Identity]\r\nidentity=$finalValue\r\n"
    }

    private fun decodeStrictUtf8(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): String {
        val length = end - start
        if (length <= 0) return ""
        val decoded = CharBuffer.allocate(length)
        return try {
            val decoder =
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, start, length), decoded, true).let {
                if (!it.isUnderflow) it.throwException()
            }
            decoder.flush(decoded).let { if (!it.isUnderflow) it.throwException() }
            decoded.flip()
            val text = decoded.toString()
            if (text.any { it == '\uFEFF' || (it.isISOControl() && it != '\t') }) {
                throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
            }
            text
        } catch (_: CharacterCodingException) {
            throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
        } finally {
            decoded.array().fill('\u0000')
        }
    }

    private fun rejectControlBytes(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ) {
        for (i in start until end) {
            val unsigned = bytes[i].toInt() and 0xFF
            if ((unsigned < 0x20 && unsigned != '\t'.code) || unsigned == 0x7F) {
                throw InvalidIdentityMaterial(DesktopIniError.INVALID_FORMAT)
            }
        }
    }

    private fun skipHorizontalSpace(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): Int {
        var i = start
        while (i < end && (bytes[i] == ' '.code.toByte() || bytes[i] == '\t'.code.toByte())) i++
        return i
    }

    private fun skipTrailingHorizontalSpace(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): Int {
        var i = end
        while (i > start && (bytes[i - 1] == ' '.code.toByte() || bytes[i - 1] == '\t'.code.toByte())) i--
        return i
    }

    private fun indexOfByte(
        bytes: ByteArray,
        start: Int,
        end: Int,
        target: Byte,
    ): Int {
        for (i in start until end) {
            if (bytes[i] == target) return i
        }
        return -1
    }

    private fun hasUtf16Bom(bytes: ByteArray): Boolean =
        bytes.size >= 2 && (
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
        )

    private fun startsWith(
        bytes: ByteArray,
        offset: Int,
        prefix: ByteArray,
    ): Boolean {
        if (offset + prefix.size > bytes.size) return false
        for (i in prefix.indices) {
            if (bytes[offset + i] != prefix[i]) return false
        }
        return true
    }

    private fun containsSequence(
        bytes: ByteArray,
        from: Int,
        needle: ByteArray,
    ): Boolean {
        val last = bytes.size - needle.size
        for (i in from..last) {
            if (startsWith(bytes, i, needle)) return true
        }
        return false
    }
}
