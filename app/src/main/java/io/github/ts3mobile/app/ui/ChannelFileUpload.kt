package io.github.ts3mobile.app.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.documents.UploadDocumentMetadata
import io.github.ts3mobile.app.documents.readUploadMetadata
import io.github.ts3mobile.app.documents.sanitizeChannelUploadName
import io.github.ts3mobile.app.documents.withStagedUpload
import io.github.ts3mobile.protocol.ChannelFileEntry
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.isChannelFileName
import io.github.ts3mobile.protocol.isChannelFilePath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path

@Composable
internal fun rememberChannelFileUpload(
    files: ChannelFiles,
    directory: String,
    target: UploadPickerTarget.Channel?,
    entries: List<ChannelFileEntry>,
    listingSettled: Boolean,
): Pair<ChannelFileUpload, () -> Unit> {
    val compositionScope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    val picker = LocalUploadPicker.current
    val uploadScope = picker?.state?.scope ?: compositionScope
    val retained =
        picker?.state?.activeChannelUpload?.takeIf {
            target != null && it.target == target && it.port === files
        }?.upload
    val upload =
        remember(files, directory, retained) {
            retained ?: ChannelFileUpload(uploadScope, files, directory) { picker?.state?.pending?.target == target && target != null }
        }
    val choice = picker?.state?.pending?.takeIf { it.target == target && it.ready }
    LaunchedEffect(choice, files, listingSettled) {
        if (choice == null || target == null || !listingSettled) return@LaunchedEffect
        val uri = picker?.state?.take(target)?.uri ?: return@LaunchedEffect
        picker?.state?.retainChannelUpload(target, files, upload)
        upload.onPick(
            uri,
            entries,
            appContext.cacheDir.toPath(),
            { readUploadMetadata(appContext.contentResolver, it) },
            { appContext.contentResolver.openInputStream(it) },
        )
    }
    return upload to {
        if (target != null) upload.pick { picker?.open?.invoke(target, files::isCurrent) == true }
    }
}

