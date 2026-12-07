package io.github.ts3mobile.protocol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedChannelException

class TransientDatagramErrorsTest {
    @Test
    fun androidNetworkHandoffDatagramErrorsAreClassifiedAsTransient() {
        assertTrue(SocketException("sendto failed: ENETUNREACH (Network is unreachable)").isTransientDatagramError())
        assertTrue(SocketException("sendto failed: EPERM (Operation not permitted)").isTransientDatagramError())
        assertTrue(SocketException("sendto failed: ENETDOWN (Network is down)").isTransientDatagramError())
        assertTrue(SocketException("recvfrom failed: ENETRESET (Network dropped connection on reset)").isTransientDatagramError())
        assertTrue(NoRouteToHostException("No route to host").isTransientDatagramError())
        assertTrue(PortUnreachableException("ICMP Port Unreachable").isTransientDatagramError())
        assertTrue(IOException("sendto failed: ENETUNREACH").isTransientDatagramError())
        assertTrue(IOException("outer", IOException("EHOSTUNREACH")).isTransientDatagramError())
    }

    @Test
    fun closedSocketTimeoutInterruptAndNonNetworkErrorsAreNeverTransient() {
        assertFalse(EOFException().isTransientDatagramError())
        assertFalse(SocketTimeoutException().isTransientDatagramError())
        assertFalse(InterruptedIOException("interrupted").isTransientDatagramError())
        assertFalse(ClosedChannelException().isTransientDatagramError())
        assertFalse(SocketException("Socket closed").isTransientDatagramError())
        assertFalse(SocketException("Socket is closed").isTransientDatagramError())
        assertFalse(SocketException("sendto failed: EBADF (Bad file descriptor)").isTransientDatagramError())
        assertFalse(IOException(NullPointerException("remote")).isTransientDatagramError())
        assertFalse(IOException("unexpected protocol failure").isTransientDatagramError())
        assertFalse(IllegalStateException("DISCONNECTED").isTransientDatagramError())
    }
}
