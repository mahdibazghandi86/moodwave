package com.moodwave.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.ui.LibraryFilter
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.SelectableTrackRow
import com.moodwave.player.ui.components.TrackSelectionPanel
import com.moodwave.player.ui.components.WaveChip
import com.moodwave.player.ui.components.formatTime
import com.moodwave.player.ui.components.rememberTrackSelectionState
import com.moodwave.player.ui.theme.AppBackground
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(viewModel: PlayerViewModel, onOpenPlayer: () -> Unit) {
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val lovedIds by viewModel.lovedIds.collectAsStateWithLifecycle()
    val likeCounts by viewModel.likeCounts.collectAsStateWithLifecycle()
    val filter by viewModel.libraryFilter.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    // Long-press selection: shared with the Search screen.
    val selection = rememberTrackSelectionState()
    val selecting = selection.selecting
    val selectedIds = selection.selectedIds
    // Newest songs first.
    val newestFirst: List<com.moodwave.player.model.Track> = remember(tracks) {
        tracks.sortedWith(
            compareByDescending<com.moodwave.player.model.Track> { it.dateAddedSec }
                .thenByDescending { it.dateModifiedSec }
                .thenBy { it.title.lowercase() }
        )
    }
    val shown: List<com.moodwave.player.model.Track> = remember(newestFirst, lovedIds, filter) {
        when (filter) {
            LibraryFilter.ALL -> newestFirst
            LibraryFilter.LIKED -> newestFirst.filter { it.id in lovedIds }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            // Tap outside the list cancels the selection.
            .clickable(enabled = selecting) { selection.clear() }
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Your Library",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (tracks.isNotEmpty()) {
                Text("${tracks.size} songs", color = TextSecondary, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WaveChip(
                text = "All songs",
                selected = filter == LibraryFilter.ALL,
                onClick = { viewModel.libraryFilter.value = LibraryFilter.ALL }
            )
            WaveChip(
                text = "Liked (${lovedIds.size})",
                selected = filter == LibraryFilter.LIKED,
                onClick = { viewModel.libraryFilter.value = LibraryFilter.LIKED }
            )
        }
        Spacer(Modifier.height(8.dp))

        // Pull down at the top of the list to scan the phone for new songs again.
        // The standard refresh indicator stays while the scan is running.
        PullToRefreshBox(
            isRefreshing = loading,
            onRefresh = { viewModel.refresh() },
            modifier = Modifier.weight(1f)
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) {
                    item {
                        Spacer(Modifier.height(24.dp))
                        Text(
                            text = when {
                                tracks.isEmpty() -> "No songs here yet. Allow music access on the Home tab."
                                filter == LibraryFilter.LIKED -> "No liked songs yet. Tap the heart in the player to add one."
                                else -> "No songs here yet."
                            },
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    items(shown, key = { it.id }) { track ->
                    val liked = track.id in lovedIds
                    val selected = track.id in selectedIds
                    val likeBadge: (@Composable () -> Unit)? = if (liked) {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Favorite,
                                    contentDescription = "In favorites",
                                    tint = SpotifyGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = (likeCounts[track.id] ?: 0).toString(),
                                    color = SpotifyGreen,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(start = 3.dp)
                                )
                            }
                        }
                    } else null
                    SelectableTrackRow(
                        track = track,
                        subtitle = "${track.artist} · ${track.album} · ${formatTime(track.durationMs)}",
                        selected = selected,
                        selecting = selecting,
                        isCurrent = currentTrack?.id == track.id,
                        trailing = likeBadge,
                        onSelect = { selection.toggle(track.id) },
                        onOpen = {
                            viewModel.playFromList(shown, track.id)
                            onOpenPlayer()
                        }
                    )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }

        TrackSelectionPanel(
            viewModel = viewModel,
            selection = selection,
            tracks = tracks
        )
    }
}
