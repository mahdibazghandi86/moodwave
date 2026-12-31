package com.moodwave.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.model.Mood
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.SelectableTrackRow
import com.moodwave.player.ui.components.TrackSelectionPanel
import com.moodwave.player.ui.components.WaveChip
import com.moodwave.player.ui.components.rememberTrackSelectionState
import com.moodwave.player.ui.theme.AppBackground
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import com.moodwave.player.ui.theme.moodGradient

private data class MoodCard(val mood: Mood, val title: String, val subtitle: String)

private val moodCards = listOf(
    MoodCard(Mood.SAD, "Sad", "Slow and heavy"),
    MoodCard(Mood.MELANCHOLIC, "Melancholic", "Bittersweet"),
    MoodCard(Mood.CALM, "Calm", "Soft and quiet"),
    MoodCard(Mood.BALANCED, "Balanced", "In between"),
    MoodCard(Mood.UPLIFTING, "Uplifting", "Bright and warm"),
    MoodCard(Mood.ENERGETIC, "Energetic", "Fast and loud")
)

@Composable
fun SearchScreen(viewModel: PlayerViewModel, onOpenPlayer: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var mood by remember { mutableStateOf<Mood?>(null) }
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val features by viewModel.features.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val results = remember(query, mood, tracks, features) { viewModel.search(query, mood) }
    // Long-press selection: same bar and sheets as Your Library.
    val selection = rememberTrackSelectionState()
    val selecting = selection.selecting
    val selectedIds = selection.selectedIds

    // A new search starts with a clean selection.
    LaunchedEffect(query, mood) { selection.clear() }

    // After a delete or an edit the results change; drop songs that are gone.
    LaunchedEffect(results) { selection.retainExisting(results) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            // Tap outside the results cancels the selection.
            .clickable(enabled = selecting) { selection.clear() }
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        Text("Search", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        TextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("What do you want to listen to?", color = Color(0xFF8A8A8A), fontSize = 15.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = Color(0xFF8A8A8A)) },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color(0xFF2A2A2A),
                unfocusedContainerColor = Color(0xFF2A2A2A),
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = SpotifyGreen
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                WaveChip(text = "All moods", selected = mood == null, onClick = { mood = null })
            }
            items(Mood.entries.toList()) { m ->
                WaveChip(
                    text = m.label,
                    selected = mood == m,
                    onClick = { mood = if (mood == m) null else m }
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        if (query.isBlank() && mood == null) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Text("Browse all", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                moodCards.chunked(2).forEach { rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowItems.forEach { card ->
                            MoodCardView(
                                card = card,
                                modifier = Modifier.weight(1f).height(92.dp),
                                onClick = { mood = card.mood }
                            )
                        }
                        if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        } else {
            val label = when {
                results.isEmpty() -> "No songs found"
                mood != null -> "${results.size} songs · ${mood?.label} mood"
                else -> "${results.size} songs"
            }
            Text(label, color = TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(results, key = { it.id }) { track ->
                    SelectableTrackRow(
                        track = track,
                        subtitle = "${track.artist} · ${viewModel.tagsOf(track).joinToString(" · ")}",
                        selected = track.id in selectedIds,
                        selecting = selecting,
                        isCurrent = currentTrack?.id == track.id,
                        onSelect = { selection.toggle(track.id) },
                        onOpen = {
                            viewModel.playFromList(results, track.id)
                            onOpenPlayer()
                        }
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
            TrackSelectionPanel(
                viewModel = viewModel,
                selection = selection,
                tracks = results
            )
        }
    }
}

@Composable
private fun MoodCardView(card: MoodCard, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = moodGradient(card.mood)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.linearGradient(listOf(colors[0], colors[1])))
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Column(modifier = Modifier.align(Alignment.TopStart)) {
            Text(card.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(card.subtitle, color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
        }
    }
}
