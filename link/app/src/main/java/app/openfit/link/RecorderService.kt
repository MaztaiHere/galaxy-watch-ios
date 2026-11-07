package app.openfit.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.samsung.android.service.health.tracking.ConnectionListener
import com.samsung.android.service.health.tracking.HealthTracker
import com.samsung.android.service.health.tracking.HealthTrackerException
import com.samsung.android.service.health.tracking.HealthTrackingService
import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.HealthTrackerType
import com.samsung.android.service.health.tracking.data.PpgType
import com.samsung.android.service.health.tracking.data.ValueKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Records raw watch signals to CSV files under files/rec/<session>/ so the algorithms can be developed
 * and checked on real data. Trackers: heart rate + beat intervals, accelerometer, continuous skin
 * temperature, and optionally raw PPG (green/red/IR, battery hungry).
 */
class RecorderService : Service() {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var ppgOn = false
    private val rotation = android.os.Handler(android.os.Looper.getMainLooper())
    private var service: HealthTrackingService? = null
    private val trackers = mutableListOf<HealthTracker>()
    private val writers = mutableMapOf<String, BufferedWriter>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopRecording(); stopSelf(); return START_NOT_STICKY }
        if (running) return START_STICKY
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL).setContentTitle("OpenFit is recording")
            .setSmallIcon(android.R.drawable.ic_menu_info_details).setOngoing(true).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "openfit:rec").apply { acquire() }
        running = true
        ppgOn = intent?.getBooleanExtra(EXTRA_PPG, false) == true
        startRecording(ppg = ppgOn)
        return START_STICKY
    }

    /** Starts a fresh session every 6 hours, so finished sessions can be deleted once the iPhone has them. */
    private val rotate = object : Runnable {
        override fun run() {
            if (running) {
                stopRecording()
                wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "openfit:rec").apply { acquire() }
                running = true
                startRecording(ppgOn)
            }
            rotation.postDelayed(this, ROTATE_MS)
        }
    }

    private fun startRecording(ppg: Boolean) {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        Retention.prune(this, session = null, acked = emptyMap())   // enforce the age and size caps
        rotation.removeCallbacks(rotate); rotation.postDelayed(rotate, ROTATE_MS)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dir = File(filesDir, "rec/$stamp").also { it.mkdirs() }
        stats.clear(); session = stamp
        fun open(name: String, header: String) { writers[name] = File(dir, "$name.csv").bufferedWriter().also { it.write(header + "\n") } }
        open("events", "ts,event")
        open("hr", "ts,hr,status,ibi,ibiStatus")
        open("act", "ts,sumAbsDelta,n")   // motion summary per 10 s: all the sleep and activity analysis needs
        if (RAW_ACC) open("acc", "ts,x,y,z")
        open("skin", "ts,object,ambient")
        open("steps", "ts,steps")   // the watch's own step counter, a running total since boot
        if (ppg) open("ppg", "ts,green,red,ir,gs,rs,irs")
        event("start ppg=$ppg battery=${battery()}")

        service = HealthTrackingService(object : ConnectionListener {
            override fun onConnectionSuccess() { attach(ppg) }
            override fun onConnectionEnded() { event("sdk connection ended") }
            override fun onConnectionFailed(e: HealthTrackerException) { event("sdk connection failed code=${e.errorCode}") }
        }, applicationContext).also { it.connectService() }

        scope.launch {
            var tick = 0
            while (isActive) {
                delay(3000); tick++
                trackers.forEach { runCatching { it.flush() } }
                synchronized(writers) { writers.values.forEach { runCatching { it.flush() } } }
                if (tick % 100 == 0) event("battery=${battery()}")   // every ~5 min
            }
        }
        // Optional, best-effort push to a development receiver (algo/receiver.py); a failure just means "try again later".
        // Off unless a host has been set (see Updater.host).
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(10 * 60_000L)
                val host = Updater.host(this@RecorderService)
                if (host == null) { lastUpload = "no host set"; continue }
                if (!onWifi()) { lastUpload = "no wifi"; continue }
                val sent = runCatching { Uploader.syncAll(File(filesDir, "rec"), host) }.getOrDefault(-1)
                lastUpload = if (sent < 0) "unreachable" else "ok +$sent B"
                if (sent > 0) event("uploaded $sent bytes to $host")
            }
        }
    }

    private fun attach(ppg: Boolean) {
        val s = service ?: return
        track(s, "hr", HealthTrackerType.HEART_RATE_CONTINUOUS, null) { dp ->
            "${v(dp, ValueKey.HeartRateSet.HEART_RATE)},${v(dp, ValueKey.HeartRateSet.HEART_RATE_STATUS)}," +
                "${v(dp, ValueKey.HeartRateSet.IBI_LIST).replace(", ", ";").trim('[', ']')},${v(dp, ValueKey.HeartRateSet.IBI_STATUS_LIST).replace(", ", ";").trim('[', ']')}"
        }
        track(s, "acc", HealthTrackerType.ACCELEROMETER_CONTINUOUS, null) { dp ->
            "${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_X)},${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_Y)},${v(dp, ValueKey.AccelerometerSet.ACCELEROMETER_Z)}"
        }
        track(s, "skin", HealthTrackerType.SKIN_TEMPERATURE_CONTINUOUS, null) { dp ->
            "${v(dp, ValueKey.SkinTemperatureSet.OBJECT_TEMPERATURE)},${v(dp, ValueKey.SkinTemperatureSet.AMBIENT_TEMPERATURE)}"
        }
        if (ppg) track(s, "ppg", HealthTrackerType.PPG_CONTINUOUS, setOf(PpgType.GREEN, PpgType.RED, PpgType.IR)) { dp ->
            "${v(dp, ValueKey.PpgSet.PPG_GREEN)},${v(dp, ValueKey.PpgSet.PPG_RED)},${v(dp, ValueKey.PpgSet.PPG_IR)}," +
                "${v(dp, ValueKey.PpgSet.GREEN_STATUS)},${v(dp, ValueKey.PpgSet.RED_STATUS)},${v(dp, ValueKey.PpgSet.IR_STATUS)}"
        }
        startSteps()
        event("trackers attached: ${trackers.size}")
    }

    private var stepListener: android.hardware.SensorEventListener? = null
    private var lastStepWrite = 0L

    /** Steps from the watch's step-counter sensor, written at most every 30 seconds. */
    private fun startSteps() {
        val sm = getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
        val sensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_STEP_COUNTER) ?: run { event("no step counter"); return }
        val counter = AtomicLong().also { stats["steps"] = it }
        stepListener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                val now = System.currentTimeMillis()
                if (now - lastStepWrite < 30_000) return
                lastStepWrite = now
                writers["steps"]?.let { w -> synchronized(w) { w.write("$now,${e.values[0].toLong()}\n"); w.flush() } }
                counter.set(e.values[0].toLong())
            }
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
        }
        sm.registerListener(stepListener, sensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL, 60_000_000)
    }

    private var actEpoch = -1L
    private var actSum = 0.0
    private var actN = 0
    private var prevMag = Double.NaN
    private var prevTs = 0L

    /** Turns the 25 Hz accelerometer stream into one line per 10 seconds: the summed change in acceleration (in g) and the sample count. */
    private fun summariseMotion(list: List<DataPoint>, row: (DataPoint) -> String, counter: AtomicLong) {
        val w = writers["act"] ?: return
        synchronized(w) {
            for (dp in list) {
                val p = row(dp).split(',')
                val mag = Math.sqrt(p.mapNotNull { it.toDoubleOrNull() }.sumOf { it * it }) / 4096.0
                val epoch = dp.timestamp / 10_000
                if (actEpoch != -1L && epoch != actEpoch) { w.write("${actEpoch * 10_000},${"%.4f".format(Locale.US, actSum)},$actN\n"); actSum = 0.0; actN = 0 }
                actEpoch = epoch
                if (!prevMag.isNaN() && dp.timestamp - prevTs < 500) actSum += Math.abs(mag - prevMag)
                prevMag = mag; prevTs = dp.timestamp; actN++; counter.incrementAndGet()
            }
            w.flush()
        }
    }

    private fun track(s: HealthTrackingService, name: String, type: HealthTrackerType, ppg: Set<PpgType>?, row: (DataPoint) -> String) {
        val t = runCatching { if (ppg != null) s.getHealthTracker(type, ppg) else s.getHealthTracker(type) }
            .getOrElse { event("tracker $name unavailable: $it"); return }
        val counter = AtomicLong().also { stats[name] = it }
        t.setEventListener(object : HealthTracker.TrackerEventListener {
            override fun onDataReceived(list: MutableList<DataPoint>) {
                if (name == "acc" && !RAW_ACC) { summariseMotion(list, row, counter); return }
                val w = writers[name] ?: return
                synchronized(w) { for (dp in list) { w.write("${dp.timestamp},${row(dp)}\n"); counter.incrementAndGet() } }
            }
            override fun onFlushCompleted() {}
            override fun onError(e: HealthTracker.TrackerError) { event("tracker $name error ${e.name}") }
        })
        trackers += t
    }

    private fun v(dp: DataPoint, key: ValueKey<*>): String = runCatching { dp.getValue(key)?.toString() ?: "" }.getOrDefault("")

    /** Skip syncing entirely unless the watch is on Wi-Fi, so the radio is never woken just to fail. */
    private fun onWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun battery(): Int = (getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private fun event(text: String) {
        Log.i("OpenFitRec", text)
        writers["events"]?.let { synchronized(it) { it.write("${System.currentTimeMillis()},${text.replace(',', ';')}\n"); it.flush() } }
    }

    private fun stopRecording() {
        if (!running) return
        running = false
        event("stop battery=${battery()}")
        trackers.forEach { runCatching { it.flush(); it.unsetEventListener() } }
        trackers.clear()
        stepListener?.let { runCatching { (getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager).unregisterListener(it) } }
        stepListener = null
        runCatching { service?.disconnectService() }
        scope.cancel()
        synchronized(writers) { writers.values.forEach { runCatching { it.flush(); it.close() } }; writers.clear() }
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    override fun onDestroy() { stopRecording(); super.onDestroy() }

    companion object {
        const val RAW_ACC = false   // raw 25 Hz acceleration is about 60 MB a day; only turn on for research
        const val ROTATE_MS = 6 * 3_600_000L
        const val ACTION_STOP = "app.openfit.link.STOP"
        const val EXTRA_PPG = "ppg"
        private const val CHANNEL = "rec"
        val stats = java.util.concurrent.ConcurrentHashMap<String, AtomicLong>()
        @Volatile var session: String = ""
        @Volatile var lastUpload: String = "-"
    }
}
