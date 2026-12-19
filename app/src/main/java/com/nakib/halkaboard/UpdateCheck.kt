package com.nakib.halkaboard

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Release update check + notification-only update flow.
 *
 * Check: app-open or once-a-day inexact alarm, at most once per
 * 24 h, tiny background thread. The keyboard (IME) never touches
 * the network, so typing speed cannot be affected.
 *
 * Update (1.2.2): tapping the "update available" notification does
 * NOT open the app. It starts [UpdateDownloadService] (a short
 * foreground service; starting it from a notification tap is an
 * explicit Android 12+ exemption), which downloads in the
 * background and shows progress in the same notification. When the
 * download is verified, the system installer is launched directly.
 * If Android blocks that background activity launch (notification
 * trampoline / BAL rules on some versions), the notification turns
 * into "tap to install" instead of failing silently.
 *
 * Privacy: the only network traffic is the release check and, after
 * the user taps, the APK download. Nothing typed or copied is sent.
 */
object UpdateCheck {

    private const val REPO = "nakib360/halka-board"
    private const val LATEST_URL =
        "https://github.com/$REPO/releases/latest"
    private const val PREFS = KbSettings.PREFS
    private const val KEY_LAST_CHECK = "update_last_check_ms"
    private const val KEY_NOTIFIED = "update_notified_version"
    private const val KEY_NOTIF_ASKED = "update_notif_permission_asked"
    const val CHANNEL_ID = "updates"
    const val NOTIFICATION_ID = 1200
    private const val DAY_MS = 24L * 60 * 60 * 1000

    const val ACTION_DOWNLOAD = "com.nakib.halkaboard.UPDATE_DOWNLOAD"
    const val ACTION_INSTALL_STATUS =
        "com.nakib.halkaboard.INSTALL_STATUS"
    const val EXTRA_VERSION = "version"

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
        try { p.edit().putLong(KEY_LAST_CHECK, now).apply() } catch (_: Exception) {}
        Thread {
            val result = try { fetchLatestTag() } catch (_: Exception) { null }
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

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "Updates",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = "HalkaBoard update notifications" }
            )
        } catch (_: Exception) { /* notifications unavailable */ }
    }

    fun builder(context: Context): Notification.Builder {
        ensureChannel(context)
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(context)
        }
    }

    /** Broadcast PendingIntent that starts the download service. */
    fun downloadPendingIntent(
        context: Context, version: String
    ): PendingIntent {
        val intent = Intent(context, UpdateReceiver::class.java)
            .setAction(ACTION_DOWNLOAD)
            .putExtra(EXTRA_VERSION, version)
        return PendingIntent.getBroadcast(
            context, NOTIFICATION_ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun notifyUpdate(context: Context, version: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            val notification = builder(context)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("HalkaBoard $version is available")
                .setContentText("Tap to download and update")
                .setContentIntent(downloadPendingIntent(context, version))
                .setAutoCancel(false)
                .build()
            nm.notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) { /* permission missing: stay silent */ }
    }

    /** Simple English status notification on the same ID. */
    fun notifyStatus(
        context: Context,
        title: String,
        text: String,
        retryVersion: String? = null,
        autoCancel: Boolean = true
    ) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            val b = builder(context)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(autoCancel)
                .setOnlyAlertOnce(true)
            if (retryVersion != null) {
                b.setContentIntent(
                    downloadPendingIntent(context, retryVersion)
                )
            }
            nm.notify(NOTIFICATION_ID, b.build())
        } catch (_: Exception) { /* stay silent */ }
    }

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
        } catch (_: Exception) { /* app-open check remains */ }
    }

    private fun dailyPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, UpdateReceiver::class.java)
            .setAction("com.nakib.halkaboard.UPDATE_CHECK")
        return PendingIntent.getBroadcast(
            context, 1201, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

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

    /** Start the background download (no app UI). */
    fun startDownload(context: Context, version: String) {
        val intent = Intent(context, UpdateDownloadService::class.java)
            .putExtra(EXTRA_VERSION, version)
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) {
            notifyStatus(
                context,
                "Update could not start",
                "Tap to try again",
                retryVersion = version,
                autoCancel = false
            )
        }
    }
}

