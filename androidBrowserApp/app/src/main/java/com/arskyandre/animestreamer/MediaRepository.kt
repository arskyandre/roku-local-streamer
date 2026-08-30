package com.arskyandre.animestreamer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class ApiException(val statusCode: Int, message: String) : IOException(message)

class MediaRepository(
    private val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    },
) {
    suspend fun status(serverUrl: String): ServerStatus =
        get(serverUrl.trimEnd('/') + "/api/status")

    suspend fun library(serverUrl: String, path: String): List<LibraryItem> {
        val query = buildList {
            if (path.isNotBlank()) add("path=${encode(path)}")
            add("device_id=${encode(AppConfig.SHARED_PROFILE_ID)}")
        }.joinToString("&")
        val dtos: List<LibraryItemDto> = get(serverUrl.trimEnd('/') + "/api/library?$query")
        return dtos.map { it.toDomain(serverUrl) }
    }

    suspend fun saveProgress(serverUrl: String, update: ProgressUpdate): ProgressResponse =
        post(serverUrl.trimEnd('/') + "/api/progress", json.encodeToString(update))

    suspend fun toggleFolder(serverUrl: String, path: String): FolderToggleResponse =
        post(
            serverUrl.trimEnd('/') + "/api/progress/folder-toggle",
            json.encodeToString(FolderToggleRequest(path = path)),
        )

    fun videoUrl(serverUrl: String, path: String): String =
        serverUrl.trimEnd('/') + path

    private suspend inline fun <reified T> get(url: String): T =
        request(method = "GET", url = url)

    private suspend inline fun <reified T> post(url: String, body: String): T =
        request(method = "POST", url = url, body = body)

    private suspend inline fun <reified T> request(
        method: String,
        url: String,
        body: String? = null,
    ): T = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.useCaches = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.bufferedWriter(StandardCharsets.UTF_8).use { it.write(body) }
            }
            val statusCode = connection.responseCode
            val responseText = (
                if (statusCode in 200..299) connection.inputStream else connection.errorStream
                )?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (statusCode !in 200..299) {
                val message = runCatching {
                    json.parseToJsonElement(responseText).jsonObject["error"]?.toString()?.trim('"')
                }.getOrNull() ?: "Falha HTTP $statusCode"
                throw ApiException(statusCode, message)
            }
            json.decodeFromString<T>(responseText)
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.toString())
}

class ServerPreferences(context: android.content.Context) {
    private val preferences = context.getSharedPreferences("anime_streamer", android.content.Context.MODE_PRIVATE)

    var lastServerUrl: String?
        get() = preferences.getString("last_server_url", null)
        set(value) {
            preferences.edit().apply {
                if (value == null) remove("last_server_url") else putString("last_server_url", value)
            }.apply()
        }
}
