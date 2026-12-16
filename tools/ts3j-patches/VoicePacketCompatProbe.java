import com.github.manevolent.ts3j.enums.CodecType;
import com.github.manevolent.ts3j.protocol.Packet;
import com.github.manevolent.ts3j.protocol.ProtocolRole;
import com.github.manevolent.ts3j.protocol.client.ClientConnectionState;
import com.github.manevolent.ts3j.protocol.header.HeaderFlag;
import com.github.manevolent.ts3j.protocol.header.ServerPacketHeader;
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice;
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper;
import com.github.manevolent.ts3j.protocol.packet.PacketBody6Ack;
import com.github.manevolent.ts3j.protocol.packet.PacketBodyType;
import com.github.manevolent.ts3j.protocol.packet.transformation.PacketTransformation;
import com.github.manevolent.ts3j.protocol.socket.client.AbstractTeamspeakClientSocket;
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

final class VoicePacketCompatProbe extends LocalTeamspeakClientSocket {
    private static final byte[] SESSION_MARKER = {1, 2, 3, 4, 5, 6, 7, 8};

    public static void main(String[] arguments) throws Exception {
        checkCompressedEmptyVoiceBody();
        checkCompressedNonEmptyVoiceBody();
        checkCompressedEmptyWhisperBody();
        checkFragmentedVoiceAndEncryptedGenerationFallback();
        System.out.println("TS3J_VOICE_PACKET_COMPAT_OK");
    }

    @Override
    protected boolean isReading() {
        return true;
    }

    private static void checkCompressedEmptyVoiceBody() {
        ServerPacketHeader header = new ServerPacketHeader();
        header.setType(PacketBodyType.VOICE);
        header.setPacketFlag(HeaderFlag.COMPRESSED, true);

        ByteBuffer buffer = ByteBuffer.allocate(5).order(ByteOrder.BIG_ENDIAN);
        buffer.putShort((short) 17);
        buffer.putShort((short) 42);
        buffer.put((byte) CodecType.OPUS_VOICE.getIndex());
        buffer.flip();

        PacketBody0Voice body = new PacketBody0Voice(ProtocolRole.SERVER);
        body.read(header, buffer);
        if (body.getPacketId() != 17 || body.getClientId() != 42 || body.getCodecType() != CodecType.OPUS_VOICE) {
            throw new AssertionError("Compressed empty voice metadata mismatch");
        }
        if (body.getCodecData().length != 0 || body.getServerFlag0() != null) {
            throw new AssertionError("Compressed empty voice must stay empty without trailing flag");
        }
    }

    private static void checkCompressedNonEmptyVoiceBody() {
        ServerPacketHeader header = new ServerPacketHeader();
        header.setType(PacketBodyType.VOICE);
        header.setPacketFlag(HeaderFlag.COMPRESSED, true);

        ByteBuffer buffer = ByteBuffer.allocate(9).order(ByteOrder.BIG_ENDIAN);
        buffer.putShort((short) 18);
        buffer.putShort((short) 42);
        buffer.put((byte) CodecType.OPUS_VOICE.getIndex());
        buffer.put(new byte[] {0x11, 0x22, 0x33});
        buffer.put((byte) 0x05);
        buffer.flip();

        PacketBody0Voice body = new PacketBody0Voice(ProtocolRole.SERVER);
        body.read(header, buffer);
        if (!Arrays.equals(new byte[] {0x11, 0x22, 0x33}, body.getCodecData())) {
            throw new AssertionError("Compressed non-empty voice payload corrupted");
        }
        if (body.getServerFlag0() == null || body.getServerFlag0() != (byte) 0x05) {
            throw new AssertionError("Compressed non-empty voice trailing byte not stripped");
        }
    }

    private static void checkCompressedEmptyWhisperBody() {
        ServerPacketHeader header = new ServerPacketHeader();
        header.setType(PacketBodyType.VOICE_WHISPER);
        header.setPacketFlag(HeaderFlag.COMPRESSED, true);

        ByteBuffer buffer = ByteBuffer.allocate(5).order(ByteOrder.BIG_ENDIAN);
        buffer.putShort((short) 19);
        buffer.putShort((short) 43);
        buffer.put((byte) CodecType.OPUS_VOICE.getIndex());
        buffer.flip();

        PacketBody1VoiceWhisper body = new PacketBody1VoiceWhisper(ProtocolRole.SERVER);
        body.read(header, buffer);
        if (body.getPacketId() != 19 || body.getClientId() != 43 || body.getCodecType() != CodecType.OPUS_VOICE) {
            throw new AssertionError("Compressed empty whisper metadata mismatch");
        }
        if (body.getCodecData().length != 0 || body.getServerFlag0() != null) {
            throw new AssertionError("Compressed empty whisper must stay empty without trailing flag");
        }
    }

