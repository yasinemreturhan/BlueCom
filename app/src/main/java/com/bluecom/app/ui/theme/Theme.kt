package com.bluecom.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Chat-app palette: teal header, green accent, near-black dark surfaces. */
object BlueComColors {
    val Teal = Color(0xFF008069)
    val Green = Color(0xFF00A884)
    val BubbleLight = Color(0xFFD9FDD3)
    val BubbleDark = Color(0xFF005C4B)
    val DarkBackground = Color(0xFF111B21)
    val DarkBar = Color(0xFF1F2C34)
    val CallBackground = Color(0xFF0B141A)
    val CallBar = Color(0xFF1F2C34)
    val Danger = Color(0xFFEA0038)
    val Amber = Color(0xFFF5A623)
}

private val LightColors = lightColorScheme(
    primary = BlueComColors.Teal,
    onPrimary = Color.White,
    primaryContainer = BlueComColors.BubbleLight,
    onPrimaryContainer = Color(0xFF0B3D2E),
    secondary = BlueComColors.Green,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7FCE3),
    onSecondaryContainer = Color(0xFF0B3D2E),
    tertiary = BlueComColors.Amber,
    onTertiary = Color.White,
    background = Color.White,
    onBackground = Color(0xFF111B21),
    surface = Color.White,
    onSurface = Color(0xFF111B21),
    surfaceVariant = Color(0xFFF0F2F5),
    onSurfaceVariant = Color(0xFF667781),
    surfaceContainer = Color(0xFFF7F8FA),
    surfaceContainerHigh = Color(0xFFF0F2F5),
    surfaceContainerHighest = Color(0xFFF0F2F5),
    surfaceContainerLow = Color(0xFFF7F8FA),
    outline = Color(0xFF8696A0),
    outlineVariant = Color(0xFFE9EDEF),
    error = BlueComColors.Danger,
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = BlueComColors.Green,
    onPrimary = BlueComColors.DarkBackground,
    primaryContainer = BlueComColors.BubbleDark,
    onPrimaryContainer = Color(0xFFE9EDEF),
    secondary = Color(0xFF21C063),
    onSecondary = BlueComColors.DarkBackground,
    secondaryContainer = Color(0xFF103529),
    onSecondaryContainer = Color(0xFFD9FDD3),
    tertiary = BlueComColors.Amber,
    onTertiary = BlueComColors.DarkBackground,
    background = BlueComColors.DarkBackground,
    onBackground = Color(0xFFE9EDEF),
    surface = BlueComColors.DarkBackground,
    onSurface = Color(0xFFE9EDEF),
    surfaceVariant = Color(0xFF202C33),
    onSurfaceVariant = Color(0xFF8696A0),
    surfaceContainer = Color(0xFF182229),
    surfaceContainerHigh = Color(0xFF202C33),
    surfaceContainerHighest = Color(0xFF202C33),
    surfaceContainerLow = Color(0xFF182229),
    outline = Color(0xFF667781),
    outlineVariant = Color(0xFF233138),
    error = Color(0xFFF15C6D),
    onError = BlueComColors.DarkBackground,
)

@Composable
fun BlueComTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, typography = BlueComTypography, content = content)
}

/** Teal bar with white content in light mode, charcoal bar in dark mode. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun blueComTopBarColors(): TopAppBarColors {
    val dark = isSystemInDarkTheme()
    val container = if (dark) BlueComColors.DarkBar else BlueComColors.Teal
    val content = if (dark) Color(0xFFE9EDEF) else Color.White
    return TopAppBarDefaults.topAppBarColors(
        containerColor = container,
        scrolledContainerColor = container,
        titleContentColor = content,
        navigationIconContentColor = content,
        actionIconContentColor = content,
    )
}

/** Always-dark scheme for the in-call screen. */
@Composable
fun CallTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, typography = BlueComTypography, content = content)
}
