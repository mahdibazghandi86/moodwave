package com.moodwave.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import com.moodwave.player.model.Track
import com.moodwave.player.ui.LibraryFilter
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.TrackRow
import com.moodwave.player.ui.components.WaveChip
import com.moodwave.player.ui.components.formatTime
import com.moodwave.player.ui.theme.AppBackground
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary

@Composable
fun LibraryScreen(viewModel: PlayerViewModel, onOpenPlayer: () -> Unit) {
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val likedIds by viewModel.likedIds.collectAsStateWithLifecycle()
    val lovedIds by viewModel.lovedIds.collectAsStateWithLifecycle()
    val filter by viewModel.libraryFilter.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    // Newest songs first.
    val newestFirst: List<Track> = remember(tracks) {
        tracks.sortedWith(
            compareByDescending<Track> { it.dateAddedSec }
                .thenByDescending { it.dateModifiedSec }
                .thenBy { it.title.lowercase() }
        )
    }
    val shown: List<Track> = remember(newestFirst, likedIds, lovedIds, filter) {
        when (filter) {
            LibraryFilter.ALL -> newestFirst
            LibraryFilter.LOVED -> newestFirst.filter { it.id in lovedIds }
            LibraryFilter.LIKED -> newestFirst.filter { it.id in likedIds }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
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
                text = "Love (${lovedIds.size})",
                selected = filter == LibraryFilter.LOVED,
                onClick = { viewModel.libraryFilter.value = LibraryFilter.LOVED }
            )
            WaveChip(
                text = "Liked (${likedIds.size})",
                selected = filter == LibraryFilter.LIKED,
                onClick = { viewModel.libraryFilter.value = LibraryFilter.LIKED }
            )
        }
        Spacer(Modifier.height(8.dp))

        if (shown.isEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text(
                text = when {
                    tracks.isEmpty() -> "No songs here yet. Allow music access on the Home tab."
                    filter == LibraryFilter.LOVED -> "No loved songs yet. Tap the heart on a song to love it."
                    filter == LibraryFilter.LIKED -> "No temporary likes yet. Tap the thumb-up on a song to like it for 7 days."
                    else -> "No songs here yet."
                },
                color = TextSecondary,
                fontSize = 13.sp
            )
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.id }) { track ->
                    val loved = track.id in lovedIds
                    val liked = track.id in likedIds
                    TrackRow(
                        track = track,
                        subtitle = "${track.artist} · ${track.album} · ${formatTime(track.durationMs)}",
                        isCurrent = currentTrack?.id == track.id,
                        trailing = when {
                            loved -> {
                                {
                                    Icon(
                                        imageVector = Icons.Default.Favorite,
                                        contentDescription = "Loved",
                                        tint = SpotifyGreen,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            liked -> {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.FavoriteBorder,
                                        contentDescription = "Temporarily liked",
                                        tint = TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            else -> null
                        }
                    ) {
                        viewModel.playFromList(shown, track.id)
                        onOpenPlayer()
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}
