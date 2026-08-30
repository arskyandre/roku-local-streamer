package com.arskyandre.animestreamer

import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import okio.Path.Companion.toOkioPath
import coil3.SingletonImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

object AppGraph {
    @Volatile
    private var initialized = false

    lateinit var repository: MediaRepository
        private set
    lateinit var preferences: ServerPreferences
        private set
    lateinit var discovery: DiscoveryClient
        private set
    lateinit var progressSaves: ProgressSaveCoordinator
        private set

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            SingletonImageLoader.setSafe { appContext ->
                ImageLoader.Builder(appContext)
                    .diskCache {
                        DiskCache.Builder()
                            .directory(appContext.cacheDir.resolve("thumbnail_cache").toOkioPath())
                            .maxSizeBytes(64L * 1024 * 1024)
                            .build()
                    }
                    .build()
            }
            repository = MediaRepository()
            preferences = ServerPreferences(context.applicationContext)
            discovery = DiscoveryClient(context.applicationContext)
            progressSaves = ProgressSaveCoordinator(repository)
            initialized = true
        }
    }
}

class ProgressSaveCoordinator(
    private val repository: MediaRepository,
) {
    private data class PendingSave(val serverUrl: String, val update: ProgressUpdate)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = linkedMapOf<String, PendingSave>()
    private val progressListeners = CopyOnWriteArraySet<(String, ProgressDto) -> Unit>()
    private val errorListeners = CopyOnWriteArraySet<(String) -> Unit>()
    private var draining = false

    fun addProgressListener(listener: (String, ProgressDto) -> Unit): () -> Unit {
        progressListeners += listener
        return { progressListeners -= listener }
    }

    fun addErrorListener(listener: (String) -> Unit): () -> Unit {
        errorListeners += listener
        return { errorListeners -= listener }
    }

    fun enqueue(serverUrl: String, update: ProgressUpdate) {
        val safeUpdate = update.copy(
            positionSeconds = update.positionSeconds.coerceAtLeast(0.0).let {
                if (update.durationSeconds > 0.0) it.coerceAtMost(update.durationSeconds) else it
            },
            durationSeconds = update.durationSeconds.coerceAtLeast(0.0),
        )
        notifyProgress(safeUpdate.mediaId, ProgressRules.optimistic(safeUpdate))
        val startDrain = synchronized(pending) {
            pending[safeUpdate.mediaId] = PendingSave(serverUrl, safeUpdate)
            if (!draining) {
                draining = true
                true
            } else {
                false
            }
        }
        if (startDrain) scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            val next = synchronized(pending) {
                val entry = pending.entries.firstOrNull()
                if (entry == null) {
                    draining = false
                    null
                } else {
                    pending.remove(entry.key)
                }
            } ?: return

            runCatching { repository.saveProgress(next.serverUrl, next.update) }
                .onSuccess { response ->
                    val hasNewerSave = synchronized(pending) { pending.containsKey(response.mediaId) }
                    if (!hasNewerSave) notifyProgress(response.mediaId, response.asProgress())
                }
                .onFailure {
                    val hasNewerSave = synchronized(pending) { pending.containsKey(next.update.mediaId) }
                    if (!hasNewerSave) errorListeners.forEach { listener ->
                        listener("Não foi possível salvar o progresso")
                    }
                }
        }
    }

    private fun notifyProgress(mediaId: String, progress: ProgressDto) {
        progressListeners.forEach { it(mediaId, progress) }
    }
}
