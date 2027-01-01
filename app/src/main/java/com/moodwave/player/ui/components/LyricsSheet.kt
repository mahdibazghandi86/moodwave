package com.moodwave.player.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.FeatureFlags
import com.moodwave.player.model.ExtractionState
import com.moodwave.player.model.ModelState
import com.moodwave.player.model.Track
import com.moodwave.player.model.activeLineIndex
import com.moodwave.player.model.formatLrc
import com.moodwave.player.model.isRtlText
import com.moodwave.player.model.lyricsSourceLabel
import com.moodwave.player.model.resolveLyrics
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import kotlin.math.roundToInt

/**
 * Lyrics sheet opened from the player. Timed lyrics highlight the active line
 * and scroll with playback; plain lyrics show as a readable text block.
 * Persian/Arabic lines use RTL layout with centered alignment.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsSheet(viewModel: PlayerViewModel, track: Track, onDismiss: () -> Unit) {
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val lyricDocs by viewModel.lyricDocs.collectAsStateWithLifecycle()
    val extraction by viewModel.lyricsExtractionStatus.collectAsStateWithLifecycle()
    val modelStatus by viewModel.whisperModelStatus.collectAsStateWithLifecycle()
    val action by viewModel.lyricActionStatus.collectAsStateWithLifecycle()
    val position by viewModel.positionMs.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editingLyrics by remember(track.id) { mutableStateOf(false) }
    var lyricDraft by remember(track.id) { mutableStateOf("") }

    val resolved = remember(lyrics[track.id], lyricDocs[track.id]) {
        resolveLyrics(lyrics[track.id], lyricDocs[track.id])
    }
    LaunchedEffect(track.id) { viewModel.loadLocalLyrics(track) }

    val busyForTrack = extraction.busy && extraction.trackId == track.id
    val anyBusy = extraction.busy

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF1E1E1E),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.title,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (resolved.source.isBlank()) "No lyrics" else lyricsSourceLabel(resolved.source),
                    color = if (resolved.source.isBlank()) TextSecondary else SpotifyGreen,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 12.dp)
                )
                if (FeatureFlags.LYRICS_SHEET_EDITOR && !editingLyrics) {
                    TextButton(onClick = {
                        lyricDraft = formatLrc(resolved.lines)
                        editingLyrics = true
                    }) {
                        Text(
                            text = if (resolved.isEmpty) "Add" else "Edit",
                            color = SpotifyGreen
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            if (FeatureFlags.LYRICS_SHEET_EDITOR && editingLyrics) {
                OutlinedTextField(
                    value = lyricDraft,
                    onValueChange = { lyricDraft = it },
                    placeholder = { Text("Add lyrics for this song…", color = TextSecondary) },
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SpotifyGreen,
                        unfocusedBorderColor = Color(0xFF3E3E3E),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = SpotifyGreen
                    )
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    TextButton(onClick = {
                        viewModel.saveLyrics(track.id, lyricDraft)
                        editingLyrics = false
                    }) {
                        Text("Save lyrics", color = SpotifyGreen)
                    }
                    TextButton(onClick = {
                        lyricDraft = formatLrc(resolved.lines)
                        editingLyrics = false
                    }) {
                        Text("Cancel", color = TextSecondary)
                    }
                }
            } else if (resolved.isEmpty) {
                Text("No lyrics yet", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = if (FeatureFlags.LYRICS_EXTRACTION) {
                        "Search LRCLIB online, or extract lyrics on the phone with Whisper."
                    } else {
                        "Search LRCLIB online, or add lyrics with the Add button."
                    },
                    color = TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(12.dp))
                if (FeatureFlags.LYRICS_EXTRACTION && busyForTrack) {
                    ExtractionProgress(extraction.state, extraction.progress)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { if (extraction.progress > 0f) extraction.progress else 0f },
                        color = SpotifyGreen,
                        trackColor = Color(0xFF3E3E3E),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { viewModel.cancelLyricsExtraction() }) {
                        Text("Cancel", color = TextSecondary)
                    }
                } else {
                    if (FeatureFlags.LYRICS_EXTRACTION && anyBusy) {
                        Text(
                            text = "Another song is being extracted…",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    Button(
                        onClick = { viewModel.searchOnlineLyrics(track) },
                        enabled = !action.busy && (!FeatureFlags.LYRICS_EXTRACTION || !anyBusy),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SpotifyGreen,
                            contentColor = Color.Black
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (action.busy) "Searching LRCLIB…" else "Search online (LRCLIB)") }
                    if (FeatureFlags.LYRICS_EXTRACTION) {
                        Spacer(Modifier.height(8.dp))
                        if (modelStatus.state == ModelState.INSTALLED) {
                            OutlinedButton(
                                onClick = { viewModel.extractLyricsForCurrent() },
                                enabled = !anyBusy && !action.busy,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Extract on phone", color = SpotifyGreen) }
                        } else {
                            Text(
                                text = "Whisper model is not installed. Download it in playback settings to extract lyrics on the phone.",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                    if (action.message.isNotBlank() && !action.busy) {
                        Text(
                            text = action.message,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                    if (FeatureFlags.LYRICS_EXTRACTION && extraction.trackId == track.id &&
                        extraction.state == ExtractionState.ERROR && extraction.message.isNotBlank()
                    ) {
                        Text(
                            text = extraction.message,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            } else {
                if (resolved.synced) {
                    SyncedLyrics(viewModel = viewModel, lines = resolved.lines, position = position)
                } else {
                    PlainLyrics(lines = resolved.lines)
                }
                if (FeatureFlags.LYRICS_EXTRACTION && busyForTrack) {
                    Spacer(Modifier.height(8.dp))
                    ExtractionProgress(extraction.state, extraction.progress)
                    LinearProgressIndicator(
                        progress = { if (extraction.progress > 0f) extraction.progress else 0f },
                        color = SpotifyGreen,
                        trackColor = Color(0xFF3E3E3E),
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(onClick = { viewModel.cancelLyricsExtraction() }) {
                        Text("Cancel", color = TextSecondary)
                    }
                } else if (FeatureFlags.LYRICS_EXTRACTION && extraction.trackId == track.id &&
                    extraction.state == ExtractionState.ERROR && extraction.message.isNotBlank()
                ) {
                    Text(
                        text = extraction.message,
                        color = TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtractionProgress(state: ExtractionState, progress: Float) {
    val text = when (state) {
        ExtractionState.PREPARING -> "Preparing audio…"
        ExtractionState.TRANSCRIBING -> "Transcribing… ${(progress * 100f).roundToInt()}%"
        else -> "Extracting…"
    }
    Text(text = text, color = SpotifyGreen, fontSize = 13.sp)
}

@Composable
private fun SyncedLyrics(
    viewModel: PlayerViewModel,
    lines: List<com.moodwave.player.model.LyricLine>,
    position: Long
) {
    val active = remember(lines, position) { activeLineIndex(lines, position) }
    val listState = rememberLazyListState()
    LaunchedEffect(active, lines) {
        if (active >= 0 && lines.isNotEmpty()) {
            listState.animateScrollToItem(active.coerceIn(0, lines.lastIndex))
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        itemsIndexed(lines) { index, line ->
            val isActive = index == active
            val rtl = isRtlText(line.text)
            val start = line.startMs
            CompositionLocalProvider(
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
                Text(
                    text = line.text,
                    color = when {
                        isActive -> SpotifyGreen
                        active >= 0 -> Color.White.copy(alpha = 0.55f)
                        else -> Color.White.copy(alpha = 0.85f)
                    },
                    fontSize = if (isActive) 20.sp else 17.sp,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    lineHeight = 26.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (start != null) {
                                Modifier.clickable { viewModel.playback.seekTo(start) }
                            } else Modifier
                        )
                        .padding(vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun PlainLyrics(lines: List<com.moodwave.player.model.LyricLine>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        for (line in lines) {
            val rtl = isRtlText(line.text)
            CompositionLocalProvider(
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
                Text(
                    text = line.text,
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 17.sp,
                    lineHeight = 26.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
