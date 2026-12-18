package com.moodwave.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moodwave.player.audio.HeuristicFeatures
import com.moodwave.player.model.Mood
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.AlbumArt
import com.moodwave.player.ui.components.TrackRow
import com.moodwave.player.ui.components.formatTime
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.moodGradient

@Composable
fun NowPlayingScreen(viewModel: PlayerViewModel, onClose: () -> Unit) {
    val track by viewModel.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val position by viewModel.positionMs.collectAsStateWithLifecycle()
    val duration by viewModel.durationMs.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val likedDetails by viewModel.likedDetails.collectAsStateWithLifecycle()
    val features by viewModel.features.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val current = track ?: return

    var showSettings by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val mood = remember(current.id, features) {
        features[current.id]?.mood ?: HeuristicFeatures.fromTrack(current).mood
    }
    val gradient = moodGradient(mood)
    val similar = remember(current.id, tracks, features) { viewModel.similarFor(current) }
    val fraction = scrubFraction ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val like = likedDetails[current.id]
    val speedInfo = speedLabel(settings)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(gradient))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Close player",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "PLAYING FROM DAILY MIX",
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 10.sp,
                        letterSpacing = 1.sp
                    )
                    Text(
                        text = current.album,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { showSettings = true }) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = "Playback settings",
                        tint = Color.White
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())
            ) {
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    AlbumArt(
                        uri = current.albumArtUri,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                        corner = 12.dp,
                        seed = current.id.hashCode()
                    )
                }
                Spacer(Modifier.height(18.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = current.title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${current.artist} · ${mood.label}",
                            color = Color.White.copy(alpha = 0.75f),
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(onClick = { viewModel.toggleLike(current.id) }) {
                            Icon(
                                imageVector = if (like != null) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = if (like != null) "Remove temporary like" else "Like for 7 days",
                                tint = if (like != null) SpotifyGreen else Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        if (like != null) {
                            val days = like.remainingDays(System.currentTimeMillis())
                            Text("${days}d left", color = Color.White.copy(alpha = 0.7f), fontSize = 10.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))

                Slider(
                    value = fraction,
                    onValueChange = { scrubFraction = it },
                    onValueChangeFinished = {
                        scrubFraction?.let { value ->
                            if (duration > 0) viewModel.playback.seekTo((value * duration).toLong())
                        }
                        scrubFraction = null
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color.White.copy(alpha = 0.28f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val shownPosition = scrubFraction?.let { (it * duration).toLong() } ?: position
                    Text(formatTime(shownPosition), color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
                    Text(formatTime(duration), color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (speedInfo.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable { showSettings = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(speedInfo, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    } else {
                        Spacer(Modifier.width(64.dp))
                    }
                    IconButton(onClick = { viewModel.playback.previous() }, modifier = Modifier.size(56.dp)) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "Previous",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .clickable { viewModel.playback.togglePlayPause() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.Black,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    IconButton(onClick = { viewModel.playback.next() }, modifier = Modifier.size(56.dp)) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Next",
                            tint = Color.White,
                            modifier = Modifier.size(38.dp)
                        )
                    }
                    Spacer(Modifier.width(64.dp))
                }

                if (similar.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("More like this", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = "Songs with a similar mood and sound",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    similar.forEach { (similarTrack, reason) ->
                        TrackRow(
                            track = similarTrack,
                            subtitle = "${similarTrack.artist} · $reason",
                            isCurrent = similarTrack.id == current.id
                        ) {
                            viewModel.playSimilar(current.id, similarTrack.id)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showSettings) {
        SettingsSheet(viewModel = viewModel, onDismiss = { showSettings = false })
    }
}
