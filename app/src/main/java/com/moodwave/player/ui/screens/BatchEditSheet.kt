package com.moodwave.player.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.WaveChip
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary

/**
 * Batch edit sheet for several songs at once. Two fields only:
 *  - Artist name: fills in -> every selected song gets this artist.
 *  - Tag: fills in -> this tag is added to every selected song.
 * A blank field changes nothing. Both fields suggest existing values from
 * the library, but any new text works too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchEditSheet(
    viewModel: PlayerViewModel,
    selectedIds: Set<Long>,
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val trackTags by viewModel.trackTags.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var artistText by remember { mutableStateOf("") }
    var tagText by remember { mutableStateOf("") }

    val artistSuggestions = remember(tracks) {
        tracks.map { it.artist.trim() }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val tagSuggestions = remember(trackTags) {
        trackTags.values.flatten().map { it.trim() }.filter { it.isNotBlank() }.distinct().sorted()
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
            Text("Edit ${selectedIds.size} songs", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Leave a field empty to keep its current value.",
                color = TextSecondary,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(16.dp))

            BatchField(label = "Artist name", value = artistText, onValueChange = { artistText = it })
            if (artistSuggestions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(artistSuggestions) { name ->
                        WaveChip(
                            text = name,
                            selected = artistText == name,
                            onClick = { artistText = name }
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            BatchField(label = "Tag", value = tagText, onValueChange = { tagText = it })
            if (tagSuggestions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(tagSuggestions) { tag ->
                        WaveChip(
                            text = tag,
                            selected = tagText.equals(tag, ignoreCase = true),
                            onClick = { tagText = tag }
                        )
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        viewModel.saveBatchEdit(
                            ids = selectedIds,
                            artistText = artistText,
                            tagText = tagText
                        )
                        onSaved()
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
                    shape = RoundedCornerShape(50)
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun BatchField(label: String, value: String, onValueChange: (String) -> Unit) {
    Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(4.dp))
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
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
}
