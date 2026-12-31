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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.moodwave.player.model.PlayMode
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.AlbumArt
import com.moodwave.player.ui.components.LyricsSheet
import com.moodwave.player.ui.components.TrackRow
import com.moodwave.player.ui.components.formatTime
import com.moodwave.player.ui.theme.SpotifyGreen
import com.moodwave.player.ui.theme.moodGradient

/**
 * Full-screen player. Page 0 is the song. Swipe left for the queue (the smart
 * Daily Mix when it is playing, otherwise the normal playlist); swipe left
 * again for songs that sound like it.
 */
@Composable
fun NowPlayingScreen(viewModel: PlayerViewModel, onClose: () -> Unit) {
    val track by viewModel.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val position by viewModel.positionMs.collectAsStateWithLifecycle()
    val duration by viewModel.durationMs.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val likedDetails by viewModel.likedDetails.collectAsStateWithLifecycle()
    val likeCounts by viewModel.likeCounts.collectAsStateWithLifecycle()
    val dislikes by viewModel.dislikes.collectAsStateWithLifecycle()
    val mix by viewModel.mix.collectAsStateWithLifecycle()
    val smartQueue by viewModel.smartQueueState.collectAsStateWithLifecycle()
    val features by viewModel.features.collectAsStateWithLifecycle()
    val moodOverrides by viewModel.moodOverrides.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val current = track ?: return

    var showSettings by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val mood = remember(current.id, features, moodOverrides) { viewModel.moodOf(current) }
    val gradient = moodGradient(mood)
    val similar = remember(current.id, tracks, features, moodOverrides, dislikes) { viewModel.similarFor(current) }
    val fraction = scrubFraction ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val likeCount = likeCounts[current.id] ?: 0
    // Only a temporary 7-day like counts for the signal button; the heart is separate.
    val liked = likedDetails[current.id]?.isLoved == false
    // A dislike counts only in the mood it was made in.
    val dislikeContextGroup = remember(smartQueue, mix, mood) {
        val context = if (smartQueue) {
            mix?.moodContext?.let { runCatching { com.moodwave.player.model.Mood.valueOf(it) }.getOrNull() }
        } else null
        (context ?: mood).group
    }
    val disliked = remember(dislikes, current.id, dislikeContextGroup) {
        dislikes[current.id]?.matches(dislikeContextGroup) == true
    }
    val speedInfo = speedLabel(settings)
    val isSmart = smartQueue
    val queueLabel = remember(queue, features, smartQueue, mix) { viewModel.queueLabel() }
    val pagerState = rememberPagerState(initialPage = 0) { 3 }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(gradient))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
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
                        text = queueLabel.uppercase(),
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

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = 1
            ) { page ->
                when (page) {
                    0 -> PlayerPage(
                        viewModel = viewModel,
                        current = current,
                        moodLabel = mood.label,
                        gradient = gradient,
                        isPlaying = isPlaying,
                        position = position,
                        duration = duration,
                        fraction = fraction,
                        scrubFraction = scrubFraction,
                        onScrub = { scrubFraction = it },
                        onScrubDone = {
                            scrubFraction?.let { value ->
                                if (duration > 0) viewModel.playback.seekTo((value * duration).toLong())
                            }
                            scrubFraction = null
                        },
                        likeCount = likeCount,
                        liked = liked,
                        disliked = disliked,
                        isSmart = isSmart,
                        speedInfo = speedInfo,
                        lyricsOpen = showLyrics,
                        playMode = settings.playMode,
                        onLove = { viewModel.addLike(current.id) },
                        onSignal = { viewModel.toggleSignal(current.id) },
                        onLyrics = { showLyrics = true },
                        onSettings = { showSettings = true },
                        onPlayMode = {
                            viewModel.updateSettings { s -> s.copy(playMode = s.playMode.next()) }
                        }
                    )
                    1 -> QueuePage(
                        viewModel = viewModel,
                        currentId = current.id,
                        queueLabel = queueLabel,
                        isSmart = isSmart,
                        queue = queue
                    )
                    else -> SimilarPage(
                        viewModel = viewModel,
                        current = current,
                        similar = similar,
                        isSmart = isSmart
                    )
                }
            }
        }
    }

    if (showSettings) {
        SettingsSheet(viewModel = viewModel, onDismiss = { showSettings = false })
    }

    if (showLyrics) {
        LyricsSheet(viewModel = viewModel, track = current, onDismiss = { showLyrics = false })
    }
}

