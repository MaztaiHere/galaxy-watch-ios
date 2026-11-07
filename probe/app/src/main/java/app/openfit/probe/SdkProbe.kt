package app.openfit.probe

import android.bluetooth.BluetoothManager
import android.content.Context
import com.samsung.android.service.health.tracking.ConnectionListener
import com.samsung.android.service.health.tracking.HealthTracker
import com.samsung.android.service.health.tracking.HealthTrackerException
import com.samsung.android.service.health.tracking.HealthTrackingService
import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.HealthTrackerType
import com.samsung.android.service.health.tracking.data.PpgType
import com.samsung.android.service.health.tracking.data.TrackerUserProfile
import com.samsung.android.service.health.tracking.data.ValueKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

interface ProbeUi {
    fun line(s: String)
    fun prompt(s: String)
    fun buzz()
}

/** One-shot sensor probe. Steps that need the wearer's hands come first, hands-free steps after. */
class SdkProbe(private val ctx: Context, private val ui: ProbeUi) {

    suspend fun run() {
        bluetoothCaps()
        val connected = CompletableDeferred<String>()
        val service = HealthTrackingService(object : ConnectionListener {
            override fun onConnectionSuccess() { connected.complete("ok") }
            override fun onConnectionEnded() {}
            override fun onConnectionFailed(e: HealthTrackerException) {
                connected.complete("FAILED code=${e.errorCode} resolvable=${e.hasResolution()} msg=${e.message}")
            }
        }, ctx.applicationContext)
        service.connectService()
        val result = withTimeoutOrNull(15_000) { connected.await() } ?: "TIMEOUT"
        ui.line("SDK connect: $result")
        if (result != "ok") return
        ui.line("SDK trackers: " + service.trackingCapability.supportHealthTrackerTypes.joinToString { it.name })

        // ---- Steps that need your hands ----
        // Placeholder profile: raw impedance is real, the derived body-composition numbers are NOT (dummy values).
        val dummy = TrackerUserProfile.Builder().setHeight(170f).setWeight(70f).setAge(30).setGender(1).build()
        countdown("1/3 BODY COMP: rest TWO fingers (one on each button) and hold still", 6)
        test(service, "BIA_ON_DEMAND", HealthTrackerType.BIA_ON_DEMAND, null, dummy, 30, 3) { dp -> bia(dp) }

        countdown("1b BODY COMP again, plain BIA tracker: two fingers, hold still", 6)
        test(service, "BIA(plain)", HealthTrackerType.BIA, null, dummy, 30, 3) { dp -> bia(dp) }

        countdown("2/3 ECG: rest a finger of your OTHER hand on the top button, hold still", 5)
        test(service, "ECG_ON_DEMAND", HealthTrackerType.ECG_ON_DEMAND, null, null, 30, 0, "ecg",
            { dp -> "${v(dp, ValueKey.EcgSet.ECG_MV)},${v(dp, ValueKey.EcgSet.LEAD_OFF)},${v(dp, ValueKey.EcgSet.SEQUENCE)}" }) { dp ->
            "mV=${v(dp, ValueKey.EcgSet.ECG_MV)} leadOff=${v(dp, ValueKey.EcgSet.LEAD_OFF)} seq=${v(dp, ValueKey.EcgSet.SEQUENCE)} ppgG=${v(dp, ValueKey.EcgSet.PPG_GREEN)}"
        }

        countdown("3/3 SpO2: keep your arm still and the watch snug", 5)
        test(service, "SPO2_ON_DEMAND", HealthTrackerType.SPO2_ON_DEMAND, null, null, 50, 0) { dp ->
            "spo2=${v(dp, ValueKey.SpO2Set.SPO2)} st=${v(dp, ValueKey.SpO2Set.STATUS)} hr=${v(dp, ValueKey.SpO2Set.HEART_RATE)} acc=${v(dp, ValueKey.SpO2Set.ACCURACY_FLAG)}"
        }

        // ---- Hands-free: just keep wearing it ----
        ui.prompt("Hands-free tests now. Just keep it on your wrist.")
        test(service, "SKIN_TEMPERATURE_ON_DEMAND", HealthTrackerType.SKIN_TEMPERATURE_ON_DEMAND, null, null, 20, 0) { dp -> skin(dp) }
        test(service, "HEART_RATE_CONTINUOUS", HealthTrackerType.HEART_RATE_CONTINUOUS, null, null, 20, 5) { dp ->
            "hr=${v(dp, ValueKey.HeartRateSet.HEART_RATE)} st=${v(dp, ValueKey.HeartRateSet.HEART_RATE_STATUS)} " +
                "ibi=${v(dp, ValueKey.HeartRateSet.IBI_LIST)} ibiSt=${v(dp, ValueKey.HeartRateSet.IBI_STATUS_LIST)}"
        }
        test(service, "ACCELEROMETER_CONTINUOUS+flush", HealthTrackerType.ACCELEROMETER_CONTINUOUS, null, null, 20, 3) { dp ->
            "x=${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_X)} y=${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_Y)} z=${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_Z)}"
        }
        test(service, "ACCELEROMETER(plain)+flush", HealthTrackerType.ACCELEROMETER, null, null, 15, 3) { dp ->
            "x=${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_X)} y=${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_Y)} z=${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_Z)}"
        }
        test(service, "PPG_CONTINUOUS(G+R+IR)", HealthTrackerType.PPG_CONTINUOUS, setOf(PpgType.GREEN, PpgType.RED, PpgType.IR), null, 15, 3) { dp ->
            "green=${v(dp, ValueKey.PpgSet.PPG_GREEN)}/${v(dp, ValueKey.PpgSet.GREEN_STATUS)} red=${v(dp, ValueKey.PpgSet.PPG_RED)}/${v(dp, ValueKey.PpgSet.RED_STATUS)} ir=${v(dp, ValueKey.PpgSet.PPG_IR)}/${v(dp, ValueKey.PpgSet.IR_STATUS)}"
        }
        test(service, "SKIN_TEMPERATURE_CONTINUOUS", HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS, null, null, 45, 5) { dp -> skin(dp) }
        service.disconnectService()
    }

