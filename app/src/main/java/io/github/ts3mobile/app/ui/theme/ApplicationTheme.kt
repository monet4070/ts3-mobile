package io.github.ts3mobile.app.ui.theme

import android.app.Activity
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.Ts3MobileApplication

internal fun Activity.applyInitialWindowTheme() {
    val application = applicationContext as? Ts3MobileApplication ?: return
    val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val darkTheme = application.appearance.state.value.mode.isDark(systemDark)
    applyWindowTheme(window, window.decorView, darkTheme)
}

@Composable
internal fun ApplicationTheme(content: @Composable () -> Unit) {
    val application = LocalContext.current.applicationContext as Ts3MobileApplication
    val preference by application.appearance.state.collectAsStateWithLifecycle()
    Ts3MobileTheme(darkTheme = preference.mode.isDark(isSystemInDarkTheme()), content = content)
}
