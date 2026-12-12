package io.github.ts3mobile.app.appearance

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.app.ui.ServiceLiveMicrophoneHost
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import io.github.ts3mobile.app.ui.theme.applyInitialWindowTheme

class AppearanceActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapAppLocaleContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyInitialWindowTheme()
        val preferences = (application as Ts3MobileApplication).appearance
        setContent {
            ApplicationTheme {
                ServiceLiveMicrophoneHost {
                    val state by preferences.state.collectAsStateWithLifecycle()
                    AppearanceScreen(state, preferences::select, preferences::retry, preferences::reset, ::finish)
                }
            }
        }
    }
}
