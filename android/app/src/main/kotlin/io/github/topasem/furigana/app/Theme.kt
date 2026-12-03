package io.github.topasem.furigana.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// The colours of the app icon: navy, white and furigana yellow.
private val Light = lightColorScheme(
    primary = Color(0xFF2E4A66),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5E3F3),
    onPrimaryContainer = Color(0xFF0E1D2B),
    secondary = Color(0xFF7A5C00),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE08A),
    onSecondaryContainer = Color(0xFF261A00),
    tertiary = Color(0xFF4F6F8F),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFAFCBE8),
    onPrimary = Color(0xFF142B40),
    primaryContainer = Color(0xFF2B3A4A),
    onPrimaryContainer = Color(0xFFD5E3F3),
    secondary = Color(0xFFFCD34A),
    onSecondary = Color(0xFF3F2E00),
    secondaryContainer = Color(0xFF5B4500),
    onSecondaryContainer = Color(0xFFFFE08A),
    tertiary = Color(0xFF9DB8D3),
)

@Composable
fun FuriganaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
