package dev.dokker.monitor

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Dark = darkColorScheme(
    primary = Color(0xFFC9D68A), onPrimary = Color(0xFF20270C),
    secondaryContainer = Color(0xFF3A4427), onSecondaryContainer = Color(0xFFE4EDBE),
    tertiary = Color(0xFFF2B84B), onTertiary = Color(0xFF2E2000),
    tertiaryContainer = Color(0xFF453511), onTertiaryContainer = Color(0xFFFFE1A6),
    error = Color(0xFFFF8A75), onError = Color(0xFF3B0A02),
    background = Color(0xFF12150F), onBackground = Color(0xFFF0F2E6),
    surface = Color(0xFF12150F), onSurface = Color(0xFFF0F2E6),
    surfaceContainer = Color(0xFF1A1E15), surfaceContainerHigh = Color(0xFF20251A),
    surfaceContainerHighest = Color(0xFF2A3022), surfaceContainerLow = Color(0xFF161A12), surfaceVariant = Color(0xFF2A3022), secondary = Color(0xFFC9D68A),
    onSurfaceVariant = Color(0xFFA9B09A), outline = Color(0xFF6F765F), outlineVariant = Color(0xFF343B2A),
)

private val Light = lightColorScheme(
    primary = Color(0xFF4F6020), onPrimary = Color.White,
    secondaryContainer = Color(0xFFDDE6B8), onSecondaryContainer = Color(0xFF2A3410),
    tertiary = Color(0xFF835500), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE3AE), onTertiaryContainer = Color(0xFF3F2900),
    error = Color(0xFFB3261E), onError = Color.White,
    background = Color(0xFFF1F3E9), onBackground = Color(0xFF1B1F14),
    surface = Color(0xFFF1F3E9), onSurface = Color(0xFF1B1F14),
    surfaceContainer = Color(0xFFE8EBDD), surfaceContainerHigh = Color(0xFFFCFDF7),
    surfaceContainerHighest = Color(0xFFDDE1CF), surfaceContainerLow = Color(0xFFEDF0E3), surfaceVariant = Color(0xFFDDE1CF), secondary = Color(0xFF4F6020),
    onSurfaceVariant = Color(0xFF555C47), outline = Color(0xFF7B836B), outlineVariant = Color(0xFFCED4BD),
)

@Composable
fun MonitorTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
