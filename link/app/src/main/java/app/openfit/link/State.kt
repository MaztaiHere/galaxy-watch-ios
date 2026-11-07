package app.openfit.link

import android.content.Context
import org.json.JSONObject

/** What the iPhone is playing, as reported over the Apple Media Service. */
object NowPlaying {
    @Volatile var title = ""
    @Volatile var artist = ""
    @Volatile var playing = false
    @Volatile var connected = false
    @Volatile var positionMs = 0L
    @Volatile var durationMs = 0L
    @Volatile var rate = 1f
    @Volatile var stamp = 0L   // SystemClock.elapsedRealtime() when positionMs was reported
}

/** The few numbers shown on the Today tile, pushed from the iPhone app over the link. */
data class Summary(val recovery: Int, val sleepMinutes: Int, val strain: Double, val hrv: Int, val restingHR: Int, val sample: Boolean) {
    val sleepText get() = "${sleepMinutes / 60} h ${sleepMinutes % 60} min"

    companion object {
        private const val KEY = "summary"
        fun save(ctx: Context, json: String) { ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).edit().putString(KEY, json).apply() }
        fun load(ctx: Context): Summary? = runCatching {
            val j = JSONObject(ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).getString(KEY, null) ?: return null)
            Summary(j.getInt("recovery"), j.getInt("sleepMinutes"), j.getDouble("strain"), j.getInt("hrv"), j.getInt("restingHR"), j.optBoolean("isSample", true))
        }.getOrNull()
    }
}

/** When the iPhone last finished downloading from this watch, as reported by the iPhone. */
object LastSync {
    fun save(ctx: Context, epochSeconds: Long) { ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).edit().putLong("lastSync", epochSeconds).apply() }
    fun load(ctx: Context): Long = ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).getLong("lastSync", 0L)

    fun describe(ctx: Context): String {
        val t = load(ctx)
        if (t == 0L) return "Not synced yet"
        val minutes = (System.currentTimeMillis() / 1000 - t) / 60
        return "Synced " + when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 24 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} d ago"
        }
    }
}

/** Name to phone number list sent from the iPhone app (with the person's permission), so the watch can place a call by name. */
object Contacts {
    private val buffer = StringBuilder()

    /** Chunks arrive in order: flag bit 0 starts a new list, bit 1 ends it. */
    fun receive(ctx: Context, flag: Int, text: String) {
        if (flag and 1 != 0) buffer.setLength(0)
        buffer.append(text)
        if (flag and 2 != 0) ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).edit().putString("contacts", buffer.toString()).apply()
    }

    private fun norm(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")

    /** The number for a caller shown as a name or as a number itself; null when unknown. */
    fun numberFor(ctx: Context, who: String): String? {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 6 && who.all { it.isDigit() || it in "+ -()" }) return digits
        val want = norm(who)
        val all = ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).getString("contacts", null) ?: return null
        return all.lineSequence().map { it.split('\t') }.firstOrNull { it.size == 2 && norm(it[0]) == want }?.get(1)
    }
}
