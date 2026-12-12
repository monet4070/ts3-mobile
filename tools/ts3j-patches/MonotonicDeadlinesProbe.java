import com.github.manevolent.ts3j.protocol.NetworkPacket;
import com.github.manevolent.ts3j.protocol.client.ClientConnectionState;
import com.github.manevolent.ts3j.protocol.packet.PacketBody;
import com.github.manevolent.ts3j.protocol.packet.PacketBody4Ping;
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket;

import java.io.EOFException;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class MonotonicDeadlinesProbe {
    public static void main(String[] args) throws Exception {
        verifyStateWait();
        verifyKeepaliveExpiry();
        System.out.println("TS3J_MONOTONIC_WAIT_AND_KEEPALIVE_OK");
    }

    private static void verifyStateWait() throws Exception {
        // No UDP socket or thread is created by this wait-only fixture.
        ProbeSocket socket = new ProbeSocket();
        socket.waitForState(ClientConnectionState.DISCONNECTED, 0);
        try {
            socket.waitForState(ClientConnectionState.CONNECTED, 1);
            throw new AssertionError("missing timeout");
        } catch (TimeoutException expected) {
            if (socket.clockReads != 3) {
                throw new AssertionError("wait did not finish at its injected deadline");
            }
        }
    }

    private static void verifyKeepaliveExpiry() throws Exception {
        KeepaliveSocket socket = new KeepaliveSocket();
        ExecutorService listeners = Executors.newSingleThreadExecutor();
        socket.setCommandExecutorService(listeners);
        try {
            socket.setState(ClientConnectionState.CONNECTING);
            socket.setState(ClientConnectionState.CONNECTED);
            try {
                socket.readPacket();
                throw new AssertionError("a transport without a server response remained readable");
            } catch (EOFException expected) {
                if (socket.getState() != ClientConnectionState.DISCONNECTED || socket.pingCount != 1) {
                    throw new AssertionError("first ping or idle deadline was measured on the wrong clock");
                }
            }
        } finally {
            socket.setState(ClientConnectionState.DISCONNECTED);
            listeners.shutdownNow();
        }
    }

    private static final class ProbeSocket extends LocalTeamspeakClientSocket {
        int clockReads;

        @Override
        protected long monotonicNanos() {
            // Cross the signed nanoTime boundary within a single wait.
            return Long.MAX_VALUE - 500_000L + ((clockReads++ - 1L) * 1_000_000L);
        }
    }

    private static final class KeepaliveSocket extends LocalTeamspeakClientSocket {
        long nanos = Long.MAX_VALUE - 100_000L;
        int pingCount;

        @Override protected void start() {
            // The probe advances the clock and drives the existing reader synchronously.
        }

        @Override protected long monotonicNanos() {
            return nanos;
        }

        @Override public void writePacket(PacketBody body) {
            if (body instanceof PacketBody4Ping) pingCount++;
        }

        @Override protected NetworkPacket readNetworkPacket(int timeoutMs) throws SocketTimeoutException {
            if (timeoutMs < 1 || timeoutMs > 1_000) throw new AssertionError("invalid keepalive read budget");
            nanos += TimeUnit.MILLISECONDS.toNanos(TIMEOUT);
            throw new SocketTimeoutException("fixture peer is idle");
        }
    }
}
