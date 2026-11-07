package app.openfit.link

import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** Pushes recording files to the development receiver on the Mac. Stateless: the receiver says how much it already has. */
object Uploader {
    private const val CHUNK = 512 * 1024

    /** Returns bytes sent, or -1 if the receiver could not be reached. */
    fun syncAll(root: File, host: String, port: Int = 8765): Long {
        var sent = 0L
        for (session in root.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }) {
            for (file in session.listFiles { f -> f.isFile }.orEmpty().sortedBy { it.name }) {
                val n = syncFile(session.name, file, host, port)
                if (n < 0) return -1
                sent += n
            }
        }
        return sent
    }

    private fun syncFile(session: String, file: File, host: String, port: Int): Long {
        val base = "http://$host:$port"
        val q = "session=$session&file=${file.name}"
        var offset = get("$base/size?$q")?.trim()?.toLongOrNull() ?: return -1
        val length = file.length()
        var total = 0L
        var resyncs = 0
        RandomAccessFile(file, "r").use { raf ->
            while (offset < length) {
                val n = minOf(CHUNK.toLong(), length - offset).toInt()
                val buf = ByteArray(n).also { raf.seek(offset); raf.readFully(it) }
                val (code, body) = post("$base/upload?$q&offset=$offset", buf)
                when {
                    code == 200 -> { offset += n; total += n }
                    code == 409 && resyncs++ < 3 -> offset = body.trim().toLongOrNull() ?: return total
                    else -> return if (code < 0) -1 else total
                }
            }
        }
        return total
    }

    private fun get(url: String): String? = runCatching {
        (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 3000; readTimeout = 3000
            if (responseCode == 200) inputStream.bufferedReader().readText() else null
        }
    }.getOrNull()

    private fun post(url: String, body: ByteArray): Pair<Int, String> = runCatching {
        (URL(url).openConnection() as HttpURLConnection).run {
            requestMethod = "POST"; doOutput = true; connectTimeout = 3000; readTimeout = 8000
            setFixedLengthStreamingMode(body.size)
            outputStream.use { it.write(body) }
            val text = (if (responseCode in 200..299) inputStream else errorStream)?.bufferedReader()?.readText() ?: ""
            responseCode to text
        }
    }.getOrElse { -1 to "" }
}
