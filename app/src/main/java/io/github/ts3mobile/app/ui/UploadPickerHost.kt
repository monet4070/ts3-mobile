package io.github.ts3mobile.app.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.os.BundleCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.OwnAvatarControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

internal sealed interface UploadPickerTarget {
    val sessionToken: String
    val attempt: Long?

    data class Channel(
        override val sessionToken: String,
        override val attempt: Long?,
        val channelId: Int,
        val directory: String = "/",
    ) : UploadPickerTarget

    data class Avatar(
        override val sessionToken: String,
        override val attempt: Long?,
        val clientId: Int,
        val uid: String,
    ) : UploadPickerTarget

    data class ChatImage(
        override val sessionToken: String,
        override val attempt: Long?,
        val channelId: Int,
    ) : UploadPickerTarget
}

internal enum class UploadPickerKind { CHANNEL, AVATAR, CHAT_IMAGE }

internal data class UploadChoice(
    val target: UploadPickerTarget,
    val ready: Boolean = false,
    val uri: Uri? = null,
)

internal class RetainedChannelUpload(
    val target: UploadPickerTarget.Channel,
    val port: ChannelFiles,
    val upload: ChannelFileUpload,
)

internal class RetainedAvatarSession(
    val target: UploadPickerTarget.Avatar,
    val control: OwnAvatarControl,
    val scope: CoroutineScope,
) {
    var prepared by mutableStateOf<PreparedAvatar?>(null)
    var busy by mutableStateOf(false)
    var issue by mutableStateOf<Int?>(null)
    var completed by mutableStateOf(false)
    var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
        busy = false
        prepared = null
    }
}

internal class UploadPickerViewModel(savedState: SavedStateHandle) : ViewModel() {
    val picker = UploadPickerState(savedState, viewModelScope)

    override fun onCleared() {
        picker.clearRetainedSessions()
    }
}

internal class UploadPickerState(
    private val savedState: SavedStateHandle,
    val scope: CoroutineScope? = null,
) {
    var pending by mutableStateOf(savedState.get<Bundle>(SAVED_CHOICE)?.readChoice())
        private set
    var activeChannelUpload by mutableStateOf<RetainedChannelUpload?>(null)
        private set
    var activeAvatar by mutableStateOf<RetainedAvatarSession?>(null)
        private set
    var activeChatImage by mutableStateOf<ChatImageSendSession?>(null)
        private set

    // The original handle also checks the channel visit generation if the user leaves and returns.
    // It survives configuration changes with the ViewModel. A prior process cannot own this service session.
    private var current: (() -> Boolean)? = null

    fun launch(
        target: UploadPickerTarget,
        isCurrent: () -> Boolean,
        open: () -> Unit,
    ): Boolean {
        pending?.takeIf { (it.ready || current == null) && !isCurrent(it.target) }?.let { discard(it.target) }
        if (pending != null || !isCurrent()) return false
        current = isCurrent
        update(UploadChoice(target))
        return try {
            open()
            true
        } catch (_: ActivityNotFoundException) {
            discard(target)
            false
        } catch (_: SecurityException) {
            discard(target)
            false
        }
    }

    fun accept(
        kind: UploadPickerKind,
        uri: Uri?,
    ) {
        val choice = pending ?: return
        if (choice.ready || choice.target.kind() != kind) return
        if (!isCurrent(choice.target)) {
            discard(choice.target)
            return
        }
        update(choice.copy(ready = true, uri = uri))
    }

    fun isCurrent(target: UploadPickerTarget): Boolean = pending?.target == target && current?.invoke() == true

    fun take(target: UploadPickerTarget): UploadChoice? {
        val choice = pending?.takeIf { it.target == target && it.ready } ?: return null
        val valid = isCurrent(target)
        discard(target)
        return choice.takeIf { valid }
    }

    fun discard(target: UploadPickerTarget) {
        if (pending?.target != target) return
        current = null
        update(null)
    }

    fun retainChannelUpload(
        target: UploadPickerTarget.Channel,
        port: ChannelFiles,
        upload: ChannelFileUpload,
    ) {
        val existing = activeChannelUpload
        if (existing != null && existing.upload !== upload) existing.upload.cancel()
        activeChannelUpload = RetainedChannelUpload(target, port, upload)
    }

    fun clearChannelUpload(target: UploadPickerTarget.Channel?) {
        val existing = activeChannelUpload ?: return
        if (target != null && existing.target != target) return
        existing.upload.cancel()
        activeChannelUpload = null
    }

    fun retainAvatar(session: RetainedAvatarSession) {
        val existing = activeAvatar
        if (existing != null && existing !== session) existing.cancel()
        activeAvatar = session
    }

    fun clearAvatar(target: UploadPickerTarget.Avatar?) {
        val existing = activeAvatar ?: return
        if (target != null && existing.target != target) return
        existing.cancel()
        activeAvatar = null
    }

    fun clearRetainedSessions() {
        clearChannelUpload(null)
        clearAvatar(null)
        activeChatImage?.let(::clearChatImage)
    }

    fun retainChatImage(session: ChatImageSendSession) {
        activeChatImage?.cancel()
        activeChatImage = session
    }

    fun clearChatImage(session: ChatImageSendSession) {
        if (activeChatImage !== session) return
        activeChatImage = null
        session.cancel()
    }

    fun discardStaleChatImage() {
        pending?.takeIf { it.ready && it.target is UploadPickerTarget.ChatImage && !isCurrent(it.target) }?.let { discard(it.target) }
        activeChatImage?.takeUnless { it.files.isCurrent() }?.let(::clearChatImage)
    }

    private fun update(choice: UploadChoice?) {
        if (choice == null) savedState.remove<Bundle>(SAVED_CHOICE) else savedState[SAVED_CHOICE] = choice.save()
        pending = choice
    }

    private companion object {
        const val SAVED_CHOICE = "pending_upload_choice"
    }
}

