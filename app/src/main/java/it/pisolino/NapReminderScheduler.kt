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
import android.os.Build

/**
 * Schedules reminders locally on the watch. No phone connection is required.
 * Android may defer these inexact alarms while Doze/battery restrictions are active.
 */
object NapReminderScheduler {
    private const val PREFS = "nap_reminders"
    private const val KEY_NAP_END = "nap_end"
    private const val KEY_DELIVERED_90 = "delivered_90"
    private const val KEY_DELIVERED_120 = "delivered_120"
    private const val EXTRA_NAP_END = "extra_nap_end"
    private const val EXTRA_OFFSET_MINUTES = "extra_offset_minutes"
    private const val CHANNEL_ID = "nap_reminders"
    private const val NOTIFICATION_90 = 901
    private const val NOTIFICATION_120 = 902
    private const val MINUTES_90 = 90
    private const val MINUTES_120 = 120
    private const val RECENT_DELIVERY_WINDOW_MS = 30L * 60L * 1000L

    fun schedule(context: Context, napEnd: Long) {
        cancelAlarms(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong(KEY_NAP_END, napEnd)
            .putBoolean(KEY_DELIVERED_90, false)
            .putBoolean(KEY_DELIVERED_120, false)
            .commit()

        context.getSystemService(AlarmManager::class.java)?.let { alarmManager ->
            scheduleOne(context, alarmManager, napEnd, MINUTES_90)
            scheduleOne(context, alarmManager, napEnd, MINUTES_120)
        }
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
            .commit()
    }

    /** Rebuilds pending alarms after reboot/update and delivers a recently missed reminder. */
    fun restore(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (napEnd <= 0L) return

        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) {
            cancel(context)
            return
        }

        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        restoreOne(context, alarmManager, napEnd, MINUTES_90, KEY_DELIVERED_90)
        restoreOne(context, alarmManager, napEnd, MINUTES_120, KEY_DELIVERED_120)
    }

    private fun scheduleOne(
        context: Context,
        alarmManager: AlarmManager,
        napEnd: Long,
        offsetMinutes: Int
    ) {
        val triggerAt = napEnd + offsetMinutes * 60_000L
        val intent = reminderIntent(context, napEnd, offsetMinutes)
        // Inexact, idle-allowed alarms avoid requiring special exact-alarm access on Wear OS.
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
    }

    private fun restoreOne(
        context: Context,
        alarmManager: AlarmManager,
        napEnd: Long,
        offsetMinutes: Int,
        deliveredKey: String
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(deliveredKey, false)) return

        val triggerAt = napEnd + offsetMinutes * 60_000L
        if (triggerAt > System.currentTimeMillis()) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                reminderIntent(context, napEnd, offsetMinutes)
            )
        } else if (System.currentTimeMillis() - triggerAt <= RECENT_DELIVERY_WINDOW_MS) {
            deliver(context, napEnd, offsetMinutes)
        } else {
            // Do not show stale reminders after the watch has been off for a long time.
            prefs.edit().putBoolean(deliveredKey, true).commit()
        }
    }

    private fun reminderIntent(context: Context, napEnd: Long, offsetMinutes: Int): PendingIntent {
        val requestCode = if (offsetMinutes == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120
        val intent = Intent(context, NapReminderReceiver::class.java).apply {
            putExtra(EXTRA_NAP_END, napEnd)
            putExtra(EXTRA_OFFSET_MINUTES, offsetMinutes)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun cancelAlarms(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(MINUTES_90, MINUTES_120).forEach { offset ->
            val requestCode = if (offset == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120
            val intent = Intent(context, NapReminderReceiver::class.java)
            val pending = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pending != null) {
                alarmManager.cancel(pending)
                pending.cancel()
            }
        }
    }

    internal fun deliver(context: Context, napEnd: Long, offsetMinutes: Int) {
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) return

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deliveredKey = if (offsetMinutes == MINUTES_90) KEY_DELIVERED_90
            else if (offsetMinutes == MINUTES_120) KEY_DELIVERED_120 else return
        if (prefs.getBoolean(deliveredKey, false)) return
        if (!hasNotificationPermission(context)) return

        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        createChannel(notificationManager)

        val isFirst = offsetMinutes == MINUTES_90
        val openApp = PendingIntent.getActivity(
            context,
            910 + offsetMinutes,
            Intent(context, Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(if (isFirst) "Possibile prossimo pisolino" else "Finestra del pisolino")
            .setContentText(if (isFirst) "Sono trascorsi 90 minuti dall'ultimo pisolino." else "Sono trascorse 2 ore dall'ultimo pisolino.")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()

        val notificationId = if (isFirst) NOTIFICATION_90 else NOTIFICATION_120
        notificationManager.notify(notificationId, notification)
        prefs.edit().putBoolean(deliveredKey, true).commit()
    }

    private fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun createChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Promemoria pisolino",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Promemoria locali per la finestra del prossimo pisolino"
            }
            manager.createNotificationChannel(channel)
        }
    }
}

class NapReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val napEnd = intent.getLongExtra("extra_nap_end", 0L)
        val offset = intent.getIntExtra("extra_offset_minutes", 0)
        if (napEnd > 0L) NapReminderScheduler.deliver(context, napEnd, offset)
    }
}

class NapReminderRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        NapReminderScheduler.restore(context)
    }
}
