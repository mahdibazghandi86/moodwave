package com.moodwave.player

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.moodwave.player.ui.PlayerViewModel
import com.moodwave.player.ui.components.MiniPlayer
import com.moodwave.player.ui.screens.FoldersScreen
import com.moodwave.player.ui.screens.HomeScreen
import com.moodwave.player.ui.screens.LibraryScreen
import com.moodwave.player.ui.screens.NowPlayingScreen
import com.moodwave.player.ui.screens.SearchScreen
import com.moodwave.player.ui.theme.AppBackground
import com.moodwave.player.ui.theme.MoodwaveTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val app = application as MoodwaveApp
            val accent by app.repository.settings.collectAsStateWithLifecycle()
            MoodwaveTheme(accent = accent.accent) {
                MoodwaveRoot()
            }
        }
    }
}

@Composable
private fun MoodwaveRoot(viewModel: PlayerViewModel = viewModel()) {
    val hasPermission by viewModel.hasPermission.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showPlayer by rememberSaveable { mutableStateOf(false) }

    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val audioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.onPermissionResult(granted)
        // Ask for notifications only after the music dialog closes. Two permission
        // dialogs at the same time are dropped on some Android 13+ phones.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            audioLauncher.launch(audioPermission)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android 13+ needs this permission to show the playback notification.
            // Without it music still plays; only the notification is hidden.
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    BackHandler(enabled = showPlayer) { showPlayer = false }

    Box(Modifier.fillMaxSize().background(AppBackground)) {
        Scaffold(
            containerColor = AppBackground,
            bottomBar = {
                Column {
                    if (currentTrack != null) {
                        MiniPlayer(viewModel, onOpen = { showPlayer = true })
                    }
                    NavigationBar(containerColor = AppBackground, tonalElevation = 0.dp) {
                        NavigationBarItem(
                            selected = tab == 0,
                            onClick = { tab = 0 },
                            icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                            label = { Text("Home") },
                            colors = navColors()
                        )
                        NavigationBarItem(
                            selected = tab == 1,
                            onClick = { tab = 1 },
                            icon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                            label = { Text("Search") },
                            colors = navColors()
                        )
                        NavigationBarItem(
                            selected = tab == 2,
                            onClick = { tab = 2 },
                            icon = { Icon(Icons.Default.LibraryMusic, contentDescription = "Your Library") },
                            label = { Text("Your Library") },
                            colors = navColors()
                        )
                        NavigationBarItem(
                            selected = tab == 3,
                            onClick = { tab = 3 },
                            icon = { Icon(Icons.Default.Folder, contentDescription = "Folders") },
                            label = { Text("Folders") },
                            colors = navColors()
                        )
                    }
                }
            }
        ) { inner ->
            Box(Modifier.fillMaxSize().padding(inner)) {
                when (tab) {
                    0 -> HomeScreen(
                        viewModel = viewModel,
                        onOpenPlayer = { showPlayer = true },
                        onRequestPermission = { audioLauncher.launch(audioPermission) }
                    )
                    1 -> SearchScreen(viewModel, onOpenPlayer = { showPlayer = true })
                    2 -> LibraryScreen(viewModel, onOpenPlayer = { showPlayer = true })
                    else -> FoldersScreen(viewModel, onOpenPlayer = { showPlayer = true })
                }
            }
        }

        if (showPlayer && currentTrack != null) {
            NowPlayingScreen(viewModel, onClose = { showPlayer = false })
        }
    }
}

@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = Color.White,
    selectedTextColor = Color.White,
    unselectedIconColor = Color(0xFFB3B3B3),
    unselectedTextColor = Color(0xFFB3B3B3),
    indicatorColor = Color.Transparent
)
