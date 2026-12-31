package com.moodwave.player.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.model.DailyMix
import com.moodwave.player.model.Mood
import com.moodwave.player.model.sanitizeMixEntries
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.TrackRow
import com.moodwave.player.ui.theme.AppBackground
import com.moodwave.player.ui.theme.AppSurfaceHigh
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.TextSecondary
import com.moodwave.player.ui.theme.moodGradient
import java.time.LocalTime

@Composable
fun HomeScreen(
    viewModel: PlayerViewModel,
    onOpenPlayer: () -> Unit,
    onRequestPermission: () -> Unit
) {
    val hasPermission by viewModel.hasPermission.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val mix by viewModel.mix.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val analysis by viewModel.analysis.collectAsStateWithLifecycle()
    val moodResetSignal by viewModel.moodResetSignal.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }
    LaunchedEffect(moodResetSignal) {
        if (moodResetSignal > 0) snackbarHost.showSnackbar("Mood reset")
    }
    val byId = remember(tracks) { tracks.associateBy { it.id } }
    val mixTracks = remember(mix, byId) {
        mix?.entries?.let { sanitizeMixEntries(it) }?.mapNotNull { byId[it.trackId] } ?: emptyList()
    }

    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(AppBackground),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
    ) {
        item {
            Text(
                text = greeting(),
                color = TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Moodwave",
                color = Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(Modifier.height(14.dp))
        }

        if (!hasPermission) {
            item {
                InfoCard(
                    title = "Bring your music",
                    body = "Moodwave reads the songs on this phone and builds a private mix on the device. Nothing is uploaded.",
                    actionLabel = "Allow music access",
                    actionIcon = Icons.Default.Favorite,
                    onAction = onRequestPermission
                )
            }
            return@LazyColumn
        }

        if (!loading && tracks.isEmpty()) {
            item {
                InfoCard(
                    title = "No music found yet",
                    body = "Copy songs to this phone (for example to the Music folder), then refresh.",
                    actionLabel = "Refresh",
                    actionIcon = Icons.Default.Refresh,
                    onAction = { viewModel.refresh() }
                )
            }
            return@LazyColumn
        }

        val currentMix = mix
        if (currentMix != null && mixTracks.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuickTile(
                        title = "Daily Mix 1",
                        subtitle = "${mixTracks.size} songs",
                        gradient = listOf(SpotifyGreen, Color(0xFF0B3D1C)),
                        icon = Icons.Default.PlayArrow,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            viewModel.playDailyMix()
                            onOpenPlayer()
                        }
                    )
                }
                Spacer(Modifier.height(14.dp))
            }
            item {
                MixHero(
                    mix = currentMix,
                    onPlay = {
                        viewModel.playDailyMix()
                        onOpenPlayer()
                    },
                    onExtend = { viewModel.extendMix() },
                    onResetMood = { viewModel.resetMood() }
                )
                Spacer(Modifier.height(14.dp))
            }
            if (analysis.isRunning) {
                item {
                    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                        Text(
                            text = "Analyzing the sound of your music (${analysis.done}/${analysis.total})…",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { analysis.fraction },
                            modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)),
                            color = SpotifyGreen,
                            trackColor = Color.White.copy(alpha = 0.12f)
                        )
                    }
                }
            }
            item {
                Text(
                    text = "Songs in today's mix",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
            itemsIndexed(currentMix.entries, key = { index, entry -> "${entry.trackId}-$index" }) { _, entry ->
                val track = byId[entry.trackId] ?: return@itemsIndexed
                TrackRow(
                    track = track,
                    subtitle = buildString {
                        append(entry.reason)
                        append(" · ")
                        append(entry.moodLabel)
                        if (entry.isDiscovery) append(" · New")
                    },
                    isCurrent = currentTrack?.id == track.id
                ) {
                    viewModel.playMixFrom(track.id)
                    onOpenPlayer()
                }
            }
        } else if (loading) {
            item {
                Text("Loading your library…", color = TextSecondary, fontSize = 14.sp)
            }
        }
    }
    SnackbarHost(
        hostState = snackbarHost,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)
    )
    }
}

@Composable
private fun MixHero(
    mix: DailyMix,
    onPlay: () -> Unit,
    onExtend: () -> Unit,
    onResetMood: () -> Unit
) {
    val mood = Mood.entries.firstOrNull { m -> mix.moodChips.any { it.label == m.label } } ?: Mood.BALANCED
    val colors = moodGradient(mood)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(colors[0], colors[1], Color(0xFF1E1E1E))))
            .padding(18.dp)
    ) {
        Text(
            text = "MADE FOR YOU",
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 11.sp,
            letterSpacing = 1.4.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(4.dp))
        Text(mix.title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(4.dp))
        Text(mix.subtitle, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            mix.moodChips.forEach { chip ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("${chip.label} ${chip.percent}%", color = Color.White, fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onPlay,
                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(4.dp))
                Text("Play", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onExtend,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add 10 songs", fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = onResetMood,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Reset mood", fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (mix.basedOnEvents > 0) {
            Text(
                text = "Learned from ${mix.basedOnEvents} signals: plays, skips, likes and dislikes",
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 11.sp
            )
        }
        if (mix.analysisNote.isNotBlank()) {
            Text(
                text = mix.analysisNote,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun QuickTile(
    title: String,
    subtitle: String,
    gradient: List<Color>,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .height(56.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Brush.linearGradient(gradient))
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(Color.Black.copy(alpha = 0.25f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.padding(horizontal = 8.dp)) {
            Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(subtitle, color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp, maxLines = 2)
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    body: String,
    actionLabel: String,
    actionIcon: ImageVector,
    onAction: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AppSurfaceHigh)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(body, color = TextSecondary, fontSize = 13.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Button(
            onClick = onAction,
            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
            shape = RoundedCornerShape(50)
        ) {
            Icon(actionIcon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(actionLabel, fontWeight = FontWeight.Bold)
        }
    }
}

private fun greeting(): String {
    val hour = LocalTime.now().hour
    return when {
        hour < 12 -> "Good morning"
        hour < 18 -> "Good afternoon"
        else -> "Good evening"
    }
}