/**
 * Daily alarm, boot, package-replaced, notification-tap download
 * start, and PackageInstaller status callbacks.
 */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            UpdateCheck.ACTION_DOWNLOAD -> {
                val version =
                    intent.getStringExtra(UpdateCheck.EXTRA_VERSION) ?: return
                UpdateCheck.startDownload(context, version)
            }
            UpdateCheck.ACTION_INSTALL_STATUS ->
                handleInstallStatus(context, intent)
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // Update installed: clear progress, re-arm checks.
                try {
                    val nm = context.getSystemService(
                        Context.NOTIFICATION_SERVICE
                    ) as NotificationManager
                    nm.cancel(UpdateCheck.NOTIFICATION_ID)
                } catch (_: Exception) {}
                UpdateCheck.scheduleDaily(context)
            }
            else -> {
                UpdateCheck.scheduleDaily(context)
                UpdateCheck.maybeCheck(context)
            }
        }
    }

    private fun handleInstallStatus(context: Context, intent: Intent) {
        val version =
            intent.getStringExtra(UpdateCheck.EXTRA_VERSION) ?: ""
        val code = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
        )
        when (code) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(
                    Intent.EXTRA_INTENT
                ) ?: return
                // Directly open the system installer. If Android
                // blocks this background launch (trampoline/BAL),
                // fall back to a tap-to-install notification whose
                // content intent goes straight to the installer.
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirm)
                    UpdateCheck.notifyStatus(
                        context,
                        "HalkaBoard $version downloaded",
                        "Confirm the update to finish",
                        autoCancel = false
                    )
                } catch (_: Exception) {
                    try {
                        val nm = context.getSystemService(
                            Context.NOTIFICATION_SERVICE
                        ) as NotificationManager
                        val pending = PendingIntent.getActivity(
                            context, UpdateCheck.NOTIFICATION_ID + 2,
                            confirm,
                            PendingIntent.FLAG_UPDATE_CURRENT or
                                PendingIntent.FLAG_IMMUTABLE
                        )
                        val notification = UpdateCheck.builder(context)
                            .setSmallIcon(R.drawable.ic_notification)
                            .setContentTitle(
                                "HalkaBoard $version downloaded"
                            )
                            .setContentText("Tap to install")
                            .setContentIntent(pending)
                            .setAutoCancel(true)
                            .build()
                        nm.notify(UpdateCheck.NOTIFICATION_ID, notification)
                    } catch (_: Exception) { /* stay silent */ }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                UpdateCheck.notifyStatus(
                    context, "HalkaBoard updated",
                    "Version $version is installed"
                )
            }
            else -> {
                // Cancelled or failed: tap retries (verified APK is
                // reused, so no re-download in the common case).
                if (version.isNotEmpty()) {
                    UpdateCheck.notifyStatus(
                        context,
                        "Update was not installed",
                        "Tap to try again",
                        retryVersion = version,
                        autoCancel = false
                    )
                }
            }
        }
    }
}

/**
 * Background download with progress in the update notification.
 * The app UI never opens. One download at a time; a second tap
 * while downloading is ignored. Partial files are never installed.
 */
class UpdateDownloadService : Service() {

    companion object {
        private const val MIN_APK_BYTES = 50_000L
        private const val MAX_APK_BYTES = 20_000_000L
        @Volatile private var downloading = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?, flags: Int, startId: Int
    ): Int {
        val version =
            intent?.getStringExtra(UpdateCheck.EXTRA_VERSION) ?: ""
        // Must call startForeground promptly after
        // startForegroundService, even on early-exit paths.
        startForegroundCompat(progressNotification(version, -1))
        if (downloading) return START_NOT_STICKY
        if (UpdateCheck.parseVersion(version) == null ||
            !UpdateCheck.isNewer(version, UpdateCheck.currentVersion(this))
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            UpdateCheck.notifyStatus(
                this, "You're up to date",
                "HalkaBoard ${UpdateCheck.currentVersion(this)} is installed"
            )
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26 &&
            !packageManager.canRequestPackageInstalls()
        ) {
            // First-time permission needs a settings screen; offer it
            // from the notification instead of opening the app.
            stopForeground(STOP_FOREGROUND_REMOVE)
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
                val act = Intent(this, UpdateActivity::class.java)
                    .putExtra(UpdateCheck.EXTRA_VERSION, version)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val pending = PendingIntent.getActivity(
                    this, UpdateCheck.NOTIFICATION_ID + 3, act,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
                nm.notify(
                    UpdateCheck.NOTIFICATION_ID,
                    UpdateCheck.builder(this)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle("Install permission needed")
                        .setContentText("Tap to allow HalkaBoard updates")
                        .setContentIntent(pending)
                        .setAutoCancel(false)
                        .build()
                )
            } catch (_: Exception) { /* stay silent */ }
            stopSelf()
            return START_NOT_STICKY
        }
        downloading = true
        Thread {
            try {
                val file = downloadAndVerify(version)
                if (file == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    UpdateCheck.notifyStatus(
                        this,
                        "Download failed",
                        "Check your connection. Tap to try again",
                        retryVersion = version,
                        autoCancel = false
                    )
                } else {
                    showProgress(version, 100, "Opening installer…")
                    val ok = install(file, version)
                    stopForeground(STOP_FOREGROUND_DETACH)
                    if (!ok) {
                        UpdateCheck.notifyStatus(
                            this,
                            "Update failed",
                            "Could not start the installer. Tap to try again",
                            retryVersion = version,
                            autoCancel = false
                        )
                    }
                }
            } finally {
                downloading = false
                stopSelf()
            }
        }.apply { isDaemon = true; name = "halka-update-download" }.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        downloading = false
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    UpdateCheck.NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(UpdateCheck.NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            try {
                startForeground(UpdateCheck.NOTIFICATION_ID, notification)
            } catch (_: Exception) { /* download still proceeds */ }
        }
    }

