package app.openfit.probe

import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.health.services.client.HealthServices
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import java.io.File

/** Probe UI: big on-screen prompts + vibration, and every line is also saved to files/results.txt on the watch. */
class MainActivity : AppCompatActivity(), ProbeUi {
    private val out = StringBuilder()
    private lateinit var log: TextView
    private lateinit var banner: TextView
    private lateinit var file: File

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        file = File(filesDir, "results.txt").also { it.writeText("") }
        banner = TextView(this).apply { textSize = 17f; setPadding(36, 40, 36, 8); text = "Starting…" }
        log = TextView(this).apply { textSize = 9f; setPadding(36, 8, 36, 40) }
        val column = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(banner); addView(log)
        }
        setContentView(ScrollView(this).apply { addView(column) })
        lifecycleScope.launch { runAll() }
    }

    override fun line(s: String) {
        out.appendLine(s); Log.i("OpenFitProbe", s)
        file.appendText(s + "\n")
        log.text = out.toString().takeLast(1500)
    }

    override fun prompt(s: String) {
        banner.text = s
        line(">>> $s")
        buzz()
    }

    override fun buzz() {
        getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(350, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private suspend fun runAll() {
        line("Device ${Build.MODEL}  Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        val hs = HealthServices.getClient(this)
        runCatching { hs.measureClient.getCapabilitiesAsync().await() }
            .onSuccess { c -> line("Measure (live): " + c.supportedDataTypesMeasure.joinToString { it.name }) }
        SdkProbe(this, this).run()
        prompt("ALL DONE. You can take the watch off now.")
        line("Done.")
    }
}
