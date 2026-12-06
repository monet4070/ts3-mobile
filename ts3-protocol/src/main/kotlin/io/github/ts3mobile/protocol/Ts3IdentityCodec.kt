package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.identity.LocalIdentity
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

class InvalidIdentityMaterial(
    message: String = "Invalid TeamSpeak identity material",
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

data class Ts3IdentitySummary(
    val uid: String,
    val keyOffset: Long,
    val securityLevel: Int,
) {
    override fun toString(): String = "Ts3IdentitySummary(securityLevel=$securityLevel, content=<redacted>)"
}

object Ts3IdentityCodec {
    const val MAX_MATERIAL_BYTES = 65_536

    fun generate(targetSecurityLevel: Int = DEFAULT_SECURITY_LEVEL): String {
        val level = targetSecurityLevel.coerceIn(0, MAX_GENERATED_SECURITY_LEVEL)
        val identity =
            try {
                LocalIdentity.generateNew(level)
            } catch (error: Exception) {
                throw InvalidIdentityMaterial("Unable to generate TeamSpeak identity", error)
            }
        return encode(identity)
    }

    fun inspect(material: String): Ts3IdentitySummary {
        val identity = decode(material)
        val uid = identity.uid?.toBase64()?.trim().orEmpty()
        if (uid.isEmpty()) throw InvalidIdentityMaterial("Identity UID is missing")
        val keyOffset = identity.keyOffset
        val securityLevel = identity.securityLevel
        if (keyOffset < 0L || securityLevel < 0) {
            throw InvalidIdentityMaterial("Identity security metadata is invalid")
        }
        return Ts3IdentitySummary(
            uid = uid,
            keyOffset = keyOffset,
            securityLevel = securityLevel,
        )
    }

    fun normalizeDesktopIni(bytes: ByteArray): String {
        if (bytes.isEmpty() || bytes.size > MAX_MATERIAL_BYTES) {
            throw InvalidIdentityMaterial("Identity file size is out of bounds")
        }
        val start =
            if (bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte()
            ) {
                3
            } else {
                0
            }
        val text =
            try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, start, bytes.size - start))
                    .toString()
            } catch (error: CharacterCodingException) {
                throw InvalidIdentityMaterial("Identity file is not valid UTF-8", error)
            }
        val normalized = normalizeIniStructure(text)
        val parsed = decode(normalized)
        val canonical = encode(parsed)
        inspect(canonical)
        return canonical
    }

    internal fun decode(material: String): LocalIdentity {
        val utf8 = material.toByteArray(Charsets.UTF_8)
        if (utf8.isEmpty() || utf8.size > MAX_MATERIAL_BYTES) {
            throw InvalidIdentityMaterial("Identity material size is out of bounds")
        }
        val prepared = normalizeIniStructure(material)
        return try {
            val identity = LocalIdentity.read(ByteArrayInputStream(prepared.toByteArray(Charsets.UTF_8)))
            if (identity?.uid == null) throw InvalidIdentityMaterial("Identity material is incomplete")
            identity
        } catch (error: InvalidIdentityMaterial) {
            throw error
        } catch (error: Exception) {
            throw InvalidIdentityMaterial("Failed to parse TeamSpeak identity material", error)
        }
    }

    private fun encode(identity: LocalIdentity): String =
        try {
            val out = ByteArrayOutputStream()
            identity.save(out)
            out.toString(Charsets.UTF_8.name())
        } catch (error: Exception) {
            throw InvalidIdentityMaterial("Failed to serialize TeamSpeak identity material", error)
        }

    private fun normalizeIniStructure(raw: String): String {
        if ('\u0000' in raw) throw InvalidIdentityMaterial("Identity material contains NUL bytes")
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        var inIdentitySection = false
        var sawSection = false
        var identityValue: String? = null
        var idValue = "TS3 Mobile"
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(';') || trimmed.startsWith('#')) continue
            if (trimmed.startsWith('[') && trimmed.endsWith(']')) {
                sawSection = true
                val sectionName = trimmed.substring(1, trimmed.length - 1).trim()
                inIdentitySection = sectionName.equals("Identity", ignoreCase = true)
                continue
            }
            if (sawSection && !inIdentitySection) continue
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val key = trimmed.substring(0, eq).trim()
            val value = unquoteIniValue(trimmed.substring(eq + 1).trim())
            when {
                key.equals("identity", ignoreCase = true) -> identityValue = value
                key.equals("id", ignoreCase = true) && value.isNotBlank() -> idValue = value
            }
        }
        val secret = identityValue?.takeIf { it.isNotBlank() } ?: throw InvalidIdentityMaterial("Missing identity key")
        val safeId = idValue.filterNot { it == '\n' || it == '\r' || it == '"' }.ifBlank { "TS3 Mobile" }
        val escapedSecret = secret.replace("\\", "\\\\").replace("\"", "\\\"")
        return "[Identity]\nid=$safeId\nidentity=\"$escapedSecret\"\nnickname=\nphonetic_nickname=\n"
    }

    private fun unquoteIniValue(value: String): String {
        if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
            return value.substring(1, value.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        return value
    }

    private const val DEFAULT_SECURITY_LEVEL = 8
    private const val MAX_GENERATED_SECURITY_LEVEL = 32
}
