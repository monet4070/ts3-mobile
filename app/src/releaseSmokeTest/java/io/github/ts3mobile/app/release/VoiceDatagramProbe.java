package io.github.ts3mobile.app.release;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.function.Consumer;

/** Load only the minified APK's transport. No TS3j dependency is packaged in the probe. */
final class VoiceDatagramProbe implements AutoCloseable {
    private static final String PROTOCOL = "com.github.manevolent.ts3j.protocol.";
    private static final byte[] MARKER = {1, 2, 3, 4, 5, 6, 7, 8};
    private final DatagramSocket receiver;
    private final DatagramSocket sender;
    private final Object client;
    private final Method readPacket;
    private final Method getBody;
    private final Method getCodecData;
    private int sequence;
    private boolean invalidMarkerRejected;

    VoiceDatagramProbe(ClassLoader loader) throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        receiver = new DatagramSocket(0, loopback);
        sender = new DatagramSocket(0, loopback);
        Class<?> socket = loader.loadClass(PROTOCOL + "socket.client.LocalTeamspeakClientSocket");
        Class<?> base = socket.getSuperclass();
        Class<?> state = loader.loadClass(PROTOCOL + "client.ClientConnectionState");
        client = socket.getConstructor().newInstance();
        set(socket, "socket", receiver);
        set(socket, "remote", sender.getLocalSocketAddress());
        // Invoke the real reader synchronously without initiating a login or background threads.
        set(base, "connectionState", state.getField("CONNECTING").get(null));
        set(base, "reading", true);
        Class<?> transform = loader.loadClass(PROTOCOL + "packet.transformation.PacketTransformation");
        Object session = transform.getConstructor(byte[].class, byte[].class).newInstance(new byte[64], MARKER);
        base.getMethod("setTransformation", transform).invoke(client, session);
        Consumer<Throwable> reject = failure -> {
            if (!invalidMarkerRejected && failure.getCause() != null &&
                    "voice session marker mismatch".equals(failure.getCause().getMessage())) {
                invalidMarkerRejected = true;
                return;
            }
            throw new AssertionError("Voice read failed", failure);
        };
        base.getMethod("setExceptionHandler", Consumer.class).invoke(client, reject);
        readPacket = base.getMethod("readPacket");
        getBody = loader.loadClass(PROTOCOL + "Packet").getMethod("getBody");
        getCodecData = loader.loadClass(PROTOCOL + "packet.PacketBody0Voice").getMethod("getCodecData");
    }

    private void set(Class<?> owner, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(client, value);
    }

    byte[] receive(byte[] encoded) throws Exception {
        // Plain server VOICE, flagged 0x10 and 0x40, with a trailer only on nonempty frames.
        ByteBuffer wire = ByteBuffer.allocate(17 + encoded.length);
        wire.put(MARKER).putShort((short) sequence).put((byte) 0xd0);
        wire.putShort((short) sequence++).putShort((short) 42).put((byte) 4).put(encoded);
        if (encoded.length > 0) wire.put((byte) 5);
        if (sequence == 1) {
            byte[] wrongSession = wire.array().clone();
            wrongSession[0] ^= 1;
            sender.send(new DatagramPacket(wrongSession, wire.position(), receiver.getLocalSocketAddress()));
        }
        sender.send(new DatagramPacket(wire.array(), wire.position(), receiver.getLocalSocketAddress()));
        Object body = getBody.invoke(readPacket.invoke(client));
        if (!invalidMarkerRejected) throw new AssertionError("Unexpected plaintext session accepted");
        byte[] parsed = (byte[]) getCodecData.invoke(body);
        if (!Arrays.equals(encoded, parsed)) throw new AssertionError("Voice payload changed in transport");
        return parsed;
    }

    @Override public void close() {
        sender.close();
        receiver.close();
    }
}