    private fun bia(dp: DataPoint) =
        "status=${v(dp, ValueKey.BiaSet.STATUS)} progress=${v(dp, ValueKey.BiaSet.PROGRESS)} " +
            "Z=${v(dp, ValueKey.BiaSet.BODY_IMPEDANCE_MAGNITUDE)} ang=${v(dp, ValueKey.BiaSet.BODY_IMPEDANCE_DEGREE)} " +
            "fat%=${v(dp, ValueKey.BiaSet.BODY_FAT_RATIO)} fatKg=${v(dp, ValueKey.BiaSet.BODY_FAT_MASS)} water=${v(dp, ValueKey.BiaSet.TOTAL_BODY_WATER)} " +
            "muscle%=${v(dp, ValueKey.BiaSet.SKELETAL_MUSCLE_RATIO)} muscleKg=${v(dp, ValueKey.BiaSet.SKELETAL_MUSCLE_MASS)} bmr=${v(dp, ValueKey.BiaSet.BASAL_METABOLIC_RATE)}"

    private fun skin(dp: DataPoint) =
        "obj=${v(dp, ValueKey.SkinTemperatureSet.OBJECT_TEMPERATURE)} amb=${v(dp, ValueKey.SkinTemperatureSet.AMBIENT_TEMPERATURE)}"

    private suspend fun countdown(text: String, seconds: Int) {
        ui.prompt("$text — starting in ${seconds}s")
        delay(seconds * 1000L)
        ui.buzz()
    }

    private fun <T> v(dp: DataPoint, key: ValueKey<T>): String =
        runCatching { dp.getValue(key)?.toString() ?: "-" }.getOrDefault("err")

    private suspend fun test(
        service: HealthTrackingService, name: String, type: HealthTrackerType, ppg: Set<PpgType>?,
        profile: TrackerUserProfile?, seconds: Int, flushEvery: Int, csvName: String? = null, csvRow: ((DataPoint) -> String)? = null,
        describe: (DataPoint) -> String,
    ) {
        val tracker = runCatching {
            when {
                ppg != null -> service.getHealthTracker(type, ppg)
                profile != null -> service.getHealthTracker(type, profile)
                else -> service.getHealthTracker(type)
            }
        }.getOrElse { ui.line("TRACKER $name: could not create: $it"); return }

        var callbacks = 0; var points = 0; var first = 0L; var last = 0L
        val samples = mutableListOf<String>()
        val lastSamples = ArrayDeque<String>()
        val csv = StringBuilder()
        var error: String? = null
        tracker.setEventListener(object : HealthTracker.TrackerEventListener {
            override fun onDataReceived(list: MutableList<DataPoint>) {
                callbacks++
                for (dp in list) {
                    points++
                    if (first == 0L) first = dp.timestamp
                    last = dp.timestamp
                    if (samples.size < 3) samples += describe(dp)
                    if (csvRow != null) csv.append(dp.timestamp).append(',').append(csvRow(dp)).append('\n')
                    else { lastSamples.addLast(describe(dp)); if (lastSamples.size > 3) lastSamples.removeFirst() }
                }
            }
            override fun onFlushCompleted() {}
            override fun onError(e: HealthTracker.TrackerError) { error = e.name }
        })
        var elapsed = 0
        while (elapsed < seconds) {
            delay(1000); elapsed++
            if (flushEvery > 0 && elapsed % flushEvery == 0) runCatching { tracker.flush() }
        }
        runCatching { tracker.flush() }
        delay(700)
        tracker.unsetEventListener()
        val span = if (points > 1) last - first else 0
        val rate = if (span > 0) "%.1f points/s".format((points - 1) * 1000.0 / span) else "n/a"
        ui.line("TRACKER $name: callbacks=$callbacks points=$points over ${seconds}s, rate~$rate" + (error?.let { ", ERROR=$it" } ?: ""))
        samples.forEachIndexed { i, s -> ui.line("  first${i + 1}: $s") }
        lastSamples.forEachIndexed { i, s -> ui.line("  last${i + 1}: $s") }
        if (csvName != null && csv.isNotEmpty()) {
            java.io.File(ctx.filesDir, "$csvName.csv").writeText(csv.toString())
            ui.line("  saved files/$csvName.csv (${csv.length} bytes)")
        }
    }

    private fun bluetoothCaps() {
        val a = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return
        ui.line("BLE: multiAdv=${a.isMultipleAdvertisementSupported} le2M=${a.isLe2MPhySupported} coded=${a.isLeCodedPhySupported} extAdv=${a.isLeExtendedAdvertisingSupported} maxAdv=${a.leMaximumAdvertisingDataLength}")
    }
}
