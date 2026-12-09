package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R

@Composable
internal fun StarPromptDialog(
    canSnooze: Boolean,
    onStar: () -> Unit,
    onSnooze: () -> Unit,
    onDismissForever: () -> Unit,
) {
    InputDialog(
        onDismissRequest = if (canSnooze) onSnooze else onDismissForever,
        title = { FeatureTitle(UiIcon.Star, stringResource(R.string.star_prompt_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    stringResource(R.string.star_prompt_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FeatureAction(
                    UiIcon.Star,
                    stringResource(R.string.star_prompt_action_star),
                    onStar,
                    Modifier.fillMaxWidth(),
                    style = FeatureActionStyle.PRIMARY,
                )
            }
        },
        dismissButton = {
            if (canSnooze) {
                FeatureAction(
                    UiIcon.History,
                    stringResource(R.string.star_prompt_action_later),
                    onSnooze,
                )
            }
        },
        confirmButton = {
            FeatureAction(
                UiIcon.Close,
                stringResource(R.string.star_prompt_action_never),
                onDismissForever,
            )
        },
    )
}
