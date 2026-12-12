package io.github.ts3mobile.app.identity

import io.github.ts3mobile.protocol.Ts3IdentityCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IdentityProfileRepositoryTest {
    @Test
    fun connectionReadWaitsForTheMutationAndReadOperationsUseNoWriteTransactions() =
        runTest {
            val fixture = IdentityStoreFixture()
            val repository =
                IdentityProfileRepository(
                    IdentityProfileStore(fixture, fixture.cipher),
                    IdentityUseGate(),
                    StandardTestDispatcher(testScheduler),
                )
            val profile = repository.createProfile("Original").single()
            val writing = CompletableDeferred<Unit>()
            val finishWrite = CompletableDeferred<Unit>()
            fixture.before = {
                writing.complete(Unit)
                finishWrite.await()
            }
            val renamed = async { repository.renameProfile(profile.id, "Renamed") }
            writing.await()
            val material = async { repository.readMaterialForConnection(profile.id) }
            try {
                runCurrent()
                assertFalse(material.isCompleted)
            } finally {
                finishWrite.complete(Unit)
            }
            assertEquals(profile.uid, Ts3IdentityCodec.inspect(material.await()).uid)
            assertEquals("Renamed", renamed.await().single().name)
            assertEquals("Renamed", repository.refresh().single().name)
            assertEquals(2, fixture.calls)
        }

    @Test
    fun busyAndInvalidNameKeepExistingProfilesAvailable() =
        runTest {
            val fixture = IdentityStoreFixture()
            val gate = IdentityUseGate()
            val repository =
                IdentityProfileRepository(IdentityProfileStore(fixture, fixture.cipher), gate, StandardTestDispatcher(testScheduler))
            val profiles = repository.createProfile("Alternate")
            val connection = checkNotNull(gate.beginConnection())
            try {
                val error = runCatching { repository.createProfile("During connection") }.exceptionOrNull()
                assertEquals(IdentityFailure.BUSY, (error as? IdentityOperationException)?.failure)
                assertEquals(IdentityFailure.BUSY, repository.state.value.lastFailure)
                assertEquals(profiles, repository.state.value.entries)
                assertFalse(repository.state.value.unreadable)
            } finally {
                gate.finishConnection(connection)
            }

            val error = runCatching { repository.renameProfile(profiles.single().id, " ") }.exceptionOrNull()
            assertEquals(IdentityFailure.INVALID_MATERIAL, (error as? IdentityOperationException)?.failure)
            assertEquals(IdentityFailure.INVALID_MATERIAL, repository.state.value.lastFailure)
            assertEquals(profiles, repository.state.value.entries)
            assertFalse(repository.state.value.unreadable)
            assertFalse(repository.state.value.busy)
            assertEquals("Renamed", repository.renameProfile(profiles.single().id, "Renamed").single().name)
            assertNull(repository.state.value.lastFailure)
        }

    @Test
    fun profileLimitIsDistinctFromUnreadableStorage() =
        runTest {
            val fixture = IdentityStoreFixture()
            val repository =
                IdentityProfileRepository(
                    IdentityProfileStore(fixture, fixture.cipher),
                    IdentityUseGate(),
                    StandardTestDispatcher(testScheduler),
                )
            repeat(IdentityProfileStore.MAX_EXTRA_PROFILES) { repository.createProfile("Alternate ${it + 1}") }
            val profiles = repository.state.value.entries

            val limitError = runCatching { repository.createProfile("One too many") }.exceptionOrNull()
            assertEquals(IdentityFailure.PROFILE_LIMIT_REACHED, (limitError as? IdentityOperationException)?.failure)
            assertEquals(IdentityFailure.PROFILE_LIMIT_REACHED, repository.state.value.lastFailure)
            assertEquals(profiles, repository.state.value.entries)
            assertFalse(repository.state.value.unreadable)

            fixture.existing = null
            val storeError = runCatching { repository.deleteProfile(profiles.first().id) }.exceptionOrNull()
            assertEquals(IdentityFailure.UNREADABLE, (storeError as? IdentityOperationException)?.failure)
            assertTrue(repository.state.value.unreadable)
        }
}
