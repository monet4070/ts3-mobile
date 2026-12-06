package io.github.ts3mobile.protocol

import java.io.ByteArrayOutputStream
import java.nio.file.Path

const val MAX_TEXT_INPUT_BYTES = 1_024
const val MAX_TEXT_EVENT_BYTES = 16_384
const val MAX_POKE_INPUT_BYTES = 100

fun String.boundedText(maxUtf8Bytes: Int): String {
    require(maxUtf8Bytes >= 0) { "maxUtf8Bytes must be non-negative" }
    if (isEmpty() || maxUtf8Bytes == 0) return ""
    if (length * 4 <= maxUtf8Bytes) return this
    var usedBytes = 0
    var index = 0
    while (index < length) {
        val codePoint = Character.codePointAt(this, index)
        val charCount = Character.charCount(codePoint)
        val utf8Len =
            when {
                codePoint <= 0x7F -> 1
                codePoint <= 0x7FF -> 2
                codePoint <= 0xFFFF -> 3
                else -> 4
            }
        if (usedBytes + utf8Len > maxUtf8Bytes) break
        usedBytes += utf8Len
        index += charCount
    }
    return if (index == length) this else substring(0, index)
}

enum class TextTargetMode {
    PRIVATE,
    CHANNEL,
    SERVER,
    UNKNOWN,
}

sealed interface TextTarget {
    data class Channel(val channelId: Int) : TextTarget

    data class Private(
        val clientId: Int,
        val expectedUid: String? = null,
    ) : TextTarget
}

enum class TextEventIssue {
    NONE,
    TRUNCATED,
    MISSING_BODY,
}

data class Ts3TextEvent(
    val mode: TextTargetMode,
    val targetId: Int?,
    val invokerId: Int?,
    val invokerUid: String?,
    val invokerName: String?,
    val body: String,
    val issue: TextEventIssue? = null,
) {
    override fun toString(): String = "Ts3TextEvent(mode=$mode, issue=$issue, content=<redacted>)"
}

data class Ts3PokeEvent(
    val invokerId: Int?,
    val invokerUid: String?,
    val invokerName: String?,
    val body: String,
    val issue: TextEventIssue? = null,
) {
    override fun toString(): String = "Ts3PokeEvent(issue=$issue, content=<redacted>)"
}

enum class TextRejection {
    PERMISSION,
    INVALID_INPUT,
    SERVER,
}

enum class TextNotSentReason {
    INVALID_INPUT,
    BUSY,
    NOT_CONNECTED,
    CONTEXT_CHANGED,
}

sealed interface TextSendOutcome {
    data object Accepted : TextSendOutcome

    data object Unknown : TextSendOutcome

    data object Unsupported : TextSendOutcome

    data class Rejected(
        val reason: TextRejection,
        val errorCode: Int? = null,
    ) : TextSendOutcome

    data class NotSent(val reason: TextNotSentReason) : TextSendOutcome
}

enum class ChannelFileFailure {
    REJECTED,
    TIMED_OUT,
    RECONNECT_REQUIRED,
    TOO_LARGE,
    SESSION_CHANGED,
    BUSY,
    INVALID_RESPONSE,
    IO,
    FAILED,
}

sealed interface ChannelFileResult<out T> {
    data class Success<T>(val value: T) : ChannelFileResult<T>

    data class Failed(val reason: ChannelFileFailure) : ChannelFileResult<Nothing>
}

data class ChannelFileEntry(
    val name: String,
    val directory: Boolean,
    val size: Long = 0L,
    val modifiedSeconds: Long = 0L,
)

interface ChannelFiles {
    fun isCurrent(): Boolean

    suspend fun list(directory: String): ChannelFileResult<List<ChannelFileEntry>>

    suspend fun stageDownload(
        remotePath: String,
        cacheDirectory: Path,
    ): ChannelFileResult<Path>
}

fun interface ServerImages {
    suspend fun download(image: ServerImage): ChannelFileResult<ByteArray>
}

fun interface AttachmentDownload {
    fun isCurrent(): Boolean = true

    suspend fun stage(cacheDirectory: Path): ChannelFileResult<Path>
}

