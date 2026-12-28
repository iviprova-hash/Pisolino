package it.pisolino

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.provider.Settings

object NapReminderScheduler {
    private const val PREFS = "nap_reminders"
    private const val KEY_NAP_END = "nap_end"
    private const val KEY_DELIVERED_90 = "delivered_90"
    private const val KEY_DELIVERED_120 = "delivered_120"
    private const val KEY_SCHEDULING_STATUS = "scheduling_status"
    private const val KEY_NOTIFICATION_STATUS = "notification_status"
    private const val NOTIFICATION_90 = 901
    private const val NOTIFICATION_120 = 902
    private const val MINUTES_90 = 90
    private const val MINUTES_120 = 120
    private const val REMINDER_LEAD_MINUTES = 5
    private const val RECENT_DELIVERY_WINDOW_MS = 30L * 60L * 1000L

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun exactAlarmSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = android.net.Uri.parse("package:" + context.packageName)
        }

    fun schedule(context: Context, napEnd: Long) {
        cancelAlarms(context)
        context.getSystemService(NotificationManager::class.java)?.apply {
            cancel(NOTIFICATION_90)
            cancel(NOTIFICATION_120)
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong(KEY_NAP_END, napEnd)
            .putBoolean(KEY_DELIVERED_90, false)
            .putBoolean(KEY_DELIVERED_120, false)
            .commit()

        val manager = context.getSystemService(AlarmManager::class.java)
        if (manager == null) {
            setSchedulingStatus(context, "Impossibile accedere al servizio sveglie")
            return
        }
        // Exact alarms are preferred. If their special permission is absent or revoked,
        // keep both reminders scheduled with the best available inexact alarm API.
        scheduleOne(context, manager, napEnd, MINUTES_90)
        scheduleOne(context, manager, napEnd, MINUTES_120)
    }

    fun cancel(context: Context) {
        cancelAlarms(context)
        context.getSystemService(NotificationManager::class.java)?.apply {
            cancel(NOTIFICATION_90)
            cancel(NOTIFICATION_120)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_NAP_END)
            .remove(KEY_DELIVERED_90)
            .remove(KEY_DELIVERED_120)
            .remove(KEY_SCHEDULING_STATUS)
            .remove(KEY_NOTIFICATION_STATUS)
            .commit()
    }

    fun restore(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (napEnd <= 0L) return
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) {
            cancel(context)
            return
        }
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        // Do not stop restoration just because exact-alarm permission is missing:
        // scheduleOne transparently falls back to an inexact alarm.
        restoreOne(context, manager, napEnd, MINUTES_90, KEY_DELIVERED_90)
        restoreOne(context, manager, napEnd, MINUTES_120, KEY_DELIVERED_120)
    }

    fun refreshChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channelId = AlarmPreferences.channelId(context)
        val mode = AlarmPreferences.mode(context)
        val soundEnabled = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE ||
            mode == AlarmPreferences.Mode.SOUND_ONLY
        val vibrationEnabled = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE ||
            mode == AlarmPreferences.Mode.VIBRATE_ONLY

        val channel = NotificationChannel(
            channelId,
            "Sveglia Pisolino",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Promemoria locali per i pisolini"
            setSound(
                if (soundEnabled) AlarmPreferences.defaultAlarmUri() else null,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(vibrationEnabled)
            vibrationPattern = longArrayOf(0, 600, 300, 600, 300, 600)
        }
        // Re-submit the channel definition. Android preserves user-controlled settings
        // on an existing channel; changing mode uses a separate mode-specific channel ID.
        manager.createNotificationChannel(channel)
    }

    private fun scheduleOne(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int) {
        val triggerAt = napEnd + (minutes - REMINDER_LEAD_MINUTES) * 60_000L
        val show = PendingIntent.getActivity(
            context,
            920 + minutes,
            Intent(context, Main::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val operation = reminderIntent(context, napEnd, minutes)
        if (canScheduleExact(context)) {
            try {
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), operation)
                setSchedulingStatus(context, "Sveglie precise programmate")
                return
            } catch (_: SecurityException) {
                // Permission may have been revoked between the check and the API call.
            }
        }
        try {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
            setSchedulingStatus(context, "Avvisi approssimativi programmati: permesso sveglie precise non disponibile")
        } catch (_: SecurityException) {
            try {
                manager.set(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                setSchedulingStatus(context, "Avvisi programmati con precisione ridotta")
            } catch (error: RuntimeException) {
                setSchedulingStatus(context, "Errore nella programmazione degli avvisi: ${error.javaClass.simpleName}")
            }
        } catch (error: RuntimeException) {
            setSchedulingStatus(context, "Errore nella programmazione degli avvisi: ${error.javaClass.simpleName}")
        }
    }

    private fun restoreOne(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int, key: String) {
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, false)) return
        val trigger = napEnd + (minutes - REMINDER_LEAD_MINUTES) * 60_000L
        if (trigger > System.currentTimeMillis()) {
            scheduleOne(context, manager, napEnd, minutes)
        } else if (System.currentTimeMillis() - trigger <= RECENT_DELIVERY_WINDOW_MS) {
            deliver(context, napEnd, minutes)
        } else {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key, true).commit()
        }
    }

    private fun reminderIntent(context: Context, napEnd: Long, minutes: Int): PendingIntent {
        val code = if (minutes == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120
        val intent = Intent(context, NapReminderReceiver::class.java)
            .putExtra("extra_nap_end", napEnd)
            .putExtra("extra_offset_minutes", minutes)
        return PendingIntent.getBroadcast(
            context, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun cancelAlarms(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(MINUTES_90, MINUTES_120).forEach { minutes ->
            val code = if (minutes == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120
            val pending = PendingIntent.getBroadcast(
                context, code, Intent(context, NapReminderReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pending != null) {
                manager.cancel(pending)
                pending.cancel()
            }
        }
    }

    @Synchronized
    internal fun deliver(context: Context, napEnd: Long, minutes: Int) {
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = if (minutes == MINUTES_90) KEY_DELIVERED_90
            else if (minutes == MINUTES_120) KEY_DELIVERED_120 else return
        if (prefs.getBoolean(key, false)) return

        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            setNotificationStatus(context, "Servizio notifiche non disponibile")
            return
        }
        if (!hasNotificationPermission(context)) {
            setNotificationStatus(context, "Permesso notifiche non concesso")
            return
        }
        if (!manager.areNotificationsEnabled()) {
            setNotificationStatus(context, "Notifiche dell'app disattivate nelle impostazioni")
            return
        }

        refreshChannel(context)
        val channelId = AlarmPreferences.channelId(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(channelId)
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) {
                setNotificationStatus(context, "Canale Sveglia Pisolino disattivato")
                return
            }
        }

        val open = PendingIntent.getActivity(
            context, 910 + minutes,
            Intent(context, Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Pisolino")
            .setContentText(
                if (minutes == MINUTES_90) "È tempo del pisolino"
                else "La finestra di tempo per iniziare il pisolino sta per scadere"
            )
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()

        val notificationId = if (minutes == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120
        try {
            manager.notify(notificationId, notification)
            // Ported from the proven experimental test path: do not mark a reminder
            // as delivered until Android reports it among the active notifications.
            val isActive = manager.activeNotifications.any { it.id == notificationId }
            if (isActive) {
                prefs.edit().putBoolean(key, true).commit()
                setNotificationStatus(context, "Notifica pubblicata e presente tra quelle attive")
            } else {
                setNotificationStatus(context, "Pubblicazione richiesta ma notifica non rilevata tra quelle attive")
            }
        } catch (_: SecurityException) {
            setNotificationStatus(context, "Android ha negato l'invio della notifica")
        } catch (error: RuntimeException) {
            setNotificationStatus(context, "Errore invio notifica: ${error.javaClass.simpleName}")
        }
    }

    fun notificationStatus(context: Context): String {
        if (!hasNotificationPermission(context)) return "Permesso notifiche non concesso"
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return "Servizio notifiche non disponibile"
        if (!manager.areNotificationsEnabled()) return "Notifiche dell'app disattivate"
        refreshChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(AlarmPreferences.channelId(context))
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return "Canale Sveglia Pisolino disattivato"
            }
        }
        return "Notifiche attive"
    }

    fun schedulingStatus(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SCHEDULING_STATUS, null) ?: "Nessun promemoria programmato"

    fun lastNotificationStatus(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NOTIFICATION_STATUS, null) ?: "Nessun tentativo di invio recente"

    private fun setSchedulingStatus(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SCHEDULING_STATUS, value).commit()
    }

    private fun setNotificationStatus(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_NOTIFICATION_STATUS, value).commit()
    }

    private fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

class NapReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val end = intent.getLongExtra("extra_nap_end", 0L)
        val minutes = intent.getIntExtra("extra_offset_minutes", 0)
        if (end > 0L) NapReminderScheduler.deliver(context, end, minutes)
    }
}

class NapReminderRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        NapReminderScheduler.restore(context)
        NapHistoryCleanup.schedule(context)
        SleepState.cleanupExpiredHistory(context)
    }
}

class ExactAlarmPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) {
            NapReminderScheduler.restore(context)
            androidx.wear.tiles.TileService.getUpdater(context)
                .requestUpdate(PisolinoTileService::class.java)
        }
    }
}