internal class ChannelFileUpload(
    private val scope: CoroutineScope,
    private val files: ChannelFiles,
    private val directory: String,
    private val picking: () -> Boolean,
) {
    private var job by mutableStateOf<Job?>(null)
    private var editName by mutableStateOf<Pair<String, CompletableDeferred<String?>>?>(null)
    private var overwriteRequest by mutableStateOf<Pair<String, CompletableDeferred<Boolean>>?>(null)
    private var failure by mutableStateOf<ChannelFileFailure?>(null)
    private var uploaded by mutableStateOf(false)
    var completedCount by mutableIntStateOf(0)
        private set
    private val progress = MutableStateFlow<Int?>(null)

    val running: Boolean get() = job != null
    val locked: Boolean get() = running || picking()

    fun resetFeedback() {
        failure = null
        uploaded = false
    }

    fun pick(launch: () -> Boolean) {
        if (locked) return
        if (!files.isCurrent()) {
            failure = ChannelFileFailure.SESSION_CHANGED
            return
        }
        resetFeedback()
        if (!launch()) failure = ChannelFileFailure.UNSUPPORTED
    }

    fun onPick(
        uri: Uri,
        entries: List<ChannelFileEntry>,
        cache: Path,
        metadata: (Uri) -> UploadDocumentMetadata,
        open: (Uri) -> InputStream?,
    ) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            failure = ChannelFileFailure.IO
            return
        }
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val document = runInterruptible(Dispatchers.IO) { metadata(uri) }
                    if (document.size != null && document.size > ChannelFiles.MAX_UPLOAD_BYTES) {
                        failure = ChannelFileFailure.TOO_LARGE
                        return@launch
                    }
                    val rawName = document.displayName
                    val suggested = sanitizeChannelUploadName(rawName)
                    val name = if (suggested == rawName && remotePath(suggested).isChannelFilePath(false)) suggested else edit(suggested)
                    if (name == null) return@launch
                    val listed = entries.firstOrNull { it.name == name }
                    if (listed?.directory == true) {
                        failure = ChannelFileFailure.ALREADY_EXISTS
                        return@launch
                    }
                    val overwrite = listed != null
                    if (overwrite && !confirmOverwrite(name)) return@launch
                    val result =
                        withStagedUpload(cache, files::isCurrent, { open(uri) }) { path ->
                            val first = send(name, path, overwrite)
                            val firstResult =
                                if (!overwrite && first == ChannelFileResult.Failed(ChannelFileFailure.ALREADY_EXISTS)) {
                                    if (confirmOverwrite(name)) send(name, path, overwrite = true) else null
                                } else {
                                    first
                                } ?: return@withStagedUpload ChannelFileResult.Success(false)
                            when (firstResult) {
                                is ChannelFileResult.Failed -> firstResult
                                is ChannelFileResult.Success -> ChannelFileResult.Success(true)
                            }
                        }
                    when (result) {
                        is ChannelFileResult.Failed -> failure = result.reason
                        is ChannelFileResult.Success ->
                            if (result.value) {
                                uploaded = true
                                completedCount++
                            }
                    }
                } catch (_: IOException) {
                    failure = ChannelFileFailure.IO
                } catch (_: SecurityException) {
                    failure = ChannelFileFailure.IO
                } finally {
                    progress.value = null
                    job = null
                }
            }
        job?.start()
    }

    fun cancel() {
        job?.cancel()
    }

    private fun remotePath(name: String) = directory.trimEnd('/') + "/" + name

    private suspend fun send(
        name: String,
        path: Path,
        overwrite: Boolean,
    ): ChannelFileResult<Unit> =
        files.upload(remotePath(name), path, overwrite) { sent, total ->
            progress.value = if (total == 0L) 100 else (sent * 100 / total).toInt()
        }

    private suspend fun edit(suggested: String): String? {
        val response = CompletableDeferred<String?>()
        editName = suggested to response
        return try {
            response.await()
        } finally {
            editName = null
        }
    }

    private suspend fun confirmOverwrite(name: String): Boolean {
        val response = CompletableDeferred<Boolean>()
        progress.value = null
        overwriteRequest = name to response
        return try {
            response.await()
        } finally {
            overwriteRequest = null
        }
    }

    @Composable
    fun Feedback() {
        val percent by progress.collectAsState()
        val issue = failure
        val sent = percent
        when {
            issue != null -> FeatureNotice(UiIcon.Info, stringResource(issue.uploadMessage()), error = true)
            uploaded -> FeatureNotice(UiIcon.Check, stringResource(R.string.channel_upload_done))
            running && editName == null && overwriteRequest == null -> {
                val label =
                    when (sent) {
                        null -> stringResource(R.string.channel_upload_preparing)
                        100 -> stringResource(R.string.channel_upload_confirming)
                        else -> stringResource(R.string.channel_upload_progress, sent)
                    }
                FeatureNotice(UiIcon.Refresh, label)
                if (sent != null) LinearProgressIndicator(progress = { sent / 100f }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    @Composable
    fun Prompts() {
        editName?.let { (suggested, response) ->
            var name by remember(response) { mutableStateOf(suggested) }
            val valid = name.isChannelFileName() && remotePath(name).isChannelFilePath(false)
            InputDialog(
                onDismissRequest = { response.complete(null) },
                title = { FeatureTitle(UiIcon.FileText, stringResource(R.string.channel_upload_name)) },
                text = {
                    OutlinedTextField(
                        name,
                        { name = it },
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.channel_upload_name)) },
                        singleLine = true,
                        isError = !valid,
                    )
                },
                confirmButton = {
                    FeatureAction(
                        UiIcon.Check,
                        stringResource(R.string.channel_upload_action),
                        { response.complete(name) },
                        enabled = valid,
                    )
                },
                dismissButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), { response.complete(null) }) },
            )
        }
        overwriteRequest?.let { (name, response) ->
            InputDialog(
                onDismissRequest = { response.complete(false) },
                title = { FeatureTitle(UiIcon.FileText, stringResource(R.string.channel_upload_overwrite_title)) },
                text = { Text(stringResource(R.string.channel_upload_overwrite_body, name)) },
                confirmButton = {
                    FeatureAction(UiIcon.Check, stringResource(R.string.channel_upload_overwrite), { response.complete(true) })
                },
                dismissButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), { response.complete(false) }) },
            )
        }
    }
}

internal fun ChannelFileFailure.uploadMessage(): Int =
    when (this) {
        ChannelFileFailure.TOO_LARGE -> R.string.channel_upload_too_large
        ChannelFileFailure.BUSY -> R.string.upload_busy
        else -> fileMessage()
    }
