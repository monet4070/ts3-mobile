package io.github.ts3mobile.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedChannelException

/**
 * Classifies transient UDP send/receive failures caused by an active bearer
 * teardown or break-before-make handoff (for example `ENETUNREACH` or `EPERM`
 * while Android switches from Wi-Fi to mobile data).
 *
 * Closed-socket, bad-descriptor, interruption, timeout and programming errors
 * are never treated as transient.
 */
internal fun Throwable.isTransientDatagramError(): Boolean {
    if (this !is IOException) return false
    if (this is EOFException ||
        this is SocketTimeoutException ||
        this is InterruptedIOException ||
        this is ClosedChannelException
    ) {
        return false
    }

    val visited = mutableSetOf<Throwable>()
    var cursor: Throwable? = this
    var matchedTransient = this is NoRouteToHostException || this is PortUnreachableException || this is SocketException
    while (cursor != null && visited.add(cursor)) {
        if (cursor is EOFException ||
            cursor is InterruptedIOException ||
            cursor is ClosedChannelException ||
            cursor is NullPointerException
        ) {
            return false
        }
        val message = cursor.message?.lowercase()
        if (message != null) {
            if (CLOSED_SOCKET_MARKERS.any { message.contains(it) }) return false
            if (TRANSIENT_NETWORK_MARKERS.any { message.contains(it) }) matchedTransient = true
        }
        cursor = cursor.cause
    }
    return matchedTransient
}

private val CLOSED_SOCKET_MARKERS =
    listOf(
        "socket closed",
        "socket is closed",
        "bad file descriptor",
        "ebadf",
        "enotsock",
    )

private val TRANSIENT_NETWORK_MARKERS =
    listOf(
        "enetunreach",
        "ehostunreach",
        "enetdown",
        "enetreset",
        "eperm",
        "eaddrnotavail",
        "enonet",
        "enobufs",
        "eagain",
        "ewouldblock",
        "econnaborted",
        "econnreset",
        "network is unreachable",
        "no route to host",
        "network is down",
        "operation not permitted",
    )
