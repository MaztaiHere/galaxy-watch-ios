package app.openfit.link

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Watch home screen: link status, music controls, and the latest log lines. */
class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var track: TextView
    private lateinit var log: TextView
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        LinkLog.init(this)
        // Optional development host for self-update and Wi-Fi upload: adb shell am start -n app.openfit.link/.MainActivity --es host <ip>
        intent.getStringExtra("host")?.let { Updater.setHost(this, it); LinkLog.log("update host set") }
        intent.getLongExtra("fetch", -1L).takeIf { it >= 0 }?.let { AncsClient.current?.debugFetch(it) }
        fun text(size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
            textSize = size; setTextColor(color); gravity = Gravity.CENTER; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        fun pill(label: String, onClick: () -> Unit) = Button(this).apply {
            this.text = label; setTextColor(Color.WHITE); textSize = 16f; isAllCaps = false
            background = GradientDrawable().apply { cornerRadius = 80f; setColor(0xFF2C2C2E.toInt()) }
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(0, 120, 1f).apply { setMargins(6, 6, 6, 6) }
        }
        status = text(13f, 0xFF8E8E93.toInt())
        track = text(15f, Color.WHITE, true).apply { maxLines = 2 }
        log = text(9f, 0xFF636366.toInt()).apply { gravity = Gravity.START }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pill("⏮") { AncsClient.current?.mediaCommand(AncsClient.CMD_PREVIOUS) })
            addView(pill("⏯") { AncsClient.current?.mediaCommand(AncsClient.CMD_TOGGLE) })
            addView(pill("⏭") { AncsClient.current?.mediaCommand(AncsClient.CMD_NEXT) })
        }
        val update = pill("Update from Mac") {
            notice("Checking for an update…")
            Thread { val msg = Updater.checkAndInstall(this); runOnUiThread { notice(msg) } }.start()
        }
        val forget = pill("Forget iPhone") {
            // Clears the watch's side of the pairing, so the iPhone and watch can pair fresh after a forget on the iPhone.
            val adapter = getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
            val phones = adapter.bondedDevices.filter { (it.name ?: "").contains("iPhone", ignoreCase = true) }
            if (phones.isEmpty()) notice("No iPhone is paired")
            phones.forEach { d ->
                val ok = runCatching { android.bluetooth.BluetoothDevice::class.java.getMethod("removeBond").invoke(d) as Boolean }
                LinkLog.log("forget ${d.name}: ${ok.getOrNull() ?: ok.exceptionOrNull()}")
                notice(if (ok.getOrNull() == true) "Forgot ${d.name}. Now pair again from the iPhone." else "Could not forget it here. Use Settings > Bluetooth.")
            }
        }
        val record = pill("Start recording") {
            startForegroundService(Intent(this, RecorderService::class.java))
            notice("Recording started")
        }
        val stopRecord = pill("Stop recording") {
            startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
            notice("Recording stopped")
        }
        val volume = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pill("Vol −") { AncsClient.current?.mediaCommand(AncsClient.CMD_VOLUME_DOWN) })
            addView(pill("Vol +") { AncsClient.current?.mediaCommand(AncsClient.CMD_VOLUME_UP) })
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 70, 60, 90)
            addView(text(18f, Color.WHITE, true).apply { this.text = "OpenFit" })
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; addView(update) })
            addView(status); addView(track); addView(controls); addView(volume)
            // The pill buttons use weighted widths, which only work inside a horizontal row.
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; addView(forget) })
            addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; addView(record); addView(stopRecord) })
            addView(log)
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); addView(column) })
        startForegroundService(Intent(this, LinkService::class.java))
        // Opening the app (re)starts recording unless it is already running, because Android only allows
        // a health recorder to start from a visible screen.
        if (RecorderService.stats.isEmpty()) startForegroundService(Intent(this, RecorderService::class.java))
        val needed = arrayOf(android.Manifest.permission.ANSWER_PHONE_CALLS, android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.CALL_PHONE,
            android.Manifest.permission.BODY_SENSORS, android.Manifest.permission.ACTIVITY_RECOGNITION)
            .filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), 1)   // lets the watch answer calls as a hands-free device
    }

    /** A message from a button, kept on screen for 20 seconds so the once-a-second refresh does not wipe it. */
    private var noticeText = ""
    private var noticeUntil = 0L
    private fun notice(text: String) { noticeText = text; noticeUntil = System.currentTimeMillis() + 20_000; status.text = text }

    private fun refresh() {
        val rec = RecorderService.stats.entries.joinToString(" ") { "${it.key}:${it.value.get()}" }
        if (System.currentTimeMillis() < noticeUntil) { handler.postDelayed(::refresh, 1000); return }
        status.text = (if (NowPlaying.connected) "iPhone linked · notifications on" else "Looking for your iPhone…") +
            (if (rec.isEmpty()) "\nNot recording" else "\nRecording $rec") + "\n" + LastSync.describe(this)
        track.text = if (NowPlaying.title.isEmpty()) (if (NowPlaying.playing) "Playing" else "Nothing playing") else "${NowPlaying.title}\n${NowPlaying.artist}"
        log.text = "build ${Updater.installedVersion(this)}\n" + LinkLog.tail().takeLast(5).joinToString("\n")
        handler.postDelayed(::refresh, 1000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("host")?.let { Updater.setHost(this, it); LinkLog.log("update host set") }
        intent.getLongExtra("fetch", -1L).takeIf { it >= 0 }?.let { AncsClient.current?.debugFetch(it) }
    }

    override fun onResume() { super.onResume(); refresh() }
    override fun onPause() { handler.removeCallbacksAndMessages(null); super.onPause() }
}
