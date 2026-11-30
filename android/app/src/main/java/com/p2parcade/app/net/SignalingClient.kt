package com.p2parcade.app.net

import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Manages the persistent TCP signaling connection and the shared UDP socket
 * used first for NAT endpoint probing and then handed directly to P2PNetplayEngine
 * so the NAT port mapping stays intact.
 */
object SignalingSession {
    interface Listener {
        fun onWelcome(code: String, publicUdpHint: String)
        fun onMatchReady(match: MatchInfo)
        fun onError(message: String)
        fun onDisconnected(reason: String)
    }

    private val ioExecutor = Executors.newSingleThreadExecutor()

    @Volatile var listener: Listener? = null
    @Volatile var myCode: String = ""
        private set
    @Volatile var activeMatch: MatchInfo? = null
    @Volatile var udpSocket: DatagramSocket? = null
        private set

    private var tcpSocket: Socket? = null
    private var writer: BufferedWriter? = null
    private var serverHost: String = "10.0.2.2"
    private var running = false

    fun connect(host: String, port: Int, clientName: String = "AndroidPlayer", fallbackHost: String? = null) {
        disconnect()
        serverHost = host
        running = true

        Thread {
            try {
                var activeHost = host
                var sock = Socket()
                try {
                    sock.connect(InetSocketAddress(host, port), 4500)
                } catch (e: Exception) {
                    try { sock.close() } catch (_: Exception) {}
                    if (!fallbackHost.isNullOrBlank() && fallbackHost != host) {
                        activeHost = fallbackHost
                        sock = Socket()
                        sock.connect(InetSocketAddress(fallbackHost, port), 4500)
                    } else {
                        throw e
                    }
                }
                serverHost = activeHost
                tcpSocket = sock
                writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))

                // Bind a single reusable UDP socket for NAT probing & P2P
                val udp = DatagramSocket()
                udpSocket = udp

                sendJson(JSONObject().apply {
                    put("type", "hello")
                    put("client_name", clientName)
                    put("rom_hash", "prototype-v1")
                })

                while (running) {
                    val line = reader.readLine() ?: break
                    handleLine(line, activeHost, udp)
                }
            } catch (e: Exception) {
                if (running) {
                    listener?.onDisconnected("连接断开: ${e.message}")
                }
            } finally {
                running = false
            }
        }.start()
    }

    private fun handleLine(line: String, host: String, udp: DatagramSocket) {
        val obj = JSONObject(line)
        when (obj.optString("type")) {
            "welcome" -> {
                val code = obj.getString("code")
                val token = obj.getString("token")
                val udpPort = obj.getInt("udp_port")
                myCode = code

                // Send UDP probe so the server learns our public UDP endpoint
                val probeBytes = UdpProtocol.buildProbe(token)
                val serverInet = InetAddress.getByName(host)
                val probePkt = DatagramPacket(probeBytes, probeBytes.size, serverInet, udpPort)
                udp.send(probePkt)

                // Try reading ProbeAck quickly (non-fatal if delayed)
                var publicHint = "UDP 已探测"
                try {
                    udp.soTimeout = 1500
                    val ackBuf = ByteArray(128)
                    val ackPkt = DatagramPacket(ackBuf, ackBuf.size)
                    udp.receive(ackPkt)
                    if (ackPkt.length > 3 && ackBuf[2] == UdpProtocol.PKT_PROBE_ACK) {
                        publicHint = String(ackBuf, 3, ackPkt.length - 3, Charsets.UTF_8)
                    }
                } catch (_: Exception) {
                } finally {
                    udp.soTimeout = 0
                }
                listener?.onWelcome(code, publicHint)
            }

            "match_ready" -> {
                val match = MatchInfo(
                    sessionId = obj.getLong("session_id"),
                    role = obj.getInt("role"),
                    peerCode = obj.getString("peer_code"),
                    peerName = obj.optString("peer_name", "Friend"),
                    peerUdp = obj.optString("peer_udp", ""),
                    serverHost = host,
                    relayUdpPort = obj.getInt("relay_udp_port"),
                    romHash = obj.optString("rom_hash", "prototype-v1")
                )
                activeMatch = match
                listener?.onMatchReady(match)
            }

            "error" -> {
                listener?.onError(obj.optString("message", "未知错误"))
            }

            "peer_left" -> {
                listener?.onError(obj.optString("reason", "好友已离开"))
            }
        }
    }

    fun connectToFriend(friendCode: String) {
        sendJson(JSONObject().apply {
            put("type", "connect")
            put("target_code", friendCode.trim())
            put("rom_hash", "prototype-v1")
        })
    }

    fun leaveMatch() {
        activeMatch = null
        sendJson(JSONObject().apply { put("type", "leave") })
    }

    private fun sendJson(obj: JSONObject) {
        ioExecutor.execute {
            try {
                writer?.let {
                    it.write(obj.toString())
                    it.newLine()
                    it.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun disconnect() {
        running = false
        try { tcpSocket?.close() } catch (_: Exception) {}
        try { udpSocket?.close() } catch (_: Exception) {}
        tcpSocket = null
        udpSocket = null
        writer = null
        myCode = ""
        activeMatch = null
    }
}
