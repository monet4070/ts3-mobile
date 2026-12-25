package io.github.ts3mobile.app.bookmarks

import io.github.ts3mobile.app.identity.backup.IdentityBackupException
import io.github.ts3mobile.app.identity.backup.validateBackupPassphrase
import io.github.ts3mobile.app.identity.documents.BackupDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class BookmarkBackupStatus {
    IDLE,
    PREPARING_EXPORT,
    SELECTING_EXPORT,
    WRITING_EXPORT,
    EXPORT_VERIFIED,
    EXPORT_UNVERIFIED,
    SELECTING_IMPORT,
    READING_IMPORT,
    PREVIEW_READY,
    IMPORTING,
    IMPORTED,
    CANCELLED,
    EMPTY_BOOKMARKS,
    INVALID_PASSPHRASE,
    PASSPHRASE_MISMATCH,
    WRONG_FILE_IDENTITY_BACKUP,
    INVALID_FORMAT,
    UNSUPPORTED_VERSION,
    AUTHENTICATION_FAILED,
    RESOURCE_LIMIT,
    PICKER_UNAVAILABLE,
    STORAGE_UNREADABLE,
    FAILED,
}

internal data class BookmarkBackupState(
    val status: BookmarkBackupStatus = BookmarkBackupStatus.IDLE,
    val createDocumentRequest: Long? = null,
    val openDocumentRequest: Long? = null,
    val exportedCount: Int? = null,
    val exportedWithPasswords: Boolean = false,
    val preview: BookmarkImportPreview? = null,
    val importedSummary: BookmarkImportPreview? = null,
    val pickerSlotBusy: Boolean = false,
) {
    val working: Boolean
        get() =
            status in
                setOf(
                    BookmarkBackupStatus.PREPARING_EXPORT,
                    BookmarkBackupStatus.WRITING_EXPORT,
                    BookmarkBackupStatus.READING_IMPORT,
                    BookmarkBackupStatus.IMPORTING,
                )

    val pickerOutstanding: Boolean
        get() =
            pickerSlotBusy ||
                status in
                    setOf(
                        BookmarkBackupStatus.SELECTING_EXPORT,
                        BookmarkBackupStatus.SELECTING_IMPORT,
                    )
}

/**
 * Coordinates encrypted `.ts3mbkm` bookmark export and import.
 * Keeps passphrases, ciphertext, and pending decrypted entries strictly in-memory inside the controller.
 */
