package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.history.ServerHistoryEntry
import io.github.ts3mobile.app.service.allowsOfflineActions
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConnectionForm(
    form: ConnectionFormState,
    history: List<ServerHistoryEntry>,
    historyError: Boolean,
    phase: ConnectionPhase,
    onHostChanged: (String) -> Unit,
    onPortChanged: (String) -> Unit,
    onNicknameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onHistorySelected: (ServerHistoryEntry) -> Unit,
    onHistoryRemoved: (ServerHistoryEntry) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    bookmarks: BookmarkState,
    onBookmarkSelect: ((ServerBookmark) -> Unit)?,
    guideToBookmarks: Boolean,
    statusText: String? = null,
    alertMessages: List<String> = emptyList(),
    onOpenBookmarks: () -> Unit = {},
    onClearIdentityProfile: () -> Unit = {},
    onResetConnectionMemory: () -> Unit = {},
    revealReady: Boolean = true,
    moreMenu: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
) {
    val enabled = phase.allowsOfflineActions
    val reveal = rememberConnectionReveal(revealReady)
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val motion = connectionMotionEnabled()
    val ownAvatar = rememberCachedOwnAvatar(form.host, form.port.toIntOrNull(), form.identityProfileId)
    var passwordVisible by remember(form.host, form.port, enabled) { mutableStateOf(false) }
    var confirmMemoryReset by remember { mutableStateOf(false) }
    val returnToForm = {
        passwordVisible = false
        focus.clearFocus()
        scope.launch {
            if (motion) scroll.animateScrollTo(0, tween(180)) else scroll.scrollTo(0)
        }
    }
    LaunchedEffect(phase, form.submitted) {
        if (!enabled || form.submitted) focus.clearFocus()
        if (form.submitted && form.toServerConfigOrNull() == null) scroll.scrollTo(0)
    }

    // Measure before applying IME insets, so opening the keyboard only scrolls the form.
    BoxWithConstraints(Modifier.fillMaxSize().background(sessionStageBackground())) {
        val density = LocalDensity.current
        val statusBarTop = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
        val viewportHeight = (maxHeight - statusBarTop).coerceAtLeast(0.dp)
        val sectionGap = if (viewportHeight >= 800.dp) 20.dp else 14.dp
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ConnectionStageHeader(phase, reveal, viewportHeight, moreMenu, actions)
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag(CONNECTION_SHEET_TAG)
                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(sectionGap),
            ) {
                Column(Modifier.fillMaxWidth().then(reveal.fields)) {
                    ConnectionFields(
                        form,
                        enabled,
                        onHostChanged,
                        onPortChanged,
                        onNicknameChanged,
                        onPasswordChanged,
                        passwordVisible,
                        onPasswordVisibility = { passwordVisible = it },
                        ownAvatar = ownAvatar,
                    )
                    form.identityProfileId?.let { profileId ->
                        ConnectionIdentityPanel(profileId, enabled, onClearIdentityProfile)
                    }
                }
                ConnectionAction(
                    phase = phase,
                    name = bookmarks.labelFor(form),
                    onConnect = {
                        passwordVisible = false
                        focus.clearFocus()
                        onConnect()
                    },
                    onDisconnect = onDisconnect,
                    modifier = reveal.action,
                )
                statusText?.let { detail ->
                    val notice = remember { BringIntoViewRequester() }
                    Box(Modifier.bringIntoViewRequester(notice)) { StatusMessage(phase, detail) }
                    LaunchedEffect(phase, detail) {
                        if (phase == ConnectionPhase.ERROR) notice.bringIntoView()
                    }
                }
                if (form.memoryError) {
                    StatusMessage(ConnectionPhase.ERROR, stringResource(R.string.connection_memory_failed))
                    if (form.memoryRecoveryRequired) {
                        OutlinedButton(
                            onClick = { confirmMemoryReset = true },
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            Text(stringResource(R.string.connection_memory_reset_action))
                        }
                    }
                }
                alertMessages.forEach { detail -> StatusMessage(ConnectionPhase.ERROR, detail) }
                ServerHistorySection(
                    form = form,
                    history = history,
                    historyError = historyError,
                    bookmarks = bookmarks,
                    enabled = enabled,
                    guideToBookmarks = guideToBookmarks,
                    onSelected = {
                        returnToForm()
                        onHistorySelected(it)
                    },
                    onRemoved = onHistoryRemoved,
                    onBookmarkSelected =
                        onBookmarkSelect?.let { select ->
                            { entry ->
                                returnToForm()
                                select(entry)
                            }
                        },
                    onOpenBookmarks = {
                        passwordVisible = false
                        onOpenBookmarks()
                    },
                    modifier = reveal.servers,
                )
            }
        }
    }
    if (confirmMemoryReset) {
        AlertDialog(
            onDismissRequest = { confirmMemoryReset = false },
            title = { Text(stringResource(R.string.connection_memory_reset_confirm_title)) },
            text = { Text(stringResource(R.string.connection_memory_reset_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmMemoryReset = false
                        onResetConnectionMemory()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.connection_memory_reset_confirm))
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmMemoryReset = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun ConnectionAction(
    phase: ConnectionPhase,
    name: String?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier,
) {
    val idle = phase.allowsOfflineActions
    val motion = connectionMotionEnabled()
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (idle) colors.primary else lerp(colors.primary, colors.onSurface, .18f),
        animationSpec = tween(if (motion) 140 else 0),
        label = "connectionAction",
    )
    val action =
        when (phase) {
            ConnectionPhase.CONNECTING -> stringResource(R.string.action_cancel_connect)
            ConnectionPhase.RECONNECTING -> stringResource(R.string.action_cancel_reconnect)
            ConnectionPhase.DISCONNECTING -> stringResource(R.string.action_disconnecting)
            ConnectionPhase.ERROR -> stringResource(R.string.action_reconnect)
            else -> if (name == null) stringResource(R.string.action_connect) else stringResource(R.string.bookmark_connect_to, name)
        }
    Button(
        onClick = if (idle) onConnect else onDisconnect,
        modifier = modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("connection_action"),
        enabled = phase != ConnectionPhase.DISCONNECTING,
        shape = RoundedCornerShape(15.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = background,
                contentColor = colors.onPrimary,
            ),
    ) {
        if (motion && !idle && phase != ConnectionPhase.DISCONNECTING) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.onPrimary)
        } else {
            AppIcon(if (idle) UiIcon.Headphones else UiIcon.Close, null)
        }
        Spacer(Modifier.width(9.dp))
        Text(
            action,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = if (phase == ConnectionPhase.DISCONNECTED && name != null) 1 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun rememberCachedOwnAvatar(
    host: String,
    port: Int?,
    identityProfileId: String?,
): Bitmap? {
    val cache = (LocalContext.current.applicationContext as? Ts3MobileApplication)?.ownAvatars ?: return null
    val revision by cache.revision.collectAsStateWithLifecycle()
    val normalizedHost = host.trim()
    val validPort = port?.takeIf { it in 1..65535 }
    var bitmap by remember(cache, normalizedHost, validPort, identityProfileId, revision) {
        mutableStateOf(
            if (normalizedHost.isNotEmpty() && validPort != null) {
                cache.cached(normalizedHost, validPort, identityProfileId)
            } else {
                null
            },
        )
    }
    LaunchedEffect(cache, normalizedHost, validPort, identityProfileId, revision) {
        bitmap =
            if (normalizedHost.isNotEmpty() && validPort != null) {
                cache.read(normalizedHost, validPort, identityProfileId)
            } else {
                null
            }
    }
    return bitmap?.takeIf { !it.isRecycled }
}

@Composable
private fun ConnectionIdentityPanel(
    profileId: String,
    enabled: Boolean,
    onClear: () -> Unit,
) {
    val repository = (LocalContext.current.applicationContext as? Ts3MobileApplication)?.identityProfiles
    val profiles = repository?.state?.collectAsStateWithLifecycle()?.value
    var refreshed by remember(repository, profileId) { mutableStateOf(false) }
    LaunchedEffect(repository, profileId) {
        if (repository != null) {
            repository.refresh()
            refreshed = true
        }
    }
    val matched = profiles?.entries?.firstOrNull { it.id == profileId }
    val unreadable = profiles?.unreadable == true
    val missing = refreshed && profiles?.loading == false && !unreadable && matched == null
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(
                when {
                    unreadable -> stringResource(R.string.status_bound_identity_unreadable)
                    matched != null -> stringResource(R.string.connection_named_extra_identity, matched.name)
                    missing -> stringResource(R.string.status_bound_identity_missing)
                    else -> stringResource(R.string.connection_uses_extra_identity)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (missing || unreadable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onClear, enabled = enabled, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.connection_use_default_identity))
            }
        }
    }
}
