package io.github.ts3mobile.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.service.ParticipantAudioSettings
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.app.service.matchesSessionMember
import io.github.ts3mobile.protocol.ChannelSpacer
import io.github.ts3mobile.protocol.ChannelTree
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

internal fun mirroredGuideX(
    x: Float,
    width: Float,
    rtl: Boolean,
): Float = if (rtl) width - x else x

internal fun guideBranchEndX(
    guideX: Float,
    branchLength: Float,
    contentLimit: Float,
    width: Float,
    rtl: Boolean,
): Float {
    val ltrEnd = (guideX + branchLength).coerceAtMost(contentLimit)
    return if (rtl) width - ltrEnd else ltrEnd
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChannelList(
    state: TeamSpeakServiceState,
    onJoinChannel: (Int, String) -> Unit,
    onPoke: (Ts3Participant) -> Unit = {},
    previews: ServerImagePreviewScope? = null,
    onOpenChannelDetails: ((Ts3Channel) -> Unit)? = null,
    onOpenParticipantDetails: ((Ts3Participant) -> Unit)? = null,
    onMoveParticipantToChannel: ((Ts3Participant, Int) -> Unit)? = null,
    welcomeDismissed: Boolean? = null,
    onDismissWelcome: (() -> Unit)? = null,
    connectionAttempt: Long? = null,
) {
    var passwordChannel by remember(state.bookmarkConnection?.token) { mutableStateOf<Ts3Channel?>(null) }
    var localDismissedWelcome by rememberSaveable(state.bookmarkConnection?.token) { mutableStateOf(false) }
    val dismissedWelcome = welcomeDismissed ?: localDismissedWelcome
    val dismissWelcome: () -> Unit = {
        if (onDismissWelcome != null) onDismissWelcome() else localDismissedWelcome = true
    }
    var expandedChannelIds by rememberSaveable { mutableStateOf(intArrayOf()) }
    val currentChannelId = state.snapshot.currentChannelId
    val rows =
        remember(state.snapshot.channels) {
            ChannelTree.flatten(state.snapshot.channels)
        }
    val participantsByChannel =
        remember(state.snapshot.participants) {
            state.snapshot.participants.groupBy(Ts3Participant::channelId)
        }
    val requestJoin: (Ts3Channel) -> Unit = { channel ->
        if (state.status.phase == ConnectionPhase.CONNECTED && state.switchingChannelId == null &&
            channel.id != currentChannelId && state.snapshot.channels.count { it.id == channel.id } == 1
        ) {
            if (channel.hasPassword) passwordChannel = channel else onJoinChannel(channel.id, "")
        }
    }
    LaunchedEffect(state.status.phase, state.snapshot.channels) {
        if (state.status.phase != ConnectionPhase.CONNECTED ||
            passwordChannel?.let { selected -> state.snapshot.channels.count { it.id == selected.id } != 1 } == true
        ) {
            passwordChannel = null
        }
    }

    LaunchedEffect(currentChannelId) {
        if (currentChannelId != null && currentChannelId !in expandedChannelIds) {
            expandedChannelIds += currentChannelId
        }
    }

    passwordChannel?.let { channel ->
        ChannelPasswordDialog(channel.name, onDismiss = { passwordChannel = null }) { password ->
            if (state.status.phase == ConnectionPhase.CONNECTED && state.snapshot.channels.count { it.id == channel.id } == 1) {
                onJoinChannel(channel.id, password)
            }
            passwordChannel = null
        }
    }

    if (rows.isEmpty()) {
        EmptyList(stringResource(R.string.empty_channels))
        return
    }

    val accentColor = MaterialTheme.colorScheme.primary
    val guideColor = MaterialTheme.colorScheme.outlineVariant
    val currentBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    val dragDropTargetBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
    val listState = rememberLazyListState()
    val dragState = remember(state.bookmarkConnection?.token, connectionAttempt) { ChannelDragMoveState() }
    val dragMoveEnabled = onMoveParticipantToChannel != null && state.status.phase == ConnectionPhase.CONNECTED
    val longPressManaged =
        state.status.phase == ConnectionPhase.CONNECTED && (onOpenParticipantDetails != null || dragMoveEnabled)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val dragSlopPx = with(density) { 16.dp.toPx() }
    val cancelPeekSlopPx = with(density) { 48.dp.toPx() }
    val edgeZonePx = with(density) { 68.dp.toPx() }
    val maxStepPx = with(density) { 14.dp.toPx() }
    var containerCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var containerTopRootY by remember { mutableFloatStateOf(0f) }
    var containerHeightPx by remember { mutableFloatStateOf(0f) }
    val currentDragMoveEnabled by rememberUpdatedState(dragMoveEnabled)
    val currentOnOpenParticipantDetails by rememberUpdatedState(onOpenParticipantDetails)
    val currentOnMoveParticipant by rememberUpdatedState(onMoveParticipantToChannel)
    val participants = state.snapshot.participants
    val currentParticipants by rememberUpdatedState(participants)

    val pressedMember = dragState.activeParticipant
    LaunchedEffect(dragState, longPressManaged, participants, pressedMember) {
        if (!longPressManaged || pressedMember != null && participants.none { it.matchesSessionMember(pressedMember) }) {
            dragState.cancelDrag()
        }
    }

    val autoScrollDelta by
        remember(dragState, edgeZonePx, maxStepPx) {
            derivedStateOf {
                if (dragState.draggingParticipant == null) {
                    0f
                } else {
                    val localY = dragState.pointerRootY - containerTopRootY
                    computeDragAutoScrollDelta(localY, containerHeightPx, edgeZonePx, maxStepPx)
                }
            }
        }

    LaunchedEffect(autoScrollDelta != 0f) {
        if (autoScrollDelta == 0f) return@LaunchedEffect
        while (autoScrollDelta != 0f) {
            withFrameNanos { }
            val step = autoScrollDelta
            if (step == 0f) break
            val consumed = listState.scrollBy(step)
            if (consumed == 0f) break
            dragState.refreshHoveredChannel()
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    containerCoords = coords
                    containerTopRootY = coords.positionInRoot().y
                    containerHeightPx = coords.size.height.toFloat()
                }
                .then(
                    if (longPressManaged) {
                        Modifier.pointerInput(dragState) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val startRootY = containerCoords?.localToRoot(down.position)?.y ?: return@awaitEachGesture
                                val targetParticipant = dragState.hitParticipantAt(startRootY) ?: return@awaitEachGesture
                                val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                                if (currentParticipants.none { it.matchesSessionMember(targetParticipant) }) return@awaitEachGesture
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                val pressRoot = containerCoords?.localToRoot(longPress.position)
                                val pressRootX = pressRoot?.x ?: longPress.position.x
                                val pressRootY = pressRoot?.y ?: startRootY
                                dragState.beginPeek(targetParticipant, pressRootY)
                                var latestRootX = pressRootX
                                var latestRootY = pressRootY
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        val currentRoot = containerCoords?.localToRoot(change.position)
                                        latestRootX = currentRoot?.x ?: change.position.x
                                        latestRootY = currentRoot?.y ?: latestRootY
                                        if (!change.pressed) {
                                            change.consume()
                                            if (currentParticipants.none { it.matchesSessionMember(targetParticipant) }) {
                                                dragState.cancelDrag()
                                                return@awaitEachGesture
                                            }
                                            when (dragState.phase) {
                                                ChannelMemberPressPhase.DRAGGING -> {
                                                    val targetChannelId = dragState.finishDrag()
                                                    if (targetChannelId != null && targetChannelId != targetParticipant.channelId) {
                                                        currentOnMoveParticipant?.invoke(targetParticipant, targetChannelId)
                                                    }
                                                }
                                                ChannelMemberPressPhase.PEEKING -> {
                                                    val peeked = dragState.finishPeek()
                                                    if (peeked != null) {
                                                        currentOnOpenParticipantDetails?.invoke(peeked)
                                                    }
                                                }
                                                ChannelMemberPressPhase.IDLE -> Unit
                                            }
                                            return@awaitEachGesture
                                        }
                                        val movedYPx = abs(latestRootY - pressRootY)
                                        val moved2DPx = kotlin.math.hypot(latestRootX - pressRootX, latestRootY - pressRootY)
                                        if (dragState.phase == ChannelMemberPressPhase.PEEKING) {
                                            if (currentDragMoveEnabled && movedYPx > dragSlopPx) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                dragState.promoteToDrag(latestRootY)
                                            } else if (!currentDragMoveEnabled && moved2DPx > cancelPeekSlopPx) {
                                                dragState.cancelDrag()
                                            }
                                        }
                                        if (dragState.phase != ChannelMemberPressPhase.IDLE) {
                                            change.consume()
                                            if (dragState.phase == ChannelMemberPressPhase.DRAGGING) {
                                                dragState.updatePointer(latestRootY)
                                            }
                                        }
                                    }
                                    dragState.cancelDrag()
                                } catch (cancelled: CancellationException) {
                                    dragState.cancelDrag()
                                    throw cancelled
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(top = 6.dp, bottom = 8.dp),
        ) {
            item(key = "channel-list-summary") {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = pluralStringResource(R.plurals.connected_channel_count, rows.size, rows.size),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                }
            }
            val welcomeMessage = state.snapshot.welcomeMessage
            if (!welcomeMessage.isNullOrBlank() && !dismissedWelcome) {
                item(key = "server-welcome") {
                    ServerWelcomeBanner(welcomeMessage, dismissWelcome)
                }
            }
            val serverIcon = state.snapshot.serverIcon
            if (serverIcon != null && previews != null) {
                item(key = "server-image") {
                    FeatureAction(
                        UiIcon.Image,
                        stringResource(R.string.server_image_server_icon),
                        { previews.open(ServerImageTarget.Server, serverIcon) },
                    )
                }
            }
            items(rows, key = { it.channel.id }) { row ->
                val isCurrent = row.channel.id == currentChannelId
                val isSwitching = row.channel.id == state.switchingChannelId
                val participants = participantsByChannel[row.channel.id].orEmpty()
                val spacer =
                    remember(row.channel.name, row.channel.parentId) {
                        ChannelSpacer.parse(row.channel.name, row.channel.parentId)
                    }
                if (spacer != null && !isCurrent && participants.isEmpty()) {
                    ChannelSpacerRow(spacer) { onOpenChannelDetails?.invoke(row.channel) }
                    return@items
                }
                val isExpanded = row.channel.id in expandedChannelIds
                val joinDescription = stringResource(R.string.channel_join_named, row.channel.name)
                val detailsDescription = stringResource(R.string.channel_details_named, row.channel.name)
                val canJoin = !isCurrent && state.switchingChannelId == null && state.status.phase == ConnectionPhase.CONNECTED
                val currentChannelDesc = stringResource(R.string.label_current_channel)

                val rowIndent = (16 + row.depth * 32).coerceAtMost(144).dp
                val draggingParticipant = dragState.draggingParticipant
                val isDropTarget =
                    draggingParticipant != null &&
                        dragState.hoveredChannelId == row.channel.id &&
                        draggingParticipant.channelId != row.channel.id
                val channelRowBg by
                    animateColorAsState(
                        targetValue =
                            when {
                                isDropTarget -> dragDropTargetBg
                                isCurrent -> currentBg
                                else -> MaterialTheme.colorScheme.surface
                            },
                        animationSpec = tween(if (LocalStage.current.reduceMotion) 0 else 130),
                        label = "channel-row-bg",
                    )
                if (dragMoveEnabled) {
                    DisposableEffect(row.channel.id) {
                        onDispose { dragState.removeChannelBand(row.channel.id) }
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (dragMoveEnabled) {
                                Modifier.onGloballyPositioned { coords ->
                                    val top = coords.positionInRoot().y
                                    dragState.recordChannelBand(row.channel.id, top, top + coords.size.height.toFloat())
                                }
                            } else {
                                Modifier
                            },
                        )
                        .then(
                            if (isDropTarget) {
                                Modifier.border(1.5.dp, accentColor, RoundedCornerShape(8.dp))
                            } else {
                                Modifier
                            },
                        )
                        .drawWithContent {
                            drawContent()
                            if (isCurrent) {
                                val barWidth = 3.dp.toPx()
                                val barX =
                                    mirroredGuideX(
                                        barWidth / 2f,
                                        size.width,
                                        layoutDirection == LayoutDirection.Rtl,
                                    )
                                drawLine(
                                    color = accentColor,
                                    start = Offset(barX, 0f),
                                    end = Offset(barX, size.height),
                                    strokeWidth = barWidth,
                                )
                            }
                        },
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = if (isCurrent) 54.dp else 52.dp)
                                .background(channelRowBg)
                                .drawBehind {
                                    val stroke = 1.dp.toPx()
                                    val rtl = layoutDirection == LayoutDirection.Rtl
                                    for (level in 0 until row.depth) {
                                        val rawX = (25 + level * 32).coerceAtMost(137).dp.toPx()
                                        val x = mirroredGuideX(rawX, size.width, rtl)
                                        val isInnermost = level == row.depth - 1
                                        drawLine(
                                            color = guideColor.copy(alpha = if (isInnermost) 0.92f else 0.55f),
                                            start = Offset(x, 0f),
                                            end = Offset(x, size.height),
                                            strokeWidth = stroke,
                                        )
                                        if (isInnermost) {
                                            val midY = size.height / 2f
                                            val branchLength = 14.dp.toPx()
                                            val branchEnd =
                                                guideBranchEndX(
                                                    guideX = rawX,
                                                    branchLength = branchLength,
                                                    contentLimit = rawX + branchLength,
                                                    width = size.width,
                                                    rtl = rtl,
                                                )
                                            drawLine(
                                                color = guideColor.copy(alpha = 0.92f),
                                                start = Offset(x, midY),
                                                end = Offset(branchEnd, midY),
                                                strokeWidth = stroke,
                                            )
                                        }
                                    }
                                }
                                .combinedClickable(
                                    onClickLabel =
                                        stringResource(
                                            if (isExpanded) R.string.action_collapse_channel else R.string.action_expand_channel,
                                        ),
                                    onClick = {
                                        expandedChannelIds =
                                            if (isExpanded) {
                                                expandedChannelIds.filterNot { it == row.channel.id }.toIntArray()
                                            } else {
                                                expandedChannelIds + row.channel.id
                                            }
                                    },
                                    onDoubleClick = { requestJoin(row.channel) },
                                    onLongClick = onOpenChannelDetails?.let { open -> { open(row.channel) } },
                                )
                                .semantics {
                                    val actions = mutableListOf<CustomAccessibilityAction>()
                                    if (canJoin) {
                                        actions +=
                                            CustomAccessibilityAction(joinDescription) {
                                                requestJoin(row.channel)
                                                true
                                            }
                                    }
                                    if (onOpenChannelDetails != null) {
                                        actions +=
                                            CustomAccessibilityAction(detailsDescription) {
                                                onOpenChannelDetails(row.channel)
                                                true
                                            }
                                    }
                                    if (actions.isNotEmpty()) customActions = actions
                                }
                                .padding(
                                    start = rowIndent,
                                    end = 6.dp,
                                    top = 6.dp,
                                    bottom = 6.dp,
                                ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val rotation by animateFloatAsState(
                            if (isExpanded) 90f else 0f,
                            tween(if (LocalStage.current.reduceMotion) 0 else 140),
                            label = "channelExpansion",
                        )
                        AppIcon(
                            icon = UiIcon.ChevronRight,
                            contentDescription = stringResource(if (isExpanded) R.string.state_expanded else R.string.state_collapsed),
                            modifier = Modifier.size(18.dp).rotate(rotation),
                            tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(7.dp))
                        AppIcon(
                            icon = if (row.channel.hasPassword) UiIcon.Lock else UiIcon.Channel,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint =
                                if (row.channel.isDefault || isCurrent) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = row.channel.name,
                            modifier = Modifier.weight(1f),
                            style =
                                when {
                                    isCurrent -> MaterialTheme.typography.titleSmall
                                    row.depth == 0 -> MaterialTheme.typography.bodyLarge
                                    else -> MaterialTheme.typography.bodyMedium
                                },
                            fontWeight =
                                when {
                                    isCurrent -> FontWeight.Bold
                                    row.depth == 0 -> FontWeight.SemiBold
                                    else -> FontWeight.Medium
                                },
                            color =
                                when {
                                    isCurrent -> MaterialTheme.colorScheme.onSurface
                                    row.depth == 0 -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
                                    else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.84f)
                                },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (row.channel.clientCount > 0) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = row.channel.clientCount.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val channelIcon = row.channel.icon
                        if (channelIcon != null && previews != null) {
                            val target = ServerImageTarget.Channel(row.channel.id)
                            ServerImagePreviewButton(target) { previews.open(target, channelIcon) }
                        }
                        if (isDropTarget) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                modifier = Modifier.padding(end = 8.dp),
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ) {
                                Text(
                                    text = stringResource(R.string.moderation_drag_drop_badge),
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        } else if (isCurrent) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                modifier = Modifier.padding(end = 8.dp).semantics { contentDescription = currentChannelDesc },
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) {
                                Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    AppIcon(UiIcon.Check, null, Modifier.size(14.dp))
                                    Text(
                                        text = stringResource(R.string.label_current_badge),
                                        modifier = Modifier.padding(start = 3.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        } else if (isSwitching) {
                            Spacer(Modifier.width(8.dp))
                            CircularProgressIndicator(
                                modifier = Modifier.padding(end = 10.dp).size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            IconButton(
                                onClick = { requestJoin(row.channel) },
                                enabled = canJoin,
                                modifier = Modifier.size(40.dp),
                            ) {
                                AppIcon(
                                    icon = UiIcon.ArrowRight,
                                    contentDescription = joinDescription,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (isExpanded && participants.isNotEmpty()) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(bottom = 3.dp),
                        ) {
                            participants.forEach { participant ->
                                val audioSettings =
                                    state.participantAudioSettings[participant.audioControlKey()] ?: ParticipantAudioSettings()
                                if (longPressManaged) {
                                    DisposableEffect(participant.id) {
                                        onDispose { dragState.removeParticipantBand(participant.id) }
                                    }
                                }
                                ChannelParticipantRow(
                                    participant = participant,
                                    isOwnClient = participant.id == state.snapshot.ownClientId,
                                    isSpeaking = state.isParticipantSpeaking(participant),
                                    audioSettings = audioSettings,
                                    depth = row.depth,
                                    inCurrentChannel = isCurrent,
                                    channelNeededTalkPower = row.channel.neededTalkPower,
                                    snapshot = state.snapshot,
                                    previews = previews,
                                    longPressManaged = longPressManaged,
                                    isPeeking = dragState.peekingParticipant?.id == participant.id,
                                    isDragging = dragState.draggingParticipant?.id == participant.id,
                                    onBoundsChanged =
                                        if (longPressManaged) {
                                            { top, bottom -> dragState.recordParticipantBand(participant, top, bottom) }
                                        } else {
                                            null
                                        },
                                    onOpenDetails = onOpenParticipantDetails?.let { open -> { open(participant) } },
                                    onPoke = { onPoke(participant) },
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(start = rowIndent, end = 14.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                )
            }
        }
        val activePeeking = dragState.peekingParticipant
        var lastPeeked by remember(dragState) { mutableStateOf<Ts3Participant?>(null) }
        var lastPeekPressInUpperHalf by remember { mutableStateOf(true) }
        if (activePeeking != null) {
            lastPeeked = activePeeking
            lastPeekPressInUpperHalf = (dragState.pressRootY - containerTopRootY) < containerHeightPx * 0.52f
        }
        AnimatedVisibility(
            visible = activePeeking != null,
            modifier =
                Modifier
                    .align(if (lastPeekPressInUpperHalf) Alignment.BottomCenter else Alignment.TopCenter)
                    .padding(top = 12.dp, bottom = 18.dp),
            enter =
                fadeIn(tween(130)) +
                    scaleIn(
                        initialScale = 0.90f,
                        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
                    ),
            exit = fadeOut(tween(100)) + scaleOut(targetScale = 0.92f),
        ) {
            lastPeeked?.takeIf { peeked -> participants.any { it.matchesSessionMember(peeked) } }?.let { peeked ->
                val audioSettings =
                    state.participantAudioSettings[peeked.audioControlKey()] ?: ParticipantAudioSettings()
                MemberPeekPreviewCard(
                    participant = peeked,
                    isOwnClient = peeked.id == state.snapshot.ownClientId,
                    audioSettings = audioSettings,
                    snapshot = state.snapshot,
                    previews = previews,
                    dragMoveEnabled = dragMoveEnabled,
                )
            }
        }

        val activeDragged = dragState.draggingParticipant
        var lastDragged by remember(dragState) { mutableStateOf<Ts3Participant?>(null) }
        var lastTargetName by remember { mutableStateOf<String?>(null) }
        var lastClampedY by remember { mutableFloatStateOf(8f) }
        if (activeDragged != null) {
            lastDragged = activeDragged
            lastTargetName =
                dragState.hoveredChannelId
                    ?.takeIf { it != activeDragged.channelId }
                    ?.let { id -> state.snapshot.channels.firstOrNull { it.id == id }?.name }
            val pillHeightOffset = with(density) { 54.dp.toPx() }
            lastClampedY =
                (dragState.pointerRootY - containerTopRootY - pillHeightOffset)
                    .coerceIn(8f, (containerHeightPx - pillHeightOffset).coerceAtLeast(8f))
        }
        AnimatedVisibility(
            visible = activeDragged != null,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(tween(100)) + scaleIn(initialScale = 0.92f),
            exit = fadeOut(tween(90)),
        ) {
            lastDragged?.takeIf { dragged -> participants.any { it.matchesSessionMember(dragged) } }?.let { dragged ->
                ChannelDragFloatingPill(
                    participant = dragged,
                    targetChannelName = lastTargetName,
                    localOffsetY = lastClampedY,
                )
            }
        }
    }
}
