package io.github.ts3mobile.app.identity

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.ts3mobile.app.crypto.AndroidKeystoreKeys
import io.github.ts3mobile.app.crypto.KeystorePayloadCipher
import io.github.ts3mobile.protocol.InvalidIdentityMaterial
import io.github.ts3mobile.protocol.Ts3IdentityCodec
import kotlinx.coroutines.flow.first
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

internal const val IDENTITY_PROFILES_DATA_STORE_NAME = "ts3_identity_profiles"
private const val IDENTITY_PROFILES_KEY_ALIAS = "ts3_mobile_identity_profiles_v1"

private val Context.identityProfilesDataStore by preferencesDataStore(name = IDENTITY_PROFILES_DATA_STORE_NAME)

data class IdentityProfileSummary(
    val id: String,
    val name: String,
    val uid: String,
    val securityLevel: Int,
) {
    override fun toString(): String = "IdentityProfileSummary(id=$id, level=$securityLevel)"
}

internal data class StoredIdentityProfile(
    val id: String,
    val name: String,
    val material: String,
) {
    fun toSummary(): IdentityProfileSummary {
        val inspected = Ts3IdentityCodec.inspect(material)
        return IdentityProfileSummary(id = id, name = name, uid = inspected.uid, securityLevel = inspected.securityLevel)
    }

    override fun toString(): String = "StoredIdentityProfile(id=$id, material=<redacted>)"
}

internal class IdentityProfileStore(
    private val store: DataStore<Preferences>,
    private val cipher: KeystorePayloadCipher,
) {
    constructor(context: Context) : this(
        context.applicationContext.identityProfilesDataStore,
        KeystorePayloadCipher(AndroidKeystoreKeys(IDENTITY_PROFILES_KEY_ALIAS)),
    )

    suspend fun listSummaries(): List<IdentityProfileSummary> = decodeAll(store.data.first()[PAYLOAD]).map(StoredIdentityProfile::toSummary)

    suspend fun readMaterial(profileId: String): String? {
        if (!isValidProfileId(profileId)) return null
        return decodeAll(store.data.first()[PAYLOAD]).firstOrNull { it.id == profileId }?.material
    }

    suspend fun createProfile(rawName: String): List<IdentityProfileSummary> {
        val name = normalizeName(rawName) ?: throw IdentityOperationException(IdentityFailure.INVALID_MATERIAL)
        var updated: List<StoredIdentityProfile> = emptyList()
        store.edit { prefs ->
            val current = decodeAll(prefs[PAYLOAD])
            if (current.size >= MAX_EXTRA_PROFILES) throw IdentityOperationException(IdentityFailure.PROFILE_LIMIT_REACHED)
            val generated = Ts3IdentityCodec.generate()
            val entry = StoredIdentityProfile(id = UUID.randomUUID().toString(), name = name, material = generated)
            updated = current + entry
            prefs[PAYLOAD] = encryptAll(updated)
        }
        return updated.map(StoredIdentityProfile::toSummary)
    }

    suspend fun renameProfile(
        profileId: String,
        rawName: String,
    ): List<IdentityProfileSummary> {
        val name = normalizeName(rawName) ?: throw IdentityOperationException(IdentityFailure.INVALID_MATERIAL)
        var updated: List<StoredIdentityProfile> = emptyList()
        store.edit { prefs ->
            val current = decodeAll(prefs[PAYLOAD])
            if (current.none { it.id == profileId }) throw IdentityOperationException(IdentityFailure.EMPTY)
            updated = current.map { if (it.id == profileId) it.copy(name = name) else it }
            prefs[PAYLOAD] = encryptAll(updated)
        }
        return updated.map(StoredIdentityProfile::toSummary)
    }

    suspend fun deleteProfile(profileId: String): List<IdentityProfileSummary> {
        var updated: List<StoredIdentityProfile> = emptyList()
        store.edit { prefs ->
            val current = decodeAll(prefs[PAYLOAD])
            updated = current.filterNot { it.id == profileId }
            if (updated.isEmpty()) {
                prefs.remove(PAYLOAD)
            } else {
                prefs[PAYLOAD] = encryptAll(updated)
            }
        }
        return updated.map(StoredIdentityProfile::toSummary)
    }

    private fun encryptAll(entries: List<StoredIdentityProfile>): String {
        val bytes = encodeProfiles(entries)
        return try {
            cipher.encrypt(bytes)
        } catch (_: Exception) {
            throw IdentityOperationException(IdentityFailure.UNREADABLE)
        }
    }

    private fun decodeAll(encrypted: String?): List<StoredIdentityProfile> {
        if (encrypted == null) return emptyList()
        val plaintext =
            try {
                cipher.decrypt(encrypted)
            } catch (_: Exception) {
                throw IdentityOperationException(IdentityFailure.UNREADABLE)
            }
        return try {
            decodeProfiles(plaintext)
        } catch (_: Exception) {
            throw IdentityOperationException(IdentityFailure.UNREADABLE)
        }
    }

    companion object {
        const val MAX_EXTRA_PROFILES = 9
        const val MAX_NAME_LENGTH = 40
        private const val MAX_ARCHIVE_BYTES = 128 * 1024
        private val PAYLOAD = stringPreferencesKey("encrypted_identity_profiles_v1")
        private val ID_REGEX = Regex("[a-zA-Z0-9-]{1,64}")

        fun isValidProfileId(id: String): Boolean = ID_REGEX.matches(id)

        fun normalizeName(raw: String): String? = raw.trim().takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH }

        internal fun encodeProfiles(entries: List<StoredIdentityProfile>): ByteArray =
            ByteArrayOutputStream().use { bytes ->
                require(entries.size <= MAX_EXTRA_PROFILES && entries.map { it.id }.distinct().size == entries.size)
                DataOutputStream(bytes).use { out ->
                    out.writeInt(1)
                    out.writeInt(entries.size)
                    entries.forEach { entry ->
                        require(isValidProfileId(entry.id) && normalizeName(entry.name) == entry.name)
                        Ts3IdentityCodec.inspect(entry.material)
                        out.writeUTF(entry.id)
                        out.writeUTF(entry.name)
                        out.writeUTF(entry.material)
                        require(bytes.size() <= MAX_ARCHIVE_BYTES)
                    }
                }
                bytes.toByteArray()
            }

        internal fun decodeProfiles(bytes: ByteArray): List<StoredIdentityProfile> =
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                require(bytes.size <= MAX_ARCHIVE_BYTES && input.readInt() == 1)
                val count = input.readInt()
                require(count in 0..MAX_EXTRA_PROFILES)
                val list =
                    List(count) {
                        val id = input.readUTF()
                        val name = input.readUTF()
                        val material = input.readUTF()
                        require(isValidProfileId(id) && normalizeName(name) == name)
                        try {
                            Ts3IdentityCodec.inspect(material)
                        } catch (_: InvalidIdentityMaterial) {
                            throw IllegalArgumentException("Invalid profile identity material")
                        }
                        StoredIdentityProfile(id = id, name = name, material = material)
                    }
                require(list.map { it.id }.distinct().size == count && input.available() == 0)
                list
            }
    }
}
