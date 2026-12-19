package com.nakib.halkaboard

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Release update check (1.2.0).
 *
 * Deliberately tiny: no libraries, no WorkManager, no background
 * service. A check runs only when the settings app opens or from a
 * once-a-day inexact alarm, at most once per 24 hours, on a short
 * background thread that dies when done. The keyboard (IME) never
 * touches the network, so typing speed cannot be affected.
 *
 * The latest release tag is read from the redirect of
 * github.com/<repo>/releases/latest (no GitHub API, so no API rate
 * limit). The APK asset is expected to follow the project's naming
 * convention: HalkaBoard-<version>.apk under tag v<version>.
 *
 * Privacy: the only network traffic is that one redirect request
 * (and, after the user taps the notification, the APK download).
 * Nothing typed, copied or stored by the keyboard is ever sent.
 * The whole feature can be turned off in Settings -> Updates.
 */
object UpdateCheck {

    private const val REPO = "nakib360/halka-board"
    private const val LATEST_URL =
        "https://github.com/$REPO/releases/latest"
    private const val PREFS = KbSettings.PREFS
    private const val KEY_LAST_CHECK = "update_last_check_ms"
    private const val KEY_NOTIFIED = "update_notified_version"
    private const val KEY_NOTIF_ASKED = "update_notif_permission_asked"
    private const val CHANNEL_ID = "updates"
    private const val NOTIFICATION_ID = 1200
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** "v1.3.0" / "1.3" -> [1,3,0]; null if not a plain version. */
    fun parseVersion(raw: String?): IntArray? {
        val s = raw?.trim()?.removePrefix("v")?.removePrefix("V")
            ?: return null
        if (!s.matches(Regex("""\d+(\.\d+){0,3}"""))) return null
        val parts = s.split('.').map { it.toIntOrNull() ?: return null }
        return IntArray(3) { i -> parts.getOrElse(i) { 0 } }
    }

    fun isNewer(candidate: String?, current: String?): Boolean {
        val c = parseVersion(candidate) ?: return false
        val cur = parseVersion(current) ?: return false
        for (i in 0 until 3) {
            if (c[i] != cur[i]) return c[i] > cur[i]
        }
        return false
    }

    fun apkUrl(version: String): String =
        "https://github.com/$REPO/releases/download/" +
            "v$version/HalkaBoard-$version.apk"

    fun currentVersion(context: Context): String = try {
        context.packageManager
            .getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (_: Exception) {
        "0"
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Check at most once per 24 h unless [force] (manual "Check now"
     * in Settings). [onResult] is called on the main thread with an
     * English message, only for manual checks.
     */
    fun maybeCheck(
        context: Context,
        force: Boolean = false,
        onResult: ((String) -> Unit)? = null
    ) {
        val app = context.applicationContext
        if (!KbSettings.load(app).updateCheckOn) {
            onResult?.invoke("Update check is off")
            return
        }
        val p = prefs(app)
        val now = System.currentTimeMillis()
        val last = try { p.getLong(KEY_LAST_CHECK, 0L) } catch (_: Exception) { 0L }
        if (!force && now - last < DAY_MS) return
        // Stamp the attempt first so failures cannot hammer GitHub.
        try { p.edit().putLong(KEY_LAST_CHECK, now).apply() } catch (_: Exception) {}
        Thread {
            val result = try {
                fetchLatestTag()
            } catch (_: Exception) {
                null
            }
            val main = Handler(Looper.getMainLooper())
            if (result == null) {
                if (onResult != null) main.post {
                    onResult("Update check failed. Check your connection.")
                }
                return@Thread
            }
            val version = result.removePrefix("v")
            if (isNewer(version, currentVersion(app))) {
                val already = try {
                    p.getString(KEY_NOTIFIED, null)
                } catch (_: Exception) { null }
                if (force || already != version) {
                    notifyUpdate(app, version)
                    try {
                        p.edit().putString(KEY_NOTIFIED, version).apply()
                    } catch (_: Exception) {}
                }
                if (onResult != null) main.post {
                    onResult("Update available: HalkaBoard $version")
                }
            } else if (onResult != null) {
                main.post { onResult("You're up to date") }
            }
        }.apply { isDaemon = true; name = "halka-update-check" }.start()
    }

    /** HEAD the /releases/latest URL and read the tag it redirects to. */
    private fun fetchLatestTag(): String? {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(LATEST_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = false
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "HalkaBoard")
            }
            val code = conn.responseCode
            if (code !in 300..399) return null
            val location = conn.getHeaderField("Location") ?: return null
            val tag = location.substringAfterLast("/tag/", "")
                .substringBefore('?').trim()
            return if (parseVersion(tag) != null) tag else null
        } finally {
            conn?.disconnect()
        }
    }

