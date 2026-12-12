package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.R

@Composable
internal fun ConnectionFields(
    form: ConnectionFormState,
    enabled: Boolean,
    onHostChanged: (String) -> Unit,
    onPortChanged: (String) -> Unit,
    onNicknameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    passwordVisible: Boolean,
    onPasswordVisibility: (Boolean) -> Unit,
    ownAvatar: Bitmap? = null,
) {
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) { if (!windowFocused) onPasswordVisibility(false) }
    val hostError = form.submitted && form.host.isBlank()
    val portError = form.submitted && form.port.toIntOrNull() !in 1..65535
    val nickError = form.submitted && form.nickname.trim().length !in 3..30
    val address = stringResource(R.string.field_server_address)
    val port = stringResource(R.string.field_port)
    val nick = stringResource(R.string.field_nickname)
    val secret = stringResource(R.string.connection_password)
    val addressHint = stringResource(R.string.field_server_address_hint)
    val hostMessage = if (hostError) stringResource(R.string.error_server_address_required) else null
    val portMessage = if (portError) stringResource(R.string.field_port_range) else null
    val nickMessage = if (nickError) stringResource(R.string.error_nickname_length) else null
    val scale = LocalDensity.current.fontScale

    Panel(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val hostField: @Composable (Modifier) -> Unit = { modifier ->
                ConnectionInput(
                    form.host,
                    onHostChanged,
                    address,
                    enabled,
                    modifier.guideAnchor(GuideAnchor.SERVER),
                    hint = addressHint,
                    validation = hostMessage,
                    keyboard = KeyboardType.Uri,
                )
            }
            val portField: @Composable (Modifier) -> Unit = { modifier ->
                ConnectionInput(form.port, onPortChanged, port, enabled, modifier, validation = portMessage, keyboard = KeyboardType.Number)
            }
            if (maxWidth >= 236.dp && scale <= 1.25f) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    hostField(Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Spacer(Modifier.height(42.dp).width(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                    portField(Modifier.padding(start = 14.dp).width((58 * scale).dp))
                }
            } else {
                Column {
                    hostField(Modifier.fillMaxWidth())
                    HorizontalDivider()
                    portField(Modifier.fillMaxWidth())
                }
            }
        }
    }
    FieldError(hostMessage)
    FieldError(portMessage)
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ownAvatar != null && !ownAvatar.isRecycled) {
            Image(
                bitmap = remember(ownAvatar) { ownAvatar.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.size(36.dp).clip(CircleShape).testTag("connection_own_avatar"),
                contentScale = ContentScale.Crop,
            )
        } else {
            DefaultAvatar(form.nickname, form.identityProfileId.orEmpty(), Modifier.size(36.dp))
        }
        Spacer(Modifier.width(12.dp))
        ConnectionInput(
            form.nickname,
            onNicknameChanged,
            nick,
            enabled,
            Modifier.weight(1f),
            valueFontSize = 16.sp,
            validation = nickMessage,
            trailingEdit = true,
        )
    }
    FieldError(nickMessage)
    HorizontalDivider(Modifier.padding(start = 52.dp))
    Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            AppIcon(UiIcon.Lock, null, Modifier.size(19.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        ConnectionInput(
            form.password,
            onPasswordChanged,
            secret,
            enabled,
            Modifier.weight(1f),
            valueFontSize = 16.sp,
            keyboard = KeyboardType.Password,
            masked = !passwordVisible,
            hint = stringResource(R.string.connection_optional),
        )
        IconButton(onClick = { onPasswordVisibility(!passwordVisible) }, enabled = enabled) {
            AppIcon(
                if (passwordVisible) UiIcon.Eye else UiIcon.EyeOff,
                stringResource(if (passwordVisible) R.string.action_hide_password else R.string.action_show_password),
                Modifier.size(18.dp),
                MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConnectionInput(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    modifier: Modifier,
    valueFontSize: TextUnit = 18.sp,
    keyboard: KeyboardType = KeyboardType.Text,
    hint: String? = null,
    validation: String? = null,
    masked: Boolean = false,
    trailingEdit: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    val labelColor =
        when {
            validation != null -> colors.error
            focused -> colors.primary
            else -> colors.onSurfaceVariant
        }
    val isPassword = keyboard == KeyboardType.Password
    val focus = LocalFocusManager.current
    BasicTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        modifier = modifier.semantics { if (validation != null) error(validation) },
        singleLine = true,
        interactionSource = interaction,
        textStyle =
            MaterialTheme.typography.bodyLarge.copy(
                fontSize = valueFontSize,
                fontWeight = FontWeight.Medium,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            ),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions =
            KeyboardOptions(
                keyboardType = keyboard,
                autoCorrectEnabled = if (isPassword || keyboard == KeyboardType.Uri) false else null,
                imeAction = if (isPassword) ImeAction.Done else ImeAction.Next,
            ),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    Text(label, color = labelColor, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        if (hint != null && value.isEmpty() && !focused) {
                            Text(hint, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1)
                        }
                        inner()
                    }
                }
                if (trailingEdit) {
                    AppIcon(UiIcon.Edit, null, Modifier.padding(end = 15.dp).size(18.dp), labelColor)
                }
            }
        },
    )
}

@Composable
private fun FieldError(message: String?) {
    if (message != null) {
        Text(
            message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )
    }
}