internal data class UploadPickerBinding(
    val state: UploadPickerState,
    val open: (UploadPickerTarget, () -> Boolean) -> Boolean,
)

internal val LocalUploadPicker = staticCompositionLocalOf<UploadPickerBinding?> { null }

@Composable
internal fun UploadPickerHost(
    state: UploadPickerState,
    content: @Composable () -> Unit,
) {
    val files =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            state.accept(UploadPickerKind.CHANNEL, it)
        }
    val images =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
            state.accept(UploadPickerKind.AVATAR, it)
        }
    val chatImages =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) {
            state.accept(UploadPickerKind.CHAT_IMAGE, it)
        }
    val binding =
        remember(state, files, images, chatImages) {
            UploadPickerBinding(state) { target, current ->
                state.launch(target, current) {
                    when (target) {
                        is UploadPickerTarget.Channel -> files.launch(arrayOf("*/*"))
                        is UploadPickerTarget.Avatar ->
                            images.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        is UploadPickerTarget.ChatImage ->
                            chatImages.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                    }
                }
            }
        }
    CompositionLocalProvider(LocalUploadPicker provides binding, content = content)
}

private fun UploadPickerTarget.kind(): UploadPickerKind =
    when (this) {
        is UploadPickerTarget.Channel -> UploadPickerKind.CHANNEL
        is UploadPickerTarget.Avatar -> UploadPickerKind.AVATAR
        is UploadPickerTarget.ChatImage -> UploadPickerKind.CHAT_IMAGE
    }

private fun UploadChoice.save() =
    Bundle().apply {
        putString("kind", target.kind().name)
        putString("session", target.sessionToken)
        target.attempt?.let { putLong("attempt", it) }
        when (val value = target) {
            is UploadPickerTarget.Channel -> {
                putInt("id", value.channelId)
                putString("target", value.directory)
            }
            is UploadPickerTarget.Avatar -> {
                putInt("id", value.clientId)
                putString("target", value.uid)
            }
            is UploadPickerTarget.ChatImage -> {
                putInt("id", value.channelId)
                putString("target", "/")
            }
        }
        putBoolean("ready", ready)
        putParcelable("uri", uri)
    }

private fun Bundle.readChoice(): UploadChoice? {
    val session = getString("session") ?: return null
    val attempt = getLong("attempt").takeIf { containsKey("attempt") }
    val detail = getString("target") ?: return null
    val target =
        when (getString("kind")) {
            UploadPickerKind.CHANNEL.name -> UploadPickerTarget.Channel(session, attempt, getInt("id"), detail)
            UploadPickerKind.AVATAR.name -> UploadPickerTarget.Avatar(session, attempt, getInt("id"), detail)
            UploadPickerKind.CHAT_IMAGE.name -> UploadPickerTarget.ChatImage(session, attempt, getInt("id"))
            else -> return null
        }
    return UploadChoice(target, getBoolean("ready"), BundleCompat.getParcelable(this, "uri", Uri::class.java))
}
