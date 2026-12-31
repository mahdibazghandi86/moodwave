package com.moodwave.player.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.model.Track
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.AlbumArt
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Edit sheet for one song: cover (tap to pick from the gallery, copied into
 * the app folder), title, artist and manual tags (the same tags as in the
 * player settings). Only the local display override changes; the audio file
 * is never rewritten.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditTrackSheet(viewModel: PlayerViewModel, track: Track, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val trackEdits by viewModel.trackEdits.collectAsStateWithLifecycle()
    val trackTags by viewModel.trackTags.collectAsStateWithLifecycle()
    val edit = trackEdits[track.id]
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var title by remember(track.id) { mutableStateOf(edit?.title?.takeIf { it.isNotBlank() } ?: track.title) }
    var artist by remember(track.id) { mutableStateOf(edit?.artist?.takeIf { it.isNotBlank() } ?: track.artist) }
    var coverPath by remember(track.id) { mutableStateOf(edit?.coverPath.orEmpty()) }
    var tagText by remember(track.id) {
        mutableStateOf(
            (edit?.tags?.takeIf { it.isNotEmpty() } ?: trackTags[track.id]).orEmpty().joinToString(", ")
        )
    }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val saved = saveCover(context, track.id, uri)
            if (saved != null) {
                withContext(Dispatchers.Main) { coverPath = saved.absolutePath }
            }
        }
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
            Text("Edit song", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(16.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                AlbumArt(
                    uri = if (coverPath.isNotBlank()) "file://$coverPath" else track.albumArtUri,
                    modifier = Modifier.size(96.dp).clickable { coverPicker.launch("image/*") },
                    corner = 12.dp,
                    seed = track.id.hashCode()
                )
                Spacer(Modifier.padding(horizontal = 6.dp))
                Column {
                    Text("Cover", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = "Tap the cover to pick a new photo.",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(onClick = { coverPicker.launch("image/*") }) {
                        Text("Choose photo", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            // Make the cover itself tappable too.
            Spacer(Modifier.height(14.dp))

            EditField(label = "Title", value = title, onValueChange = { title = it })
            Spacer(Modifier.height(10.dp))
            EditField(label = "Artist", value = artist, onValueChange = { artist = it })
            Spacer(Modifier.height(10.dp))
            EditField(label = "Tags (separated by commas)", value = tagText, onValueChange = { tagText = it })
            Text(
                text = "A song can have several tags, for example Rap, Pop. The smart mix uses all of them.",
                color = TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        viewModel.saveTrackEdit(
                            trackId = track.id,
                            title = title.ifBlank { track.title },
                            artist = artist.ifBlank { track.artist },
                            coverPath = coverPath,
                            tags = Track.normalizeTags(tagText)
                        )
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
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

/**
 * Copies the picked image into the app folder safely: bytes go to a temp file
 * first, the file must decode as a real image, and only then is it renamed
 * over the old cover. A failed or killed copy never leaves a half-written
 * cover where the app expects a valid picture.
 */
private fun saveCover(context: android.content.Context, trackId: Long, uri: Uri): File? {
    val dir = File(context.filesDir, "covers").apply { mkdirs() }
    val dest = File(dir, "$trackId.jpg")
    val temp = File(dir, "$trackId.jpg.tmp")
    return try {
        if (temp.exists()) temp.delete()
        val input = context.contentResolver.openInputStream(uri) ?: return null
        input.use { source ->
            temp.outputStream().use { target -> source.copyTo(target) }
        }
        if (temp.length() <= 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(temp.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        try {
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        dest
    } catch (_: Throwable) {
        null
    } finally {
        if (temp.exists()) runCatching { temp.delete() }
    }
}

@Composable
private fun EditField(label: String, value: String, onValueChange: (String) -> Unit) {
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
