package it.pisolino

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Keeps Pisolino's process in the foreground while a nap cycle has pending
 * reminder/alarm events. AlarmManager remains the event source; this service
 * only protects the scheduling process from ordinary background process
 * eviction. It does not hold a permanent CPU wakelock.
 */
class NapAlarmKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!NapReminderScheduler.hasPendingEvents(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        return try {
            createNotificationChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // Pisolino is an exact-alarm app. Android explicitly permits
                // systemExempted FGS for continuing alarms in the background.
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            keepAlivePreferences().edit()
                .putBoolean(KEY_RUNNING, true)
                .putString(KEY_STATUS, "Servizio foreground attivo")
                .putLong(KEY_STARTED_AT, System.currentTimeMillis())
                .commit()
            START_STICKY
        } catch (error: Exception) {
            keepAlivePreferences().edit()
                .putBoolean(KEY_RUNNING, false)
                .putString(KEY_STATUS, "Avvio servizio non riuscito: ${error.javaClass.simpleName}")
                .putLong(KEY_FAILED_AT, System.currentTimeMillis())
                .commit()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            START_NOT_STICKY
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Programmazione Pisolino",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mantiene attiva la programmazione dei promemoria e delle sveglie"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ongoing_pisolino)
            .setContentTitle("Pisolino")
            .setContentText("Promemoria e sveglie programmati")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .build()

    override fun onDestroy() {
        keepAlivePreferences().edit()
            .putBoolean(KEY_RUNNING, false)
            .putString(KEY_STATUS, "Servizio foreground arrestato")
            .putLong(KEY_STOPPED_AT, System.currentTimeMillis())
            .commit()
        super.onDestroy()
    }

    private fun keepAlivePreferences() =
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS = "nap_alarm_keepalive"
        private const val CHANNEL_ID = "pisolino_alarm_guard_v1"
        private const val NOTIFICATION_ID = 7781
        private const val KEY_RUNNING = "running"
        private const val KEY_STATUS = "status"
        private const val KEY_STARTED_AT = "started_at"
        private const val KEY_STOPPED_AT = "stopped_at"
        private const val KEY_FAILED_AT = "failed_at"

        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, NapAlarmKeepAliveService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_STATUS, "Avvio servizio richiesto")
                    .commit()
            } catch (error: Exception) {
                appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_RUNNING, false)
                    .putString(KEY_STATUS, "Richiesta avvio rifiutata: ${error.javaClass.simpleName}")
                    .putLong(KEY_FAILED_AT, System.currentTimeMillis())
                    .commit()
            }
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            appContext.stopService(Intent(appContext, NapAlarmKeepAliveService::class.java))
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_RUNNING, false)
                .putString(KEY_STATUS, "Non necessario · nessun evento pendente")
                .commit()
        }
    }
}
