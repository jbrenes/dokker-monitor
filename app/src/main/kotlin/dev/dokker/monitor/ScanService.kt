package dev.dokker.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import dev.dokker.obd.ScanState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps the app running while a full scan is busy, also with the screen off. The scan itself runs in [MonitorEngine]. */
class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine get() = (application as DokkerApp).engine
    private var watching = false

    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DokkerMonitor:scan").apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) engine.session?.stopScan()
        // Android wants the notification within seconds of every start, even if there is nothing left to do.
        val notification = notification(this, engine.ui.value.car.scan, engine.ui.value.simulated)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(NOTIFICATION_ID, notification)
        if (!watching) {
            watching = true
            scope.launch { watch() }
        }
        return START_NOT_STICKY
    }

    private suspend fun watch() {
        engine.ui.map { it.car.scan to it.simulated }.distinctUntilChanged().conflate().collect { (scan, simulated) ->
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(this, scan, simulated))
            if (!scan.scanning) {
                stopForeground(STOP_FOREGROUND_DETACH) // Leaves the last message, such as why the scan paused.
                stopSelf()
                return@collect
            }
            // Renewed while the scan makes progress, so it can never drain the phone for long after a problem.
            wakeLock.acquire(WAKE_MS)
            delay(UPDATE_MS)
        }
    }

    override fun onDestroy() {
        if (wakeLock.isHeld) wakeLock.release()
        scope.cancel()
    }

    companion object {
        const val ACTION_STOP = "dev.dokker.monitor.STOP_SCAN"
        private const val CHANNEL = "scan"
        private const val NOTIFICATION_ID = 1
        private const val UPDATE_MS = 2_000L
        private const val WAKE_MS = 60_000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, ScanService::class.java))
        }

        fun notification(context: Context, scan: ScanState, simulated: Boolean): Notification {
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Renault scan", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
            )
            val stop = PendingIntent.getService(context, 0, Intent(context, ScanService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
            val progress = scan.progress[scan.ecu]
            val builder = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_car)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(scan.scanning)
                .setContentTitle((if (simulated) "Simulated car: " else "") + if (scan.scanning) "Scanning ${scan.ecu.request}" else "Scan stopped")
            if (scan.scanning && progress != null) {
                builder.setContentText("${percent(progress)}, ${scan.found(scan.ecu)} found" + (scan.secondsLeft?.let { ", ${timeLeft(it)} left" } ?: ""))
                builder.setProgress(1000, (progress.percent * 10).toInt(), false)
                builder.addAction(Notification.Action.Builder(null, "Stop", stop).build())
            } else {
                builder.setContentText(scan.message.orEmpty()).setStyle(Notification.BigTextStyle().bigText(scan.message.orEmpty())).setAutoCancel(true)
            }
            return builder.build()
        }
    }
}
