package io.github.ts3mobile.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ts3mobile.app.chat.ChatBinding
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.TextSendOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.atomic.AtomicReference

typealias SendChannelImageMessage = suspend (ChatBinding, String, () -> Boolean) -> TextSendOutcome

internal class ChatImageSendSession(
    val target: UploadPickerTarget.ChatImage,
    val files: ChannelFiles,
    val channelName: String,
    private val scope: CoroutineScope,
    private val formatLink: (String) -> String?,
    private val sendLink: suspend (String) -> TextSendOutcome,
    private val onSent: (ChatImageSendSession) -> Unit,
) {
    var preparing by mutableStateOf(true)
        private set
    var prepared by mutableStateOf<PreparedChatImage?>(null)
        private set
    var uploading by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var progress by mutableIntStateOf(0)
        private set
    var uploadFailure by mutableStateOf<ChannelFileFailure?>(null)
        private set
    var uploadedLink by mutableStateOf<String?>(null)
        private set
    var sendOutcome by mutableStateOf<TextSendOutcome?>(null)
        private set
    private var job: Job? = null
    val canRetryLink: Boolean
        get() = uploadedLink != null && sendOutcome != TextSendOutcome.Unknown && !sending && files.isCurrent()

    fun prepareImage(prepare: () -> PreparedChatImage?) {
        launch {
            val unclaimed = AtomicReference<PreparedChatImage?>()
            try {
                runInterruptible(Dispatchers.IO) { unclaimed.set(prepare()) }
                prepared = unclaimed.getAndSet(null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                prepared = null
            } catch (_: Exception) {
                prepared = null
            } finally {
                preparing = false
                unclaimed.getAndSet(null)?.discard()
            }
        }
    }

    fun uploadAndSend() {
        val image = prepared ?: return
        if (job != null || uploadedLink != null || !files.isCurrent()) return
        val link = formatLink(image.fileName)
        if (link == null) {
            uploadFailure = ChannelFileFailure.UNSUPPORTED
            return
        }
        uploadFailure = null
        progress = 0
        uploading = true
        launch {
            try {
                val result =
                    files.upload("/${image.fileName}", image.stagedFile, overwrite = false) { sent, total ->
                        if (total > 0L) progress = ((sent * 100L) / total).toInt().coerceIn(0, 100)
                    }
                when (result) {
                    is ChannelFileResult.Failed -> uploadFailure = result.reason
                    is ChannelFileResult.Success -> uploadedLink = link
                }
            } finally {
                uploading = false
            }
            ensureActive()
            if (uploadedLink != null) submitLink(link)
        }
    }

    fun retryLink() {
        val link = uploadedLink ?: return
        if (job == null && canRetryLink) launch { submitLink(link) }
    }

    private suspend fun submitLink(link: String) {
        sending = true
        try {
            val outcome = sendLink(link)
            sendOutcome = outcome
            if (outcome == TextSendOutcome.Accepted) onSent(this)
        } finally {
            sending = false
        }
    }

    private fun launch(action: suspend CoroutineScope.() -> Unit) {
        val pending =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    action()
                } finally {
                    job = null
                }
            }
        job = pending
        pending.start()
    }

    fun cancel() {
        val image = prepared
        prepared = null
        val activeJob = job
        if (activeJob == null) {
            image?.discard(recyclePreview = false)
        } else {
            activeJob.invokeOnCompletion { image?.discard(recyclePreview = false) }
            activeJob.cancel()
        }
    }
}
