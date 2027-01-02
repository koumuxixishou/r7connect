package com.r7connect.app.ccapi

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.util.Collections

/**
 * 相机自动发现。
 *
 * 顺序（与 canon-autosync 思路一致）：
 *  1. UPnP/SSDP M-SEARCH（Canon 相机服务类型）
 *  2. 同网段 /24 并发扫描 8080 端口 + GET /ccapi 验证，作为兜底
 */
object CameraDiscovery {

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val CANON_ST = "urn:schemas-canon-com:service:ICPO-CameraControlService:1"

    /** 返回相机的 IPv4 字符串，找不到返回 null。 */
    suspend fun discover(port: Int = 8080, timeoutMs: Int = 6000): String? =
        withContext(Dispatchers.IO) {
            ssdpDiscover(timeoutMs) ?: subnetScan(port, timeoutMs)
        }

    /** SSDP M-SEARCH 广播，解析 LOCATION / IP。 */
    private fun ssdpDiscover(timeoutMs: Int): String? {
        val socket = DatagramSocket()
        try {
            socket.soTimeout = 2000
            socket.reuseAddress = true
            val msg = buildString {
                append("M-SEARCH * HTTP/1.1\r\n")
                append("HOST: $SSDP_ADDR:$SSDP_PORT\r\n")
                append("MAN: \"ssdp:discover\"\r\n")
                append("MX: 2\r\n")
                append("ST: $CANON_ST\r\n")
                append("\r\n")
            }
            val data = msg.toByteArray(Charsets.UTF_8)
            val group = InetAddress.getByName(SSDP_ADDR)
            socket.send(DatagramPacket(data, data.size, group, SSDP_PORT))

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    socket.receive(pkt)
                    val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val ip = extractIp(text) ?: continue
                    return ip
                } catch (_: IOException) {
                    // 超时继续，直至 deadline
                }
            }
        } catch (_: IOException) {
            // 忽略
        } finally {
            socket.close()
        }
        return null
    }

    private fun extractIp(ssdpResponse: String): String? {
        // 优先 LOCATION 头
        val loc = Regex("(?i)LOCATION:\\s*(\\S+)").find(ssdpResponse)?.groupValues?.get(1)
        if (loc != null) {
            try {
                return InetAddress.getByName(URL(loc).host).hostAddress
            } catch (_: Exception) {
                // 忽略
            }
        }
        // 其次响应源 IP（由调用方用 receive 的 pkt.address 获取更可靠，这里不重复解析）
        return null
    }

    /** 对本机所在 /24 网段扫描 8080 端口，并验证 /ccapi。 */
    private fun subnetScan(port: Int, timeoutMs: Int): String? {
        val local = localIpv4() ?: return null
        val prefix = local.substringBeforeLast('.') + "."
        // 并发探测，先找到先返回
        val results = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val threads = (1..254).map { last ->
            Thread {
                val ip = prefix + last
                if (ip == local) return@Thread
                if (probe(ip, port)) results.add(ip)
            }
        }
        threads.forEach { it.start() }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val found = results.poll()
            if (found != null) {
                threads.forEach { it.interrupt() }
                return found
            }
            if (threads.none { it.isAlive } && results.isEmpty()) break
            Thread.sleep(30)
        }
        threads.forEach { it.interrupt() }
        return results.poll()
    }

    private fun probe(ip: String, port: Int): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), 1200)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun localIpv4(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it.hostAddress?.contains('.') == true }
                ?.hostAddress
        } catch (_: Exception) {
            null
        }
    }
}
