package ru.letotam.ddterm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import ru.letotam.ddterm.files.Transfer
import ru.letotam.ddterm.files.TransferState

/** Держит соединения и передачи живыми, пока приложение в фоне. */
class SessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var nm: NotificationManager

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Сессии и передачи", NotificationManager.IMPORTANCE_LOW),
        )
        val n = notification(app.sessions.list.value.size, null)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID, n)
        }
        scope.launch {
            combine(app.sessions.list, app.transfers.current) { s, t -> s.size to t }
                .sample(300)
                .collect { (count, t) ->
                    if (!stopIfIdle()) nm.notify(ID, notification(count, t))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_TRANSFERS) app.transfers.cancelAll()
        stopIfIdle()
        return START_NOT_STICKY
    }

    /** Ни сессий, ни передач — сервис больше не нужен. */
    private fun stopIfIdle(): Boolean {
        if (app.needsForeground) return false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return true
    }

    private fun notification(count: Int, t: Pair<Transfer, TransferState>?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("ddterm")
            .setContentIntent(open)
            .setOngoing(true)
        val parts = mutableListOf<String>()
        if (count > 0) parts += sessionsText(count)
        if (t != null) {
            val (tr, st) = t
            val verb = if (tr.isDownload) "Скачивание" else "Загрузка"
            parts += "$verb: ${tr.spec.title}"
            if (st is TransferState.Running && st.total > 0) {
                b.setProgress(1000, (st.done * 1000 / st.total).toInt().coerceIn(0, 1000), false)
            } else b.setProgress(0, 0, true)
            val cancel = PendingIntent.getService(
                this, 1, Intent(this, SessionService::class.java).setAction(ACTION_CANCEL_TRANSFERS),
                PendingIntent.FLAG_IMMUTABLE,
            )
            b.addAction(Notification.Action.Builder(null, "Отменить передачи", cancel).build())
        }
        b.setContentText(parts.joinToString(" · ").ifEmpty { "Работает" })
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "sessions"
        private const val ID = 1
        const val ACTION_CANCEL_TRANSFERS = "ru.letotam.ddterm.CANCEL_TRANSFERS"

        fun sessionsText(n: Int): String {
            val w = when {
                n % 10 == 1 && n % 100 != 11 -> "открытая сессия"
                n % 10 in 2..4 && n % 100 !in 12..14 -> "открытые сессии"
                else -> "открытых сессий"
            }
            return "$n $w"
        }
    }
}
