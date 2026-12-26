package io.github.ts3mobile.app.identity

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.app.crypto.MissingLocalCipherKey
import io.github.ts3mobile.app.crypto.UnusableLocalCipherKey
import io.github.ts3mobile.protocol.InvalidIdentityMaterial
import io.github.ts3mobile.protocol.Ts3IdentityCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.MessageDigest
import java.security.ProviderException

/** All durable changes use this one DataStore; unchanged legacy reads do not rewrite it. */
internal class IdentityStore(
    private val store: DataStore<Preferences>,
    private val cipher: KeystorePayloadCipher,
    private val hasPersistedState: () -> Boolean = { false },
) {
    suspend fun getOrCreate(): String =
        durable {
            val stateExisted = hasPersistedState()
            var material: String? = null
            store.edit { preferences ->
                recoverPending(preferences)
                val encrypted = preferences[ACTIVE]
                material =
                    if (encrypted != null) {
                        decode(encrypted)
                    } else {
                        if (stateExisted || FIELDS.any { preferences[it] != null }) fail(IdentityFailure.UNREADABLE)
                        Ts3IdentityCodec.generate().also { preferences[ACTIVE] = encrypt(it) }
                    }
            }
            checkNotNull(material)
        }

    suspend fun readMaterial(): String =
        durable {
            var material: String? = null
            store.edit {
                recoverPending(it)
                material = decode(it[ACTIVE] ?: fail(IdentityFailure.EMPTY))
            }
            checkNotNull(material)
        }

    suspend fun snapshot(): IdentitySnapshot =
        durable {
            var result: IdentitySnapshot? = null
            store.edit {
                // If both pending copies fail, retain all evidence and allow explicit external recovery.
                try {
                    recoverPending(it)
                } catch (_: IdentityOperationException) {
                    // describe records UNREADABLE; only explicit external recovery may replace it.
                }
                result = describe(it)
            }
            checkNotNull(result)
        }

    suspend fun replace(
        material: String,
        expectedRevision: String,
    ): IdentitySnapshot = commit(material, expectedRevision)

    suspend fun rollback(expectedRevision: String): IdentitySnapshot = commit(null, expectedRevision)

    /**
     * Raises the active identity's proof-of-work offset in place for the exact same UID,
     * preserving any existing rollback target from a prior identity replacement.
     */
    suspend fun updateSameIdentity(
        material: String,
        expectedRevision: String,
    ): IdentitySnapshot =
        durable {
            val nextSummary =
                try {
                    Ts3IdentityCodec.inspect(material)
                } catch (_: InvalidIdentityMaterial) {
                    fail(IdentityFailure.INVALID_MATERIAL)
                }
            var expectedDigest = ""
            store.edit { preferences ->
                recoverPending(preferences)
                if (revision(preferences) != expectedRevision) fail(IdentityFailure.STALE_CONFIRMATION)
                val original = preferences[ACTIVE] ?: fail(IdentityFailure.EMPTY)
                val current =
                    when (val read = readMaterial(original)) {
                        is MaterialRead.Ready -> read.material
                        MaterialRead.KeyUnavailable -> fail(IdentityFailure.STORAGE_FAILED)
                        MaterialRead.Corrupt, MaterialRead.KeyMissing -> fail(IdentityFailure.EMPTY)
                    }
                val currentSummary = Ts3IdentityCodec.inspect(current)
                if (nextSummary.uid != currentSummary.uid || nextSummary.securityLevel <= currentSummary.securityLevel) {
                    fail(IdentityFailure.INVALID_MATERIAL)
                }
                preferences[UPGRADE_PREVIOUS] = original
                preferences[ACTIVE] = encrypt(material)
                expectedDigest = digest(material.toByteArray(Charsets.UTF_8))
                preferences[PENDING] = expectedDigest
            }
            var result: IdentitySnapshot? = null
            store.edit {
                recoverPending(it)
                if (digest(decode(checkNotNull(it[ACTIVE])).toByteArray(Charsets.UTF_8)) != expectedDigest) {
                    fail(IdentityFailure.VERIFICATION_FAILED)
                }
                result = describe(it)
            }
            checkNotNull(result)
        }

    private suspend fun commit(
        replacement: String?,
        expectedRevision: String,
    ): IdentitySnapshot =
        durable {
            replacement?.let {
                try {
                    Ts3IdentityCodec.inspect(it)
                } catch (_: InvalidIdentityMaterial) {
                    fail(IdentityFailure.INVALID_MATERIAL)
                }
            }
            var expectedDigest = ""
            store.edit { preferences ->
                if (revision(preferences) != expectedRevision) fail(IdentityFailure.STALE_CONFIRMATION)
                val next =
                    if (replacement != null) {
                        replacement
                    } else {
                        val rollback = preferences[ROLLBACK] ?: fail(IdentityFailure.NO_ROLLBACK)
                        when (val read = readMaterial(rollback)) {
                            is MaterialRead.Ready -> read.material
                            MaterialRead.KeyUnavailable -> fail(IdentityFailure.STORAGE_FAILED)
                            MaterialRead.Corrupt, MaterialRead.KeyMissing -> fail(IdentityFailure.NO_ROLLBACK)
                        }
                    }
                // A corrupt original is evidence, never a claimed usable rollback.
                // Unavailable Keystore/provider access is neither: fail closed before
                // moving any blob or requesting a replacement key.
                val original = preferences[ACTIVE]
                val previous =
                    when (val read = original?.let(::readMaterial)) {
                        null -> null
                        is MaterialRead.Ready -> read.material
                        MaterialRead.KeyUnavailable -> fail(IdentityFailure.STORAGE_FAILED)
                        MaterialRead.Corrupt, MaterialRead.KeyMissing -> null
                    }
                if (previous != null) {
                    preferences[ROLLBACK] = checkNotNull(original)
                } else if (original != null) {
                    preferences[EVIDENCE] = original
                    preferences[ROLLBACK]?.let { rollback ->
                        when (readMaterial(rollback)) {
                            is MaterialRead.Ready -> Unit
                            MaterialRead.KeyUnavailable -> fail(IdentityFailure.STORAGE_FAILED)
                            MaterialRead.Corrupt, MaterialRead.KeyMissing -> preferences.remove(ROLLBACK)
                        }
                    }
                }
                preferences[ACTIVE] = encrypt(next)
                expectedDigest = digest(next.toByteArray(Charsets.UTF_8))
                preferences.remove(UPGRADE_PREVIOUS)
                preferences[PENDING] = expectedDigest
            }
            // Acknowledged transaction precedes readback. If this fails, pending remains recoverable.
            var result: IdentitySnapshot? = null
            store.edit {
                recoverPending(it)
                if (digest(decode(checkNotNull(it[ACTIVE])).toByteArray(Charsets.UTF_8)) != expectedDigest) {
                    fail(IdentityFailure.VERIFICATION_FAILED)
                }
                result = describe(it)
            }
            checkNotNull(result)
        }

    // A temporary provider failure is not evidence that a different identity should be restored.
    private fun recoveryMaterial(encrypted: String?): String? =
        when (val read = encrypted?.let(::readMaterial)) {
            is MaterialRead.Ready -> read.material
            MaterialRead.KeyUnavailable -> fail(IdentityFailure.STORAGE_FAILED)
            MaterialRead.Corrupt, MaterialRead.KeyMissing, null -> null
        }

    private fun recoverPending(preferences: MutablePreferences) {
        val expected = preferences[PENDING] ?: return
        val active = recoveryMaterial(preferences[ACTIVE])
        if (active != null && digest(active.toByteArray(Charsets.UTF_8)) == expected) {
            preferences.remove(PENDING)
            preferences.remove(UPGRADE_PREVIOUS)
            return
        }
        val upgradePrevious = preferences[UPGRADE_PREVIOUS]
        if (upgradePrevious != null) {
            // An in-place upgrade may only return to its own previous active identity;
            // ROLLBACK can belong to a different UID from an earlier replacement.
            if (recoveryMaterial(upgradePrevious) == null) fail(IdentityFailure.UNREADABLE)
            preferences[ACTIVE]?.let { preferences[EVIDENCE] = it }
            preferences[ACTIVE] = upgradePrevious
            preferences.remove(PENDING)
            preferences.remove(UPGRADE_PREVIOUS)
            return
        }
        val rollback = preferences[ROLLBACK]
        if (recoveryMaterial(rollback) == null) fail(IdentityFailure.UNREADABLE)
        preferences[ACTIVE]?.let { preferences[EVIDENCE] = it }
        preferences[ACTIVE] = checkNotNull(rollback)
        preferences.remove(PENDING)
    }

    private fun describe(preferences: Preferences): IdentitySnapshot {
        val active = valid(preferences[ACTIVE])
        return IdentitySnapshot(
            active = active?.let(Ts3IdentityCodec::inspect),
            rollback = valid(preferences[ROLLBACK])?.let(Ts3IdentityCodec::inspect),
            unreadable =
                (preferences[ACTIVE] != null && active == null) || preferences[PENDING] != null ||
                    preferences[UPGRADE_PREVIOUS] != null ||
                    (preferences[ACTIVE] == null && (hasPersistedState() || FIELDS.any { preferences[it] != null })),
            revision = revision(preferences),
        )
    }

    private fun valid(encrypted: String?): String? = encrypted?.let { (readMaterial(it) as? MaterialRead.Ready)?.material }

    private fun decode(encrypted: String): String =
        when (val read = readMaterial(encrypted)) {
            is MaterialRead.Ready -> read.material
            MaterialRead.Corrupt,
            MaterialRead.KeyMissing,
            MaterialRead.KeyUnavailable,
            -> fail(IdentityFailure.UNREADABLE)
        }

    private fun readMaterial(encrypted: String): MaterialRead =
        try {
            val bytes = cipher.decrypt(encrypted)
            try {
                val material =
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString()
                Ts3IdentityCodec.inspect(material)
                MaterialRead.Ready(material)
            } finally {
                bytes.fill(0)
            }
        } catch (error: Exception) {
            when {
                error.isKeystoreUnavailable() -> MaterialRead.KeyUnavailable
                error is MissingLocalCipherKey -> MaterialRead.KeyMissing
                else -> MaterialRead.Corrupt
            }
        }

    private fun Throwable.isKeystoreUnavailable(): Boolean {
        val visited = mutableSetOf<Throwable>()
        var current: Throwable? = this
        while (current != null && visited.add(current)) {
            if (current is UnusableLocalCipherKey ||
                current is InvalidKeyException ||
                current is KeyStoreException ||
                current is ProviderException
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private sealed interface MaterialRead {
        data class Ready(val material: String) : MaterialRead

        data object Corrupt : MaterialRead

        data object KeyMissing : MaterialRead

        data object KeyUnavailable : MaterialRead
    }

    private fun encrypt(material: String): String {
        val bytes = material.toByteArray(Charsets.UTF_8)
        return try {
            cipher.encrypt(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun revision(preferences: Preferences): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FIELDS.forEach { field ->
            val bytes = preferences[field]?.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes?.size ?: -1).array())
            bytes?.let(digest::update)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** DataStore actors must acknowledge before cancellation can release the owning lease. */
    private suspend fun <T> durable(block: suspend () -> T): T =
        withContext(NonCancellable) {
            try {
                block()
            } catch (error: IdentityOperationException) {
                throw error
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                fail(IdentityFailure.STORAGE_FAILED)
            }
        }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun fail(failure: IdentityFailure): Nothing = throw IdentityOperationException(failure)

    companion object {
        val ACTIVE = stringPreferencesKey("encrypted_identity")
        val ROLLBACK = stringPreferencesKey("identity_rollback_v1")
        val PENDING = stringPreferencesKey("identity_pending_sha256_v1")
        val EVIDENCE = stringPreferencesKey("identity_recovery_evidence_v1")
        val UPGRADE_PREVIOUS = stringPreferencesKey("identity_upgrade_previous_v1")
        private val FIELDS = listOf(ACTIVE, ROLLBACK, PENDING, EVIDENCE, UPGRADE_PREVIOUS)
    }
}
