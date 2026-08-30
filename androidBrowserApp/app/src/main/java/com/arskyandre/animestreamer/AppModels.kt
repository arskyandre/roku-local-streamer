package com.arskyandre.animestreamer

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URI
import kotlin.math.roundToInt

object AppConfig {
    const val SHARED_PROFILE_ID = "600aa290-7dbb-56e8-9152-339efe62284b"
    const val DISCOVERY_PORT = 8765
    const val DISCOVERY_QUERY = "ROKU_ANIME_DISCOVER|1"
}

@Serializable
data class DiscoveryResponse(
    val service: String,
    val version: Int,
    val name: String,
    @SerialName("base_url") val baseUrl: String,
)

@Serializable
data class ServerStatus(
    val service: String,
    val version: Int,
    val name: String,
)

@Serializable
data class ProgressDto(
    @SerialName("position_seconds") val positionSeconds: Double = 0.0,
    @SerialName("duration_seconds") val durationSeconds: Double = 0.0,
    val percent: Int = 0,
    val completed: Boolean = false,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class ProgressResponse(
    @SerialName("device_id") val deviceId: String,
    @SerialName("media_id") val mediaId: String,
    @SerialName("position_seconds") val positionSeconds: Double,
    @SerialName("duration_seconds") val durationSeconds: Double,
    val percent: Int,
    val completed: Boolean,
    @SerialName("updated_at") val updatedAt: String? = null,
) {
    fun asProgress() = ProgressDto(
        positionSeconds = positionSeconds,
        durationSeconds = durationSeconds,
        percent = percent.coerceIn(0, 100),
        completed = completed,
        updatedAt = updatedAt,
    )
}

@Serializable
data class LibraryItemDto(
    val type: String,
    val name: String? = null,
    val title: String? = null,
    val path: String,
    val empty: Boolean = false,
    val thumbnail: String = "",
    @SerialName("media_id") val mediaId: String? = null,
    val format: String? = null,
    val progress: ProgressDto? = null,
)

@Serializable
data class ProgressUpdate(
    @SerialName("device_id") val deviceId: String = AppConfig.SHARED_PROFILE_ID,
    @SerialName("media_id") val mediaId: String,
    @SerialName("position_seconds") val positionSeconds: Double,
    @SerialName("duration_seconds") val durationSeconds: Double,
    val completed: Boolean,
)

@Serializable
data class FolderToggleRequest(
    @SerialName("device_id") val deviceId: String = AppConfig.SHARED_PROFILE_ID,
    val path: String,
)

@Serializable
data class FolderToggleResponse(
    val path: String,
    @SerialName("video_count") val videoCount: Int,
    val completed: Boolean,
    @SerialName("updated_videos") val updatedVideos: Int,
)

enum class LibraryItemType { Folder, Video }

data class LibraryItem(
    val type: LibraryItemType,
    val title: String,
    val path: String,
    val mediaId: String = "",
    val thumbnailUrl: String = "",
    val empty: Boolean = false,
    val progress: ProgressDto = ProgressDto(),
) {
    val stableKey: String get() = if (type == LibraryItemType.Video) mediaId else path
}

fun LibraryItemDto.toDomain(serverUrl: String): LibraryItem {
    val itemType = if (type == "folder") LibraryItemType.Folder else LibraryItemType.Video
    return LibraryItem(
        type = itemType,
        title = if (itemType == LibraryItemType.Folder) name.orEmpty() else title.orEmpty(),
        path = path,
        mediaId = mediaId.orEmpty(),
        thumbnailUrl = thumbnail.takeIf { it.isNotBlank() }?.let { serverUrl.trimEnd('/') + it }.orEmpty(),
        empty = empty,
        progress = progress ?: ProgressDto(),
    )
}

object ProgressRules {
    fun resumePosition(progress: ProgressDto): Double {
        if (progress.completed || progress.positionSeconds < 10.0) return 0.0
        val duration = progress.durationSeconds
        if (duration > 0.0) {
            if (progress.positionSeconds >= duration * 0.95) return 0.0
            if (duration >= 60.0 && progress.positionSeconds >= duration - 30.0) return 0.0
        }
        return progress.positionSeconds
    }

    fun isCompleted(positionSeconds: Double, durationSeconds: Double, explicit: Boolean = false): Boolean {
        if (explicit) return true
        if (durationSeconds <= 0.0) return false
        if (positionSeconds >= durationSeconds * 0.95) return true
        return durationSeconds >= 60.0 && positionSeconds >= durationSeconds - 30.0
    }

    fun percent(positionSeconds: Double, durationSeconds: Double, completed: Boolean): Int {
        if (completed) return 100
        if (durationSeconds <= 0.0) return 0
        return (positionSeconds * 100.0 / durationSeconds).roundToInt().coerceIn(0, 100)
    }

    fun optimistic(update: ProgressUpdate) = ProgressDto(
        positionSeconds = update.positionSeconds.coerceAtLeast(0.0),
        durationSeconds = update.durationSeconds.coerceAtLeast(0.0),
        percent = percent(update.positionSeconds, update.durationSeconds, update.completed),
        completed = update.completed,
    )
}

fun normalizeServerUrl(input: String): String {
    var candidate = input.trim().trimEnd('/')
    require(candidate.isNotBlank()) { "Informe o endereço do servidor" }
    if (!candidate.contains("://")) candidate = "http://$candidate"
    val parsed = URI(candidate)
    require(parsed.scheme.equals("http", ignoreCase = true)) { "O servidor deve usar http://" }
    require(!parsed.host.isNullOrBlank()) { "Endereço inválido" }
    require(parsed.rawPath.isNullOrBlank() || parsed.rawPath == "/") { "Use apenas o endereço, sem caminho" }
    val port = if (parsed.port == -1) 8080 else parsed.port
    require(port in 1..65535) { "Porta inválida" }
    return URI("http", null, parsed.host, port, null, null, null).toString()
}

fun isValidServer(status: ServerStatus): Boolean =
    status.service == "roku-media-server" && status.version == 1

fun isValidDiscovery(response: DiscoveryResponse): Boolean =
    response.service == "roku-media-server" &&
        response.version == 1 &&
        response.baseUrl.startsWith("http://")
