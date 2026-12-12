import com.github.manevolent.ts3j.protocol.Packet;
import com.github.manevolent.ts3j.protocol.ProtocolRole;
import com.github.manevolent.ts3j.protocol.header.ClientPacketHeader;
import com.github.manevolent.ts3j.protocol.packet.PacketBody4Ping;
import com.github.manevolent.ts3j.protocol.packet.statistics.PacketStatistics;

/** Uses public API so the same probe can run against the released dependency and a candidate. */
public final class PacketStatisticsProbe {
    public static void main(String[] args) throws InterruptedException {
        if (args.length == 1 && args[0].equals("measure")) {
            measureWrites();
            return;
        }

        Packet packet = new Packet(ProtocolRole.CLIENT, new ClientPacketHeader());
        packet.setBody(new PacketBody4Ping(ProtocolRole.CLIENT));
        PacketStatistics statistics = new PacketStatistics();
        statistics.processOutgoing(packet);
        statistics.processIncoming(packet);
        Thread.sleep(1_100L);

        check(statistics.getSentPacketsLastSecond() == 0, "outgoing sample did not expire from the second window");
        check(statistics.getSentPacketsLastMinute() == 1, "outgoing sample fell out of the minute window early");
        check(statistics.getReceivedPacketsLastSecond() == 0, "incoming sample did not expire from the second window");
        check(statistics.getReceivedPacketsLastMinute() == 1, "incoming sample fell out of the minute window early");
        check(statistics.getSentBytesLastMinute() == packet.getSize(), "outgoing byte count changed");
        check(statistics.getReceivedBytesLastMinute() == packet.getSize(), "incoming byte count changed");
        System.out.println("TS3J_STATISTICS_MINUTE_OK");
    }

    private static void measureWrites() {
        Packet packet = new Packet(ProtocolRole.CLIENT, new ClientPacketHeader());
        packet.setBody(new PacketBody4Ping(ProtocolRole.CLIENT));
        int batchSize = 15_000;
        for (int run = 0; run < 5; run++) {
            PacketStatistics statistics = new PacketStatistics();
            for (int i = 0; i < batchSize; i++) statistics.processIncoming(packet);
            long start = System.nanoTime();
            for (int i = 0; i < batchSize; i++) statistics.processIncoming(packet);
            long elapsed = System.nanoTime() - start;
            check(statistics.getReceivedPackets() == batchSize * 2, "unexpected workload count");
            System.out.printf(java.util.Locale.ROOT, "run=%d mean_ns_per_packet=%.1f%n", run + 1, (double) elapsed / batchSize);
        }
    }

    private static void check(boolean assertion, String detail) {
        if (!assertion) throw new AssertionError(detail);
    }
}
