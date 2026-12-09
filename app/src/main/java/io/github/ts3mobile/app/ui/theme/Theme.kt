package io.github.ts3mobile.app.ui.theme

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.Window
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

@Composable
fun Ts3MobileTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val colors = tailSyncColors(darkTheme)

    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                applyWindowTheme(window, view, darkTheme, colors.background.toArgb())
            }
        }
    }

    MaterialTheme(
        colorScheme = colors,
        typography = TailSyncTypography,
        shapes =
            Shapes(
                extraSmall = RoundedCornerShape(4.dp),
                small = RoundedCornerShape(6.dp),
                medium = RoundedCornerShape(10.dp),
                large = RoundedCornerShape(12.dp),
                extraLarge = RoundedCornerShape(16.dp),
            ),
        content = content,
    )
}

internal fun applyWindowTheme(
    window: Window,
    view: View,
    darkTheme: Boolean,
    backgroundArgb: Int = tailSyncColors(darkTheme).background.toArgb(),
) {
    window.setBackgroundDrawable(ColorDrawable(backgroundArgb))
    @Suppress("DEPRECATION")
    window.statusBarColor = backgroundArgb
    @Suppress("DEPRECATION")
    window.navigationBarColor = backgroundArgb
    WindowCompat.getInsetsController(window, view).apply {
        isAppearanceLightStatusBars = !darkTheme
        isAppearanceLightNavigationBars = !darkTheme
    }
}
