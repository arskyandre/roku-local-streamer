package com.arskyandre.animestreamer

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arskyandre.animestreamer.ui.theme.AnimeStreamerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.initialize(applicationContext)
        enableEdgeToEdge()
        setContent {
            AnimeStreamerTheme(darkTheme = true, dynamicColor = false) {
                val mainViewModel: MainViewModel = viewModel()
                val state by mainViewModel.uiState.collectAsState()
                val context = LocalContext.current
                val playerLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) { result ->
                    if (result.resultCode == Activity.RESULT_OK) {
                        val data = result.data ?: return@rememberLauncherForActivityResult
                        val mediaId = data.getStringExtra(PlayerActivity.RESULT_MEDIA_ID).orEmpty()
                        if (mediaId.isNotBlank()) {
                            mainViewModel.applyPlayerProgress(
                                mediaId = mediaId,
                                position = data.getDoubleExtra(PlayerActivity.RESULT_POSITION, 0.0),
                                duration = data.getDoubleExtra(PlayerActivity.RESULT_DURATION, 0.0),
                                completed = data.getBooleanExtra(PlayerActivity.RESULT_COMPLETED, false),
                            )
                        }
                    }
                }

                MainScreen(
                    state = state,
                    onRefresh = mainViewModel::refreshLibrary,
                    onRetryDiscovery = mainViewModel::startAutomaticConnection,
                    onManualConnect = mainViewModel::connectManually,
                    onOpenFolder = mainViewModel::openFolder,
                    onBackFolder = mainViewModel::goToParentFolder,
                    onToggleCompletion = mainViewModel::toggleCompletion,
                    onPlayVideo = { item ->
                        playerLauncher.launch(
                            PlayerActivity.createIntent(
                                context = context,
                                serverUrl = state.serverUrl,
                                folderItems = state.items,
                                selectedMediaId = item.mediaId,
                            ),
                        )
                    },
                    onMessageShown = mainViewModel::consumeTransientMessage,
                )
            }
        }
    }
}
