package io.github.ts3mobile.protocol

import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.TimeUnit

private const val POST_EOF_STATUS_GRACE_MS = 400L

internal class UploadTimeouts(
    val connectMs: Long = 3_000,
    val idleWriteMs: Long = 20_000,
    val confirmationMs: Long = 15_000,
    val totalMs: Long = 300_000,
)

/** Coordinates upload ownership: only a partially written, non-rejected payload is cleaned up. */
internal class UploadProgress {
    var wrotePayload: Boolean = false
    var serverRejected: Boolean = false
}

/** A nonblocking channel keeps connect and writes cancellable, even when the peer stops reading. */
internal fun SocketChannel.sendUpload(
    peer: InetAddress,
    offer: Ts3jUploadOffer,
    source: InputStream,
    size: Long,
    timeouts: UploadTimeouts,
    progress: UploadProgress,
    current: () -> Boolean,
    acknowledged: () -> Boolean,
    onProgress: (Long, Long) -> Unit,
) {
    val started = System.nanoTime()
    val deadline = started + TimeUnit.MILLISECONDS.toNanos(timeouts.totalMs)
    configureBlocking(false)
    Selector.open().use { selector ->
        val selection = register(selector, SelectionKey.OP_CONNECT)

        fun remaining(until: Long): Long {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (!current()) throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
            acknowledged()
            val left = minOf(until, deadline) - System.nanoTime()
            if (left <= 0) throw SocketTimeoutException()
            return TimeUnit.NANOSECONDS.toMillis(left).coerceIn(1, 100)
        }

        val connectDeadline = started + TimeUnit.MILLISECONDS.toNanos(timeouts.connectMs)
        remaining(connectDeadline)
        if (!connect(InetSocketAddress(peer, offer.port))) {
            while (!finishConnect()) {
                selector.select(remaining(connectDeadline))
                selector.selectedKeys().clear()
            }
        }
        selection.interestOps(SelectionKey.OP_WRITE)
        val idleNanos = TimeUnit.MILLISECONDS.toNanos(timeouts.idleWriteMs)
        var writeDeadline = System.nanoTime() + idleNanos

        fun writeFully(
            bytes: ByteBuffer,
            payload: Boolean = false,
        ) {
            while (bytes.hasRemaining()) {
                val waitMs = remaining(writeDeadline)
                if (write(bytes) == 0) {
                    selector.select(waitMs)
                    selector.selectedKeys().clear()
                } else {
                    if (payload) progress.wrotePayload = true
                    writeDeadline = System.nanoTime() + idleNanos
                }
            }
        }

        try {
            writeFully(ByteBuffer.wrap(offer.key))
        } finally {
            offer.key.fill(0)
        }

        val buffer = ByteArray(16 * 1024)
        var sent = 0L
        onProgress(sent, size)
        while (sent < size) {
            remaining(writeDeadline)
            val count = source.read(buffer, 0, minOf(buffer.size.toLong(), size - sent).toInt())
            if (count <= 0) throw FileReplyFailure(ChannelFileFailure.IO)
            writeFully(ByteBuffer.wrap(buffer, 0, count), payload = true)
            sent += count
            onProgress(sent, size)
        }
        remaining(deadline)
        shutdownOutput()
        selection.interestOps(SelectionKey.OP_READ)
        val response = ByteBuffer.allocate(1)
        val confirmationDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeouts.confirmationMs)
        var eofSeen = false
        while (!eofSeen) {
            val waitMs = remaining(confirmationDeadline)
            if (acknowledged()) break
            when (read(response)) {
                -1 -> eofSeen = true
                0 -> {
                    selector.select(waitMs)
                    selector.selectedKeys().clear()
                }
                else -> throw FileReplyFailure(ChannelFileFailure.INVALID_RESPONSE)
            }
        }
        if (eofSeen) {
            val graceDeadline =
                minOf(
                    confirmationDeadline,
                    deadline,
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(POST_EOF_STATUS_GRACE_MS),
                )
            while (!acknowledged()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (!current()) throw FileReplyFailure(ChannelFileFailure.SESSION_CHANGED)
                val left = graceDeadline - System.nanoTime()
                if (left <= 0L) break
                Thread.sleep(minOf(10L, TimeUnit.NANOSECONDS.toMillis(left).coerceAtLeast(1L)))
            }
        }
        acknowledged()
    }
}
