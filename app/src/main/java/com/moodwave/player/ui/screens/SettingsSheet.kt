package com.moodwave.player.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.model.EqualizerPresets
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.WaveChip
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(viewModel: PlayerViewModel, onDismiss: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF1E1E1E),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = SpotifyGreen)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Playback settings",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { viewModel.updateSettings { PlaybackSettings() } }) {
                    Text("Reset", color = SpotifyGreen)
                }
            }
            Text(
                text = "Changes apply to the song that is playing right now.",
                color = TextSecondary,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(16.dp))

            // ---------------------------------------------------------- speed
            SettingHeader("Speed", String.format(Locale.US, "%.2fx", settings.speed))
            Slider(
                value = settings.speed,
                onValueChange = { v -> viewModel.updateSettings { it.copy(speed = v) } },
                valueRange = 0.5f..1.5f,
                colors = greenSliderColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.75f, 1.0f, 1.25f, 1.5f).forEach { value ->
                    WaveChip(
                        text = String.format(Locale.US, "%.2fx", value),
                        selected = abs(settings.speed - value) < 0.01f,
                        onClick = { viewModel.updateSettings { it.copy(speed = value) } }
                    )
                }
            }
            Spacer(Modifier.height(20.dp))

            // ---------------------------------------------------------- pitch
            SettingHeader("Pitch", pitchLabel(settings.pitchSemitones))
            Slider(
                value = settings.pitchSemitones,
                onValueChange = { v -> viewModel.updateSettings { it.copy(pitchSemitones = v.roundToInt().toFloat()) } },
                valueRange = -6f..6f,
                steps = 11,
                colors = greenSliderColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-6f, -3f, 0f, 3f, 6f).forEach { value ->
                    WaveChip(
                        text = pitchLabel(value),
                        selected = abs(settings.pitchSemitones - value) < 0.01f,
                        onClick = { viewModel.updateSettings { it.copy(pitchSemitones = value) } }
                    )
                }
            }
            Text(
                text = "Pitch changes the key without changing the speed.",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
            Spacer(Modifier.height(20.dp))

            // ----------------------------------------------------- equalizer
            SettingHeader("Equalizer", settings.preset)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(EqualizerPresets.presets.keys.toList()) { name ->
                    WaveChip(
                        text = name,
                        selected = settings.preset == name,
                        onClick = {
                            val gains = EqualizerPresets.presets[name] ?: listOf(0f, 0f, 0f, 0f, 0f)
                            viewModel.updateSettings { it.withEqGains(gains) }
                        }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            EqualizerPresets.bands.forEachIndexed { index, band ->
                val gain = settings.eqGains.getOrElse(index) { 0f }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(64.dp)) {
                        Text(band.frequency, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(band.name, color = TextSecondary, fontSize = 11.sp)
                    }
                    Slider(
                        value = gain,
                        onValueChange = { v ->
                            viewModel.updateSettings { s ->
                                val gains = s.eqGains.toMutableList()
                                while (gains.size < 5) gains.add(0f)
                                gains[index] = v
                                s.withEqGains(gains)
                            }
                        },
                        valueRange = -12f..12f,
                        colors = greenSliderColors(),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = formatDb(gain),
                        color = Color.White,
                        fontSize = 12.sp,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(52.dp)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            // --------------------------------------------------- extra effects
            SettingHeader("Bass boost", "${(settings.bassBoost * 100f).roundToInt()}%")
            Slider(
                value = settings.bassBoost,
                onValueChange = { v -> viewModel.updateSettings { it.copy(bassBoost = v) } },
                valueRange = 0f..1f,
                colors = greenSliderColors(),
                modifier = Modifier.fillMaxWidth()
            )
            SettingHeader("Virtualizer", "${(settings.virtualizer * 100f).roundToInt()}%")
            Slider(
                value = settings.virtualizer,
                onValueChange = { v -> viewModel.updateSettings { it.copy(virtualizer = v) } },
                valueRange = 0f..1f,
                colors = greenSliderColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "Audio effects use the phone's built-in audio effects. Some phones support only some of them.",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Composable
private fun SettingHeader(title: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Text(value, color = SpotifyGreen, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun greenSliderColors() = SliderDefaults.colors(
    thumbColor = SpotifyGreen,
    activeTrackColor = SpotifyGreen,
    inactiveTrackColor = Color(0xFF3E3E3E)
)

internal fun pitchLabel(semitones: Float): String {
    val value = semitones.roundToInt()
    return when {
        value > 0 -> "+$value st"
        value < 0 -> "$value st"
        else -> "0 st"
    }
}

private fun formatDb(gain: Float): String {
    val rounded = (gain * 10f).roundToInt() / 10f
    val prefix = if (rounded > 0f) "+" else ""
    return String.format(Locale.US, "%s%.1f dB", prefix, rounded)
}

internal fun speedLabel(settings: PlaybackSettings): String {
    val parts = ArrayList<String>()
    if (abs(settings.speed - 1f) > 0.001f) parts.add(String.format(Locale.US, "%.2fx", settings.speed))
    if (abs(settings.pitchSemitones) > 0.001f) parts.add(pitchLabel(settings.pitchSemitones))
    if (settings.eqGains.any { abs(it) > 0.05f } || settings.bassBoost > 0f || settings.virtualizer > 0f) {
        parts.add(if (settings.preset != "Custom") settings.preset else "EQ")
    }
    return parts.joinToString(" · ")
}