    private fun notifyUpdate(context: Context, version: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID, "Updates",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "HalkaBoard update notifications"
                    }
                )
            }
            val intent = Intent(context, UpdateActivity::class.java)
                .putExtra(UpdateActivity.EXTRA_VERSION, version)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            val pending = PendingIntent.getActivity(
                context, NOTIFICATION_ID, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(context, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION") Notification.Builder(context)
            }
            val notification = builder
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("HalkaBoard $version is available")
                .setContentText("Tap to download and update")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            // Notifications off / permission missing: stay silent.
        }
    }

    /** Once-a-day inexact alarm (never wakes the phone). */
    fun scheduleDaily(context: Context) {
        try {
            val app = context.applicationContext
            val am = app.getSystemService(Context.ALARM_SERVICE)
                as AlarmManager
            val pending = dailyPendingIntent(app)
            if (!KbSettings.load(app).updateCheckOn) {
                am.cancel(pending)
                return
            }
            am.setInexactRepeating(
                AlarmManager.RTC,
                System.currentTimeMillis() + DAY_MS,
                AlarmManager.INTERVAL_DAY,
                pending
            )
        } catch (_: Exception) { /* alarm unavailable: app-open check remains */ }
    }

    private fun dailyPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, UpdateReceiver::class.java)
            .setAction("com.nakib.halkaboard.UPDATE_CHECK")
        return PendingIntent.getBroadcast(
            context, 1201, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Ask for notification permission once (Android 13+). */
    fun maybeRequestNotificationPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT < 33) return
        if (!KbSettings.load(activity).updateCheckOn) return
        val p = prefs(activity)
        val asked = try {
            p.getBoolean(KEY_NOTIF_ASKED, false)
        } catch (_: Exception) { false }
        if (asked) return
        try { p.edit().putBoolean(KEY_NOTIF_ASKED, true).apply() } catch (_: Exception) {}
        try {
            activity.requestPermissions(
                arrayOf("android.permission.POST_NOTIFICATIONS"), 1202
            )
        } catch (_: Exception) { /* permission UI unavailable */ }
    }
}

/** Daily alarm + boot: re-arm the alarm and run the throttled check. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        UpdateCheck.scheduleDaily(context)
        UpdateCheck.maybeCheck(context)
    }
}

/**
 * Tap target of the update notification: downloads the release APK,
 * verifies it (size, ZIP magic, package name, newer version) and
 * hands it to the system installer. A broken or wrong file never
 * reaches the installer. All messages are in English.
 */
class UpdateActivity : Activity() {

