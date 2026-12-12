package io.github.ts3mobile.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Warm paper and terracotta, following TailSync's Canvas palette. No dynamic colors.
internal fun tailSyncColors(dark: Boolean) = if (dark) DarkColors else LightColors

private val LightColors =
    lightColorScheme(
        primary = Color(0xFFB94D2B), onPrimary = Color(0xFFFFFDF7),
        primaryContainer = Color(0xFFF7E6DC), onPrimaryContainer = Color(0xFFA84023),
        secondary = Color(0xFF71665E), onSecondary = Color(0xFFFFFDF7),
        secondaryContainer = Color(0xFFEFE8D8), onSecondaryContainer = Color(0xFF4B4235),
        tertiary = Color(0xFF8D4F1A), onTertiary = Color(0xFFFFFDF7),
        tertiaryContainer = Color(0xFFF3E3CB), onTertiaryContainer = Color(0xFF754018),
        background = Color(0xFFFCF9F3), onBackground = Color(0xFF292520),
        surface = Color(0xFFFFFCF8), onSurface = Color(0xFF292520),
        surfaceVariant = Color(0xFFEFE9DC), onSurfaceVariant = Color(0xFF71665E),
        // Material 3 menus/dialogs use these roles instead of surface.
        surfaceDim = Color(0xFFE7DFCF), surfaceBright = Color(0xFFFFFCF8),
        surfaceContainerLowest = Color(0xFFFFFCF8), surfaceContainerLow = Color(0xFFFBF7EE),
        surfaceContainer = Color(0xFFFFFAF0), surfaceContainerHigh = Color(0xFFF8F1E4),
        surfaceContainerHighest = Color(0xFFEEE5D5),
        inverseSurface = Color(0xFF393127), inverseOnSurface = Color(0xFFF5EFE3), inversePrimary = Color(0xFFF2AB8A),
        outline = Color(0xFF847967), outlineVariant = Color(0xFFE3D9C6),
        surfaceTint = Color.Transparent,
        error = Color(0xFFA02D2E), onError = Color(0xFFFFFDF7),
        errorContainer = Color(0xFFF8E2DB), onErrorContainer = Color(0xFF8D2E27),
    )

private val DarkColors =
    darkColorScheme(
        primary = Color(0xFFF19B74), onPrimary = Color(0xFF291B15),
        primaryContainer = Color(0xFF473327), onPrimaryContainer = Color(0xFFF2AB8A),
        secondary = Color(0xFFBFB3A8), onSecondary = Color(0xFF221F1C),
        secondaryContainer = Color(0xFF413A32), onSecondaryContainer = Color(0xFFEEE4D0),
        tertiary = Color(0xFFE2A26C), onTertiary = Color(0xFF38230E),
        tertiaryContainer = Color(0xFF493423), onTertiaryContainer = Color(0xFFEFC093),
        background = Color(0xFF221F1C), onBackground = Color(0xFFF5EFE7),
        surface = Color(0xFF2B2723), onSurface = Color(0xFFF5EFE7),
        surfaceVariant = Color(0xFF413A32), onSurfaceVariant = Color(0xFFBFB3A8),
        surfaceDim = Color(0xFF221F1C), surfaceBright = Color(0xFF443C30),
        surfaceContainerLowest = Color(0xFF17140F), surfaceContainerLow = Color(0xFF242019),
        surfaceContainer = Color(0xFF2C261D), surfaceContainerHigh = Color(0xFF352E23),
        surfaceContainerHighest = Color(0xFF403729),
        inverseSurface = Color(0xFFF5EFE7), inverseOnSurface = Color(0xFF413A32), inversePrimary = Color(0xFFA84023),
        outline = Color(0xFF9D937F), outlineVariant = Color(0xFF50463B),
        surfaceTint = Color.Transparent,
        error = Color(0xFFFFAAA3), onError = Color(0xFF3E1710),
        errorContainer = Color(0xFF4C2B23), onErrorContainer = Color(0xFFF6B0A1),
    )
