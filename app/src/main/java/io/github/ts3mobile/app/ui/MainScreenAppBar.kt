package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ConnectionPhase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal data class MainMenuAction(
    val label: Int,
    val icon: UiIcon,
    val startsGroup: Boolean = false,
    val action: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MainScreenAppBar(
    phase: ConnectionPhase,
    largeText: Boolean,
    onOpenMenu: () -> Unit,
    actions: List<MainMenuAction>,
    guidedAction: Int? = null,
) {
    Column {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconTile(UiIcon.Audio, Modifier.size(32.dp))
                    Text(
                        stringResource(R.string.app_name),
                        style = if (largeText) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            actions = {
                StatusIndicator(phase)
                Spacer(Modifier.width(4.dp))
                MainScreenMoreMenu(onOpenMenu, actions, guidedAction)
                Spacer(Modifier.width(4.dp))
            },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun rememberImeSafePopupOpener(onOpen: () -> Unit): () -> Unit {
    val currentOnOpen by rememberUpdatedState(onOpen)
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    var pendingOpen by remember { mutableStateOf(false) }

    LaunchedEffect(pendingOpen) {
        if (!pendingOpen) return@LaunchedEffect
        withTimeoutOrNull(350L) {
            snapshotFlow { ime.getBottom(density) }.first { it == 0 }
        }
        pendingOpen = false
        currentOnOpen()
    }

    return {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        if (ime.getBottom(density) > 0) {
            pendingOpen = true
        } else {
            currentOnOpen()
        }
    }
}

@Composable
internal fun MainScreenMoreMenu(
    onOpenMenu: () -> Unit,
    actions: List<MainMenuAction>,
    guidedAction: Int? = null,
    onDarkStage: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    val openMenu = rememberImeSafePopupOpener { expanded = true }
    val triggerTint = if (onDarkStage) StageInk.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant
    val menuBg = if (onDarkStage) StageMenuBackground else MaterialTheme.colorScheme.surfaceContainer
    val menuBorder = if (onDarkStage) StageMenuBorder else MaterialTheme.colorScheme.outlineVariant
    val itemInk = if (onDarkStage) StageInk else MaterialTheme.colorScheme.onSurface
    val itemIconTint = if (onDarkStage) StageInk.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant
    val highlightColor = if (onDarkStage) StageAccent else MaterialTheme.colorScheme.primary
    Box {
        IconButton(
            onClick = {
                onOpenMenu()
                openMenu()
            },
            modifier = Modifier.guideAnchor(GuideAnchor.MENU),
        ) { AppIcon(UiIcon.More, stringResource(R.string.action_more), tint = triggerTint) }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 240.dp, max = 320.dp),
            shape = UnifiedMenuShape,
            containerColor = menuBg,
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, menuBorder),
        ) {
            actions.forEach { action ->
                if (action.startsGroup) HorizontalDivider(color = menuBorder)
                val highlighted = action.label == guidedAction
                DropdownMenuItem(
                    text = { Text(stringResource(action.label), color = itemInk) },
                    leadingIcon = { AppIcon(action.icon, null, tint = itemIconTint) },
                    enabled = guidedAction == null || highlighted,
                    modifier =
                        if (highlighted) {
                            Modifier.border(2.dp, highlightColor, MaterialTheme.shapes.small)
                        } else {
                            Modifier
                        },
                    onClick = {
                        expanded = false
                        action.action()
                    },
                )
            }
        }
    }
}
