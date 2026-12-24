package io.github.ts3mobile.app.release;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
    private final Method getPacketId;
    private final Object handler;
    private final Method dispatch;
    private final List<Object> delivered = new ArrayList<>();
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
        Class<?> packet = loader.loadClass(PROTOCOL + "Packet");
        Class<?> body = loader.loadClass(PROTOCOL + "packet.PacketBody0Voice");
        getBody = packet.getMethod("getBody");
        getCodecData = body.getMethod("getCodecData");
        getPacketId = body.getMethod("getPacketId");
        Class<?> connected = loader.loadClass(PROTOCOL + "packet.handler.client.LocalClientHandlerConnected");
        handler = connected.getConstructor(socket).newInstance(client);
        dispatch = connected.getMethod("handlePacket", packet);
        base.getMethod("setVoiceHandler", Consumer.class).invoke(client, (Consumer<Object>) delivered::add);
    }

    private void set(Class<?> owner, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(client, value);
    }

    byte[] receive(byte[] encoded) throws Exception {
        Object packet = read(encoded, sequence);
        byte[] parsed = (byte[]) getCodecData.invoke(getBody.invoke(packet));
        if (!Arrays.equals(encoded, parsed)) throw new AssertionError("Voice payload changed in transport");
        return parsed;
    }

    void verifyBundles(byte[] frame) throws Exception {
        for (int count = 2; count <= 4; count++) {
            ByteBuffer bundle = ByteBuffer.allocate(1 + count * frame.length);
            bundle.put((byte) count);
            for (int i = 0; i < count; i++) bundle.put(frame);
            if (bundle.capacity() + 17 > 500) throw new AssertionError("Oversized TS3j test datagram");
            Object packet = read(bundle.array(), 65535);
            delivered.clear();
            dispatch.invoke(handler, packet);
            if (delivered.size() != count) {
                byte[] raw = (byte[]) getCodecData.invoke(getBody.invoke(packet));
                throw new AssertionError("Expected " + count + " callbacks, received " + delivered.size()
                        + ", payload bytes sent=" + bundle.capacity() + ", read=" + raw.length + ", TOC=" + (frame[0] & 255));
            }
            for (int i = 0; i < count; i++) {
                Object segment = delivered.get(i);
                if ((Integer) getPacketId.invoke(segment) != ((65535 + i) & 0xffff) ||
                        !Arrays.equals(frame, (byte[]) getCodecData.invoke(segment))) {
                    throw new AssertionError("Bundled voice sequence or bytes changed");
                }
            }
        }
    }

    private Object read(byte[] encoded, int voiceId) throws Exception {
        // Plain server VOICE, flagged 0x10 and 0x40, with a trailer only on nonempty frames.
        ByteBuffer wire = ByteBuffer.allocate(17 + encoded.length);
        wire.put(MARKER).putShort((short) sequence).put((byte) 0xd0);
        sequence++;
        wire.putShort((short) voiceId).putShort((short) 42).put((byte) 4).put(encoded);
        if (encoded.length > 0) wire.put((byte) 5);
        if (sequence == 1) {
            byte[] wrongSession = wire.array().clone();
            wrongSession[0] ^= 1;
            sender.send(new DatagramPacket(wrongSession, wire.position(), receiver.getLocalSocketAddress()));
        }
        sender.send(new DatagramPacket(wire.array(), wire.position(), receiver.getLocalSocketAddress()));
        Object packet = readPacket.invoke(client);
        if (!invalidMarkerRejected) throw new AssertionError("Unexpected plaintext session accepted");
        return packet;
    }

    @Override public void close() {
        sender.close();
        receiver.close();
    }
}
