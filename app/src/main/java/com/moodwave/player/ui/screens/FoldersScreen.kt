package com.moodwave.player.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.theme.AppBackground
import com.moodwave.player.ui.theme.AppSurfaceHigh
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary

@Composable
fun FoldersScreen(viewModel: PlayerViewModel, onOpenPlayer: () -> Unit) {
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val disabled by viewModel.disabledFolders.collectAsStateWithLifecycle()
    val entries = folders.entries.sortedBy { it.key.lowercase() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Folders",
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Turn a folder off to hide its songs, or play only one folder.",
            color = TextSecondary,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(12.dp))
        if (entries.isEmpty()) {
            Text(
                "No folders found. Allow music access first.",
                color = TextSecondary,
                fontSize = 13.sp
            )
        } else {
            LazyColumn {
                items(entries, key = { it.key }) { (name, count) ->
                    val isEnabled = name !in disabled
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = null,
                            tint = if (isEnabled) SpotifyGreen else TextSecondary,
                            modifier = Modifier.size(28.dp)
                        )
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(
                                text = name,
                                color = if (isEnabled) Color.White else TextSecondary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = if (isEnabled) "$count songs" else "Off · $count songs hidden",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        IconButton(
                            onClick = {
                                viewModel.playFolder(name)
                                onOpenPlayer()
                            },
                            enabled = isEnabled
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Play only this folder",
                                tint = if (isEnabled) Color.White else TextSecondary
                            )
                        }
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = { viewModel.setFolderEnabled(name, it) },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = SpotifyGreen,
                                checkedThumbColor = Color.Black
                            )
                        )
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}
