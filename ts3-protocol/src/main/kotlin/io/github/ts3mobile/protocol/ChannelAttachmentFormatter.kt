package io.github.ts3mobile.protocol

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Formats a desktop-compatible `[url=ts3file://...]filename[/url]` message
 * referencing a file uploaded to a channel on the currently connected server.
 *
 * Returns `null` if any parameter is invalid, if the resulting URL fails
 * round-trip validation through [ChannelAttachment.parse], or if the formatted
 * message exceeds [MAX_TEXT_INPUT_BYTES].
 */
object ChannelAttachmentFormatter {
    fun formatChannelMessage(
        host: String,
        port: Int,
        serverUid: VirtualServerUid,
        channelId: Int,
        directory: String,
        fileName: String,
    ): String? {
        val trimmedHost = host.trim()
        if (trimmedHost.isEmpty() || trimmedHost.any { it.isWhitespace() || it.isISOControl() }) return null
        if (port !in 1..65_535 || channelId <= 0) return null
        val normalizedDirectory = directory.removeSuffix("/").ifEmpty { "/" }
        if (!normalizedDirectory.isChannelFilePath(allowRoot = true) || !fileName.isChannelFileName()) return null
        if ('[' in fileName || ']' in fileName) return null

        val uriHost =
            if (':' in trimmedHost && !trimmedHost.startsWith('[')) {
                "[$trimmedHost]"
            } else {
                trimmedHost
            }
        val url =
            buildString {
                append("ts3file://")
                append(uriHost)
                append("?port=").append(port)
                append("&serverUID=").append(encodeQueryValue(serverUid.wireValue()))
                append("&path=").append(encodeQueryValue(normalizedDirectory))
                append("&filename=").append(encodeQueryValue(fileName))
                append("&isDir=0")
                append("&channel=").append(channelId)
            }
        val parsed = ChannelAttachment.parse(url) ?: return null
        if (parsed.serverUid != serverUid ||
            parsed.channelId != channelId ||
            parsed.directory != normalizedDirectory ||
            parsed.fileName != fileName
        ) {
            return null
        }
        val message =
            if ('[' in uriHost || ']' in uriHost) {
                url
            } else {
                "[url=$url]$fileName[/url]"
            }
        if (message.toByteArray(StandardCharsets.UTF_8).size > MAX_TEXT_INPUT_BYTES) return null
        return message
    }

    private fun encodeQueryValue(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