internal class BookmarkBackupController(
    private val scope: CoroutineScope,
    private val readBookmarks: suspend () -> List<ServerBookmark>,
    private val importBookmarks: suspend (List<ServerBookmark>) -> BookmarkImportPreview,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val codec: BookmarkBackupCodec = BookmarkBackupCodec(),
    private val prepareExport: (
        List<ServerBookmark>,
        Boolean,
        CharArray,
    ) -> PreparedBookmarkBackup = { entries, includePasswords, password ->
        PreparedBookmarkBackup.prepare(entries, includePasswords, password, codec)
    },
) : AutoCloseable {
    private val mutableState = MutableStateFlow(BookmarkBackupState())
    val state = mutableState.asStateFlow()

    private var generation = 0L
    private var job: Job? = null
    private var pendingExport: PreparedBookmarkBackup? = null
    private var pendingExportToken: Long? = null
    private var exportPickerClaimed = false
    private var pendingImportPassphrase: CharArray? = null
    private var pendingImportToken: Long? = null
    private var importPickerClaimed = false
    private var pendingImportEntries: List<ServerBookmark>? = null
    private var closed = false

    fun startExport(
        includePasswords: Boolean,
        passphrase: CharArray,
        confirmation: CharArray,
    ) {
        if (closed || mutableState.value.working || mutableState.value.pickerOutstanding ||
            hasOutstandingPickerSlot()
        ) {
            passphrase.fill('\u0000')
            confirmation.fill('\u0000')
            return
        }
        val token = ++generation
        clearSensitiveState()
        val matches = passphrase.contentEquals(confirmation)
        val secret = passphrase.copyOf()
        passphrase.fill('\u0000')
        confirmation.fill('\u0000')
        if (!matches) {
            secret.fill('\u0000')
            publish(token, BookmarkBackupState(status = BookmarkBackupStatus.PASSPHRASE_MISMATCH))
            return
        }
        if (!isValidPassphrase(secret)) {
            secret.fill('\u0000')
            publish(token, BookmarkBackupState(status = BookmarkBackupStatus.INVALID_PASSPHRASE))
            return
        }
        publish(token, BookmarkBackupState(status = BookmarkBackupStatus.PREPARING_EXPORT))
        job =
            scope.launch {
                var prepared: PreparedBookmarkBackup? = null
                try {
                    withContext(io) {
                        val entries = readBookmarks()
                        prepared = prepareExport(entries, includePasswords, secret)
                    }
                    if (current(token)) {
                        pendingExport = prepared
                        val ready = prepared
                        prepared = null
                        pendingExportToken = token
                        publish(
                            token,
                            BookmarkBackupState(
                                status = BookmarkBackupStatus.SELECTING_EXPORT,
                                createDocumentRequest = token,
                                exportedCount = ready?.exportedCount,
                                exportedWithPasswords = ready?.includesPasswords == true,
                            ),
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: BookmarkBackupException) {
                    publish(token, BookmarkBackupState(status = error.failure.toStatus()))
                } catch (_: UnreadableBookmarkArchive) {
                    publish(token, BookmarkBackupState(status = BookmarkBackupStatus.STORAGE_UNREADABLE))
                } catch (_: Exception) {
                    publish(token, BookmarkBackupState(status = BookmarkBackupStatus.FAILED))
                } finally {
                    prepared?.close()
                    secret.fill('\u0000')
                }
            }
        job?.invokeOnCompletion { secret.fill('\u0000') }
    }

    fun claimCreateDocumentRequest(token: Long): Boolean {
        if (!current(token) || pendingExportToken != token || mutableState.value.createDocumentRequest != token) return false
        exportPickerClaimed = true
        mutableState.value = mutableState.value.copy(createDocumentRequest = null, pickerSlotBusy = true)
        return true
    }

    fun onExportDocumentPicked(document: BackupDocument?) {
        val token = pendingExportToken ?: return
        pendingExportToken = null
        exportPickerClaimed = false
        val prepared = pendingExport
        pendingExport = null
        if (!current(token) || prepared == null) {
            prepared?.close()
            mutableState.value = mutableState.value.copy(pickerSlotBusy = hasOutstandingPickerSlot())
            return
        }
        if (document == null) {
            prepared.close()
            publish(token, BookmarkBackupState(status = BookmarkBackupStatus.CANCELLED))
            return
        }
        publish(
            token,
            BookmarkBackupState(
                status = BookmarkBackupStatus.WRITING_EXPORT,
                exportedCount = prepared.exportedCount,
                exportedWithPasswords = prepared.includesPasswords,
            ),
        )
        job =
            scope.launch {
                try {
                    withContext(io) { prepared.writeAndVerify(document) }
                    publish(
                        token,
                        BookmarkBackupState(
                            status = BookmarkBackupStatus.EXPORT_VERIFIED,
                            exportedCount = prepared.exportedCount,
                            exportedWithPasswords = prepared.includesPasswords,
                        ),
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    publish(token, BookmarkBackupState(status = BookmarkBackupStatus.EXPORT_UNVERIFIED))
                } finally {
                    prepared.close()
                }
            }
        job?.invokeOnCompletion { prepared.close() }
    }

    fun onExportPickerUnavailable() {
        val token = pendingExportToken ?: return
        onExportDocumentPicked(null)
        publish(token, BookmarkBackupState(status = BookmarkBackupStatus.PICKER_UNAVAILABLE))
    }

    fun startImport(passphrase: CharArray) {
        if (closed || mutableState.value.working || mutableState.value.pickerOutstanding ||
            hasOutstandingPickerSlot()
        ) {
            passphrase.fill('\u0000')
            return
        }
        val token = ++generation
        clearSensitiveState()
        val secret = passphrase.copyOf()
        passphrase.fill('\u0000')
        if (!isValidPassphrase(secret)) {
            secret.fill('\u0000')
            publish(token, BookmarkBackupState(status = BookmarkBackupStatus.INVALID_PASSPHRASE))
            return
        }
        pendingImportPassphrase = secret
        pendingImportToken = token
        publish(
            token,
            BookmarkBackupState(
                status = BookmarkBackupStatus.SELECTING_IMPORT,
                openDocumentRequest = token,
            ),
        )
    }

    fun claimOpenDocumentRequest(token: Long): Boolean {
        if (!current(token) || pendingImportToken != token || mutableState.value.openDocumentRequest != token) return false
        importPickerClaimed = true
        mutableState.value = mutableState.value.copy(openDocumentRequest = null, pickerSlotBusy = true)
        return true
    }

    fun onImportDocumentPicked(document: BackupDocument?) {
        val token = pendingImportToken ?: return
        pendingImportToken = null
        importPickerClaimed = false
        val secret = pendingImportPassphrase
        pendingImportPassphrase = null
        if (!current(token) || secret == null) {
            secret?.fill('\u0000')
            mutableState.value = mutableState.value.copy(pickerSlotBusy = hasOutstandingPickerSlot())
            return
        }
        if (document == null) {
            secret.fill('\u0000')
            publish(token, BookmarkBackupState(status = BookmarkBackupStatus.CANCELLED))
            return
        }
        publish(token, BookmarkBackupState(status = BookmarkBackupStatus.READING_IMPORT))
        job =
            scope.launch {
                try {
                    val result =
                        withContext(io) {
                            val raw = document.openRead().use(codec::readBounded)
                            val plaintext =
                                try {
                                    codec.decrypt(raw, secret)
                                } finally {
                                    raw.fill(0)
                                }
                            val importedEntries =
                                try {
                                    codec.decodePlaintext(plaintext)
                                } finally {
                                    plaintext.fill(0)
                                }
                            if (importedEntries.isEmpty()) {
                                throw BookmarkBackupException(BookmarkBackupFailure.EMPTY_BOOKMARKS)
                            }
                            val existing = readBookmarks()
                            val plan = planBookmarkImport(existing, importedEntries)
                            Pair(importedEntries, plan.preview)
                        }
                    if (current(token)) {
                        pendingImportEntries = result.first
                        publish(
                            token,
                            BookmarkBackupState(
                                status = BookmarkBackupStatus.PREVIEW_READY,
                                preview = result.second,
                            ),
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: BookmarkBackupException) {
                    publish(token, BookmarkBackupState(status = error.failure.toStatus()))
                } catch (_: UnreadableBookmarkArchive) {
                    publish(token, BookmarkBackupState(status = BookmarkBackupStatus.STORAGE_UNREADABLE))
                } catch (_: Exception) {
                    publish(token, BookmarkBackupState(status = BookmarkBackupStatus.FAILED))
                } finally {
                    secret.fill('\u0000')
                }
            }
        job?.invokeOnCompletion { secret.fill('\u0000') }
    }

    fun onImportPickerUnavailable() {
        val token = pendingImportToken ?: return
        onImportDocumentPicked(null)
        publish(token, BookmarkBackupState(status = BookmarkBackupStatus.PICKER_UNAVAILABLE))
    }

    fun confirmImport() {
        val entries = pendingImportEntries ?: return
        if (closed || mutableState.value.working) return
        val token = ++generation
        pendingImportEntries = null
        publish(token, BookmarkBackupState(status = BookmarkBackupStatus.IMPORTING))
        job =
            scope.launch {
                try {
                    val summary = withContext(io) { importBookmarks(entries) }
                    publish(
                        token,
                        BookmarkBackupState(
                            status = BookmarkBackupStatus.IMPORTED,
                            importedSummary = summary,
                        ),
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: UnreadableBookmarkArchive) {
                    publish(token, BookmarkBackupState(status = BookmarkBackupStatus.STORAGE_UNREADABLE))
                } catch (_: Exception) {
                    publish(token, BookmarkBackupState(status = BookmarkBackupStatus.FAILED))
                }
            }
    }

    fun reset() {
        if (closed) return
        abandonPending(BookmarkBackupStatus.IDLE)
    }

    fun cancel() {
        if (closed) return
        abandonPending(BookmarkBackupStatus.CANCELLED)
    }

    override fun close() {
        if (closed) return
        generation++
        job?.cancel()
        clearSensitiveState()
        closed = true
    }

    private fun abandonPending(status: BookmarkBackupStatus) {
        generation++
        job?.cancel()
        val keepExportSlot = exportPickerClaimed && pendingExportToken != null
        val keepImportSlot = importPickerClaimed && pendingImportToken != null
        pendingExport?.close()
        pendingExport = null
        pendingImportPassphrase?.fill('\u0000')
        pendingImportPassphrase = null
        pendingImportEntries = null
        if (!keepExportSlot) {
            pendingExportToken = null
            exportPickerClaimed = false
        }
        if (!keepImportSlot) {
            pendingImportToken = null
            importPickerClaimed = false
        }
        mutableState.value =
            BookmarkBackupState(
                status = status,
                pickerSlotBusy = hasOutstandingPickerSlot(),
            )
    }

    private fun clearSensitiveState() {
        pendingExport?.close()
        pendingExport = null
        pendingExportToken = null
        exportPickerClaimed = false
        pendingImportPassphrase?.fill('\u0000')
        pendingImportPassphrase = null
        pendingImportToken = null
        importPickerClaimed = false
        pendingImportEntries = null
    }

    private fun hasOutstandingPickerSlot(): Boolean = pendingExportToken != null || pendingImportToken != null

    private fun current(token: Long): Boolean = !closed && generation == token

    private fun publish(
        token: Long,
        state: BookmarkBackupState,
    ) {
        if (current(token)) {
            mutableState.value = state.copy(pickerSlotBusy = hasOutstandingPickerSlot())
        }
    }

    private fun isValidPassphrase(passphrase: CharArray): Boolean =
        try {
            validateBackupPassphrase(passphrase)
            true
        } catch (_: IdentityBackupException) {
            false
        }
}

private fun BookmarkBackupFailure.toStatus(): BookmarkBackupStatus =
    when (this) {
        BookmarkBackupFailure.EMPTY_BOOKMARKS -> BookmarkBackupStatus.EMPTY_BOOKMARKS
        BookmarkBackupFailure.INVALID_PASSPHRASE -> BookmarkBackupStatus.INVALID_PASSPHRASE
        BookmarkBackupFailure.WRONG_FILE_IDENTITY_BACKUP -> BookmarkBackupStatus.WRONG_FILE_IDENTITY_BACKUP
        BookmarkBackupFailure.INVALID_FORMAT -> BookmarkBackupStatus.INVALID_FORMAT
        BookmarkBackupFailure.UNSUPPORTED_VERSION,
        BookmarkBackupFailure.UNSUPPORTED_ALGORITHM,
        -> BookmarkBackupStatus.UNSUPPORTED_VERSION
        BookmarkBackupFailure.RESOURCE_LIMIT -> BookmarkBackupStatus.RESOURCE_LIMIT
        BookmarkBackupFailure.AUTHENTICATION_FAILED -> BookmarkBackupStatus.AUTHENTICATION_FAILED
        BookmarkBackupFailure.CRYPTO_UNAVAILABLE -> BookmarkBackupStatus.FAILED
    }
