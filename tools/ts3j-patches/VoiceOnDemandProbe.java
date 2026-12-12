import com.github.manevolent.ts3j.audio.Microphone;
import com.github.manevolent.ts3j.enums.CodecType;
import com.github.manevolent.ts3j.protocol.client.ClientConnectionState;
import com.github.manevolent.ts3j.protocol.packet.PacketBody;
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice;
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class VoiceOnDemandProbe {
    public static void main(String[] args) throws Exception {
        FixtureSocket socket = new FixtureSocket();
        ExecutorService listeners = Executors.newSingleThreadExecutor();
        socket.setCommandExecutorService(listeners);
        FixtureMicrophone microphone = new FixtureMicrophone();
        try {
            socket.setMicrophone(microphone, true);
            socket.setState(ClientConnectionState.CONNECTED);
            check(microphone.queried.await(1, TimeUnit.SECONDS), "sender did not start");
            checkIdle(microphone);

            microphone.ready = true;
            microphone.frame.set(new byte[] {1});
            socket.signalMicrophone();
            check(socket.nextFrame().length == 1, "first encoded frame did not wake the sender");
            check(socket.frames.poll(80, TimeUnit.MILLISECONDS) == null, "temporary empty queue ended a talkspurt");

            microphone.ready = false;
            socket.signalMicrophone();
            check(socket.nextFrame().length == 0, "missing end marker");
            check(socket.frames.poll(80, TimeUnit.MILLISECONDS) == null, "duplicate end marker");
            checkIdle(microphone);

            microphone.ready = true;
            socket.stallNextFrame = true;
            microphone.frame.set(new byte[] {2});
            socket.signalMicrophone();
            check(socket.stalled.await(1, TimeUnit.SECONDS), "sender did not reach the simulated pause");
            microphone.frame.set(new byte[] {3});
            socket.resume.countDown();
            check(socket.nextFrame().length == 1, "delayed frame not delivered");
            check(socket.nextFrame().length == 1, "next frame not delivered");
            microphone.frame.set(new byte[] {4});
            check(socket.nextFrame().length == 1, "third frame not delivered");
            long first = socket.frameTimes.remove();
            long second = socket.frameTimes.remove();
            long third = socket.frameTimes.remove();
            check(second - first >= TimeUnit.MILLISECONDS.toNanos(100), "the fixture did not simulate a long pause");
            check(third - second >= TimeUnit.MILLISECONDS.toNanos(10), "missed ticks caused a packet burst");
        } finally {
            socket.resume.countDown();
            socket.setMicrophone(null);
            socket.setState(ClientConnectionState.DISCONNECTED);
            listeners.shutdownNow();
        }
        System.out.println("TS3J_ON_DEMAND_IDLE_TALKSPURT_AND_PACING_OK");
    }

    private static void checkIdle(FixtureMicrophone microphone) throws InterruptedException {
        int before = microphone.queries.get();
        Thread.sleep(160L);
        check(microphone.queries.get() - before < 3, "idle sender is still polling");
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }

    private static final class FixtureSocket extends LocalTeamspeakClientSocket {
        final BlockingQueue<byte[]> frames = new LinkedBlockingQueue<>();
        final BlockingQueue<Long> frameTimes = new LinkedBlockingQueue<>();
        final CountDownLatch stalled = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        volatile boolean stallNextFrame;

        @Override
        public void writePacket(PacketBody body) {
            if (!(body instanceof PacketBody0Voice)) return;
            long started = System.nanoTime();
            if (stallNextFrame) {
                stallNextFrame = false;
                frameTimes.clear();
                try {
                    Thread.sleep(130L);
                    stalled.countDown();
                    if (!resume.await(1, TimeUnit.SECONDS)) throw new AssertionError("pause did not resume");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            frameTimes.add(started);
            frames.add(((PacketBody0Voice) body).getCodecData());
        }

        byte[] nextFrame() throws InterruptedException {
            byte[] frame = frames.poll(1, TimeUnit.SECONDS);
            if (frame == null) throw new AssertionError("missing voice frame");
            return frame;
        }
    }

    private static final class FixtureMicrophone implements Microphone {
        final CountDownLatch queried = new CountDownLatch(1);
        final AtomicInteger queries = new AtomicInteger();
        final AtomicReference<byte[]> frame = new AtomicReference<>();
        volatile boolean ready;

        @Override public boolean isReady() {
            queries.incrementAndGet();
            queried.countDown();
            return ready;
        }

        @Override public CodecType getCodec() {
            return CodecType.OPUS_VOICE;
        }

        @Override public byte[] provide() {
            byte[] next = frame.getAndSet(null);
            return next == null ? new byte[0] : next;
        }
    }
}