    companion object {
        const val EXTRA_VERSION = "version"
        private const val ACTION_STATUS = "com.nakib.halkaboard.INSTALL_STATUS"
        private const val MIN_APK_BYTES = 50_000L
        private const val MAX_APK_BYTES = 20_000_000L
    }

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private var version: String = ""
    private var started = false
    private var awaitingInstallPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        version = intent?.getStringExtra(EXTRA_VERSION) ?: ""
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            setBackgroundColor(0xFF000000.toInt())
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(0xFFF4F5F7.toInt())
            gravity = Gravity.CENTER
        }
        progress = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 24 }
        }
        root.addView(status)
        root.addView(progress)
        setContentView(root)

        if (intent?.action == ACTION_STATUS) {
            handleInstallStatus(intent)
            return
        }
        if (UpdateCheck.parseVersion(version) == null ||
            !UpdateCheck.isNewer(version, UpdateCheck.currentVersion(this))
        ) {
            status.text = "You're up to date"
            progress.visibility = android.view.View.GONE
            return
        }
        ensureInstallPermissionThenStart()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_STATUS) handleInstallStatus(intent)
    }

    override fun onResume() {
        super.onResume()
        if (awaitingInstallPermission) {
            awaitingInstallPermission = false
            ensureInstallPermissionThenStart()
        }
    }

    private fun ensureInstallPermissionThenStart() {
        if (started) return
        if (Build.VERSION.SDK_INT >= 26 &&
            !packageManager.canRequestPackageInstalls()
        ) {
            status.text = "Allow HalkaBoard to install updates"
            progress.visibility = android.view.View.GONE
            AlertDialog.Builder(this)
                .setTitle("Install permission needed")
                .setMessage(
                    "To update itself, HalkaBoard needs permission " +
                        "to install apps. You can turn this off again " +
                        "in Settings."
                )
                .setNegativeButton("Cancel") { _, _ -> finish() }
                .setPositiveButton("Open Settings") { _, _ ->
                    awaitingInstallPermission = true
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) {
                        toast("Could not open Settings")
                        finish()
                    }
                }
                .setOnCancelListener { finish() }
                .show()
            return
        }
        started = true
        downloadAndInstall()
    }

    private fun downloadAndInstall() {
        status.text = "Downloading HalkaBoard $version…"
        progress.visibility = android.view.View.VISIBLE
        Thread {
            val file = try {
                downloadApk()
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (file == null) {
                    status.text = "Download failed. Check your " +
                        "connection and try again."
                    progress.visibility = android.view.View.GONE
                    toast("Download failed")
                } else {
                    status.text = "Download complete. Opening installer…"
                    install(file)
                }
            }
        }.apply { isDaemon = true; name = "halka-update-download" }.start()
    }

    /** Returns the verified APK file, or null (partial file deleted). */
    private fun downloadApk(): File? {
        val dir = File(cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "HalkaBoard-$version.apk")
        val partial = File(dir, "HalkaBoard-$version.apk.part")
        partial.delete()
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(UpdateCheck.apkUrl(version)).openConnection()
                as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 30000
                setRequestProperty("User-Agent", "HalkaBoard")
            }
            if (conn.responseCode != 200) return null
            val expected = conn.contentLengthLong
            if (expected > MAX_APK_BYTES) return null
            var total = 0L
            conn.inputStream.use { input ->
                partial.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_APK_BYTES) return null
                        out.write(buf, 0, n)
                        if (expected > 0) {
                            val pct = (total * 100 / expected).toInt()
                            runOnUiThread { progress.progress = pct }
                        }
                    }
                }
            }
            if (total < MIN_APK_BYTES) return null
            if (expected > 0 && total != expected) return null
            // ZIP magic + package/version verification before install.
            FileInputStream(partial).use { fis ->
                if (fis.read() != 'P'.code || fis.read() != 'K'.code) {
                    return null
                }
            }
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageArchiveInfo(
                partial.absolutePath, 0
            ) ?: return null
            if (info.packageName != packageName) return null
            if (!UpdateCheck.isNewer(
                    info.versionName, UpdateCheck.currentVersion(this)
                )
            ) return null
            target.delete()
            if (!partial.renameTo(target)) return null
            return target
        } catch (_: Exception) {
            return null
        } finally {
            conn?.disconnect()
            partial.delete()
        }
    }

    private fun install(file: File) {
        try {
            val installer = packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply { setAppPackageName(packageName) }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("apk", 0, file.length()).use { out ->
                    FileInputStream(file).use { it.copyTo(out) }
                    session.fsync(out)
                }
                val statusIntent = Intent(this, UpdateActivity::class.java)
                    .setAction(ACTION_STATUS)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val pending = PendingIntent.getActivity(
                    this, sessionId, statusIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_MUTABLE
                )
                session.commit(pending.intentSender)
            }
        } catch (_: Exception) {
            status.text = "Could not start the installer."
            progress.visibility = android.view.View.GONE
            toast("Update failed")
        }
    }

    private fun handleInstallStatus(intent: Intent) {
        val code = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
        )
        when (code) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(
                    Intent.EXTRA_INTENT
                )
                if (confirm != null) {
                    status.text = "Confirm the update to finish"
                    progress.visibility = android.view.View.GONE
                    try {
                        startActivity(confirm)
                    } catch (_: Exception) {
                        status.text = "Could not open the installer."
                        toast("Update failed")
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                status.text = "Update installed"
                progress.visibility = android.view.View.GONE
                toast("HalkaBoard updated")
                finish()
            }
            else -> {
                status.text = "Update was not installed."
                progress.visibility = android.view.View.GONE
                toast("Update cancelled")
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
