package io.github.ts3mobile.protocol

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest

data class IdentitySecurityProgress(
    val currentLevel: Int,
    val targetLevel: Int,
    val bestOffset: Long,
    val hashesChecked: Long,
)

data class ImprovedIdentityResult(
    val material: String,
    val summary: Ts3IdentitySummary,
    val reachedTarget: Boolean,
    val hashesChecked: Long,
) {
    override fun toString(): String = "ImprovedIdentityResult(summary=$summary, reachedTarget=$reachedTarget, hashesChecked=$hashesChecked)"
}

/**
 * Pure-JVM, cancellable TeamSpeak 3 identity proof-of-work stepper.
 * Reuses the pinned LocalIdentity for key decoding, validation, and export while computing
 * SHA-1 offsets in small interruptible chunks with zero per-iteration allocations.
 */
object Ts3IdentitySecurityImprover {
    const val MIN_TARGET_LEVEL = 1
    const val MAX_TARGET_LEVEL = 32
    internal const val CHECK_INTERVAL = 4_096
    private const val PROGRESS_INTERVAL = 65_536

    suspend fun improve(
        material: String,
        targetLevel: Int,
        shouldStop: () -> Boolean = { false },
        onProgress: (IdentitySecurityProgress) -> Unit = {},
    ): ImprovedIdentityResult {
        if (targetLevel !in MIN_TARGET_LEVEL..MAX_TARGET_LEVEL) {
            throw IllegalArgumentException("Target security level out of supported range")
        }
        val initialSummary = Ts3IdentityCodec.inspect(material)
        if (initialSummary.securityLevel >= targetLevel) {
            return ImprovedIdentityResult(material, initialSummary, reachedTarget = true, hashesChecked = 0L)
        }
        val identity = Ts3IdentityCodec.decode(material)
        val publicKeyAscii = identity.publicKeyString.toByteArray(Charsets.US_ASCII)
        val buffer = ByteArray(publicKeyAscii.size + 20)
        val digits = ByteArray(20)
        val digest = MessageDigest.getInstance("SHA-1")
        val digestOutput = ByteArray(20)
        System.arraycopy(publicKeyAscii, 0, buffer, 0, publicKeyAscii.size)

        var bestLevel = initialSummary.securityLevel
        var bestOffset = initialSummary.keyOffset
        var candidate = bestOffset
        var hashesChecked = 0L

        try {
            onProgress(IdentitySecurityProgress(bestLevel, targetLevel, bestOffset, hashesChecked))
            while (bestLevel < targetLevel && candidate < Long.MAX_VALUE) {
                if ((hashesChecked and (CHECK_INTERVAL - 1).toLong()) == 0L) {
                    currentCoroutineContext().ensureActive()
                    if (shouldStop()) break
                    if (hashesChecked > 0L && (hashesChecked and (PROGRESS_INTERVAL - 1).toLong()) == 0L) {
                        onProgress(IdentitySecurityProgress(bestLevel, targetLevel, bestOffset, hashesChecked))
                    }
                }
                candidate++
                hashesChecked++
                val totalLen = writeDecimalOffset(buffer, publicKeyAscii.size, digits, candidate)
                digest.reset()
                digest.update(buffer, 0, totalLen)
                digest.digest(digestOutput, 0, digestOutput.size)
                val level = leadingZeroBitsLittleEndian(digestOutput)
                if (level > bestLevel) {
                    bestLevel = level
                    bestOffset = candidate
                    onProgress(IdentitySecurityProgress(bestLevel, targetLevel, bestOffset, hashesChecked))
                }
            }
            if (bestOffset == initialSummary.keyOffset) {
                return ImprovedIdentityResult(material, initialSummary, reachedTarget = false, hashesChecked = hashesChecked)
            }
            identity.setKeyOffset(bestOffset)
            val exported = identity.export()
            val verified = Ts3IdentityCodec.inspect(exported)
            check(verified.uid == initialSummary.uid && verified.keyOffset == bestOffset && verified.securityLevel == bestLevel)
            return ImprovedIdentityResult(exported, verified, reachedTarget = bestLevel >= targetLevel, hashesChecked = hashesChecked)
        } finally {
            buffer.fill(0)
            digits.fill(0)
            digestOutput.fill(0)
            publicKeyAscii.fill(0)
        }
    }

    internal fun leadingZeroBitsLittleEndian(hash: ByteArray): Int {
        var bits = 0
        var index = 0
        while (index < hash.size && hash[index] == 0.toByte()) {
            bits += 8
            index++
        }
        if (index < hash.size) {
            bits += Integer.numberOfTrailingZeros(hash[index].toInt() and 0xFF)
        }
        return bits
    }

    private fun writeDecimalOffset(
        destination: ByteArray,
        prefixLength: Int,
        scratchDigits: ByteArray,
        offset: Long,
    ): Int {
        var value = offset
        var count = 0
        do {
            scratchDigits[count++] = ('0'.code + (value % 10L).toInt()).toByte()
            value /= 10L
        } while (value > 0L)
        for (i in 0 until count) {
            destination[prefixLength + i] = scratchDigits[count - 1 - i]
        }
        return prefixLength + count
    }
}
