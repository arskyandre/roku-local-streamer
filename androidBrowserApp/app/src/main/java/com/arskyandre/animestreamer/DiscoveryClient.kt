package com.arskyandre.animestreamer

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

class DiscoveryClient(context: Context) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun discoverOnce(): DiscoveryResponse? = withContext(Dispatchers.IO) {
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("anime-streamer-discovery")?.apply {
            setReferenceCounted(false)
        }
        runCatching { multicastLock?.acquire() }
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val payload = AppConfig.DISCOVERY_QUERY.toByteArray(Charsets.UTF_8)
                broadcastAddresses().forEach { address ->
                    runCatching {
                        socket.send(DatagramPacket(payload, payload.size, address, AppConfig.DISCOVERY_PORT))
                    }
                }

                val deadline = SystemClock.elapsedRealtime() + 3_000
                val buffer = ByteArray(2_048)
                while (SystemClock.elapsedRealtime() < deadline) {
                    val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)
                    socket.soTimeout = remaining.toInt()
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        return@withContext null
                    }
                    val response = runCatching {
                        json.decodeFromString<DiscoveryResponse>(
                            packet.data.decodeToString(packet.offset, packet.offset + packet.length),
                        )
                    }.getOrNull() ?: continue
                    if (isValidDiscovery(response)) {
                        val normalized = runCatching { normalizeServerUrl(response.baseUrl) }.getOrNull()
                            ?: continue
                        return@withContext response.copy(baseUrl = normalized)
                    }
                }
                null
            }
        } finally {
            if (multicastLock?.isHeld == true) runCatching { multicastLock.release() }
        }
    }

    private fun broadcastAddresses(): Set<InetAddress> {
        val addresses = linkedSetOf(InetAddress.getByName("255.255.255.255"))
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return addresses
        while (interfaces.hasMoreElements()) {
            val network = interfaces.nextElement()
            if (!runCatching { network.isUp && !network.isLoopback }.getOrDefault(false)) continue
            network.interfaceAddresses.mapNotNullTo(addresses) { it.broadcast }
        }
        return addresses
    }
}