    private fun progressNotification(
        version: String, pct: Int, label: String? = null
    ): Notification {
        val text = label ?: if (pct >= 0) {
            "Downloading… $pct%"
        } else {
            "Downloading…"
        }
        return UpdateCheck.builder(this)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Downloading HalkaBoard $version")
            .setContentText(text)
            .setProgress(100, pct.coerceAtLeast(0), pct < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun showProgress(version: String, pct: Int, label: String? = null) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.notify(
                UpdateCheck.NOTIFICATION_ID,
                progressNotification(version, pct, label)
            )
        } catch (_: Exception) { /* progress is best-effort */ }
    }

    /** Verified APK file, or null. Reuses an already-verified file. */
    private fun downloadAndVerify(version: String): File? {
        val dir = File(cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "HalkaBoard-$version.apk")
        if (target.exists() && verify(target, version)) {
            showProgress(version, 100)
            return target
        }
        target.delete()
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
            var lastPct = -1
            var lastAt = 0L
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
                            val now = System.currentTimeMillis()
                            if (pct != lastPct && now - lastAt >= 300) {
                                lastPct = pct
                                lastAt = now
                                showProgress(version, pct)
                            }
                        }
                    }
                }
            }
            if (total < MIN_APK_BYTES) return null
            if (expected > 0 && total != expected) return null
            if (!verify(partial, version)) return null
            if (!partial.renameTo(target)) return null
            showProgress(version, 100)
            return target
        } catch (_: Exception) {
            return null
        } finally {
            conn?.disconnect()
            partial.delete()
        }
    }

    private fun verify(file: File, version: String): Boolean {
        return try {
            if (file.length() < MIN_APK_BYTES ||
                file.length() > MAX_APK_BYTES
            ) return false
            FileInputStream(file).use { fis ->
                if (fis.read() != 'P'.code || fis.read() != 'K'.code) {
                    return false
                }
            }
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageArchiveInfo(
                file.absolutePath, 0
            ) ?: return false
            info.packageName == packageName &&
                info.versionName == version &&
                UpdateCheck.isNewer(
                    info.versionName, UpdateCheck.currentVersion(this)
                )
        } catch (_: Exception) {
            false
        }
    }

    private fun install(file: File, version: String): Boolean {
        return try {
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
                val statusIntent = Intent(this, UpdateReceiver::class.java)
                    .setAction(UpdateCheck.ACTION_INSTALL_STATUS)
                    .putExtra(UpdateCheck.EXTRA_VERSION, version)
                val pending = PendingIntent.getBroadcast(
                    this, sessionId, statusIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_MUTABLE
                )
                session.commit(pending.intentSender)
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * Invisible trampoline used only when a screen is unavoidable:
 * first-time install-permission settings. After permission is
 * granted it starts the background download and finishes — no
 * download UI, no popup.
 */
class UpdateActivity : Activity() {

    private var version: String = ""
    private var awaitingPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        version = intent?.getStringExtra(UpdateCheck.EXTRA_VERSION) ?: ""
        if (Build.VERSION.SDK_INT >= 26 &&
            !packageManager.canRequestPackageInstalls()
        ) {
            AlertDialog.Builder(this)
                .setTitle("Install permission needed")
                .setMessage(
                    "To update itself, HalkaBoard needs permission " +
                        "to install apps. You can turn this off again " +
                        "in Settings."
                )
                .setNegativeButton("Cancel") { _, _ -> finish() }
                .setPositiveButton("Open Settings") { _, _ ->
                    awaitingPermission = true
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) {
                        Toast.makeText(
                            this, "Could not open Settings",
                            Toast.LENGTH_SHORT
                        ).show()
                        finish()
                    }
                }
                .setOnCancelListener { finish() }
                .show()
        } else {
            UpdateCheck.startDownload(this, version)
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (awaitingPermission) {
            awaitingPermission = false
            if (Build.VERSION.SDK_INT < 26 ||
                packageManager.canRequestPackageInstalls()
            ) {
                UpdateCheck.startDownload(this, version)
            }
            finish()
        }
    }
}
