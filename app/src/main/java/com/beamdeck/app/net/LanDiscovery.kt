package com.beamdeck.app.net

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * UDP local LAN discovery responder (runs on TV) & active scanner (runs on Phone).
 */
class TvDiscoveryResponder(
    private val context: Context,
    private val tvNameProvider: () -> String,
    private val tcpPortProvider: () -> Int,
    private val isVitronProvider: () -> Boolean
) {
    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        Thread({
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(BeamDeckPorts.UDP_DISCOVERY))
                    soTimeout = 1500
                }
                socket = sock
                val buf = ByteArray(1024)
                while (running) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                        if (msg == BeamDeckPorts.DISCOVER_MAGIC) {
                            val netInfo = LanNetworkUtil.getLocalNetworkInfo(context)
                            val reply = ProtocolJson.buildDiscoverReply(
                                name = tvNameProvider(),
                                ip = netInfo.ipAddress,
                                port = tcpPortProvider(),
                                isVitronTv = isVitronProvider(),
                                model = Build.MODEL.orEmpty(),
                                androidVersion = Build.VERSION.RELEASE.orEmpty()
                            )
                            val bytes = reply.toByteArray(Charsets.UTF_8)
                            val resp = DatagramPacket(bytes, bytes.size, packet.address, packet.port)
                            sock.send(resp)
                        }
                    } catch (_: SocketTimeoutException) {
                        // Continue loop
                    } catch (_: Throwable) {
                        if (!running) break
                    }
                }
            } catch (_: Throwable) {
                // Socket bind failed or closed
            } finally {
                stop()
            }
        }, "BeamDeck-UdpDiscovery").start()
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
    }
}

object PhoneLanScanner {
    suspend fun scanForTvs(
        context: Context,
        timeoutMs: Long = 2200L
    ): List<DiscoveredTv> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, DiscoveredTv>()
        val netInfo = LanNetworkUtil.getLocalNetworkInfo(context)
        val payload = BeamDeckPorts.DISCOVER_MAGIC.toByteArray(Charsets.UTF_8)

        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket().apply {
                broadcast = true
                soTimeout = 350
            }
            // Send discovery probe twice across all subnet broadcast addresses for reliability
            repeat(2) {
                for (bcast in netInfo.broadcastAddresses) {
                    runCatching {
                        val packet = DatagramPacket(payload, payload.size, bcast, BeamDeckPorts.UDP_DISCOVERY)
                        sock.send(packet)
                    }
                }
                val deadline = System.currentTimeMillis() + (timeoutMs / 2)
                val buf = ByteArray(2048)
                while (isActive && System.currentTimeMillis() < deadline) {
                    val resp = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(resp)
                        val body = String(resp.data, 0, resp.length, Charsets.UTF_8)
                        val tv = ProtocolJson.parseDiscoverReply(body, resp.address.hostAddress.orEmpty())
                        if (tv != null && tv.ip != netInfo.ipAddress) {
                            found[tv.ip] = tv
                        }
                    } catch (_: SocketTimeoutException) {
                        // Poll again until deadline
                    } catch (_: Throwable) {
                        break
                    }
                }
            }
        } catch (_: Throwable) {
            // Return whatever was discovered
        } finally {
            runCatching { sock?.close() }
        }
        found.values.toList()
    }
}
