package com.arskyandre.animestreamer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.arskyandre.animestreamer.ui.theme.AnimeStreamerTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

private data class PlayerQueueItem(
    val mediaId: String,
    val videoPath: String,
    val title: String,
    var positionSeconds: Double,
    var durationSeconds: Double,
    var completed: Boolean,
)

class PlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var serverUrl: String
    private lateinit var mediaId: String
    private lateinit var videoPath: String
    private var title by mutableStateOf("")
    private var queueItems: List<PlayerQueueItem> = emptyList()
    private var activeQueueIndex = 0
    private var lastKnownPosition = 0.0
    private var lastKnownDuration = 0.0
    private var lastQueuedPosition = 0.0
    private var playbackCompleted = false
    private var closing = false
    private var playbackError by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.initialize(applicationContext)

        serverUrl = intent.getStringExtra(EXTRA_SERVER_URL).orEmpty()
        queueItems = readQueue()
        if (serverUrl.isBlank() || queueItems.isEmpty()) {
            finish()
            return
        }
        activeQueueIndex = intent.getIntExtra(EXTRA_START_INDEX, 0).coerceIn(queueItems.indices)
        selectQueueItem(activeQueueIndex, seekToSavedPosition = false)

        enterFullscreen()
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val initialPositionMs = (lastKnownPosition * 1_000).toLong()
        val mediaItems = queueItems.map { item ->
            MediaItem.Builder()
                .setMediaId(item.mediaId)
                .setUri(AppGraph.repository.videoUrl(serverUrl, item.videoPath))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
                .build()
        }
        player = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .apply {
                addListener(playerListener)
                setMediaItems(mediaItems, activeQueueIndex, initialPositionMs)
                prepare()
                playWhenReady = true
            }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = closePlayer()
        })

        lifecycleScope.launch {
            var secondsSinceSave = 0
            while (isActive) {
                delay(1_000)
                if (!::player.isInitialized || closing) continue
                updateKnownProgress()
                if (player.isPlaying && lastKnownPosition > 0.0) {
                    secondsSinceSave += 1
                    if (secondsSinceSave >= 10 && abs(lastKnownPosition - lastQueuedPosition) >= 1.0) {
                        queueProgress(completed = false)
                        secondsSinceSave = 0
                    }
                }
            }
        }

        setContent {
            AnimeStreamerTheme(darkTheme = true, dynamicColor = false) {
                PlayerScreen(
                    player = player,
                    title = title,
                    error = playbackError,
                    onRetry = {
                        playbackError = null
                        player.prepare()
                        player.play()
                    },
                    onBack = ::closePlayer,
                )
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val oldIndex = oldPosition.mediaItemIndex
            val newIndex = newPosition.mediaItemIndex
            if (oldIndex == newIndex ||
                oldIndex !in queueItems.indices ||
                newIndex !in queueItems.indices ||
                oldIndex != activeQueueIndex
            ) {
                return
            }

            queueProgressSnapshot(
                item = queueItems[oldIndex],
                positionSeconds = oldPosition.positionMs.coerceAtLeast(0) / 1_000.0,
                durationSeconds = lastKnownDuration,
                explicitlyCompleted = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            )
            selectQueueItem(newIndex, seekToSavedPosition = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateKnownProgress()
            when (playbackState) {
                Player.STATE_ENDED -> {
                    playbackCompleted = true
                    if (lastKnownDuration > 0.0) lastKnownPosition = lastKnownDuration
                    queueProgress(completed = true)
                }
                Player.STATE_READY -> playbackError = null
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            updateKnownProgress()
            queueProgress(completed = false)
            playbackError = "Não foi possível reproduzir este vídeo."
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateKnownProgress()
            if (!isPlaying && player.playbackState == Player.STATE_READY) {
                queueProgress(completed = false)
            }
        }
    }

    private fun selectQueueItem(index: Int, seekToSavedPosition: Boolean) {
        activeQueueIndex = index
        val item = queueItems[index]
        mediaId = item.mediaId
        videoPath = item.videoPath
        title = item.title
        playbackCompleted = false
        playbackError = null

        val resume = ProgressRules.resumePosition(
            ProgressDto(
                positionSeconds = item.positionSeconds,
                durationSeconds = item.durationSeconds,
                completed = item.completed,
            ),
        )
        lastKnownPosition = resume
        lastKnownDuration = item.durationSeconds
        lastQueuedPosition = resume
        if (seekToSavedPosition && resume > 0.0 && ::player.isInitialized) {
            player.seekTo(index, (resume * 1_000).toLong())
        }
    }

    private fun updateKnownProgress() {
        if (!::player.isInitialized) return
        val positionMs = player.currentPosition
        val durationMs = player.duration
        if (positionMs >= 0) lastKnownPosition = positionMs / 1_000.0
        if (durationMs > 0 && durationMs != androidx.media3.common.C.TIME_UNSET) {
            lastKnownDuration = durationMs / 1_000.0
        }
    }

    private fun queueProgress(completed: Boolean) {
        if (mediaId.isBlank() || activeQueueIndex !in queueItems.indices) return
        updateKnownProgress()
        queueProgressSnapshot(
            item = queueItems[activeQueueIndex],
            positionSeconds = lastKnownPosition,
            durationSeconds = lastKnownDuration,
            explicitlyCompleted = completed || playbackCompleted,
        )
    }

    private fun queueProgressSnapshot(
        item: PlayerQueueItem,
        positionSeconds: Double,
        durationSeconds: Double,
        explicitlyCompleted: Boolean,
    ) {
        if (positionSeconds <= 0.0 && !explicitlyCompleted) return
        val effectiveCompleted = ProgressRules.isCompleted(
            positionSeconds = positionSeconds,
            durationSeconds = durationSeconds,
            explicit = explicitlyCompleted,
        )
        val savedPosition = if (effectiveCompleted && durationSeconds > 0.0 && explicitlyCompleted) {
            durationSeconds
        } else {
            positionSeconds
        }
        item.positionSeconds = savedPosition
        item.durationSeconds = durationSeconds
        item.completed = effectiveCompleted
        if (item.mediaId == mediaId) lastQueuedPosition = savedPosition
        AppGraph.progressSaves.enqueue(
            serverUrl,
            ProgressUpdate(
                mediaId = item.mediaId,
                positionSeconds = savedPosition,
                durationSeconds = durationSeconds,
                completed = effectiveCompleted,
            ),
        )
    }

    override fun onPause() {
        if (::player.isInitialized && !closing) {
            updateKnownProgress()
            queueProgress(completed = playbackCompleted)
        }
        super.onPause()
    }

    override fun onStop() {
        if (::player.isInitialized && !closing) {
            player.pause()
            queueProgress(completed = playbackCompleted)
        }
        super.onStop()
    }

    private fun closePlayer() {
        if (closing) return
        closing = true
        updateKnownProgress()
        queueProgress(completed = playbackCompleted)
        val completed = ProgressRules.isCompleted(
            lastKnownPosition,
            lastKnownDuration,
            playbackCompleted,
        )
        setResult(
            Activity.RESULT_OK,
            Intent()
                .putExtra(RESULT_MEDIA_ID, mediaId)
                .putExtra(RESULT_POSITION, lastKnownPosition)
                .putExtra(RESULT_DURATION, lastKnownDuration)
                .putExtra(RESULT_COMPLETED, completed),
        )
        player.release()
        finish()
    }

    override fun onDestroy() {
        if (::player.isInitialized && !closing) player.release()
        super.onDestroy()
    }

    private fun readQueue(): List<PlayerQueueItem> {
        val mediaIds = intent.getStringArrayListExtra(EXTRA_QUEUE_MEDIA_IDS) ?: arrayListOf()
        val videoPaths = intent.getStringArrayListExtra(EXTRA_QUEUE_VIDEO_PATHS) ?: arrayListOf()
        val titles = intent.getStringArrayListExtra(EXTRA_QUEUE_TITLES) ?: arrayListOf()
        val positions = intent.getDoubleArrayExtra(EXTRA_QUEUE_POSITIONS) ?: doubleArrayOf()
        val durations = intent.getDoubleArrayExtra(EXTRA_QUEUE_DURATIONS) ?: doubleArrayOf()
        val completed = intent.getBooleanArrayExtra(EXTRA_QUEUE_COMPLETED) ?: booleanArrayOf()
        val queueSize = minOf(mediaIds.size, videoPaths.size, titles.size)
        if (queueSize > 0) {
            return List(queueSize) { index ->
                PlayerQueueItem(
                    mediaId = mediaIds[index],
                    videoPath = videoPaths[index],
                    title = titles[index],
                    positionSeconds = positions.getOrElse(index) { 0.0 },
                    durationSeconds = durations.getOrElse(index) { 0.0 },
                    completed = completed.getOrElse(index) { false },
                )
            }
        }

        val legacyMediaId = intent.getStringExtra(EXTRA_MEDIA_ID).orEmpty()
        val legacyVideoPath = intent.getStringExtra(EXTRA_VIDEO_PATH).orEmpty()
        if (legacyMediaId.isBlank() || legacyVideoPath.isBlank()) return emptyList()
        return listOf(
            PlayerQueueItem(
                mediaId = legacyMediaId,
                videoPath = legacyVideoPath,
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                positionSeconds = intent.getDoubleExtra(EXTRA_POSITION, 0.0),
                durationSeconds = intent.getDoubleExtra(EXTRA_DURATION, 0.0),
                completed = intent.getBooleanExtra(EXTRA_COMPLETED, false),
            ),
        )
    }

    private fun enterFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        private const val EXTRA_SERVER_URL = "server_url"
        private const val EXTRA_START_INDEX = "start_index"
        private const val EXTRA_QUEUE_MEDIA_IDS = "queue_media_ids"
        private const val EXTRA_QUEUE_VIDEO_PATHS = "queue_video_paths"
        private const val EXTRA_QUEUE_TITLES = "queue_titles"
        private const val EXTRA_QUEUE_POSITIONS = "queue_positions"
        private const val EXTRA_QUEUE_DURATIONS = "queue_durations"
        private const val EXTRA_QUEUE_COMPLETED = "queue_completed"
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val EXTRA_VIDEO_PATH = "video_path"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_POSITION = "position"
        private const val EXTRA_DURATION = "duration"
        private const val EXTRA_COMPLETED = "completed"

        const val RESULT_MEDIA_ID = "result_media_id"
        const val RESULT_POSITION = "result_position"
        const val RESULT_DURATION = "result_duration"
        const val RESULT_COMPLETED = "result_completed"

        fun createIntent(
            context: Context,
            serverUrl: String,
            folderItems: List<LibraryItem>,
            selectedMediaId: String,
        ): Intent {
            val videos = folderItems.filter { it.type == LibraryItemType.Video }
            val startIndex = videos.indexOfFirst { it.mediaId == selectedMediaId }.coerceAtLeast(0)
            return Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_SERVER_URL, serverUrl)
                .putExtra(EXTRA_START_INDEX, startIndex)
                .putStringArrayListExtra(EXTRA_QUEUE_MEDIA_IDS, ArrayList(videos.map { it.mediaId }))
                .putStringArrayListExtra(EXTRA_QUEUE_VIDEO_PATHS, ArrayList(videos.map { it.path }))
                .putStringArrayListExtra(EXTRA_QUEUE_TITLES, ArrayList(videos.map { it.title }))
                .putExtra(EXTRA_QUEUE_POSITIONS, videos.map { it.progress.positionSeconds }.toDoubleArray())
                .putExtra(EXTRA_QUEUE_DURATIONS, videos.map { it.progress.durationSeconds }.toDoubleArray())
                .putExtra(EXTRA_QUEUE_COMPLETED, videos.map { it.progress.completed }.toBooleanArray())
        }
    }
}

