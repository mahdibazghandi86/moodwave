package com.moodwave.player.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.moodwave.player.model.Mood

/** Accent colors the user can pick from settings. */
val AccentColors: Map<String, Pair<String, Color>> = linkedMapOf(
    "green" to ("Green" to Color(0xFF1DB954)),
    "blue" to ("Blue" to Color(0xFF3B82F6)),
    "purple" to ("Purple" to Color(0xFF8E2DE2)),
    "red" to ("Red" to Color(0xFFE5484D)),
    "orange" to ("Orange" to Color(0xFFF97316)),
    "pink" to ("Pink" to Color(0xFFEC4899))
)

/** Current accent color. Set from the theme setting before composition. */
var SpotifyGreen: Color = AccentColors.getValue("green").second
val AppBackground = Color(0xFF121212)
val AppSurface = Color(0xFF1E1E1E)
val AppSurfaceHigh = Color(0xFF282828)
val TextSecondary = Color(0xFFB3B3B3)

private val WaveColors = darkColorScheme(
    primary = SpotifyGreen,
    onPrimary = Color(0xFF00130A),
    primaryContainer = Color(0xFF0E5A28),
    onPrimaryContainer = Color(0xFFD6FFE0),
    secondary = TextSecondary,
    onSecondary = Color(0xFF121212),
    background = AppBackground,
    onBackground = Color(0xFFFFFFFF),
    surface = AppBackground,
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = AppSurfaceHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = AppSurface,
    surfaceContainerHigh = AppSurfaceHigh,
    surfaceContainerLow = Color(0xFF181818),
    outline = Color(0xFF727272)
)

@Composable
fun MoodwaveTheme(accent: String = "green", content: @Composable () -> Unit) {
    val color = AccentColors[accent]?.second ?: AccentColors.getValue("green").second
    SpotifyGreen = color
    val scheme = WaveColors.copy(primary = color)
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Top-to-bottom gradient for the now playing screen, one palette per mood. */
fun moodGradient(mood: Mood): List<Color> = when (mood) {
    Mood.SAD -> listOf(Color(0xFF1B3A6B), Color(0xFF16274A), AppBackground)
    Mood.MELANCHOLIC -> listOf(Color(0xFF4B2E6B), Color(0xFF2A1B40), AppBackground)
    Mood.CALM -> listOf(Color(0xFF14524F), Color(0xFF0D3331), AppBackground)
    Mood.BALANCED -> listOf(Color(0xFF1F4D3A), Color(0xFF143126), AppBackground)
    Mood.UPLIFTING -> listOf(Color(0xFFB05A1B), Color(0xFF5A2B1E), AppBackground)
    Mood.ENERGETIC -> listOf(Color(0xFFB3261E), Color(0xFF5A1A18), AppBackground)
}
