package io.github.ts3mobile.app.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.OwnAvatarControl
import io.github.ts3mobile.protocol.ServerImage
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.IOException

internal class OwnAvatarEntry(val open: () -> Unit, val showing: Boolean)

@Composable
internal fun rememberOwnAvatarEntry(
    state: TeamSpeakServiceState,
    attempt: Long?,
    previews: ServerImagePreviewScope?,
    openControl: ((String) -> OwnAvatarControl?)?,
    onOpen: () -> Unit,
): OwnAvatarEntry? {
    val picker = LocalUploadPicker.current?.state
    val token = state.bookmarkConnection?.token
    val own = state.snapshot.participants.firstOrNull { it.id == state.snapshot.ownClientId }
    val target = if (token != null && own != null) UploadPickerTarget.Avatar(token, attempt, own.id, own.uniqueIdentifier) else null
    val pending = picker?.pending?.target as? UploadPickerTarget.Avatar
    val retained = picker?.activeAvatar
    var control by remember(target, state.status.phase) { mutableStateOf<OwnAvatarControl?>(null) }
    LaunchedEffect(pending, retained, openControl != null, state.status.phase, token, own?.id, own?.uniqueIdentifier, attempt) {
        if (pending != null && openControl != null) {
            if (picker.isCurrent(pending) != true) {
                picker.discard(pending)
            } else if (state.status.phase == ConnectionPhase.CONNECTED) {
                if (token != pending.sessionToken) {
                    picker.discard(pending)
                } else if (own != null && (pending.attempt == null || attempt != null)) {
                    if (pending != target) {
                        picker.discard(pending)
                    } else if (control == null) {
                        val reopened = openControl(token)
                        if (reopened == null || !reopened.isCurrent()) picker.discard(pending) else control = reopened
                    }
                }
            }
        }
        if (retained != null && openControl != null) {
            if (retained.completed || !retained.control.isCurrent()) {
                picker.clearAvatar(retained.target)
            } else if (state.status.phase == ConnectionPhase.CONNECTED) {
                if (token != retained.target.sessionToken) {
                    picker.clearAvatar(retained.target)
                } else if (own != null && (retained.target.attempt == null || attempt != null)) {
                    if (retained.target != target) {
                        picker.clearAvatar(retained.target)
                    } else if (control == null) {
                        control = retained.control
                    }
                }
            }
        }
    }
    if (state.status.phase != ConnectionPhase.CONNECTED || openControl == null || token == null || target == null) return null
    control?.let {
        OwnAvatarDialog(it, own, previews, target) {
            picker?.clearAvatar(target)
            control = null
        }
    }
    return OwnAvatarEntry(open = {
        onOpen()
        control = openControl(token)
    }, showing = control != null)
}

