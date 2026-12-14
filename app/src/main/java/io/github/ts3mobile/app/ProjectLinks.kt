package io.github.ts3mobile.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import io.github.ts3mobile.app.settings.StarPromptPrefs

internal const val PROJECT_REPOSITORY = "monet4070/ts3-mobile"
internal const val PROJECT_REPOSITORY_URL = "https://github.com/$PROJECT_REPOSITORY"
internal const val PROJECT_ISSUES_URL = "$PROJECT_REPOSITORY_URL/issues"

internal fun openProjectRepository(context: Context) {
    StarPromptPrefs.markRepositoryVisited(context)
    openProjectUrl(context, PROJECT_REPOSITORY_URL)
}

internal fun openProjectIssues(context: Context) {
    openProjectUrl(context, PROJECT_ISSUES_URL)
}

private fun openProjectUrl(
    context: Context,
    url: String,
) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.repository_open_failed, Toast.LENGTH_SHORT).show()
    }
}
