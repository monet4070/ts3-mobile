package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.ts3mobile.app.R

internal data class ParticipantMenuExtraAction(
    val labelRes: Int,
    val icon: UiIcon,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
internal fun ParticipantChatAction(
    nickname: String,
    onOpen: () -> Unit,
    onPoke: () -> Unit,
    onDetails: (() -> Unit)? = null,
    extraActions: List<ParticipantMenuExtraAction> = emptyList(),
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            AppIcon(UiIcon.ChevronDown, stringResource(R.string.chat_user_actions, nickname))
        }
        if (expanded) {
            SessionSheet(nickname, { expanded = false }) {
                if (onDetails != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.member_details_action)) },
                        leadingIcon = { AppIcon(UiIcon.User, null) },
                        onClick = {
                            expanded = false
                            onDetails()
                        },
                    )
                }
                DropdownMenuItem(text = {
                    Text(
                        stringResource(R.string.chat_open_private),
                    )
                }, leadingIcon = { AppIcon(UiIcon.Chat, null) }, onClick = {
                    expanded = false
                    onOpen()
                })
                DropdownMenuItem(text = {
                    Text(
                        stringResource(R.string.poke_action),
                    )
                }, leadingIcon = { AppIcon(UiIcon.Poke, null) }, onClick = {
                    expanded = false
                    onPoke()
                })
                if (extraActions.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    extraActions.forEach { action ->
                        val contentColor =
                            if (action.destructive) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        DropdownMenuItem(
                            text = { Text(stringResource(action.labelRes), color = contentColor) },
                            leadingIcon = { AppIcon(action.icon, null, tint = contentColor) },
                            onClick = {
                                expanded = false
                                action.onClick()
                            },
                        )
                    }
                }
            }
        }
    }
}
