package io.github.ts3mobile.app.identity

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

internal data class IdentityProfilesState(
    val entries: List<IdentityProfileSummary> = emptyList(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val unreadable: Boolean = false,
    val lastFailure: IdentityFailure? = null,
)

/** Application-scoped repository for extra named identities; mutations share [IdentityUseGate]. */
internal class IdentityProfileRepository(
    private val store: IdentityProfileStore,
    private val gate: IdentityUseGate,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val storageAccess = Mutex()
    private val mutable = MutableStateFlow(IdentityProfilesState())
    val state: StateFlow<IdentityProfilesState> = mutable.asStateFlow()

    suspend fun refresh(): List<IdentityProfileSummary> =
        withContext(dispatcher) {
            storageAccess.withLock {
                mutable.update { it.copy(loading = true) }
                try {
                    store.listSummaries().also { list ->
                        mutable.update { it.copy(entries = list, unreadable = false, lastFailure = null) }
                    }
                } catch (_: IdentityOperationException) {
                    mutable.update { it.copy(unreadable = true, lastFailure = IdentityFailure.UNREADABLE) }
                    emptyList()
                } catch (_: IOException) {
                    mutable.update { it.copy(unreadable = true, lastFailure = IdentityFailure.UNREADABLE) }
                    emptyList()
                } finally {
                    mutable.update { it.copy(loading = false) }
                }
            }
        }

    /** Fails closed when a connection explicitly binds a profile ID that no longer exists. */
    suspend fun readMaterialForConnection(profileId: String): String =
        withContext(dispatcher) {
            storageAccess.withLock {
                try {
                    store.readMaterial(profileId) ?: throw IdentityOperationException(IdentityFailure.EMPTY)
                } catch (_: IOException) {
                    throw IdentityOperationException(IdentityFailure.UNREADABLE)
                }
            }
        }

    suspend fun createProfile(name: String): List<IdentityProfileSummary> = mutate { store.createProfile(name) }

    suspend fun renameProfile(
        profileId: String,
        name: String,
    ): List<IdentityProfileSummary> = mutate { store.renameProfile(profileId, name) }

    suspend fun deleteProfile(profileId: String): List<IdentityProfileSummary> = mutate { store.deleteProfile(profileId) }

    private suspend fun mutate(action: suspend () -> List<IdentityProfileSummary>): List<IdentityProfileSummary> {
        currentCoroutineContext().ensureActive()
        val token = gate.beginMaintenance()
        if (token == null) {
            mutable.update { it.copy(lastFailure = IdentityFailure.BUSY) }
            throw IdentityOperationException(IdentityFailure.BUSY)
        }
        mutable.update { it.copy(busy = true, lastFailure = null) }
        return withContext(NonCancellable + dispatcher) {
            try {
                storageAccess.withLock {
                    try {
                        action().also { updated ->
                            mutable.update { it.copy(entries = updated, unreadable = false, lastFailure = null) }
                        }
                    } catch (error: IdentityOperationException) {
                        mutable.update {
                            it.copy(unreadable = it.unreadable || error.failure == IdentityFailure.UNREADABLE, lastFailure = error.failure)
                        }
                        throw error
                    } catch (_: IOException) {
                        mutable.update { it.copy(lastFailure = IdentityFailure.STORAGE_FAILED) }
                        throw IdentityOperationException(IdentityFailure.STORAGE_FAILED)
                    }
                }
            } finally {
                mutable.update { it.copy(busy = false) }
                gate.finishMaintenance(token)
            }
        }
    }
}
