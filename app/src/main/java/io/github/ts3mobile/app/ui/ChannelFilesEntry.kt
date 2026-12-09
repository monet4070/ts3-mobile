package io.github.ts3mobile.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.ConnectionPhase

internal data class OpenedChannelFiles(val port: ChannelFiles, val directory: String = "/")

@Composable
internal fun rememberChannelFilesEntry(
    state: TeamSpeakServiceState,
    channelId: Int?,
    attempt: Long?,
    openFiles: (() -> ChannelFiles?)?,
    guideVisit: GuideRoute?,
    onClosed: () -> Unit,
): ChannelFilesEntry? {
    val picker = LocalUploadPicker.current?.state
    val token = state.bookmarkConnection?.token
    val choice = picker?.pending?.target as? UploadPickerTarget.Channel
    val retained = picker?.activeChannelUpload
    var opened by remember(token, channelId, attempt) { mutableStateOf<OpenedChannelFiles?>(null) }
    LaunchedEffect(choice, retained, openFiles != null, state.status.phase, token, channelId, attempt) {
        if (choice != null && openFiles != null) {
            if (picker.isCurrent(choice) != true) {
                picker.discard(choice)
            } else if (state.status.phase == ConnectionPhase.CONNECTED) {
                if (choice.sessionToken != token || choice.channelId != channelId) {
                    picker.discard(choice)
                } else if (choice.attempt == null || attempt != null) {
                    if (choice.attempt != attempt) {
                        picker.discard(choice)
                    } else if (opened == null) {
                        val port = openFiles()
                        if (port == null || !port.isCurrent()) {
                            picker.discard(choice)
                        } else {
                            opened = OpenedChannelFiles(port, choice.directory)
                        }
                    }
                }
            }
        }
        if (retained != null && openFiles != null) {
            if (!retained.port.isCurrent()) {
                picker.clearChannelUpload(retained.target)
            } else if (state.status.phase == ConnectionPhase.CONNECTED) {
                if (retained.target.sessionToken != token || retained.target.channelId != channelId) {
                    picker.clearChannelUpload(retained.target)
                } else if (retained.target.attempt == null || attempt != null) {
                    if (retained.target.attempt != attempt) {
                        picker.clearChannelUpload(retained.target)
                    } else if (opened == null) {
                        opened = OpenedChannelFiles(retained.port, retained.target.directory)
                    }
                }
            }
        }
    }
    opened?.let { files ->
        val target =
            if (token != null && channelId != null) UploadPickerTarget.Channel(token, attempt, channelId, files.directory) else null
        GuideDestinationTip(guideVisit.takeIf { it == GuideRoute.FILES }) {
            ChannelFilesDialog(files.port, target) {
                opened = null
                onClosed()
            }
        }
    }

    return if (channelId != null && openFiles != null) {
        val open = {
            opened = openFiles()?.let { OpenedChannelFiles(it) }
            opened != null
        }
        ChannelFilesEntry(open, opened != null)
    } else {
        null
    }
}

internal data class ChannelFilesEntry(val open: () -> Boolean, val showing: Boolean)
