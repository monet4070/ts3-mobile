package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R

@Composable
internal fun FeatureHelpScreen(
    snackbar: SnackbarHostState,
    onTopicSelected: (GuideStep) -> Unit,
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val normalized = query.trim().lowercase()

    SettingsPage(R.string.guide_help, onBack, snackbar) {
        OutlinedTextField(
            value = query,
            onValueChange = { if (it.length <= 120) query = it },
            placeholder = { Text(stringResource(R.string.guide_search_placeholder)) },
            leadingIcon = { AppIcon(UiIcon.Search, null, Modifier.size(18.dp)) },
            trailingIcon =
                if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            AppIcon(UiIcon.Close, stringResource(R.string.action_close), Modifier.size(16.dp))
                        }
                    }
                } else {
                    null
                },
            singleLine = true,
            colors = connectionFieldColors(),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        )

        var anyMatched = false
        GuideCategory.entries.forEach { category ->
            val items =
                guideTopics.filter { topic ->
                    val matchesQuery =
                        normalized.isEmpty() ||
                            context.getString(topic.title).lowercase().contains(normalized) ||
                            context.getString(topic.description).lowercase().contains(normalized)
                    topic.category == category && matchesQuery
                }
            if (items.isNotEmpty()) {
                anyMatched = true
                SettingsActionGroup(
                    items.map { topic ->
                        SettingsAction(
                            title = topic.title,
                            icon = topic.icon,
                            detail = topic.description,
                        ) { onTopicSelected(topic) }
                    },
                    category.title,
                )
            }
        }
        if (!anyMatched) {
            FeatureNotice(UiIcon.Search, stringResource(R.string.guide_search_empty))
        }
    }
}
