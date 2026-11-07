package app.openfit.link

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Keeps the watch from filling up. A recording file is deleted once the iPhone has confirmed it holds every byte of it;
 * the session being recorded right now is never touched. As a safety net, sessions older than 10 days are dropped, and
 * if the total passes 150 MB the oldest go first, so a phone that stays away for weeks cannot fill the watch.
 */
object Retention {
    private const val MAX_AGE_MS = 10 * 24 * 3_600_000L
    private const val MAX_BYTES = 150L * 1024 * 1024

    private fun root(ctx: Context) = File(ctx.filesDir, "rec")

    /** [acked] maps "session/file.csv" to the byte count the iPhone has confirmed. */
    fun prune(ctx: Context, session: String?, acked: Map<String, Long>) {
        val active = session ?: RecorderService.session
        val sessions = root(ctx).listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        var freed = 0L
        for (dir in sessions) {
            if (dir.name == active) continue
            val ageMs = System.currentTimeMillis() - (runCatching { fmt.parse(dir.name)!!.time }.getOrDefault(System.currentTimeMillis()))
            dir.listFiles()?.forEach { f ->
                val confirmed = acked["${dir.name}/${f.name}"]
                if (confirmed != null && confirmed == f.length()) { freed += f.length(); f.delete() }
                else if (ageMs > MAX_AGE_MS) { freed += f.length(); f.delete() }
            }
            if (dir.listFiles().isNullOrEmpty()) dir.delete()
        }
        // Size cap: oldest finished sessions first.
        var total = root(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        for (dir in root(ctx).listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()) {
            if (total <= MAX_BYTES) break
            if (dir.name == active) continue
            total -= dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            dir.deleteRecursively()
        }
        if (freed > 0) LinkLog.log("cleanup: freed ${freed / 1024} KB")
    }

    private val pending = StringBuilder()

    /** Receives the iPhone's confirmation list in ordered pieces (bit 0 starts a list, bit 1 ends it), then prunes. */
    fun receive(ctx: Context, flag: Int, text: String) {
        if (flag and 1 != 0) pending.setLength(0)
        pending.append(text)
        if (flag and 2 == 0) return
        val acked = pending.lines().mapNotNull { l -> l.split(',').takeIf { it.size == 2 }?.let { it[0] to (it[1].toLongOrNull() ?: -1L) } }.toMap()
        prune(ctx, null, acked)
    }
}