@Composable
internal fun OwnAvatarDialog(
    control: OwnAvatarControl,
    participant: Ts3Participant?,
    previews: ServerImagePreviewScope?,
    target: UploadPickerTarget.Avatar,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val compositionScope = rememberCoroutineScope()
    val avatar = participant?.avatar
    var currentBitmap by remember(avatar, previews) { mutableStateOf(avatar?.let { previews?.cachedAvatar(it) }) }
    val picker = LocalUploadPicker.current
    val retained = picker?.state?.activeAvatar?.takeIf { it.target == target && it.control === control }
    val session =
        remember(control, target, retained) {
            retained ?: RetainedAvatarSession(target, control, picker?.state?.scope ?: compositionScope)
        }
    val picking = picker?.state?.pending?.target == target
    val choice = picker?.state?.pending?.takeIf { it.target == target && it.ready }
    var confirmClear by remember(control) { mutableStateOf(false) }
    LaunchedEffect(session.completed) {
        if (session.completed) onDismiss()
    }
    LaunchedEffect(avatar, previews) {
        if (avatar != null && currentBitmap == null) currentBitmap = previews?.loadAvatar(avatar)
    }
    LaunchedEffect(choice, control) {
        if (choice == null) return@LaunchedEffect
        val uri = picker?.state?.take(target)?.uri ?: return@LaunchedEffect
        picker?.state?.retainAvatar(session)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            session.issue = R.string.own_avatar_invalid_image
            return@LaunchedEffect
        }
        session.issue = null
        session.busy = true
        session.prepared = null
        session.job =
            session.scope.launch {
                try {
                    session.prepared =
                        runInterruptible(Dispatchers.IO) { prepareAvatar { appContext.contentResolver.openInputStream(uri) } }
                    if (session.prepared == null) session.issue = R.string.own_avatar_invalid_image
                } catch (_: IOException) {
                    session.issue = R.string.own_avatar_invalid_image
                } catch (_: SecurityException) {
                    session.issue = R.string.own_avatar_invalid_image
                } finally {
                    session.busy = false
                    session.job = null
                }
            }
    }

    val busy = session.busy
    val prepared = session.prepared
    InputDialog(
        scrollable = false,
        onDismissRequest = { if (!busy && !picking) onDismiss() },
        title = { FeatureTitle(UiIcon.User, stringResource(R.string.own_avatar_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OwnAvatarPreview(prepared?.preview ?: previews?.uploadedThumbnail(avatar) ?: currentBitmap, participant?.nickname)
                prepared?.let { Text(Formatter.formatFileSize(context, it.bytes.size.toLong())) }
                val error = session.issue
                if (error != null) FeatureNotice(UiIcon.Info, stringResource(error), error = true)
                if (busy) FeatureNotice(UiIcon.Refresh, stringResource(R.string.own_avatar_working))
                FeatureAction(UiIcon.Image, stringResource(R.string.own_avatar_choose), {
                    session.issue = null
                    if (picker?.open?.invoke(target, control::isCurrent) != true) session.issue = R.string.upload_unavailable
                }, enabled = !busy && !picking)
                if (avatar != null) {
                    FeatureAction(
                        UiIcon.Trash,
                        stringResource(R.string.own_avatar_clear),
                        { confirmClear = true },
                        enabled = !busy && !picking,
                    )
                }
            }
        },
        confirmButton = {
            prepared?.let { image ->
                FeatureAction(UiIcon.Check, stringResource(R.string.own_avatar_upload), {
                    picker?.state?.retainAvatar(session)
                    session.issue = null
                    session.busy = true
                    session.job =
                        session.scope.launch {
                            val expected = participant?.let { ServerImage.avatar(it.uniqueIdentifier, image.bytes) }
                            val clearPending = expected?.let { previews?.prepareUploadedAvatar(it, image.preview) }
                            try {
                                when (val result = control.uploadAvatar(image.bytes)) {
                                    is ChannelFileResult.Success ->
                                        if (control.isCurrent()) {
                                            previews?.storeUploadedAvatar(result.value, image.preview)
                                            session.completed = true
                                        } else {
                                            session.issue = R.string.channel_files_session_changed
                                        }
                                    is ChannelFileResult.Failed -> session.issue = result.reason.avatarMessage()
                                }
                            } finally {
                                clearPending?.invoke()
                                session.busy = false
                                session.job = null
                            }
                        }
                }, enabled = !busy && !picking, style = FeatureActionStyle.PRIMARY)
            }
        },
        dismissButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_close), onDismiss, enabled = !busy && !picking) },
    )
    if (confirmClear) {
        InputDialog(
            onDismissRequest = { confirmClear = false },
            title = { FeatureTitle(UiIcon.Trash, stringResource(R.string.own_avatar_clear)) },
            text = { Text(stringResource(R.string.own_avatar_clear_body)) },
            confirmButton = {
                FeatureAction(UiIcon.Trash, stringResource(R.string.own_avatar_clear_confirm), {
                    picker?.state?.retainAvatar(session)
                    confirmClear = false
                    session.issue = null
                    session.busy = true
                    session.job =
                        session.scope.launch {
                            try {
                                when (val result = control.clearAvatar()) {
                                    is ChannelFileResult.Success -> session.completed = true
                                    is ChannelFileResult.Failed -> session.issue = result.reason.avatarMessage()
                                }
                            } finally {
                                session.busy = false
                                session.job = null
                            }
                        }
                }, style = FeatureActionStyle.DESTRUCTIVE)
            },
            dismissButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), { confirmClear = false }) },
        )
    }
}

@Composable
private fun OwnAvatarPreview(
    bitmap: Bitmap?,
    nickname: String?,
) {
    Box(
        Modifier.size(112.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap == null) {
            Text(nickname.orEmpty().trim().take(1).uppercase().ifEmpty { "?" }, style = MaterialTheme.typography.headlineLarge)
        } else {
            Image(
                remember(bitmap) { bitmap.asImageBitmap() },
                stringResource(R.string.server_image_avatar),
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

private fun ChannelFileFailure.avatarMessage(): Int =
    if (this == ChannelFileFailure.TOO_LARGE) R.string.own_avatar_too_large else uploadMessage()
