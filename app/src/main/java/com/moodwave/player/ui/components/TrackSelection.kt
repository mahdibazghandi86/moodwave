package com.moodwave.player.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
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
import com.moodwave.player.model.Track
import com.moodwave.player.model.TrackSelectionRules
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.SharePrep
import com.moodwave.player.ui.TrackSharer
import com.moodwave.player.ui.screens.BatchEditSheet
import com.moodwave.player.ui.screens.EditTrackSheet
import com.moodwave.player.ui.theme.AppSurfaceHigh
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Selection of songs in a list. Shared by Your Library and Search, so both
 * screens select, edit, share and delete in the same way.
 */
@Stable
class TrackSelectionState {
    var selectedIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    val selecting: Boolean get() = selectedIds.isNotEmpty()

    fun toggle(trackId: Long) {
        selectedIds = TrackSelectionRules.toggle(selectedIds, trackId)
    }

    /** Drops songs that are no longer in the list, for example after a delete. */
    fun retainExisting(tracks: List<Track>) {
        if (selectedIds.isEmpty()) return
        val ids = tracks.mapTo(HashSet()) { it.id }
        selectedIds = TrackSelectionRules.retainExisting(selectedIds, ids)
    }

    fun clear() {
        selectedIds = emptySet()
    }
}

@Composable
fun rememberTrackSelectionState(): TrackSelectionState = remember { TrackSelectionState() }

/**
 * One song row in a selectable list. Long press starts the selection, a tap
 * toggles the song while selecting, and a selected song is highlighted with a
 * check mark. When the row is not selected, [trailing] shows the screen's own
 * extra content (for example the favorites heart in Your Library).
 */
@Composable
fun SelectableTrackRow(
    track: Track,
    subtitle: String,
    selected: Boolean,
    selecting: Boolean,
    isCurrent: Boolean,
    trailing: @Composable (() -> Unit)? = null,
    onSelect: () -> Unit,
    onOpen: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) SpotifyGreen.copy(alpha = 0.18f) else Color.Transparent)
    ) {
        TrackRow(
            track = track,
            subtitle = subtitle,
            isCurrent = isCurrent,
            trailing = when {
                selected -> {{
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Selected",
                        tint = SpotifyGreen,
                        modifier = Modifier.size(22.dp)
                    )
                }}
                else -> trailing
            },
            onLongClick = { if (!selecting) onSelect() }
        ) {
            if (selecting) onSelect() else onOpen()
        }
    }
}

/**
 * Bottom action bar (Edit, Share, Delete) and its dialogs and sheets.
 * [tracks] is the list the user sees on this screen; it is used to find the
 * selected songs for sharing and editing. Back and a tap outside the list
 * cancel the selection (the caller handles the outside tap).
 */
@Composable
fun TrackSelectionPanel(
    viewModel: PlayerViewModel,
    selection: TrackSelectionState,
    tracks: List<Track>
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var editTrackId by remember { mutableStateOf<Long?>(null) }
    var showBatchEdit by remember { mutableStateOf(false) }
    val selectedIds = selection.selectedIds
    val selecting = selection.selecting

    BackHandler(enabled = selecting) { selection.clear() }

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
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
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
                                .getOrElse { SharePrep(null, targets.size, 0) }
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
                                selection.clear()
                            }
                        }
                    }
                },
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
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
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171))
            ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.padding(horizontal = 2.dp))
                Text("Delete", fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(8.dp))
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
                        selection.clear()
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
            onSaved = { selection.clear() }
        )
    }
}
