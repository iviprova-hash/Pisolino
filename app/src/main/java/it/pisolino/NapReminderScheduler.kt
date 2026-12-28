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
    private const val NOTIFICATION_90 = 901
    private const val NOTIFICATION_120 = 902
    private const val MINUTES_90 = 90
    private const val MINUTES_120 = 120
    private const val RECENT_DELIVERY_WINDOW_MS = 30L * 60L * 1000L

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun exactAlarmSettingsIntent(context: Context): Intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply { data = android.net.Uri.parse("package:" + context.packageName) }

    fun schedule(context: Context, napEnd: Long) {
        cancelAlarms(context)
        context.getSystemService(NotificationManager::class.java)?.apply {
            cancel(NOTIFICATION_90)
            cancel(NOTIFICATION_120)
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_NAP_END, napEnd).putBoolean(KEY_DELIVERED_90, false)
            .putBoolean(KEY_DELIVERED_120, false).commit()
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        if (!canScheduleExact(context)) return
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
            .remove(KEY_NAP_END).remove(KEY_DELIVERED_90).remove(KEY_DELIVERED_120).commit()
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
        if (!canScheduleExact(context)) return
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        restoreOne(context, manager, napEnd, MINUTES_90, KEY_DELIVERED_90)
        restoreOne(context, manager, napEnd, MINUTES_120, KEY_DELIVERED_120)
    }

    fun refreshChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channelId = AlarmPreferences.channelId(context)
        if (manager.getNotificationChannel(channelId) != null) return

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
        manager.createNotificationChannel(channel)
    }

    private fun scheduleOne(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int) {
        val triggerAt = napEnd + minutes * 60_000L
        val show = PendingIntent.getActivity(context, 920 + minutes, Intent(context, Main::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), reminderIntent(context, napEnd, minutes))
    }

    private fun restoreOne(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int, key: String) {
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, false)) return
        val trigger = napEnd + minutes * 60_000L
        if (trigger > System.currentTimeMillis()) scheduleOne(context, manager, napEnd, minutes)
        else if (System.currentTimeMillis() - trigger <= RECENT_DELIVERY_WINDOW_MS) deliver(context, napEnd, minutes)
        else context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key, true).commit()
    }

    private fun reminderIntent(context: Context, napEnd: Long, minutes: Int): PendingIntent {
        val code = if (minutes == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120
        val intent = Intent(context, NapReminderReceiver::class.java)
            .putExtra("extra_nap_end", napEnd).putExtra("extra_offset_minutes", minutes)
        return PendingIntent.getBroadcast(context, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun cancelAlarms(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(MINUTES_90, MINUTES_120).forEach { minutes ->
            val code = if (minutes == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120
            val pending = PendingIntent.getBroadcast(context, code, Intent(context, NapReminderReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (pending != null) {
                manager.cancel(pending)
                pending.cancel()
            }
        }
    }

    internal fun deliver(context: Context, napEnd: Long, minutes: Int) {
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = if (minutes == MINUTES_90) KEY_DELIVERED_90 else if (minutes == MINUTES_120) KEY_DELIVERED_120 else return
        if (prefs.getBoolean(key, false) || !hasNotificationPermission(context)) return
        refreshChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val open = PendingIntent.getActivity(context, 910 + minutes,
            Intent(context, Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, AlarmPreferences.channelId(context))
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (minutes == MINUTES_90) "Possibile prossimo pisolino" else "Finestra del pisolino")
            .setContentText(if (minutes == MINUTES_90) "Sono trascorsi 90 minuti dall'ultimo pisolino." else "Sono trascorse 2 ore dall'ultimo pisolino.")
            .setCategory(Notification.CATEGORY_ALARM).setAutoCancel(true)
            .setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE).build()
        manager.notify(if (minutes == MINUTES_90) NOTIFICATION_90 else NOTIFICATION_120, notification)
        prefs.edit().putBoolean(key, true).commit()
    }

    private fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

class NapReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra(NapReminderTestScheduler.EXTRA_IS_TEST, false)) {
            NapReminderTestScheduler.onAlarmReceived(
                context,
                intent.getStringExtra(NapReminderTestScheduler.EXTRA_TEST_SLOT) ?: "quick"
            )
            return
        }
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