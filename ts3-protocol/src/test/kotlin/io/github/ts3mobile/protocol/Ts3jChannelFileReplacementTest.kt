package io.github.ts3mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Ts3jChannelFileReplacementTest {
    @Test fun incompleteTransferLeavesOriginalBytesAndRemovesStaging() {
        val fixture = RemoteFiles()
        val outcome =
            assertThrows(InterruptedException::class.java) {
                fixture.replacement.replace(TARGET, REPLACEMENT.length.toLong(), { true }) {
                    fixture.files[it] = "partial"
                    Thread.currentThread().interrupt()
                    throw InterruptedException()
                }
            }
        assertTrue(outcome.cause == null)
        assertTrue(Thread.interrupted())
        assertEquals(mapOf(TARGET to ORIGINAL), fixture.files)
        assertFalse(fixture.renamePairs.any { (from, to) -> from == TARGET || to == TARGET })
    }

    @Test fun aShortStagedFileNeverReachesTheOriginalPath() {
        val fixture = RemoteFiles()
        val error =
            assertThrows(FileReplyFailure::class.java) {
                fixture.replacement.replace(TARGET, REPLACEMENT.length.toLong(), { true }) { fixture.files[it] = "short" }
            }
        assertEquals(ChannelFileFailure.INVALID_RESPONSE, error.reason)
        assertEquals(mapOf(TARGET to ORIGINAL), fixture.files)
        assertFalse(fixture.renamePairs.any { (from, to) -> from == TARGET || to == TARGET })
    }

    @Test fun directoryArrivingDuringUploadIsLeftInPlace() {
        val fixture = RemoteFiles()
        val error =
            assertThrows(FileReplyFailure::class.java) {
                fixture.replacement.replace(TARGET, REPLACEMENT.length.toLong(), { true }) {
                    fixture.files[it] = REPLACEMENT
                    fixture.targetIsDirectory = true
                }
            }
        assertEquals(ChannelFileFailure.ALREADY_EXISTS, error.reason)
        assertEquals(mapOf(TARGET to ORIGINAL), fixture.files)
        assertFalse(fixture.renamePairs.any { (from, to) -> from == TARGET || to == TARGET })
    }

    @Test fun deniedRenameDoesNotStartUploading() {
        val fixture = RemoteFiles()
        fixture.denyRename = true
        val error =
            assertThrows(FileReplyFailure::class.java) {
                fixture.replacement.replace(TARGET, REPLACEMENT.length.toLong(), { true }) { error("Transfer must not start") }
            }
        assertEquals(ChannelFileFailure.PERMISSION_DENIED, error.reason)
        assertEquals(mapOf(TARGET to ORIGINAL), fixture.files)
    }

    @Test fun failedPublishRestoresBackupAndRemovesStaging() {
        val fixture = RemoteFiles()
        fixture.failPublish = true
        val error =
            assertThrows(FileReplyFailure::class.java) {
                fixture.replacement.replace(TARGET, REPLACEMENT.length.toLong(), { true }) { fixture.files[it] = REPLACEMENT }
            }
        assertEquals(ChannelFileFailure.PERMISSION_DENIED, error.reason)
        assertEquals(mapOf(TARGET to ORIGINAL), fixture.files)
        assertTrue(fixture.renamePairs.any { (from, to) -> from.contains(".ts3m-backup-") && to == TARGET })
    }

    @Test fun conflictWhileRestoringKeepsBackupAndReportsUnconfirmedOutcome() {
        val fixture = RemoteFiles()
        fixture.concurrentUpload = true
        val error =
            assertThrows(FileReplyFailure::class.java) {
                fixture.replacement.replace(TARGET, REPLACEMENT.length.toLong(), { true }) { fixture.files[it] = REPLACEMENT }
            }
        assertEquals(ChannelFileFailure.REPLACEMENT_UNCONFIRMED, error.reason)
        assertEquals("another upload", fixture.files[TARGET])
        assertEquals(ORIGINAL, fixture.files.entries.single { it.key.contains(".ts3m-backup-") }.value)
        assertFalse(fixture.files.keys.any { it.contains(".ts3m-upload-") })
    }

    @Test fun successfulReplacementRemovesBackupAfterPublishingNewBytes() {
        val fixture = RemoteFiles()
        fixture.replacement.replace(TARGET, REPLACEMENT.length.toLong(), { true }) {
            assertEquals(ORIGINAL, fixture.files[TARGET])
            fixture.files[it] = REPLACEMENT
        }
        assertEquals(mapOf(TARGET to REPLACEMENT), fixture.files)
    }

    private class RemoteFiles {
        val files = mutableMapOf(TARGET to ORIGINAL)
        val renamePairs = mutableListOf<Pair<String, String>>()
        var targetIsDirectory = false
        var denyRename = false
        var failPublish = false
        var concurrentUpload = false
        val replacement =
            Ts3jChannelFileReplacement(
                lookup = { path, _, _ ->
                    files[path]?.let { content ->
                        ChannelFileEntry(path.substringAfterLast('/'), path == TARGET && targetIsDirectory, content.length.toLong())
                    }
                },
                rename = { from, to, _, _ -> rename(from, to) },
                delete = { path, _, _ ->
                    assertFalse(Thread.currentThread().isInterrupted)
                    files.remove(path)
                    TextSendOutcome.Accepted
                },
                timeoutMs = 500,
                current = { true },
            )

        private fun rename(
            from: String,
            to: String,
        ): TextSendOutcome {
            renamePairs += from to to
            if (denyRename || failPublish && to == TARGET && from.contains(".ts3m-upload-")) return rejected(2568)
            if (concurrentUpload && to == TARGET && from.contains(".ts3m-upload-")) files[to] = "another upload"
            if (files.containsKey(to)) return rejected(2050)
            val content = files.remove(from) ?: return rejected(2052)
            files[to] = content
            return TextSendOutcome.Accepted
        }

        private fun rejected(code: Int) = TextSendOutcome.Rejected(TextRejection.SERVER, code)
    }

    private companion object {
        const val TARGET = "/target folder/a.bin"
        const val ORIGINAL = "original bytes"
        const val REPLACEMENT = "new bytes"
    }
}
