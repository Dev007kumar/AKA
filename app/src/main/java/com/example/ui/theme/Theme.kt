package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val StreamHubDarkColorScheme =
    darkColorScheme(
        primary = CoralPrimaryDark,
        onPrimary = Color(0xFF3E0012),
        primaryContainer = CoralContainerDark,
        onPrimaryContainer = Color(0xFFFFD9DF),
        secondary = TealSecondary,
        onSecondary = Color(0xFF003731),
        secondaryContainer = TealContainerDark,
        onSecondaryContainer = Color(0xFF9EF2E5),
        tertiary = AmberTertiary,
        background = DarkBackground,
        onBackground = DarkOnSurface,
        surface = DarkSurface,
        onSurface = DarkOnSurface,
        surfaceVariant = DarkSurfaceContainer,
        onSurfaceVariant = DarkOnSurfaceVariant,
        surfaceContainerLowest = DarkBackground,
        surfaceContainerLow = DarkSurface,
        surfaceContainer = DarkSurfaceContainer,
        surfaceContainerHigh = DarkSurfaceContainerHigh,
        surfaceContainerHighest = Color(0xFF2B3350),
        outline = DarkOutline,
    )

private val StreamHubLightColorScheme =
    lightColorScheme(
        primary = CoralPrimary,
        onPrimary = Color.White,
        primaryContainer = CoralContainerLight,
        onPrimaryContainer = Color(0xFF400011),
        secondary = TealSecondaryLight,
        onSecondary = Color.White,
        secondaryContainer = TealContainerLight,
        onSecondaryContainer = Color(0xFF00201C),
        tertiary = AmberTertiary,
        background = LightBackground,
        onBackground = LightOnSurface,
        surface = LightSurface,
        onSurface = LightOnSurface,
        surfaceVariant = LightSurfaceContainer,
        onSurfaceVariant = LightOnSurfaceVariant,
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = LightBackground,
        surfaceContainer = LightSurfaceContainer,
        surfaceContainerHigh = LightSurfaceContainerHigh,
        surfaceContainerHighest = Color(0xFFD9DFEE),
        outline = LightOutline,
    )

@Composable
fun StreamHubTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme =
        when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> StreamHubDarkColorScheme
            else -> StreamHubLightColorScheme
        }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content,
    )
}
