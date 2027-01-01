package com.moodwave.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.FeatureFlags
import com.moodwave.player.audio.separation.SeparationState
import com.moodwave.player.model.EqualizerPresets
import com.moodwave.player.model.ExtractionState
import com.moodwave.player.model.ModelState
import com.moodwave.player.model.WhisperLanguage
import com.moodwave.player.model.WhisperModelSize
import com.moodwave.player.model.formatLrc
import com.moodwave.player.model.lyricsSourceLabel
import com.moodwave.player.model.resolveLyrics
import com.moodwave.player.model.whisperLanguageByCode
import com.moodwave.player.model.whisperModelByKey
import com.moodwave.player.model.Mood
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.WaveChip
import com.moodwave.player.ui.theme.AccentColors
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(viewModel: PlayerViewModel, onDismiss: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val vocalModelStatus by viewModel.vocalModelStatus.collectAsStateWithLifecycle()
    val separationStatus by viewModel.separationStatus.collectAsStateWithLifecycle()
    val whisperModelStatus by viewModel.whisperModelStatus.collectAsStateWithLifecycle()
    val extractionStatus by viewModel.lyricsExtractionStatus.collectAsStateWithLifecycle()
    val lyricDocs by viewModel.lyricDocs.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val moodOverrides by viewModel.moodOverrides.collectAsStateWithLifecycle()
    val trackTags by viewModel.trackTags.collectAsStateWithLifecycle()
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val features by viewModel.features.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = currentTrack
    val currentMoodOverride = current?.let { moodOverrides[it.id] }
    val selectedModel = whisperModelByKey(settings.whisperModel)
    val selectedLanguage = whisperLanguageByCode(settings.whisperLanguage)
    var lyricText by remember(current?.id, lyrics, lyricDocs) {
        mutableStateOf(
            current?.let { formatLrc(resolveLyrics(lyrics[it.id], lyricDocs[it.id]).lines) }.orEmpty()
        )
    }
    var tagText by remember(current?.id, trackTags) {
        mutableStateOf(current?.let { trackTags[it.id]?.joinToString(", ") }.orEmpty())
    }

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
                TextButton(onClick = { viewModel.updateSettings { s -> PlaybackSettings(accent = s.accent) } }) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Equalizer", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (settings.eqEnabled) "On · ${settings.preset}" else "Off",
                        color = SpotifyGreen,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Switch(
                    checked = settings.eqEnabled,
                    onCheckedChange = { on -> viewModel.updateSettings { it.copy(eqEnabled = on) } },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = SpotifyGreen,
                        checkedThumbColor = Color.Black
                    )
                )
            }
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(EqualizerPresets.presets.keys.toList() + "Custom") { name ->
                    WaveChip(
                        text = name,
                        selected = settings.preset == name && settings.eqEnabled,
                        onClick = {
                            if (name == "Custom") {
                                viewModel.updateSettings { it.copy(preset = "Custom", eqEnabled = true) }
                            } else {
                                val gains = EqualizerPresets.presets[name] ?: listOf(0f, 0f, 0f, 0f, 0f)
                                viewModel.updateSettings { it.withEqGains(gains) }
                            }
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
                                // Any manual change switches the preset to Custom.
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
            Text(
                text = "Move any band to switch to Custom. Turn the switch on to hear the changes.",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(Modifier.height(16.dp))

            if (FeatureFlags.VOCAL_SEPARATION) {
            // ------------------------------------------------ vocal separation
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Vocal separation", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (settings.vocalSeparationEnabled) "On" else "Off",
                        color = if (settings.vocalSeparationEnabled) SpotifyGreen else TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Switch(
                    checked = settings.vocalSeparationEnabled,
                    onCheckedChange = { on ->
                        viewModel.updateSettings { it.copy(vocalSeparationEnabled = on) }
                    },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = SpotifyGreen,
                        checkedThumbColor = Color.Black
                    )
                )
            }
            if (settings.vocalSeparationEnabled) {
                val installed = vocalModelStatus.state == ModelState.INSTALLED
                when (vocalModelStatus.state) {
                    ModelState.INSTALLED -> {
                        val statusText = when (separationStatus.state) {
                            SeparationState.PREPARING ->
                                if (separationStatus.trackId == null || separationStatus.trackId == current?.id) {
                                    "Preparing current song… ${(separationStatus.progress * 100f).roundToInt()}%"
                                } else {
                                    "Preparing next song… ${(separationStatus.progress * 100f).roundToInt()}%"
                                }
                            SeparationState.ERROR ->
                                "Separation failed: ${separationStatus.message.ifBlank { "engine failed" }}. Playing the original."
                            SeparationState.WAITING -> "Waiting for a song…"
                            else -> "Ready"
                        }
                        Text(
                            text = statusText,
                            color = if (separationStatus.state == SeparationState.ERROR) TextSecondary else SpotifyGreen,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    ModelState.DOWNLOADING -> {
                        Text(
                            text = "Downloading model… ${(vocalModelStatus.progress * 100f).roundToInt()}%",
                            color = SpotifyGreen,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { vocalModelStatus.progress },
                            color = SpotifyGreen,
                            trackColor = Color(0xFF3E3E3E),
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(onClick = { viewModel.cancelVocalModelDownload() }) {
                            Text("Cancel", color = TextSecondary)
                        }
                    }
                    ModelState.VERIFYING -> Text(
                        text = "Checking model…",
                        color = SpotifyGreen,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    ModelState.ERROR -> {
                        Text(
                            text = vocalModelStatus.message.ifBlank { "Download failed" },
                            color = TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = { viewModel.downloadVocalModel() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SpotifyGreen,
                                contentColor = Color.Black
                            )
                        ) { Text("Try again") }
                    }
                    ModelState.NOT_INSTALLED -> {
                        Text(
                            text = "Model not installed · 66.8 MB",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = { viewModel.downloadVocalModel() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SpotifyGreen,
                                contentColor = Color.Black
                            )
                        ) { Text("Download model") }
                    }
                }
                Spacer(Modifier.height(10.dp))
                SettingHeader("Vocal", "${(settings.vocalGain * 100f).roundToInt()}%")
                Slider(
                    value = settings.vocalGain,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(vocalGain = v) } },
                    valueRange = 0f..1f,
                    enabled = installed,
                    colors = greenSliderColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                SettingHeader("Music", "${(settings.musicGain * 100f).roundToInt()}%")
                Slider(
                    value = settings.musicGain,
                    onValueChange = { v -> viewModel.updateSettings { it.copy(musicGain = v) } },
                    valueRange = 0f..1f,
                    enabled = installed,
                    colors = greenSliderColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "When on, the current song is separated on the phone. Sliders apply to the prepared song. With the switch off, playback is the original file.",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Text(
                text = "Model: UVR-MDX-NET-Voc_FT (Anjok07 & aufr33, MIT) · MDX-Net (KUIELab, MIT) · ONNX Runtime (MIT). The model is downloaded once from the internet and then works offline.",
                color = TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
            }
            Spacer(Modifier.height(20.dp))

            if (FeatureFlags.LYRICS_EXTRACTION) {
            // ------------------------------------------------------------ lyrics
            Text("Lyrics", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            val lyricSource = current?.let {
                resolveLyrics(lyrics[it.id], lyricDocs[it.id]).source
            }.orEmpty()
            Text(
                text = when {
                    current == null -> "Play a song to extract its lyrics."
                    lyricSource.isBlank() -> "No lyrics saved for this song yet."
                    else -> "Current source: ${lyricsSourceLabel(lyricSource)}"
                },
                color = if (lyricSource.isNotBlank()) SpotifyGreen else TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text("Whisper model", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(WhisperModelSize.entries.toList()) { model ->
                    WaveChip(
                        text = "${model.displayName} · ${model.sizeLabel}",
                        selected = selectedModel == model,
                        onClick = { viewModel.updateSettings { it.copy(whisperModel = model.key) } }
                    )
                }
            }
            Text(
                text = "${selectedModel.note}. Downloaded once and works offline. VAD removes silence and music.",
                color = TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(Modifier.height(8.dp))
            Text("Lyrics language", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WhisperLanguage.entries.forEach { language ->
                    WaveChip(
                        text = language.displayName,
                        selected = selectedLanguage == language,
                        onClick = { viewModel.updateSettings { it.copy(whisperLanguage = language.code) } }
                    )
                }
            }
            Text(
                text = "Whisper uses this language instead of auto-detection, which is unreliable on singing.",
                color = TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(Modifier.height(8.dp))
            when (whisperModelStatus.state) {
                ModelState.INSTALLED -> Text(
                    text = "Whisper model ready (${selectedModel.displayName}, multilingual)",
                    color = SpotifyGreen,
                    fontSize = 13.sp
                )
                ModelState.DOWNLOADING -> {
                    Text(
                        text = "Downloading Whisper model (${selectedModel.displayName})… ${(whisperModelStatus.progress * 100f).roundToInt()}%",
                        color = SpotifyGreen,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { whisperModelStatus.progress },
                        color = SpotifyGreen,
                        trackColor = Color(0xFF3E3E3E),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { viewModel.cancelWhisperModelDownload() }) {
                        Text("Cancel", color = TextSecondary)
                    }
                }
                ModelState.VERIFYING -> Text(
                    text = "Checking Whisper model…",
                    color = SpotifyGreen,
                    fontSize = 13.sp
                )
                ModelState.ERROR -> {
                    Text(
                        text = whisperModelStatus.message.ifBlank { "Download failed" },
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = { viewModel.downloadWhisperModel() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SpotifyGreen,
                            contentColor = Color.Black
                        )
                    ) { Text("Try again") }
                }
                ModelState.NOT_INSTALLED -> {
                    Text(
                        text = "Model not installed · ${selectedModel.displayName} · ${selectedModel.sizeLabel}",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = { viewModel.downloadWhisperModel() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SpotifyGreen,
                            contentColor = Color.Black
                        )
                    ) { Text("Download model (${selectedModel.sizeLabel})") }
                }
            }
            if (current != null) {
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.extractLyricsForCurrent() },
                    enabled = whisperModelStatus.state == ModelState.INSTALLED && !extractionStatus.busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SpotifyGreen,
                        contentColor = Color.Black
                    )
                ) { Text("Extract lyrics for current song") }
                if (extractionStatus.busy) {
                    val progress = extractionStatus.progress
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = when (extractionStatus.state) {
                            ExtractionState.PREPARING -> "Preparing audio…"
                            else -> "Transcribing… ${(progress * 100f).roundToInt()}%"
                        },
                        color = SpotifyGreen,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { if (progress > 0f) progress else 0f },
                        color = SpotifyGreen,
                        trackColor = Color(0xFF3E3E3E),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { viewModel.cancelLyricsExtraction() }) {
                        Text("Cancel", color = TextSecondary)
                    }
                } else if (extractionStatus.trackId == current.id &&
                    extractionStatus.state == ExtractionState.ERROR && extractionStatus.message.isNotBlank()
                ) {
                    Text(
                        text = extractionStatus.message,
                        color = TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                } else if (extractionStatus.trackId == current.id && extractionStatus.state == ExtractionState.DONE) {
                    Text(
                        text = extractionStatus.message.ifBlank { "Lyrics saved" },
                        color = SpotifyGreen,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (whisperModelStatus.state != ModelState.INSTALLED) {
                    Text(
                        text = "Download the Whisper model to enable extraction.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                Text(
                    text = "Whisper (${selectedModel.displayName}, multilingual) runs on the phone and works offline. A cached vocal stem is used when available; otherwise the song's original audio. VAD removes silence, long songs are split into chunks, and repeated or empty lines are removed. Extraction runs one song at a time.",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            }
            Spacer(Modifier.height(16.dp))

            // --------------------------------------------------------- volume
            SettingHeader("Volume", "${(settings.volume * 100f).roundToInt()}%")
            Slider(
                value = settings.volume,
                onValueChange = { v -> viewModel.updateSettings { it.copy(volume = v) } },
                valueRange = 0f..2f,
                colors = greenSliderColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1.0f to "100%", 1.5f to "150%", 2.0f to "200%").forEach { (value, label) ->
                    WaveChip(
                        text = label,
                        selected = abs(settings.volume - value) < 0.01f,
                        onClick = { viewModel.updateSettings { it.copy(volume = value) } }
                    )
                }
            }
            Text(
                text = "Above 100% uses the phone's loudness booster with a limiter. Some phones support it only partly.",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
            Spacer(Modifier.height(16.dp))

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
            Spacer(Modifier.height(20.dp))

            // --------------------------------------------------------- theme
            SettingHeader("Theme color", AccentColors[settings.accent]?.first ?: "Green")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AccentColors.forEach { (key, value) ->
                    val (_, color) = value
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(color)
                            .clickable { viewModel.updateSettings { it.copy(accent = key) } },
                        contentAlignment = Alignment.Center
                    ) {
                        if (settings.accent == key) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))

            // -------------------------------------------------- song details
            if (current != null) {
                Text(
                    text = "Song: ${current.title}",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                Text("Mood analysis", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                val sound = features[current.id]
                Text(
                    text = if (sound != null && sound.analyzed && sound.hasModelScores) {
                        "Energy ${sound.energyScore} · Calm ${sound.calmScore} · ${sound.moodLabel}"
                    } else {
                        "In the analysis queue…"
                    },
                    color = SpotifyGreen,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
                )
                Spacer(Modifier.height(4.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        WaveChip(
                            text = "Auto",
                            selected = currentMoodOverride == null,
                            onClick = { viewModel.setMoodOverride(current.id, null) }
                        )
                    }
                    items(Mood.entries.toList()) { mood ->
                        WaveChip(
                            text = mood.label,
                            selected = currentMoodOverride == mood.name,
                            onClick = { viewModel.setMoodOverride(current.id, mood) }
                        )
                    }
                }
                Text(
                    text = "Wrong mood? Pick the right one here.",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(14.dp))
                Text("Tags", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = viewModel.tagsOf(current).joinToString(" · "),
                    color = SpotifyGreen,
                    fontSize = 13.sp
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = tagText,
                    onValueChange = { tagText = it },
                    placeholder = { Text("Add tags, for example Rap, Pop", color = TextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SpotifyGreen,
                        unfocusedBorderColor = Color(0xFF3E3E3E),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = SpotifyGreen
                    )
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    TextButton(onClick = { viewModel.setTrackTags(current.id, tagText) }) {
                        Text("Save tags", color = SpotifyGreen)
                    }
                    TextButton(onClick = {
                        tagText = ""
                        viewModel.setTrackTags(current.id, "")
                    }) {
                        Text("Clear", color = TextSecondary)
                    }
                }
                Text(
                    text = "A song can have several tags, for example Balanced + Rap. The smart mix uses all of them.",
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Spacer(Modifier.height(14.dp))
                Text("Lyrics", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = lyricText,
                    onValueChange = { lyricText = it },
                    placeholder = { Text("Add lyrics for this song…", color = TextSecondary) },
                    modifier = Modifier.fillMaxWidth().height(140.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SpotifyGreen,
                        unfocusedBorderColor = Color(0xFF3E3E3E),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = SpotifyGreen
                    )
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    TextButton(onClick = { viewModel.saveLyrics(current.id, lyricText) }) {
                        Text("Save lyrics", color = SpotifyGreen)
                    }
                    TextButton(onClick = {
                        lyricText = ""
                        viewModel.clearLyrics(current.id)
                    }) {
                        Text("Clear", color = TextSecondary)
                    }
                }
            }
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
    if (settings.eqEnabled && (settings.eqGains.any { abs(it) > 0.05f } || settings.bassBoost > 0f || settings.virtualizer > 0f)) {
        parts.add(if (settings.preset != "Custom") settings.preset else "EQ")
    }
    return parts.joinToString(" · ")
}