    private static void checkFragmentedVoiceAndEncryptedGenerationFallback() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (DatagramSocket receiver = new DatagramSocket(0, loopback);
             DatagramSocket peer = new DatagramSocket(0, loopback)) {

            VoicePacketCompatProbe client = new VoicePacketCompatProbe();
            setField(LocalTeamspeakClientSocket.class, client, "socket", receiver);
            setField(LocalTeamspeakClientSocket.class, client, "remote", peer.getLocalSocketAddress());
            setField(AbstractTeamspeakClientSocket.class, client, "connectionState", ClientConnectionState.CONNECTING);

            byte[] iv = new byte[64];
            for (int i = 0; i < iv.length; i++) iv[i] = (byte) (i + 1);
            PacketTransformation transformation = new PacketTransformation(iv, SESSION_MARKER);
            client.setTransformation(transformation);

            AtomicReference<Throwable> reported = new AtomicReference<>();
            client.setExceptionHandler(reported::set);
            InetSocketAddress destination = (InetSocketAddress) receiver.getLocalSocketAddress();

            // 1. Unencrypted VOICE packet carrying FRAGMENTED + COMPRESSED and empty payload must be accepted.
            sendUnencryptedVoice(peer, destination, 1, 7, new byte[0], true, true);
            Packet fragmentedVoice = client.readPacket();
            PacketBody0Voice voiceBody = (PacketBody0Voice) fragmentedVoice.getBody();
            if (voiceBody.getClientId() != 7 || voiceBody.getCodecData().length != 0) {
                throw new AssertionError("Fragmented compressed empty VOICE packet failed");
            }
            if (reported.get() != null) {
                throw new AssertionError("Unexpected exception for fragmented VOICE", reported.get());
            }

            // 2. Unencrypted VOICE_WHISPER packet carrying FRAGMENTED must also be accepted.
            sendUnencryptedWhisper(peer, destination, 2, 8, new byte[] {0x44, 0x55}, true, false);
            Packet fragmentedWhisper = client.readPacket();
            PacketBody1VoiceWhisper whisperBody = (PacketBody1VoiceWhisper) fragmentedWhisper.getBody();
            if (whisperBody.getClientId() != 8 || !Arrays.equals(new byte[] {0x44, 0x55}, whisperBody.getCodecData())) {
                throw new AssertionError("Fragmented VOICE_WHISPER packet failed");
            }

            // 3. Encrypted VOICE packet from generation + 1 must decrypt via next-generation fallback.
            sendEncryptedVoice(peer, destination, transformation, 3, 1, 9, new byte[] {0x71, 0x72, 0x73});
            Packet nextGenVoice = client.readPacket();
            PacketBody0Voice nextGenBody = (PacketBody0Voice) nextGenVoice.getBody();
            if (nextGenVoice.getHeader().getGeneration() != 1
                    || nextGenBody.getClientId() != 9
                    || !Arrays.equals(new byte[] {0x71, 0x72, 0x73}, nextGenBody.getCodecData())) {
                throw new AssertionError("Next-generation encrypted VOICE fallback failed");
            }

            // 4. Non-voice non-splittable packet (ACK) with FRAGMENTED must still be rejected, then next valid VOICE read.
            if (reported.get() != null) throw new AssertionError("Unexpected voice failure", reported.get());
            sendUnencryptedFragmentedAck(peer, destination, 4);
            sendUnencryptedVoice(peer, destination, 5, 10, new byte[] {0x2A}, false, false);
            Packet afterAck = client.readPacket();
            if (reported.get() == null || !"Problem reading ACK".equals(reported.get().getMessage())
                    || !(reported.get().getCause() instanceof IllegalArgumentException)) {
                throw new AssertionError("Fragmented non-voice ACK was not rejected as expected");
            }
            PacketBody0Voice recovered = (PacketBody0Voice) afterAck.getBody();
            if (recovered.getClientId() != 10 || !Arrays.equals(new byte[] {0x2A}, recovered.getCodecData())) {
                throw new AssertionError("Reader did not continue after rejected non-voice packet");
            }
        }
    }

    private static void sendUnencryptedVoice(
            DatagramSocket peer,
            InetSocketAddress destination,
            int packetId,
            int clientId,
            byte[] codecData,
            boolean fragmented,
            boolean compressed
    ) throws IOException {
        ServerPacketHeader header = new ServerPacketHeader();
        header.setType(PacketBodyType.VOICE);
        header.setPacketId(packetId);
        header.setMac(SESSION_MARKER.clone());
        header.setPacketFlag(HeaderFlag.UNENCRYPTED, true);
        header.setPacketFlag(HeaderFlag.FRAGMENTED, fragmented);
        header.setPacketFlag(HeaderFlag.COMPRESSED, compressed);

        PacketBody0Voice body = new PacketBody0Voice(ProtocolRole.SERVER);
        body.setPacketId(packetId);
        body.setClientId(clientId);
        body.setCodecType(CodecType.OPUS_VOICE);
        body.setCodecData(codecData);

        ByteBuffer wire = ByteBuffer.allocate(header.getSize() + body.getSize()).order(ByteOrder.BIG_ENDIAN);
        header.write(wire);
        body.write(wire);
        peer.send(new DatagramPacket(wire.array(), wire.position(), destination));
    }

    private static void sendUnencryptedWhisper(
            DatagramSocket peer,
            InetSocketAddress destination,
            int packetId,
            int clientId,
            byte[] codecData,
            boolean fragmented,
            boolean compressed
    ) throws IOException {
        ServerPacketHeader header = new ServerPacketHeader();
        header.setType(PacketBodyType.VOICE_WHISPER);
        header.setPacketId(packetId);
        header.setMac(SESSION_MARKER.clone());
        header.setPacketFlag(HeaderFlag.UNENCRYPTED, true);
        header.setPacketFlag(HeaderFlag.FRAGMENTED, fragmented);
        header.setPacketFlag(HeaderFlag.COMPRESSED, compressed);

        PacketBody1VoiceWhisper body = new PacketBody1VoiceWhisper(ProtocolRole.SERVER);
        body.setPacketId(packetId);
        body.setClientId(clientId);
        body.setCodecType(CodecType.OPUS_VOICE);
        body.setCodecData(codecData);

        ByteBuffer wire = ByteBuffer.allocate(header.getSize() + body.getSize()).order(ByteOrder.BIG_ENDIAN);
        header.write(wire);
        body.write(wire);
        peer.send(new DatagramPacket(wire.array(), wire.position(), destination));
    }

    private static void sendEncryptedVoice(
            DatagramSocket peer,
            InetSocketAddress destination,
            PacketTransformation transformation,
            int packetId,
            int generation,
            int clientId,
            byte[] codecData
    ) throws IOException {
        ServerPacketHeader header = new ServerPacketHeader();
        header.setType(PacketBodyType.VOICE);
        header.setPacketId(packetId);
        header.setGeneration(generation);

        PacketBody0Voice body = new PacketBody0Voice(ProtocolRole.SERVER);
        body.setPacketId(packetId);
        body.setClientId(clientId);
        body.setCodecType(CodecType.OPUS_VOICE);
        body.setCodecData(codecData);

        Packet packet = new Packet(ProtocolRole.SERVER, header);
        packet.setBody(body);
        ByteBuffer encrypted = transformation.encrypt(packet);
        peer.send(new DatagramPacket(encrypted.array(), encrypted.position(), destination));
    }

    private static void sendUnencryptedFragmentedAck(
            DatagramSocket peer,
            InetSocketAddress destination,
            int packetId
    ) throws IOException {
        ServerPacketHeader header = new ServerPacketHeader();
        header.setType(PacketBodyType.ACK);
        header.setPacketId(packetId);
        header.setPacketFlag(HeaderFlag.UNENCRYPTED, true);
        header.setPacketFlag(HeaderFlag.FRAGMENTED, true);

        PacketBody6Ack body = new PacketBody6Ack(ProtocolRole.SERVER, packetId);
        ByteBuffer wire = ByteBuffer.allocate(header.getSize() + body.getSize()).order(ByteOrder.BIG_ENDIAN);
        header.write(wire);
        body.write(wire);
        peer.send(new DatagramPacket(wire.array(), wire.position(), destination));
    }

    private static void setField(Class<?> owner, Object instance, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }
}
