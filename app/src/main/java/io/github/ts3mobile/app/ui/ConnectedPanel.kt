package io.github.ts3mobile.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.chat.ChatConversationKey
import io.github.ts3mobile.app.chat.ChatNotificationDestination
import io.github.ts3mobile.app.chat.ChatState
import io.github.ts3mobile.app.chat.PokeRecipient
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ServerImages
import io.github.ts3mobile.protocol.TextTarget
import io.github.ts3mobile.protocol.Ts3Participant
import io.github.ts3mobile.protocol.boundedText

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConnectedContent(
    state: TeamSpeakServiceState,
    onDisconnect: () -> Unit,
    onPlaybackMutedChange: (Boolean) -> Unit,
    onParticipantMutedChange: (String, Boolean) -> Unit,
    onParticipantVolumeChange: (String, Int) -> Unit,
    onAudioRouteSelected: (Int) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
    onJoinChannel: (Int, String) -> Unit,
    chat: ChatState = ChatState(),
    onChatDraft: (String) -> Unit = {},
    onChatSend: () -> Unit = {},
    onChatVisible: (ChatConversationKey, Long) -> Unit = { _, _ -> },
    onOpenPrivateChat: (Int) -> Unit = {},
    onChatConversationSelected: (ChatConversationKey) -> Unit = {},
    onChatConversationClosed: (ChatConversationKey) -> Unit = {},
    onChatSelected: (Boolean) -> Unit = {},
    onPoke: (PokeRecipient, String) -> Boolean = { _, _ -> false },
    onOpenSearch: () -> Unit = {},
    onOpenPresence: () -> Unit = {},
    chatNotification: ChatNotificationDestination? = null,
    onChatNotificationConsumed: (String) -> Unit = {},
    onUserNavigation: () -> Unit = {},
    microphoneVolumeShortcut: @Composable () -> Unit = {},
    openServerImages: ((String) -> ServerImages?)? = null,
    serverImages: ServerImagePreviewScope? = null,
    openChatAttachment: OpenChatAttachment? = null,
    guideNavigation: GuideNavigation? = null,
    onOpenChannelDetails: ((io.github.ts3mobile.protocol.Ts3Channel) -> Unit)? = null,
    onOpenTalkPower: (() -> Unit)? = null,
    moreMenu: @Composable () -> Unit = {},
) {
    ChatSessionState(chat) { conversations ->
        var selectedTab by rememberSaveable { mutableStateOf(SessionTab.CHANNELS) }
        var notificationPicker by rememberSaveable { mutableStateOf(false) }
        var notificationSelection by rememberSaveable { mutableStateOf<Long?>(null) }
        ChatNotificationNavigationEffect(chatNotification, chat, onChatConversationSelected, { picker ->
            onPushToTalkChanged(false)
            selectedTab = SessionTab.CHAT
            notificationPicker = picker
        }, onChatNotificationConsumed)
        LaunchedEffect(chat.selected, notificationSelection) {
            if (notificationSelection != null && chat.active.id == notificationSelection) {
                notificationPicker = false
                notificationSelection = null
            }
        }
        val imeVisible = WindowInsets.isImeVisible
        val fontScale = LocalDensity.current.fontScale
        val screenHeightDp = LocalConfiguration.current.screenHeightDp
        val compactHeader = selectedTab == SessionTab.CHAT && screenHeightDp < 700
        val hideHeaderForIme = selectedTab == SessionTab.CHAT && (screenHeightDp < 540 || fontScale > 1.3f) && imeVisible
        val showBottomTabs = selectedTab != SessionTab.CHAT || !imeVisible
        val recovering = state.status.phase != ConnectionPhase.CONNECTED
        val chatAttachments =
            if (!recovering && selectedTab == SessionTab.CHAT && !notificationPicker) {
                rememberChatAttachmentActions(state, chat.binding, openChatAttachment)
            } else {
                null
            }
        val imageConnectionToken = state.bookmarkConnection?.token
        val currentOpenServerImages by rememberUpdatedState(openServerImages)
        val images =
            if (!recovering) {
                val scope =
                    serverImages ?: if (imageConnectionToken != null && openServerImages != null) {
                        remember(imageConnectionToken, chat.binding?.attempt) {
                            ServerImagePreviewScope { currentOpenServerImages?.invoke(imageConnectionToken) }
                        }
                    } else {
                        null
                    }
                scope?.also { it.Show(state.snapshot) }
            } else {
                null
            }
        var pokeRecipient by remember { mutableStateOf<PokeRecipient?>(null) }
        val openPoke: (Ts3Participant) -> Unit = { participant ->
            onPushToTalkChanged(false)
            pokeRecipient =
                PokeRecipient(
                    chat.binding,
                    TextTarget.Private(participant.id, participant.uniqueIdentifier),
                    participant.nickname.boundedText(256),
                )
        }
        pokeRecipient?.let { recipient ->
            PokeSendDialog(recipient, chat, state.snapshot.participants, onPoke, { pokeRecipient = null })
        }
        DisposableEffect(selectedTab) { onDispose { onPushToTalkChanged(false) } }
        LaunchedEffect(selectedTab) { onChatSelected(selectedTab == SessionTab.CHAT) }
        Column(
            Modifier
                .fillMaxSize()
                .background(sessionStageBackground()),
        ) {
            AnimatedVisibility(
                visible = !hideHeaderForIme,
                enter = expandVertically(animationSpec = tween(200), expandFrom = Alignment.Top) + fadeIn(tween(150)),
                exit = shrinkVertically(animationSpec = tween(180), shrinkTowards = Alignment.Top) + fadeOut(tween(120)),
            ) {
                SessionHeader(
                    state = state,
                    onDisconnect = onDisconnect,
                    onPlaybackMutedChange = onPlaybackMutedChange,
                    onAudioRouteSelected = onAudioRouteSelected,
                    compact = compactHeader || selectedTab == SessionTab.CHAT,
                    showSpeakers = selectedTab == SessionTab.CHANNELS && !recovering,
                    onParticipantMutedChange = onParticipantMutedChange,
                    onParticipantVolumeChange = onParticipantVolumeChange,
                    previews = images,
                    onOpenSearch = {
                        onPushToTalkChanged(false)
                        onOpenSearch()
                    },
                    onOpenPresence = {
                        onPushToTalkChanged(false)
                        onOpenPresence()
                    },
                    moreMenu = moreMenu,
                )
            }
            val bottomInsets =
                if (selectedTab == SessionTab.CHAT) {
                    WindowInsets.navigationBars.union(WindowInsets.ime)
                } else {
                    WindowInsets.navigationBars
                }
            Surface(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(bottomInsets)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (selectedTab) {
                            SessionTab.CHANNELS ->
                                if (recovering) {
                                    Text(
                                        stringResource(R.string.chat_recovering_lists),
                                        modifier = Modifier.padding(16.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    ChannelList(state, onJoinChannel, openPoke, images, onOpenChannelDetails)
                                }
                            SessionTab.PARTICIPANTS ->
                                if (recovering) {
                                    Text(
                                        stringResource(R.string.chat_recovering_lists),
                                        modifier = Modifier.padding(16.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    ParticipantList(state, onParticipantMutedChange, onParticipantVolumeChange, {
                                        onPushToTalkChanged(false)
                                        onOpenPrivateChat(it)
                                        onUserNavigation()
                                        selectedTab = SessionTab.CHAT
                                    }, openPoke, images)
                                }
                            SessionTab.CHAT ->
                                if (notificationPicker) {
                                    ChatNotificationConversationList(chat) { id, key ->
                                        onUserNavigation()
                                        notificationSelection = id
                                        onChatConversationSelected(key)
                                    }
                                } else {
                                    ChatConversationContent(
                                        chat,
                                        conversations,
                                        onChatDraft,
                                        onChatSend,
                                        onChatVisible,
                                        { onPushToTalkChanged(false) },
                                        {
                                            onUserNavigation()
                                            onChatConversationSelected(it)
                                        },
                                        onChatConversationClosed,
                                        chatAttachments,
                                    )
                                }
                        }
                    }
                    if (selectedTab == SessionTab.CHAT) {
                        CompactChatVoiceBar(state, onMicrophoneModeChanged, onPushToTalkChanged, microphoneVolumeShortcut)
                    } else {
                        if (!recovering && onOpenTalkPower != null) {
                            val currentChannel = state.snapshot.channels.firstOrNull { it.id == state.snapshot.currentChannelId }
                            val ownParticipant = state.snapshot.participants.firstOrNull { it.id == state.snapshot.ownClientId }
                            if (currentChannel != null &&
                                currentChannel.neededTalkPower > 0 &&
                                ownParticipant != null &&
                                !ownParticipant.isTalker &&
                                ownParticipant.talkPower < currentChannel.neededTalkPower
                            ) {
                                TalkPowerBanner(
                                    neededTalkPower = currentChannel.neededTalkPower,
                                    alreadyRequested = ownParticipant.talkRequest,
                                    onOpenDialog = {
                                        onPushToTalkChanged(false)
                                        onOpenTalkPower()
                                    },
                                )
                            }
                        }
                        MicrophoneControl(
                            mode = state.microphoneMode,
                            isTransmitting = state.isTransmitting,
                            isCapturing = state.isCapturing,
                            captureDeferred =
                                state.microphoneError == io.github.ts3mobile.app.service.UserMessage.MicrophoneResumeInApp,
                            onMicrophoneModeChanged = onMicrophoneModeChanged,
                            onPushToTalkChanged = onPushToTalkChanged,
                            microphoneVolumeShortcut = microphoneVolumeShortcut,
                        )
                    }
                    AnimatedVisibility(
                        visible = showBottomTabs,
                        enter = expandVertically(animationSpec = tween(200), expandFrom = Alignment.Bottom) + fadeIn(tween(150)),
                        exit = shrinkVertically(animationSpec = tween(180), shrinkTowards = Alignment.Bottom) + fadeOut(tween(120)),
                    ) {
                        NavigationTabs(selectedTab, {
                            onUserNavigation()
                            notificationPicker = false
                            notificationSelection = null
                            onPushToTalkChanged(false)
                            selectedTab = it
                            guideNavigation?.onTabSelected?.invoke(it)
                        }, chat.totalUnread, guidedTab = guideNavigation?.route?.tab)
                    }
                }
            }
        }
    }
}
