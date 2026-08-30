package com.arskyandre.animestreamer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest

private val AppBackground = Color(0xFF080B14)
private val HeaderBackground = Color(0xFF0D1220)
private val CardBackground = Color(0xFF151B2A)
private val AccentBlue = Color(0xFFFF4F8B)
private val ProgressBlue = Color(0xFFFF4F8B)
private val CompletedGreen = Color(0xFF56D6A7)
private val MutedText = Color(0xFF97A1B8)

@Composable
fun MainScreen(
    state: MainUiState,
    onRefresh: () -> Unit,
    onRetryDiscovery: () -> Unit,
    onManualConnect: (String) -> Unit,
    onOpenFolder: (String) -> Unit,
    onBackFolder: () -> Boolean,
    onToggleCompletion: (LibraryItem) -> Unit,
    onPlayVideo: (LibraryItem) -> Unit,
    onMessageShown: () -> Unit,
) {
    var showManualDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(enabled = state.currentPath.isNotBlank()) {
        onBackFolder()
    }

    LaunchedEffect(state.connected) {
        if (state.connected) showManualDialog = false
    }

    LaunchedEffect(state.transientMessage) {
        state.transientMessage?.let {
            snackbarHostState.showSnackbar(it)
            onMessageShown()
        }
    }

    Scaffold(
        containerColor = AppBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            AppHeader(state)
            if (state.connected) {
                LibraryHeader(
                    state = state,
                    onBackFolder = onBackFolder,
                    onRefresh = onRefresh,
                )
                LibraryContent(
                    state = state,
                    onRefresh = onRefresh,
                    onOpenFolder = onOpenFolder,
                    onToggleCompletion = onToggleCompletion,
                    onPlayVideo = onPlayVideo,
                    modifier = Modifier.weight(1f),
                )
            } else {
                ConnectionPanel(
                    state = state,
                    onRetry = onRetryDiscovery,
                    onManual = { showManualDialog = true },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (showManualDialog) {
        ManualServerDialog(
            error = state.manualConnectionError,
            onDismiss = { showManualDialog = false },
            onConnect = onManualConnect,
        )
    }
}

@Composable
private fun AppHeader(state: MainUiState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HeaderBackground)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(5.dp)
                    .height(28.dp)
                    .background(AccentBlue),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "ANIME STREAM",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                letterSpacing = 1.sp,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(9.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (state.connected) CompletedGreen else AccentBlue),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = state.connectionMessage,
                color = MutedText,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun LibraryHeader(
    state: MainUiState,
    onBackFolder: () -> Boolean,
    onRefresh: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.currentPath.isNotBlank()) {
                IconButton(onClick = { onBackFolder() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar", tint = Color.White)
                }
            }
            Text(
                text = state.breadcrumb,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Atualizar", tint = Color.White)
            }
        }
        HorizontalDivider(color = Color(0xFF20273A))
    }
}

@Composable
private fun LibraryContent(
    state: MainUiState,
    onRefresh: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onToggleCompletion: (LibraryItem) -> Unit,
    onPlayVideo: (LibraryItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state.libraryState) {
        LibraryLoadState.Loading, LibraryLoadState.Idle -> StatePanel("Atualizando...", modifier, true)
        LibraryLoadState.Empty -> StatePanel("Nenhum item encontrado", modifier)
        LibraryLoadState.Error -> {
            Column(
                modifier = modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(state.libraryError.orEmpty(), color = Color.White)
                Spacer(Modifier.height(12.dp))
                Button(onClick = onRefresh) { Text("Tentar novamente") }
            }
        }
        LibraryLoadState.Ready -> {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(160.dp),
                modifier = modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(state.items, key = { it.stableKey }) { item ->
                    LibraryCard(
                        item = item,
                        onClick = {
                            if (item.type == LibraryItemType.Folder) onOpenFolder(item.path)
                            else onPlayVideo(item)
                        },
                        onToggleCompletion = { onToggleCompletion(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatePanel(message: String, modifier: Modifier, loading: Boolean = false) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(color = AccentBlue)
            Spacer(Modifier.height(16.dp))
        }
        Text(message, color = Color.White)
    }
}

@Composable
private fun LibraryCard(
    item: LibraryItem,
    onClick: () -> Unit,
    onToggleCompletion: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val thumbnailRequest = remember(context, item.thumbnailUrl) {
        ImageRequest.Builder(context)
            .data(item.thumbnailUrl)
            .size(512, 288)
            .build()
    }
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = CardBackground),
        shape = RoundedCornerShape(8.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF101625)),
            ) {
                if (item.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = thumbnailRequest,
                        contentDescription = "Miniatura de ${item.title}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = if (item.type == LibraryItemType.Folder) Icons.Default.Folder else Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = MutedText,
                            modifier = Modifier.size(34.dp),
                        )
                        Text(
                            if (item.type == LibraryItemType.Folder) "PASTA" else "VÍDEO",
                            color = MutedText,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                ProgressOverlay(item, Modifier.align(Alignment.BottomCenter))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .width(4.dp)
                        .height(52.dp)
                        .background(Color(0xFF3A4359)),
                )
                Text(
                    text = item.title,
                    color = Color(0xFFDDE1EA),
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp),
                )
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Ações", tint = Color.White)
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        val watched = item.progress.completed ||
                            (item.type == LibraryItemType.Video && item.progress.percent > 85)
                        DropdownMenuItem(
                            text = { Text(if (watched) "Marcar como não visto" else "Marcar como concluído") },
                            onClick = {
                                menuExpanded = false
                                onToggleCompletion()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressOverlay(item: LibraryItem, modifier: Modifier = Modifier) {
    val visible = item.type == LibraryItemType.Folder ||
        item.progress.completed ||
        item.progress.percent > 0
    if (!visible) return
    val completed = item.progress.completed
    val fraction = if (completed) 1f else item.progress.percent.coerceIn(0, 100) / 100f
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xB8080B14)),
    ) {
        Text(
            text = when {
                completed -> "Concluído"
                item.type == LibraryItemType.Folder -> "Não concluído"
                else -> "${item.progress.percent.coerceIn(0, 100)}% visto"
            },
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(5.dp)
                .background(Color(0xFF343C50)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(5.dp)
                    .background(if (completed) CompletedGreen else ProgressBlue),
            )
        }
    }
}

@Composable
private fun ConnectionPanel(
    state: MainUiState,
    onRetry: () -> Unit,
    onManual: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Default.Router, contentDescription = null, tint = AccentBlue, modifier = Modifier.size(52.dp))
        Spacer(Modifier.height(18.dp))
        Text(state.connectionMessage, color = Color.White)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = onRetry) { Text("Tentar novamente") }
            if (state.manualConnectionAvailable) {
                Button(onClick = onManual) { Text("Informar servidor") }
            }
        }
    }
}

@Composable
private fun ManualServerDialog(
    error: String?,
    onDismiss: () -> Unit,
    onConnect: (String) -> Unit,
) {
    var address by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Conectar manualmente") },
        text = {
            Column {
                Text("Informe o IP ou endereço do computador na rede local.")
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    singleLine = true,
                    label = { Text("Ex.: 192.168.1.10") },
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConnect(address) }, enabled = address.isNotBlank()) {
                Text("Conectar")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
