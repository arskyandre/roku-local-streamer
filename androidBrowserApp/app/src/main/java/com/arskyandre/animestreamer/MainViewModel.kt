package com.arskyandre.animestreamer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class LibraryLoadState { Idle, Loading, Ready, Empty, Error }

data class MainUiState(
    val connected: Boolean = false,
    val connectionMessage: String = "Procurando o servidor na rede local...",
    val serverUrl: String = "",
    val serverName: String = "",
    val manualConnectionAvailable: Boolean = false,
    val manualConnectionError: String? = null,
    val currentPath: String = "",
    val items: List<LibraryItem> = emptyList(),
    val libraryState: LibraryLoadState = LibraryLoadState.Idle,
    val libraryError: String? = null,
    val transientMessage: String? = null,
) {
    val breadcrumb: String
        get() = if (currentPath.isBlank()) "Biblioteca"
        else "Biblioteca > " + currentPath.replace("/", " > ")
}

class MainViewModel : ViewModel() {
    private val repository = AppGraph.repository
    private val preferences = AppGraph.preferences
    private val discovery = AppGraph.discovery
    private val progressSaves = AppGraph.progressSaves

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val pathHistory = mutableListOf<String>()
    private var connectionJob: Job? = null
    private var libraryJob: Job? = null

    private val removeProgressListener = progressSaves.addProgressListener(::updateVideoProgress)
    private val removeErrorListener = progressSaves.addErrorListener { message ->
        _uiState.update { it.copy(transientMessage = message) }
    }

    init {
        startAutomaticConnection()
    }

