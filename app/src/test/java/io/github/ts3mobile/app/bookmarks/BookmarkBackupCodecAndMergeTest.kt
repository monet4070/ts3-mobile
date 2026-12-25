package io.github.ts3mobile.app.bookmarks

import io.github.ts3mobile.app.identity.backup.IdentityBackupCodec
import io.github.ts3mobile.app.identity.backup.IdentityBackupException
import io.github.ts3mobile.app.identity.backup.IdentityBackupFailure
import io.github.ts3mobile.app.identity.documents.BackupDocument
import io.github.ts3mobile.app.identity.documents.UnverifiedBackupDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class BookmarkBackupCodecAndMergeTest {
    private val fastKey: (CharArray, ByteArray, Int) -> SecretKey = { passphrase, salt, _ ->
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update(String(passphrase).toByteArray(Charsets.UTF_8))
        SecretKeySpec(digest.digest(), "AES")
    }
    private val codec = BookmarkBackupCodec(deriveKey = fastKey)
    private val identityCodec = IdentityBackupCodec(deriveKey = fastKey)

    private fun sampleBookmark(
        id: String = "bm-1",
        name: String = "Squad Voice",
        host: String = "voice.example.invalid",
        port: Int = 9987,
        nickname: String = "Alice",
        rememberPasswords: Boolean = true,
        password: String = "server-secret",
        channelPassword: String = "chan-secret",
        revision: Long = 1L,
    ) = ServerBookmark(
        id = id,
        revision = revision,
        name = name,
        host = host,
        port = port,
        nickname = nickname,
        defaultChannelId = 4,
        rememberPasswords = rememberPasswords,
        password = password,
        channelPassword = channelPassword,
    )

    @Test
    fun roundTripPreservesOrStripsPasswordsAccordingToOption() {
        val entries = listOf(sampleBookmark().copy(identityProfileId = "local-profile"))
        val pass = "correct horse battery staple".toCharArray()

        val withPwPlain = codec.encodePlaintext(entries, includePasswords = true)
        val withPwContainer = codec.encrypt(withPwPlain, pass)
        val decodedWithPw = codec.decodePlaintext(codec.decrypt(withPwContainer, pass))
        assertEquals(1, decodedWithPw.size)
        assertTrue(decodedWithPw[0].rememberPasswords)
        assertEquals("server-secret", decodedWithPw[0].password)
        assertEquals("chan-secret", decodedWithPw[0].channelPassword)
        assertNull(decodedWithPw[0].identityProfileId)
        assertEquals(1, DataInputStream(ByteArrayInputStream(withPwPlain)).readInt())

        val noPwPlain = codec.encodePlaintext(entries, includePasswords = false)
        val noPwContainer = codec.encrypt(noPwPlain, pass)
        val decodedNoPw = codec.decodePlaintext(codec.decrypt(noPwContainer, pass))
        assertEquals(1, decodedNoPw.size)
        assertFalse(decodedNoPw[0].rememberPasswords)
        assertEquals("", decodedNoPw[0].password)
        assertEquals("", decodedNoPw[0].channelPassword)
        assertNull(decodedNoPw[0].identityProfileId)
    }

    @Test
    fun passwordFreeImportPreservesSecretsOnlyForTheSameEndpointAndChannel() {
        val current = sampleBookmark().copy(identityProfileId = "local-profile")
        val withoutPasswords = codec.prepareEntriesForBackup(listOf(current), includePasswords = false).single()
        val duplicate = planBookmarkImport(listOf(current), listOf(withoutPasswords))
        assertEquals(1, duplicate.preview.skippedCount)
        assertEquals(current, duplicate.merged.single())

        val changedChannel = planBookmarkImport(listOf(current), listOf(withoutPasswords.copy(defaultChannelId = 5))).merged.single()
        assertEquals(current.password, changedChannel.password)
        assertEquals("", changedChannel.channelPassword)
        assertEquals(current.identityProfileId, changedChannel.identityProfileId)

        val changedEndpoint =
            planBookmarkImport(listOf(current), listOf(withoutPasswords.copy(host = "different.example.invalid"))).merged.single()
        assertEquals("", changedEndpoint.password)
        assertEquals("", changedEndpoint.channelPassword)
        assertNull(changedEndpoint.identityProfileId)
    }

    @Test
    fun importingLegacyBindingsKeepsLocalBindingsAndAddsUnboundBookmarks() {
        val current = sampleBookmark().copy(identityProfileId = "local-profile")
        val legacyUpdate = current.copy(nickname = "Updated", identityProfileId = "another-device")
        val legacyNew = sampleBookmark(id = "new", host = "another.example.invalid").copy(identityProfileId = "another-device")
        val incoming = codec.decodePlaintext(BookmarkCodec.encode(listOf(legacyUpdate, legacyNew)))

        val plan = planBookmarkImport(listOf(current), incoming)

        assertEquals(1, plan.preview.updatedCount)
        assertEquals(1, plan.preview.addedCount)
        assertEquals("local-profile", plan.merged[0].identityProfileId)
        assertEquals("Updated", plan.merged[0].nickname)
        assertNull(plan.merged[1].identityProfileId)

        val duplicate = planBookmarkImport(listOf(current), listOf(current.copy(identityProfileId = null)))
        assertEquals(1, duplicate.preview.skippedCount)
        assertEquals(listOf(current), duplicate.merged)
    }

    @Test
    fun bookmarkAndIdentityBackupContainersArePhysicallyIsolated() {
        val pass = "correct horse battery staple".toCharArray()
        val identityContainer = identityCodec.encrypt("synthetic-identity".toByteArray(), pass)
        try {
            codec.decrypt(identityContainer, pass)
            fail("Expected identity backup to be rejected with WRONG_FILE_IDENTITY_BACKUP")
        } catch (error: BookmarkBackupException) {
            assertEquals(BookmarkBackupFailure.WRONG_FILE_IDENTITY_BACKUP, error.failure)
        }

        val bookmarkContainer = codec.encrypt(codec.encodePlaintext(listOf(sampleBookmark()), includePasswords = false), pass)
        try {
            identityCodec.decrypt(bookmarkContainer, pass)
            fail("Expected bookmark backup to be rejected by identity codec")
        } catch (error: IdentityBackupException) {
            assertEquals(IdentityBackupFailure.INVALID_FORMAT, error.failure)
        }
    }

    @Test
    fun wrongPassphraseAndTamperedHeaderFailAuthentication() {
        val pass = "correct horse battery staple".toCharArray()
        val wrong = "wrong passphrase twelve plus".toCharArray()
        val container = codec.encrypt(codec.encodePlaintext(listOf(sampleBookmark()), includePasswords = false), pass)

        try {
            codec.decrypt(container, wrong)
            fail("Expected AUTHENTICATION_FAILED")
        } catch (error: BookmarkBackupException) {
            assertEquals(BookmarkBackupFailure.AUTHENTICATION_FAILED, error.failure)
        }

        val tampered = container.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0x01).toByte()
        try {
            codec.decrypt(tampered, pass)
            fail("Expected AUTHENTICATION_FAILED for tampered ciphertext")
        } catch (error: BookmarkBackupException) {
            assertEquals(BookmarkBackupFailure.AUTHENTICATION_FAILED, error.failure)
        }
    }

    @Test
    fun readBoundedRejectsOversizeStream() {
        val oversized = ByteArray(BookmarkBackupCodec.MAX_FILE_BYTES + 1)
        try {
            codec.readBounded(ByteArrayInputStream(oversized))
            fail("Expected RESOURCE_LIMIT")
        } catch (error: BookmarkBackupException) {
            assertEquals(BookmarkBackupFailure.RESOURCE_LIMIT, error.failure)
        }
    }

    @Test
    fun preparedBackupWriteAndVerifyDetectsCorruptedReadback() {
        val pass = "correct horse battery staple".toCharArray()
        val goodDoc = InMemoryBackupDocument()
        PreparedBookmarkBackup.prepare(listOf(sampleBookmark()), true, pass, codec).use { prepared ->
            prepared.writeAndVerify(goodDoc)
        }
        assertTrue(goodDoc.bytes.isNotEmpty())

        val badDoc = InMemoryBackupDocument(corruptOnRead = true)
        try {
            PreparedBookmarkBackup.prepare(listOf(sampleBookmark()), true, pass, codec).use { prepared ->
                prepared.writeAndVerify(badDoc)
            }
            fail("Expected UnverifiedBackupDocument")
        } catch (_: UnverifiedBackupDocument) {
            // expected
        }
    }

    @Test
    fun mergePlannerHandlesAddUpdateSkipAndFiftyEntryCap() {
        val existing =
            listOf(
                sampleBookmark(id = "keep-same", name = "Lobby", host = "lobby.example.invalid", revision = 2L),
                sampleBookmark(id = "update-me", name = "Raid", host = "raid.example.invalid", nickname = "OldNick", revision = 3L),
            )
        val incoming =
            listOf(
                sampleBookmark(id = "keep-same", name = "Lobby", host = "lobby.example.invalid"),
                sampleBookmark(id = "other-id", name = "Raid", host = "raid.example.invalid", nickname = "NewNick"),
                sampleBookmark(id = "brand-new", name = "Club", host = "club.example.invalid"),
            )

        val plan = planBookmarkImport(existing, incoming)
        assertEquals(3, plan.preview.incomingCount)
        assertEquals(1, plan.preview.addedCount)
        assertEquals(1, plan.preview.updatedCount)
        assertEquals(1, plan.preview.skippedCount)
        assertEquals(0, plan.preview.overflowCount)
        assertEquals(3, plan.merged.size)
        val updated = plan.merged.single { it.id == "update-me" }
        assertEquals("NewNick", updated.nickname)
        assertEquals(4L, updated.revision)

        val fullExisting =
            (1..BookmarkCodec.MAX_ENTRIES).map { idx ->
                sampleBookmark(id = "ex-$idx", name = "Server $idx", host = "s$idx.example.invalid")
            }
        val overflowPlan =
            planBookmarkImport(
                fullExisting,
                listOf(sampleBookmark(id = "extra-1", name = "Overflow", host = "extra.example.invalid")),
            )
        assertEquals(0, overflowPlan.preview.addedCount)
        assertEquals(1, overflowPlan.preview.overflowCount)
        assertEquals(BookmarkCodec.MAX_ENTRIES, overflowPlan.merged.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun controllerExportsAndImportsWithPreviewConfirmation() =
        runTest {
            val stored = mutableListOf(sampleBookmark(id = "s-1", name = "Alpha", host = "alpha.example.invalid"))
            val controller =
                BookmarkBackupController(
                    scope = this,
                    readBookmarks = { stored.toList() },
                    importBookmarks = { incoming ->
                        val plan = planBookmarkImport(stored, incoming)
                        stored.clear()
                        stored.addAll(plan.merged)
                        plan.preview
                    },
                    io = Dispatchers.Unconfined,
                    codec = codec,
                )

            val doc = InMemoryBackupDocument()
            controller.startExport(
                includePasswords = true,
                passphrase = "backup passphrase 123".toCharArray(),
                confirmation = "backup passphrase 123".toCharArray(),
            )
            advanceUntilIdle()
            val createToken = controller.state.value.createDocumentRequest
            assertNotNull(createToken)
            assertTrue(controller.claimCreateDocumentRequest(createToken!!))
            controller.onExportDocumentPicked(doc)
            advanceUntilIdle()
            assertEquals(BookmarkBackupStatus.EXPORT_VERIFIED, controller.state.value.status)

            stored.clear()
            controller.startImport("backup passphrase 123".toCharArray())
            val openToken = controller.state.value.openDocumentRequest
            assertNotNull(openToken)
            assertTrue(controller.claimOpenDocumentRequest(openToken!!))
            controller.onImportDocumentPicked(doc)
            advanceUntilIdle()
            assertEquals(BookmarkBackupStatus.PREVIEW_READY, controller.state.value.status)
            assertEquals(1, controller.state.value.preview?.addedCount)
            assertTrue("Should not mutate store before confirmation", stored.isEmpty())

            controller.confirmImport()
            advanceUntilIdle()
            assertEquals(BookmarkBackupStatus.IMPORTED, controller.state.value.status)
            assertEquals(1, stored.size)
            assertEquals("Alpha", stored[0].name)
            controller.close()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lateExportPickerAfterCancelCannotApplyToANewExport() =
        runTest {
            val stored = mutableListOf(sampleBookmark(id = "s-1", name = "Alpha", host = "alpha.example.invalid"))
            val controller =
                BookmarkBackupController(
                    scope = this,
                    readBookmarks = { stored.toList() },
                    importBookmarks = { incoming -> planBookmarkImport(stored, incoming).preview },
                    io = Dispatchers.Unconfined,
                    codec = codec,
                )
            val pass = "backup passphrase 123".toCharArray()
            controller.startExport(includePasswords = true, passphrase = pass.copyOf(), confirmation = pass.copyOf())
            advanceUntilIdle()
            val oldToken = checkNotNull(controller.state.value.createDocumentRequest)
            assertTrue(controller.claimCreateDocumentRequest(oldToken))
            controller.cancel()
            assertEquals(BookmarkBackupStatus.CANCELLED, controller.state.value.status)
            assertTrue(controller.state.value.pickerOutstanding)

            controller.startExport(includePasswords = true, passphrase = pass.copyOf(), confirmation = pass.copyOf())
            advanceUntilIdle()
            assertEquals(BookmarkBackupStatus.CANCELLED, controller.state.value.status)
            assertNull(controller.state.value.createDocumentRequest)

            controller.onExportDocumentPicked(InMemoryBackupDocument())
            advanceUntilIdle()
            assertEquals(BookmarkBackupStatus.CANCELLED, controller.state.value.status)
            assertFalse(controller.state.value.pickerOutstanding)

            controller.startExport(includePasswords = true, passphrase = pass.copyOf(), confirmation = pass.copyOf())
            advanceUntilIdle()
            val newToken = checkNotNull(controller.state.value.createDocumentRequest)
            assertTrue(newToken > oldToken)
            assertTrue(controller.claimCreateDocumentRequest(newToken))
            val document = InMemoryBackupDocument()
            controller.onExportDocumentPicked(document)
            advanceUntilIdle()
            assertEquals(BookmarkBackupStatus.EXPORT_VERIFIED, controller.state.value.status)
            controller.close()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun lateImportPickerAfterCancelCannotReplaceANewImportPassphraseSlot() =
        runTest {
            val controller =
                BookmarkBackupController(
                    scope = this,
                    readBookmarks = { emptyList() },
                    importBookmarks = { incoming -> planBookmarkImport(emptyList(), incoming).preview },
                    io = Dispatchers.Unconfined,
                    codec = codec,
                )
            controller.startImport("backup passphrase 123".toCharArray())
            val oldToken = checkNotNull(controller.state.value.openDocumentRequest)
            assertTrue(controller.claimOpenDocumentRequest(oldToken))
            controller.cancel()
            assertTrue(controller.state.value.pickerOutstanding)

            controller.startImport("another passphrase 456".toCharArray())
            assertNull(controller.state.value.openDocumentRequest)
            controller.onImportDocumentPicked(InMemoryBackupDocument())
            assertEquals(BookmarkBackupStatus.CANCELLED, controller.state.value.status)
            assertFalse(controller.state.value.pickerOutstanding)

            controller.startImport("another passphrase 456".toCharArray())
            val newToken = checkNotNull(controller.state.value.openDocumentRequest)
            assertTrue(newToken > oldToken)
            controller.close()
        }

    private class InMemoryBackupDocument(private val corruptOnRead: Boolean = false) : BackupDocument {
        var bytes: ByteArray = ByteArray(0)

        override fun openWrite(): OutputStream =
            object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    bytes = toByteArray()
                }
            }

        override fun openRead(): InputStream {
            val payload =
                if (corruptOnRead && bytes.isNotEmpty()) {
                    bytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
                } else {
                    bytes
                }
            return ByteArrayInputStream(payload)
        }
    }
}
