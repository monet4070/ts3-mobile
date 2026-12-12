package io.github.ts3mobile.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class LocalGroupReadinessProbeTest {
    @Test fun groupMetadataIsEventuallyPublishedOnAnExplicitLocalServer(): Unit =
        runBlocking {
            val port = System.getProperty("ts3.fileProbePort")?.toIntOrNull()
            assumeTrue("An isolated server on IPv4 loopback is required", port != null)
            val connected = AtomicBoolean(false)
            val groupSnapshot = CompletableDeferred<SessionSnapshot>()
            val listener =
                object : Ts3SessionListener {
                    override fun onStatusChanged(status: ConnectionStatus) {
                        if (status.phase == ConnectionPhase.CONNECTED) connected.set(true)
                    }

                    override fun onSnapshotChanged(snapshot: SessionSnapshot) {
                        if (connected.get() && (snapshot.serverGroups.isNotEmpty() || snapshot.channelGroups.isNotEmpty())) {
                            groupSnapshot.complete(snapshot)
                        }
                    }

                    override fun onVoiceFrame(frame: VoiceFrame) = Unit
                }
            Ts3jSessionClient().use { session ->
                session.connect(
                    ServerConfig(fixtureIpv4Loopback.hostAddress, checkNotNull(port), "Group Fixture"),
                    Ts3IdentityCodec.generate(),
                    listener,
                )
                assertTrue(connected.get())
                val published = withTimeout(6_000) { groupSnapshot.await() }
                assertTrue(published.serverGroups.isNotEmpty())
                assertTrue(published.channelGroups.isNotEmpty())
            }
        }
}
