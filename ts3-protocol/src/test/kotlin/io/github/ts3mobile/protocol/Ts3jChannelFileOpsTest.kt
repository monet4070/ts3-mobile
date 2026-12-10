package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ts3jChannelFileOpsTest {
    @Test fun createDirectoryAndDeleteValidatePathsAndSubmitExpectedCommands() {
        val recorded = mutableListOf<SingleCommand>()
        val files =
            Ts3jChannelFiles(
                replies = Ts3jChannelFileReplies(),
                peerAddress = { null },
                execute = { cmd, _, canSubmit ->
                    assertTrue(canSubmit())
                    recorded += cmd
                    TextSendOutcome.Accepted
                },
            )

        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.INVALID_PATH), files.createDirectory(2, "/") { true })
        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.INVALID_PATH), files.delete(2, "/") { true })
        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.INVALID_PATH), files.delete(2, "/../escape") { true })
        assertTrue(recorded.isEmpty())

        assertEquals(ChannelFileResult.Success(Unit), files.createDirectory(2, "/Maps/Alpha", "pwHash") { true })
        assertEquals(ChannelFileResult.Success(Unit), files.delete(2, "/Maps/Alpha/note.txt", "pwHash") { true })

        assertEquals("ftcreatedir", recorded[0].name)
        assertEquals("2", recorded[0].get("cid").value)
        assertEquals("pwHash", recorded[0].get("cpw").value)
        assertEquals("/Maps/Alpha", recorded[0].get("dirname").value)

        assertEquals("ftdeletefile", recorded[1].name)
        assertEquals("2", recorded[1].get("cid").value)
        assertEquals("/Maps/Alpha/note.txt", recorded[1].get("name").value)
    }

    @Test fun serverRejectionMapsPermissionDeniedAlreadyExistsAndInvalidPassword() {
        var nextError = 2568 // PERMISSION_DENIED
        val files =
            Ts3jChannelFiles(
                replies = Ts3jChannelFileReplies(),
                peerAddress = { null },
                execute = { _, _, _ -> TextSendOutcome.Rejected(TextRejection.SERVER, nextError) },
            )

        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.PERMISSION_DENIED), files.delete(2, "/a.txt") { true })
        nextError = 2050 // ALREADY_EXISTS
        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.ALREADY_EXISTS), files.createDirectory(2, "/Dup") { true })
        nextError = 781 // INVALID_CHANNEL_PASSWORD
        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.INVALID_CHANNEL_PASSWORD), files.delete(2, "/a.txt") { true })
    }

    @Test fun previewableImageNameRecognizesSafeExtensionsOnly() {
        assertTrue("map-callouts.png".isPreviewableImageName())
        assertTrue("PHOTO.JPG".isPreviewableImageName())
        assertTrue("banner.webp".isPreviewableImageName())
        assertTrue("clip.gif".isPreviewableImageName())
        assertFalse("notes.txt".isPreviewableImageName())
        assertFalse("archive.zip".isPreviewableImageName())
        assertFalse("../bad.png".isPreviewableImageName())
    }
}
