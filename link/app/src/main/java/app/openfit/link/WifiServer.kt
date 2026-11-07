package app.openfit.link

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.ServerSocket
import java.net.Socket

/**
 * Minimal HTTP server for the Wi-Fi fast lane. The iPhone learns "ip:port" over Bluetooth, then downloads over Wi-Fi.
 * Test endpoint: GET /test?size=N streams N bytes of the same deterministic pattern as the Bluetooth test file.
 */
class WifiServer(private val ctx: Context, private val log: (String) -> Unit) {
    private var server: ServerSocket? = null

    fun start() {
        val s = ServerSocket(0).also { server = it }
        Thread {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                Thread { serve(c) }.start()
            }
        }.start()
        log("wifi server on port ${s.localPort}")
    }

    fun stop() { runCatching { server?.close() } }

    /** "ip:port" of this watch on the local Wi-Fi network, or null when it is not on Wi-Fi. */
    fun address(): String? {
        val port = server?.localPort ?: return null
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val ip = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress ?: return null
        return "$ip:$port"
    }

    private fun serve(sock: Socket) {
        sock.use {
            val reader = sock.getInputStream().bufferedReader()
            val request = reader.readLine() ?: return
            while (true) { val h = reader.readLine(); if (h.isNullOrEmpty()) break }
            val size = Regex("size=(\\d+)").find(request)?.groupValues?.get(1)?.toLongOrNull()?.coerceIn(1, 64L * 1024 * 1024) ?: (4L * 1024 * 1024)
            val out = sock.getOutputStream().buffered(64 * 1024)
            out.write("HTTP/1.1 200 OK\r\nContent-Length: $size\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n".toByteArray())
            val buf = ByteArray(64 * 1024)
            var pos = 0L
            val t0 = System.nanoTime()
            while (pos < size) {
                val n = minOf(buf.size.toLong(), size - pos).toInt()
                for (i in 0 until n) buf[i] = LinkServer.testByte((pos + i).toInt())
                out.write(buf, 0, n); pos += n
            }
            out.flush()
            val s = (System.nanoTime() - t0) / 1e9
            log("wifi: sent $size bytes in %.1fs (%.1f MB/s)".format(s, size / 1048576.0 / s))
        }
    }
}
