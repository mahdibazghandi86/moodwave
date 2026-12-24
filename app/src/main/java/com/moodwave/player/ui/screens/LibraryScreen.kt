package com.moodwave.player.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.model.Track
import com.moodwave.player.ui.LibraryFilter
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.TrackSharer
import com.moodwave.player.ui.components.TrackRow
import com.moodwave.player.ui.components.WaveChip
import com.moodwave.player.ui.components.formatTime
import com.moodwave.player.ui.theme.AppBackground
import com.moodwave.player.ui.theme.AppSurfaceHigh
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(viewModel: PlayerViewModel, onOpenPlayer: () -> Unit) {
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val lovedIds by viewModel.lovedIds.collectAsStateWithLifecycle()
    val likeCounts by viewModel.likeCounts.collectAsStateWithLifecycle()
    val filter by viewModel.libraryFilter.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    // Long-press selection: selected songs get a highlight and a check.
    var selectedIds by remember { mutableStateOf(setOf<Long>()) }
    val selecting = selectedIds.isNotEmpty()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var editTrackId by remember { mutableStateOf<Long?>(null) }
    var showBatchEdit by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(enabled = selecting) { selectedIds = emptySet() }
    // Newest songs first.
    val newestFirst: List<Track> = remember(tracks) {
        tracks.sortedWith(
            compareByDescending<Track> { it.dateAddedSec }
                .thenByDescending { it.dateModifiedSec }
                .thenBy { it.title.lowercase() }
        )
    }
    val shown: List<Track> = remember(newestFirst, lovedIds, filter) {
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
            .clickable(enabled = selecting) { selectedIds = emptySet() }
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

        if (shown.isEmpty()) {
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
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.id }) { track ->
                    val liked = track.id in lovedIds
                    val selected = track.id in selectedIds
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) SpotifyGreen.copy(alpha = 0.18f) else Color.Transparent)
                    ) {
                        TrackRow(
                            track = track,
                            subtitle = "${track.artist} · ${track.album} · ${formatTime(track.durationMs)}",
                            isCurrent = currentTrack?.id == track.id,
                            trailing = when {
                                selected -> {{
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = SpotifyGreen,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }}
                                liked -> {{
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
                                }}
                                else -> null
                            },
                            onLongClick = {
                                if (!selecting) selectedIds = setOf(track.id)
                            }
                        ) {
                            if (selecting) {
                                selectedIds = if (selected) selectedIds - track.id else selectedIds + track.id
                            } else {
                                viewModel.playFromList(shown, track.id)
                                onOpenPlayer()
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }

        if (selecting) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AppSurfaceHigh)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        if (selectedIds.size == 1) editTrackId = selectedIds.single() else showBatchEdit = true
                    },
                    enabled = selectedIds.isNotEmpty(),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.padding(horizontal = 2.dp))
                    Text("Edit", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.padding(horizontal = 4.dp))
                OutlinedButton(
                    onClick = {
                        val targets = tracks.filter { it.id in selectedIds }
                        scope.launch {
                            val prep = withContext(Dispatchers.IO) {
                                runCatching { TrackSharer.prepare(context, targets) }
                                    .getOrElse { com.moodwave.player.ui.SharePrep(null, targets.size, 0) }
                            }
                            if (prep.found == 0) {
                                android.widget.Toast.makeText(
                                    context,
                                    "Song file is not available",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                val started = TrackSharer.launch(context, prep)
                                if (!started) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "No app can share this file",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    if (prep.found < prep.requested) {
                                        val missing = prep.requested - prep.found
                                        android.widget.Toast.makeText(
                                            context,
                                            if (missing == 1) "1 song file is not available"
                                            else "$missing song files are not available",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                    selectedIds = emptySet()
                                }
                            }
                        }
                    },
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.padding(horizontal = 2.dp))
                    Text("Share", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.padding(horizontal = 4.dp))
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, Color(0xFFF87171)),
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171))
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.padding(horizontal = 2.dp))
                    Text("Delete", fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showDeleteConfirm) {
        val count = selectedIds.size
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = Color(0xFF1E1E1E),
            title = { Text("Remove songs?", color = Color.White) },
            text = {
                Text(
                    text = "Remove $count ${if (count == 1) "song" else "songs"} from the library? The audio files stay on your phone.",
                    color = TextSecondary,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteSongs(selectedIds)
                        selectedIds = emptySet()
                        showDeleteConfirm = false
                    }
                ) {
                    Text("Delete", color = Color(0xFFF87171), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = SpotifyGreen)
                }
            }
        )
    }

    val editTrack = editTrackId?.let { id -> tracks.firstOrNull { it.id == id } }
    if (editTrack != null) {
        EditTrackSheet(
            viewModel = viewModel,
            track = editTrack,
            onDismiss = { editTrackId = null }
        )
    }

    if (showBatchEdit && selectedIds.size > 1) {
        BatchEditSheet(
            viewModel = viewModel,
            selectedIds = selectedIds,
            onDismiss = { showBatchEdit = false },
            onSaved = { selectedIds = emptySet() }
        )
    }
}
