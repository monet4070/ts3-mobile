package io.github.ts3mobile.app.documents

import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.isChannelFileName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream
import java.nio.file.Files

class UploadFileStagingTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun sanitizesUnsafeNamesAndTrimsUnicodeWithoutLosingExtension() {
        assertEquals("upload", sanitizeChannelUploadName(null))
        assertEquals("upload", sanitizeChannelUploadName(".."))
        assertEquals("A_B_C_.txt", sanitizeChannelUploadName("A/B\\C\u202e.txt"))
        assertEquals("word_.txt", sanitizeChannelUploadName("word\uDB40\uDC01.txt"))
        assertEquals("valid name.txt", sanitizeChannelUploadName("valid name.txt"))
        val name = sanitizeChannelUploadName("🧩".repeat(100) + ".文本")
        assertTrue(name.isChannelFileName())
        assertTrue(name.endsWith(".文本"))
        assertTrue(name.removeSuffix(".文本").replace("🧩", "").isEmpty())
        assertTrue(name.toByteArray().size in 252..255)
    }

    @Test fun stagesExactBytesAndDeletesAfterSuccessOrCancellation() =
        runBlocking {
            val directory = temporary.newFolder().toPath()
            val bytes = ByteArray(45_000) { (it % 251).toByte() }
            val result =
                withStagedUpload(directory, { true }, bytes::inputStream) { path ->
                    assertArrayEquals(bytes, Files.readAllBytes(path))
                    ChannelFileResult.Success(Unit)
                }
            assertEquals(ChannelFileResult.Success(Unit), result)
            val staged = CompletableDeferred<Unit>()
            val hold = CompletableDeferred<ChannelFileResult<Unit>>()
            val pending =
                async {
                    withStagedUpload(directory, { true }, bytes::inputStream) {
                        staged.complete(Unit)
                        hold.await()
                    }
                }
            staged.await()
            pending.cancelAndJoin()
            Files.list(directory).use { assertEquals(0L, it.count()) }
        }

    @Test fun rejectsStreamOverLimitAndRemovesPartialFile() =
        runBlocking {
            val directory = temporary.newFolder().toPath()
            val oversized =
                object : InputStream() {
                    var remaining = ChannelFiles.MAX_UPLOAD_BYTES + 1

                    override fun read(): Int = error("Expected a buffered read")

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        val count = minOf(length.toLong(), remaining).toInt()
                        if (count == 0) return -1
                        remaining -= count
                        return count
                    }
                }
            assertEquals(
                ChannelFileResult.Failed(ChannelFileFailure.TOO_LARGE),
                withStagedUpload<Unit>(directory, { true }, { oversized }) {
                    error("Oversized source reached the upload")
                },
            )
            Files.list(directory).use { assertEquals(0L, it.count()) }
        }
}
