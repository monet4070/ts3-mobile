package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.ts3mobile.app.R

@Composable
internal fun ChannelPasswordDialog(
    channelName: String,
    onDismiss: () -> Unit,
    onJoin: (String) -> Unit,
) {
    var channelPassword by remember { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    val dismiss = {
        onDismiss()
        channelPassword = ""
        passwordVisible = false
    }
    val title = stringResource(R.string.channel_join_title, channelName)
    val field = @Composable { modifier: Modifier ->
        OutlinedTextField(
            modifier = modifier,
            shape = MaterialTheme.shapes.small,
            colors = connectionFieldColors(),
            value = channelPassword,
            onValueChange = { channelPassword = it },
            singleLine = true,
            label = { Text(stringResource(R.string.field_channel_password)) },
            leadingIcon = { AppIcon(UiIcon.Lock, contentDescription = null) },
            trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    AppIcon(
                        icon =
                            if (passwordVisible) {
                                UiIcon.EyeOff
                            } else {
                                UiIcon.Eye
                            },
                        contentDescription =
                            stringResource(
                                if (passwordVisible) {
                                    R.string.action_hide_password
                                } else {
                                    R.string.action_show_password
                                },
                            ),
                    )
                }
            },
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
            visualTransformation =
                if (passwordVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
        )
    }
    val join = @Composable {
        OutlinedButton(onClick = {
            onJoin(channelPassword)
            dismiss()
        }) { Text(stringResource(R.string.action_join)) }
    }
    val cancel = @Composable {
        OutlinedButton(onClick = dismiss) { Text(stringResource(R.string.action_cancel)) }
    }
    val config = LocalConfiguration.current
    if (config.screenWidthDp >= 480 && config.screenHeightDp < 480) {
        // Leave room for the landscape IME without shrinking the editable area below its touch target.
        Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                modifier = Modifier.padding(horizontal = 12.dp).widthIn(max = 680.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        field(Modifier.weight(1f))
                        cancel()
                        join()
                    }
                }
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(title) },
            text = { field(Modifier) },
            confirmButton = join,
            dismissButton = cancel,
        )
    }
}