@Composable
private fun PlayerScreen(
    player: ExoPlayer,
    title: String,
    error: String?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { context ->
                (LayoutInflater.from(context)
                    .inflate(R.layout.view_player, null, false) as PlayerView).apply {
                    this.player = player
                    useController = true
                    findViewById<android.view.View>(R.id.exo_skip_back_30)
                        .setOnClickListener { seekBackThirtySeconds(player) }
                    findViewById<android.view.View>(R.id.exo_skip_forward_30)
                        .setOnClickListener { seekForwardThirtySeconds(player) }
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        if (error != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color(0xDD101625), MaterialTheme.shapes.medium)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(text = title, color = Color.White, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                Text(text = error, color = Color.White)
                Spacer(Modifier.height(16.dp))
                Row {
                    TextButton(onClick = onBack) { Text("Voltar") }
                    Button(onClick = onRetry) { Text("Tentar novamente") }
                }
            }
        }
    }
}

private fun seekBackThirtySeconds(player: Player) {
    val targetPosition = (player.currentPosition - 30_000L).coerceAtLeast(0L)
    player.seekTo(player.currentMediaItemIndex, targetPosition)
}

private fun seekForwardThirtySeconds(player: Player) {
    val requestedPosition = player.currentPosition + 30_000L
    val duration = player.duration
    val targetPosition = if (duration > 0) minOf(requestedPosition, duration) else requestedPosition
    player.seekTo(player.currentMediaItemIndex, targetPosition)
}