@Composable
private fun PlayerPage(
    viewModel: PlayerViewModel,
    current: com.moodwave.player.model.Track,
    moodLabel: String,
    gradient: List<Color>,
    isPlaying: Boolean,
    position: Long,
    duration: Long,
    fraction: Float,
    scrubFraction: Float?,
    onScrub: (Float?) -> Unit,
    onScrubDone: () -> Unit,
    likeCount: Int,
    liked: Boolean,
    disliked: Boolean,
    isSmart: Boolean,
    speedInfo: String,
    lyricsOpen: Boolean,
    onLove: () -> Unit,
    onSignal: () -> Unit,
    onLyrics: () -> Unit,
    onSettings: () -> Unit,
    playMode: PlayMode,
    onPlayMode: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(4.dp))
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
                    text = "${current.artist} · $moodLabel",
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // Heart with a like counter: each tap adds one like. No on/off state.
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable { onLove() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = "Add a like",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
                Text(
                    text = likeCount.toString(),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            // One signal button for the smart mix: none -> like -> dislike -> none.
            // It is hidden in library playback. The heart above is separate.
            if (isSmart) {
                IconButton(onClick = onSignal) {
                    Icon(
                        imageVector = if (disliked) Icons.Default.ThumbDown else Icons.Default.ThumbUp,
                        contentDescription = when {
                            disliked -> "Disliked. Tap to remove"
                            liked -> "Liked for 7 days. Tap for dislike"
                            else -> "Like for 7 days. Tap again for dislike"
                        },
                        tint = when {
                            disliked -> Color(0xFFF87171)
                            liked -> SpotifyGreen
                            else -> Color.White
                        },
                        modifier = Modifier.size(23.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        Slider(
            value = fraction,
            onValueChange = { onScrub(it) },
            onValueChangeFinished = onScrubDone,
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
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left side: lyrics in the left corner, with the speed chip next to it when active.
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start
            ) {
                IconButton(onClick = onLyrics, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Default.Lyrics,
                        contentDescription = "Lyrics",
                        tint = if (lyricsOpen) SpotifyGreen else Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
                if (speedInfo.isNotBlank()) {
                    Spacer(Modifier.width(4.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color.White.copy(alpha = 0.16f))
                                .clickable { onSettings() }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = speedInfo,
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            // Center group: previous, play/pause, next. Equal side weights keep play/pause centered.
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { viewModel.playback.previous() }, modifier = Modifier.size(46.dp)) {
                    Icon(
                        imageVector = Icons.Default.SkipPrevious,
                        contentDescription = "Previous",
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .clickable { viewModel.playback.togglePlayPause() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = Color.Black,
                        modifier = Modifier.size(32.dp)
                    )
                }
                IconButton(onClick = { viewModel.playback.next() }, modifier = Modifier.size(46.dp)) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = "Next",
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }
            // Right side: play mode button in the right corner.
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(onClick = onPlayMode, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = when (playMode) {
                            PlayMode.OFF, PlayMode.SHUFFLE -> Icons.Default.Shuffle
                            PlayMode.REPEAT_ONE -> Icons.Default.RepeatOne
                        },
                        contentDescription = when (playMode) {
                            PlayMode.OFF -> "Shuffle off. Tap for shuffle"
                            PlayMode.SHUFFLE -> "Shuffle on. Tap for repeat one"
                            PlayMode.REPEAT_ONE -> "Repeat one. Tap to turn off"
                        },
                        tint = if (playMode.isActive) SpotifyGreen else Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = "Swipe left for the queue · swipe again for similar songs",
            color = Color.White.copy(alpha = 0.5f),
            fontSize = 11.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun QueuePage(
    viewModel: PlayerViewModel,
    currentId: Long,
    queueLabel: String,
    isSmart: Boolean,
    queue: List<com.moodwave.player.model.Track>
) {
    val currentIndex = queue.indexOfFirst { it.id == currentId }
    // LazyColumn composes only the visible rows, so swiping between pages stays smooth.
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            Text(queueLabel, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                text = if (isSmart) "Your smart playlist for today" else "The playlist you are playing",
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
        }
        if (queue.isEmpty()) {
            item {
                Text("No songs in the queue.", color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp)
            }
        }
        itemsIndexed(queue, key = { index, track -> "${track.id}-$index" }) { index, track ->
            TrackRow(
                track = track,
                subtitle = buildString {
                    append(track.artist)
                    if (index == currentIndex) append(" · Now playing")
                },
                isCurrent = track.id == currentId
            ) {
                viewModel.playQueueAt(index)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun SimilarPage(
    viewModel: PlayerViewModel,
    current: com.moodwave.player.model.Track,
    similar: List<Pair<com.moodwave.player.model.Track, String>>,
    isSmart: Boolean
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        item {
            Spacer(Modifier.height(8.dp))
            Text("More like this", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                text = if (isSmart) {
                    "Tap a song to rebuild your smart mix around it"
                } else {
                    "Songs with a similar mood and sound"
                },
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
        }
        if (similar.isEmpty()) {
            item {
                Text(
                    "No similar songs found. Add more music to your library.",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 13.sp
                )
            }
        }
        items(similar, key = { it.first.id }) { (similarTrack, reason) ->
            TrackRow(
                track = similarTrack,
                subtitle = "${similarTrack.artist} · $reason",
                isCurrent = similarTrack.id == current.id
            ) {
                viewModel.playSimilar(current.id, similarTrack.id)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