data class ChannelAttachment(
    val serverUid: VirtualServerUid,
    val channelId: Int,
    val directory: String,
    val fileName: String,
    val remotePath: String,
) {
    override fun toString(): String = "ChannelAttachment(channelId=$channelId, content=<redacted>)"

    companion object {
        private const val SCHEME_PREFIX = "ts3file://"
        private const val MAX_RAW_URI_LENGTH = 2_048
        private const val MAX_PATH_BYTES = 1_024
        private const val MAX_NAME_BYTES = 255

        fun parse(raw: String): ChannelAttachment? {
            if (raw.length > MAX_RAW_URI_LENGTH || !raw.startsWith(SCHEME_PREFIX, ignoreCase = true)) return null
            if (raw.any { it.isWhitespace() || it.isISOControl() }) return null
            val remainder = raw.substring(SCHEME_PREFIX.length)
            val queryStart = remainder.indexOf('?')
            if (queryStart <= 0 || '#' in remainder) return null
            val hostPart = remainder.substring(0, queryStart)
            if (hostPart.isBlank() || '/' in hostPart) return null
            val queryPart = remainder.substring(queryStart + 1)
            if (queryPart.isEmpty()) return null

            val params = LinkedHashMap<String, String>()
            for (pair in queryPart.split('&')) {
                if (pair.isEmpty()) return null
                val eq = pair.indexOf('=')
                if (eq <= 0) return null
                val key = decodePercentComponent(pair.substring(0, eq)) ?: return null
                val value = decodePercentComponent(pair.substring(eq + 1)) ?: return null
                if (params.put(key, value) != null) return null
            }

            if (params["isDir"]?.let { it != "0" } == true) return null
            val serverUid = VirtualServerUid.parse(params["serverUID"]) ?: return null
            val channelId = params["channel"]?.toIntOrNull()?.takeIf { it > 0 } ?: return null
            params["port"]?.let { portText ->
                val port = portText.toIntOrNull() ?: return null
                if (port !in 1..65535) return null
            }

            val rawName = params["filename"] ?: return null
            if (!isSafeSingleName(rawName)) return null
            val normalizedDir = normalizeDirectory(params["path"] ?: "/") ?: return null
            val remotePath = if (normalizedDir == "/") "/$rawName" else "$normalizedDir/$rawName"
            if (remotePath.toByteArray(Charsets.UTF_8).size > MAX_PATH_BYTES) return null

            return ChannelAttachment(
                serverUid = serverUid,
                channelId = channelId,
                directory = normalizedDir,
                fileName = rawName,
                remotePath = remotePath,
            )
        }

        internal fun isSafeSingleName(name: String): Boolean {
            if (name.isBlank() || name == "." || name == "..") return false
            if (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) return false
            return name.none { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }
        }

        internal fun normalizeDirectory(raw: String): String? {
            if (raw.isEmpty() || !raw.startsWith('/')) return null
            if (raw.any { it == '\\' || it == '\u0000' || it.isISOControl() }) return null
            if (raw == "/") return "/"
            val segments = raw.split('/').filter { it.isNotEmpty() }
            if (segments.any { it == "." || it == ".." }) return null
            val normalized = "/" + segments.joinToString("/")
            if (normalized.toByteArray(Charsets.UTF_8).size > MAX_PATH_BYTES) return null
            return normalized
        }

        private fun decodePercentComponent(encoded: String): String? {
            if ('%' !in encoded) return encoded
            val out = ByteArrayOutputStream(encoded.length)
            var index = 0
            while (index < encoded.length) {
                val ch = encoded[index]
                if (ch == '%') {
                    if (index + 2 >= encoded.length) return null
                    val hi = Character.digit(encoded[index + 1], 16)
                    val lo = Character.digit(encoded[index + 2], 16)
                    if (hi < 0 || lo < 0) return null
                    out.write((hi shl 4) or lo)
                    index += 3
                } else {
                    val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                    out.write(bytes, 0, bytes.size)
                    index++
                }
            }
            return try {
                val decoder =
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                decoder.decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                null
            }
        }
    }
}