    fun startAutomaticConnection() {
        connectionJob?.cancel()
        connectionJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    connected = false,
                    connectionMessage = "Procurando o servidor na rede local...",
                    manualConnectionError = null,
                )
            }

            val remembered = preferences.lastServerUrl
            if (!remembered.isNullOrBlank()) {
                val rememberedStatus = runCatching { repository.status(remembered) }.getOrNull()
                if (rememberedStatus != null && isValidServer(rememberedStatus)) {
                    connect(remembered, rememberedStatus.name)
                    return@launch
                }
            }

            while (isActive) {
                _uiState.update {
                    it.copy(connectionMessage = "Procurando o servidor na rede local...")
                }
                val response = discovery.discoverOnce()
                if (response != null) {
                    val status = runCatching { repository.status(response.baseUrl) }.getOrNull()
                    if (status != null && isValidServer(status)) {
                        connect(response.baseUrl, response.name)
                        return@launch
                    }
                }
                _uiState.update {
                    it.copy(
                        connectionMessage = "Servidor não encontrado, tentando novamente...",
                        manualConnectionAvailable = true,
                    )
                }
                delay(5_000)
            }
        }
    }

    fun connectManually(input: String) {
        connectionJob?.cancel()
        connectionJob = viewModelScope.launch {
            val normalized = runCatching { normalizeServerUrl(input) }.getOrElse { error ->
                _uiState.update { it.copy(manualConnectionError = error.message ?: "Endereço inválido") }
                return@launch
            }
            _uiState.update {
                it.copy(
                    connectionMessage = "Conectando...",
                    manualConnectionError = null,
                )
            }
            val status = runCatching { repository.status(normalized) }.getOrElse {
                _uiState.update {
                    it.copy(
                        connectionMessage = "Servidor não encontrado, tentando novamente...",
                        manualConnectionAvailable = true,
                        manualConnectionError = "Não foi possível conectar a esse endereço",
                    )
                }
                return@launch
            }
            if (!isValidServer(status)) {
                _uiState.update { it.copy(manualConnectionError = "Esse endereço não é um servidor Anime Stream") }
                return@launch
            }
            connect(normalized, status.name)
        }
    }

    private fun connect(serverUrl: String, serverName: String) {
        preferences.lastServerUrl = serverUrl
        pathHistory.clear()
        _uiState.update {
            it.copy(
                connected = true,
                serverUrl = serverUrl,
                serverName = serverName,
                connectionMessage = "Conectado a: $serverName",
                manualConnectionError = null,
                currentPath = "",
            )
        }
        loadLibrary("")
    }

    fun refreshLibrary() = loadLibrary(_uiState.value.currentPath)

    fun openFolder(path: String) {
        pathHistory += _uiState.value.currentPath
        _uiState.update { it.copy(currentPath = path) }
        loadLibrary(path)
    }

    fun goToParentFolder(): Boolean {
        if (_uiState.value.currentPath.isBlank()) return false
        val parent = pathHistory.removeLastOrNull() ?: ""
        _uiState.update { it.copy(currentPath = parent) }
        loadLibrary(parent)
        return true
    }

    private fun loadLibrary(path: String) {
        val serverUrl = _uiState.value.serverUrl
        if (serverUrl.isBlank()) return
        libraryJob?.cancel()
        libraryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    libraryState = LibraryLoadState.Loading,
                    libraryError = null,
                    items = emptyList(),
                )
            }
            runCatching { repository.library(serverUrl, path) }
                .onSuccess { items ->
                    _uiState.update {
                        it.copy(
                            items = items,
                            libraryState = if (items.isEmpty()) LibraryLoadState.Empty else LibraryLoadState.Ready,
                        )
                    }
                }
                .onFailure {
                    _uiState.update { state ->
                        state.copy(
                            libraryState = LibraryLoadState.Error,
                            libraryError = "Não foi possível carregar a biblioteca",
                        )
                    }
                }
        }
    }

    fun toggleCompletion(item: LibraryItem) {
        val serverUrl = _uiState.value.serverUrl
        if (serverUrl.isBlank()) return
        if (item.type == LibraryItemType.Video) {
            val markUnwatched = item.progress.completed || item.progress.percent > 85
            val position = if (markUnwatched) 0.0 else item.progress.durationSeconds
            progressSaves.enqueue(
                serverUrl,
                ProgressUpdate(
                    mediaId = item.mediaId,
                    positionSeconds = position,
                    durationSeconds = item.progress.durationSeconds,
                    completed = !markUnwatched,
                ),
            )
            return
        }

        val previous = item.progress
        updateFolderProgress(item.path, !previous.completed)
        viewModelScope.launch {
            runCatching { repository.toggleFolder(serverUrl, item.path) }
                .onSuccess { updateFolderProgress(it.path, it.completed) }
                .onFailure {
                    updateFolderProgress(item.path, previous.completed)
                    _uiState.update { it.copy(transientMessage = "Não foi possível atualizar a pasta") }
                }
        }
    }

    fun applyPlayerProgress(mediaId: String, position: Double, duration: Double, completed: Boolean) {
        updateVideoProgress(
            mediaId,
            ProgressDto(
                positionSeconds = position,
                durationSeconds = duration,
                percent = ProgressRules.percent(position, duration, completed),
                completed = completed,
            ),
        )
    }

    private fun updateVideoProgress(mediaId: String, progress: ProgressDto) {
        _uiState.update { state ->
            state.copy(items = state.items.map { item ->
                if (item.type == LibraryItemType.Video && item.mediaId == mediaId) {
                    item.copy(progress = progress)
                } else item
            })
        }
    }

    private fun updateFolderProgress(path: String, completed: Boolean) {
        _uiState.update { state ->
            state.copy(items = state.items.map { item ->
                if (item.type == LibraryItemType.Folder && item.path == path) {
                    item.copy(progress = item.progress.copy(percent = if (completed) 100 else 0, completed = completed))
                } else item
            })
        }
    }

    fun consumeTransientMessage() {
        _uiState.update { it.copy(transientMessage = null) }
    }

    override fun onCleared() {
        removeProgressListener()
        removeErrorListener()
        super.onCleared()
    }
}
