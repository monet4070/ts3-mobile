package io.github.ts3mobile.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R

internal enum class SessionTab { CHANNELS, PARTICIPANTS, CHAT, CAR }

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NavigationTabs(
    selected: SessionTab,
    onSelect: (SessionTab) -> Unit,
    unread: Int = 0,
    guidedTab: SessionTab? = null,
) {
    val tabs =
        listOf(
            R.string.tab_channels to UiIcon.Channel,
            R.string.tab_participants to UiIcon.Users,
            R.string.tab_chat to UiIcon.Chat,
            R.string.tab_car to UiIcon.Car,
        )
    Column(
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface),
    ) {
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
            val scrollable = LocalDensity.current.fontScale > 1.3f || maxWidth < 328.dp
            Row(
                Modifier.fillMaxWidth()
                    .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tabs.forEachIndexed { index, (label, icon) ->
                    val tab = SessionTab.entries[index]
                    val isSelected = selected == tab
                    val unreadDescription =
                        if (tab == SessionTab.CHAT && unread > 0) {
                            pluralStringResource(R.plurals.chat_unread_messages, unread, unread)
                        } else {
                            null
                        }
                    val bringIntoView = remember { BringIntoViewRequester() }
                    val guideModifier = Modifier.guideAnchor(tab.guideEntry)
                    LaunchedEffect(selected, scrollable, guidedTab) {
                        if ((guidedTab ?: selected) == tab) bringIntoView.bringIntoView()
                    }
                    val activeTint =
                        androidx.compose.animation.animateColorAsState(
                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            androidx.compose.animation.core.tween(
                                if (io.github.ts3mobile.app.appearance.LocalStage.current.reduceMotion) 0 else 175,
                            ),
                            label = "selectedTab",
                        ).value
                    val itemModifier =
                        (if (scrollable) Modifier.widthIn(min = 108.dp) else Modifier.weight(1f))
                            .bringIntoViewRequester(bringIntoView)
                            .then(guideModifier)
                    Surface(
                        modifier = itemModifier,
                        shape = RoundedCornerShape(12.dp),
                        color = if (scrollable && isSelected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
                        contentColor = activeTint,
                    ) {
                        val selectModifier =
                            Modifier
                                .selectable(
                                    isSelected,
                                    enabled = guidedTab == null || guidedTab == tab,
                                    role = Role.Tab,
                                    onClick = { onSelect(tab) },
                                )
                                .semantics { if (unreadDescription != null) stateDescription = unreadDescription }
                        if (scrollable) {
                            Row(
                                selectModifier.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            ) {
                                AppIcon(icon, null, Modifier.size(18.dp), tint = activeTint)
                                Text(
                                    stringResource(label),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = activeTint,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                if (tab == SessionTab.CHAT && unread > 0) {
                                    Badge(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ) { Text(if (unread > 99) "99+" else unread.toString()) }
                                }
                            }
                        } else {
                            Column(
                                selectModifier.heightIn(min = 50.dp).padding(horizontal = 4.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                            ) {
                                if (tab == SessionTab.CHAT && unread > 0) {
                                    BadgedBox(
                                        badge = {
                                            Badge(
                                                containerColor = MaterialTheme.colorScheme.primary,
                                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                            ) { Text(if (unread > 99) "99+" else unread.toString()) }
                                        },
                                    ) {
                                        Box(Modifier.padding(horizontal = 4.dp)) {
                                            AppIcon(icon, null, Modifier.size(20.dp), tint = activeTint)
                                        }
                                    }
                                } else {
                                    AppIcon(icon, null, Modifier.size(20.dp), tint = activeTint)
                                }
                                Text(
                                    stringResource(label),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = activeTint,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
