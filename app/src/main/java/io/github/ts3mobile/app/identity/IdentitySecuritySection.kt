package io.github.ts3mobile.app.identity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.SettingsSection
import io.github.ts3mobile.app.ui.UiIcon
import io.github.ts3mobile.protocol.Ts3IdentitySecurityImprover
import io.github.ts3mobile.protocol.Ts3IdentitySummary

private val SECURITY_PRESETS = listOf(16, 20, 23, 26)
private const val HIGH_LEVEL_WARNING_THRESHOLD = 26

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IdentitySecuritySection(
    summary: Ts3IdentitySummary?,
    state: IdentitySecurityState,
    useState: IdentityUseState,
    otherBusy: Boolean,
    onStart: (Int) -> Unit,
    onStopAndSave: () -> Unit,
    onCancel: () -> Unit,
) {
    if (summary == null) return
    val currentLevel = summary.securityLevel
    val minTarget = (currentLevel + 1).coerceAtMost(Ts3IdentitySecurityImprover.MAX_TARGET_LEVEL)
    val canRaise = currentLevel < Ts3IdentitySecurityImprover.MAX_TARGET_LEVEL
    val defaultTarget = SECURITY_PRESETS.firstOrNull { it > currentLevel } ?: minTarget
    var selectedTarget by remember(summary.uid, currentLevel) { mutableIntStateOf(defaultTarget) }
    var confirmHighTarget by remember { mutableStateOf(false) }

    val canStart = canRaise && !otherBusy && !state.active && useState == IdentityUseState.IDLE

    SettingsSection(stringResource(R.string.identity_security_section_title), UiIcon.Shield) {
        Text(
            stringResource(R.string.identity_security_section_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!canRaise) {
            IdentityStatusLine(R.string.identity_security_max_reached, UiIcon.Check)
        } else if (state.active) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                stringResource(
                    R.string.identity_security_progress,
                    state.currentLevel.coerceAtLeast(currentLevel),
                    state.targetLevel,
                    state.hashesChecked,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (state.status == IdentitySecurityStatus.SAVING) {
                IdentityStatusLine(R.string.identity_security_saving, UiIcon.Info)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.hasPartialGain) {
                        Button(
                            onClick = onStopAndSave,
                            enabled = state.status == IdentitySecurityStatus.RUNNING,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.identity_security_save_partial, state.currentLevel))
                        }
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = if (state.hasPartialGain) Modifier else Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SECURITY_PRESETS.filter { it > currentLevel }.forEach { preset ->
                    FilterChip(
                        selected = selectedTarget == preset,
                        onClick = { selectedTarget = preset },
                        enabled = canStart,
                        label = { Text(stringResource(R.string.identity_security_level_chip, preset)) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { selectedTarget = (selectedTarget - 1).coerceAtLeast(minTarget) },
                    enabled = canStart && selectedTarget > minTarget,
                ) { Text("−") }
                Text(
                    stringResource(R.string.identity_security_target_label, selectedTarget),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(
                    onClick = {
                        selectedTarget = (selectedTarget + 1).coerceAtMost(Ts3IdentitySecurityImprover.MAX_TARGET_LEVEL)
                    },
                    enabled = canStart && selectedTarget < Ts3IdentitySecurityImprover.MAX_TARGET_LEVEL,
                ) { Text("+") }
            }
            if (selectedTarget > HIGH_LEVEL_WARNING_THRESHOLD) {
                Text(
                    stringResource(R.string.identity_security_high_target_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(
                onClick = {
                    if (selectedTarget > HIGH_LEVEL_WARNING_THRESHOLD) {
                        confirmHighTarget = true
                    } else {
                        onStart(selectedTarget)
                    }
                },
                enabled = canStart,
                modifier = Modifier.fillMaxWidth(),
            ) {
                IdentityActionLabel(UiIcon.Activity, R.string.identity_security_start)
            }
        }

        if (!state.active && state.status != IdentitySecurityStatus.READY) {
            SecurityOutcomeLine(state)
        }
    }

    if (confirmHighTarget) {
        AlertDialog(
            onDismissRequest = { confirmHighTarget = false },
            title = { Text(stringResource(R.string.identity_security_high_target_title, selectedTarget)) },
            text = { Text(stringResource(R.string.identity_security_high_target_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmHighTarget = false
                        onStart(selectedTarget)
                    },
                    enabled = canStart,
                ) { Text(stringResource(R.string.identity_security_start)) }
            },
            dismissButton = {
                OutlinedButton(onClick = { confirmHighTarget = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun SecurityOutcomeLine(state: IdentitySecurityState) {
    val (text, icon, error) =
        when (state.status) {
            IdentitySecurityStatus.DONE ->
                Triple(stringResource(R.string.identity_security_done, state.currentLevel), UiIcon.Check, false)
            IdentitySecurityStatus.PARTIAL_SAVED ->
                Triple(stringResource(R.string.identity_security_partial_saved, state.currentLevel), UiIcon.Check, false)
            IdentitySecurityStatus.CANCELLED ->
                Triple(stringResource(R.string.identity_security_cancelled), UiIcon.Info, false)
            IdentitySecurityStatus.FAILED -> {
                val res =
                    when (state.failure) {
                        IdentityFailure.BUSY -> R.string.identity_disconnect_first
                        else -> R.string.identity_store_failed
                    }
                Triple(stringResource(res), UiIcon.Info, true)
            }
            else -> return
        }
    val tint = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            io.github.ts3mobile.app.ui.AppIcon(icon, null, Modifier, tint)
            Text(text, style = MaterialTheme.typography.titleSmall, color = tint)
        }
    }
}
