package app.openfit.link

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update over the local network, so a new build never needs a debugging connection.
 * The development computer (algo/receiver.py) serves /ota/version (a number) and /ota/link.apk. Android asks for one confirmation the first time.
 *
 * There is no built-in address. Set the computer's LAN address once, for example over adb:
 *   adb shell am start -n app.openfit.link/.MainActivity --es host <computer-ip>
 * It is stored on the watch and also used by the optional Wi-Fi uploader (Uploader.kt).
 */
object Updater {
    private const val PORT = 8765

    /** The development computer's address, or null when none has been set. */
    fun host(ctx: Context): String? =
        ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).getString("host", null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setHost(ctx: Context, host: String) {
        ctx.getSharedPreferences("openfit", Context.MODE_PRIVATE).edit().putString("host", host.trim()).apply()
    }

    fun installedVersion(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** Runs on the calling thread; call from a background thread. Returns a short status line. */
    fun checkAndInstall(ctx: Context): String {
        val host = host(ctx) ?: return "No update host set (see README)"
        val base = "http://$host:$PORT/ota"
        val latest = runCatching { fetch("$base/version").toString(Charsets.UTF_8).trim().toLong() }
            .onFailure { LinkLog.log("update: check failed: $it") }.getOrNull()
            ?: return "Mac not reachable (is the watch on Wi-Fi?)"
        val mine = installedVersion(ctx)
        if (latest <= mine) return "Up to date (build $mine)"
        val apk = runCatching { fetch("$base/link.apk") }.getOrNull() ?: return "Download failed"
        val file = File(ctx.cacheDir, "update.apk").also { it.writeBytes(apk) }
        return install(ctx, file, latest)
    }

    private fun fetch(url: String): ByteArray = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 4000; readTimeout = 60000
        if (responseCode != 200) error("http $responseCode")
        inputStream.use { it.readBytes() }
    }

    private fun install(ctx: Context, file: File, version: Long): String {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)   // silent when Android allows it
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            val intent = Intent(ctx, InstallResultReceiver::class.java).setPackage(ctx.packageName)
            val pending = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
        return "Installing build $version…"
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                LinkLog.log("update: waiting for your confirmation on the watch")
                @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
            }
            PackageInstaller.STATUS_SUCCESS -> LinkLog.log("update: installed")
            else -> LinkLog.log("update: failed status=$status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}

/** After an update or a reboot, bring the link service back up. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { context.startForegroundService(Intent(context, LinkService::class.java)) }
            .onFailure { LinkLog.init(context); LinkLog.log("could not restart the service automatically: $it") }
    }
}
