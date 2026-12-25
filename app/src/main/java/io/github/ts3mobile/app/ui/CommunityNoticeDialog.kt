package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R

@Composable
internal fun CommunityNoticeDialog(
    onOpenIssues: () -> Unit,
    onOpenRepository: () -> Unit,
    onDismiss: () -> Unit,
) {
    InputDialog(
        scrollable = false,
        onDismissRequest = onDismiss,
        title = { FeatureTitle(UiIcon.Info, stringResource(R.string.community_notice_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.community_notice_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FeatureAction(
                    UiIcon.Chat,
                    stringResource(R.string.community_notice_action_issues),
                    onOpenIssues,
                    Modifier.fillMaxWidth(),
                    style = FeatureActionStyle.PRIMARY,
                )
                FeatureAction(
                    UiIcon.ExternalLink,
                    stringResource(R.string.community_notice_action_contribute),
                    onOpenRepository,
                    Modifier.fillMaxWidth(),
                    style = FeatureActionStyle.QUIET,
                )
            }
        },
        confirmButton = {
            FeatureAction(
                UiIcon.Check,
                stringResource(R.string.community_notice_action_dismiss),
                onDismiss,
            )
        },
    )
}
