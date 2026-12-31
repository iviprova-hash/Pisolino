package it.pisolino

import android.Manifest
import android.app.ActivityOptions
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
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Production scheduler. Reminder notifications and full-screen alarm activities
 * share the same configured nap windows; there is no parallel test scheduler.
 */
object NapReminderScheduler {
    private const val PREFS = "nap_reminders"
    private const val DEBUG_PREFS = "nap_reminder_debug"
    private const val KEY_NAP_END = "nap_end"

    private const val KEY_REMINDER_FIRST_DONE = "reminder_90_done"
    private const val KEY_REMINDER_SECOND_DONE = "reminder_120_done"
    private const val KEY_ALARM_FIRST_DONE = "alarm_90_done"
    private const val KEY_ALARM_SECOND_DONE = "alarm_120_done"
    private const val KEY_ALARM_FIRST_RETRIES = "alarm_90_retries"
    private const val KEY_ALARM_SECOND_RETRIES = "alarm_120_retries"
    private const val KEY_ACTIVE_ALARM = "alarm_active"
    private const val KEY_ACTIVE_ALARM_STARTED = "alarm_active_started"
    private const val KEY_ACTIVE_ALARM_NAP_END = "alarm_active_nap_end"
    private const val KEY_ACTIVE_ALARM_SLOT = "alarm_active_slot"
    private const val KEY_ACTIVE_ALARM_EXPECTED_STOP = "alarm_active_expected_stop"
    private const val KEY_ACTIVE_ALARM_STARTUP_DEADLINE = "alarm_active_startup_deadline"
    private const val ALARM_STARTUP_TIMEOUT_MS = 20_000L
    private const val KEY_ALARM_FIRST_DEFERRED_AT = "alarm_90_deferred_at"
    private const val KEY_ALARM_SECOND_DEFERRED_AT = "alarm_120_deferred_at"
    private const val MAX_ALARM_LATENESS_MS = 5L * 60L * 1000L

    private const val KEY_SCHEDULING_STATUS = "scheduling_status"
    private const val KEY_NOTIFICATION_STATUS = "notification_status"
    private const val KEY_REMINDER_FIRST_SCHEDULE = "reminder_90_schedule"
    private const val KEY_REMINDER_SECOND_SCHEDULE = "reminder_120_schedule"
    private const val KEY_ALARM_FIRST_SCHEDULE = "alarm_90_schedule"
    private const val KEY_ALARM_SECOND_SCHEDULE = "alarm_120_schedule"
    private const val KEY_REMINDER_FIRST_DELIVERY = "reminder_90_delivery"
    private const val KEY_REMINDER_SECOND_DELIVERY = "reminder_120_delivery"
    private const val KEY_ALARM_FIRST_DELIVERY = "alarm_90_delivery"
    private const val KEY_ALARM_SECOND_DELIVERY = "alarm_120_delivery"
    private const val KEY_ALARM_FIRST_RECEIVED = "alarm_90_received"
    private const val KEY_ALARM_SECOND_RECEIVED = "alarm_120_received"

    private const val REMINDER_FIRST_ID = 901
    private const val REMINDER_SECOND_ID = 902
    private const val ALARM_FIRST_REQUEST = 911
    private const val ALARM_SECOND_REQUEST = 912
    private const val STANDARD_NOTIFICATION_CHANNEL = "nap_standard_notification_v1"
    private const val RECENT_DELIVERY_WINDOW_MS = 30L * 60L * 1000L

    private const val DEFAULT_FIRST_MINUTES = 90
    private const val DEFAULT_SECOND_MINUTES = 120
    private const val DEFAULT_REMINDER_LEAD_MINUTES = 5

    data class DebugSettings(
        val enabled: Boolean,
        val firstWindowMinutes: Int,
        val secondWindowMinutes: Int,
        val reminderLeadMinutes: Int
    )

    private data class EffectiveSettings(
        val firstWindowMinutes: Int,
        val secondWindowMinutes: Int,
        val reminderLeadMinutes: Int
    )

    fun debugSettings(context: Context): DebugSettings {
        val p = context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE)
        val first = p.getInt("first_window", DEFAULT_FIRST_MINUTES).coerceIn(2, 240)
        val second = p.getInt("second_window", DEFAULT_SECOND_MINUTES).coerceIn(first + 1, 360)
        val lead = p.getInt("reminder_lead", DEFAULT_REMINDER_LEAD_MINUTES).coerceIn(0, 30)
        return DebugSettings(p.getBoolean("enabled", false), first, second, lead)
    }

    fun saveDebugSettings(
        context: Context,
        enabled: Boolean,
        firstWindowMinutes: Int,
        secondWindowMinutes: Int,
        reminderLeadMinutes: Int
    ): Boolean {
        if (firstWindowMinutes !in 2..240) return false
        if (secondWindowMinutes !in (firstWindowMinutes + 1)..360) return false
        if (reminderLeadMinutes !in 0..30 || reminderLeadMinutes >= firstWindowMinutes) return false
        context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", enabled)
            .putInt("first_window", firstWindowMinutes)
            .putInt("second_window", secondWindowMinutes)
            .putInt("reminder_lead", reminderLeadMinutes)
            .commit()
        reschedulePendingEvents(context)
        return true
    }

    fun resetDebugSettings(context: Context) {
        context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", false)
            .putInt("first_window", DEFAULT_FIRST_MINUTES)
            .putInt("second_window", DEFAULT_SECOND_MINUTES)
            .putInt("reminder_lead", DEFAULT_REMINDER_LEAD_MINUTES)
            .commit()
        reschedulePendingEvents(context)
    }

    private fun effectiveSettings(context: Context): EffectiveSettings {
        // Values edited in the Test/diagnostics section are the app-wide nap windows.
        // The legacy "enabled" flag is intentionally ignored so settings never silently
        // fall back to fixed defaults during normal use.
        val configured = debugSettings(context)
        return EffectiveSettings(
            configured.firstWindowMinutes,
            configured.secondWindowMinutes,
            configured.reminderLeadMinutes
        )
    }

    fun configuredWindowMinutes(context: Context): Pair<Int, Int> {
        val config = effectiveSettings(context)
        return config.firstWindowMinutes to config.secondWindowMinutes
    }

    /**
     * Rebuild only pending events after a settings change. Already delivered events stay
     * marked as done, and a running nap is left untouched; its STOP will use the new values.
     */
    @Synchronized
    private fun reschedulePendingEvents(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (napEnd <= 0L) return

        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) return

        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        cancelAlarmEvents(context)
        cancelReminderEvents(context)

        val config = effectiveSettings(context)
        for (slot in 0..1) {
            val offset = if (slot == 0) config.firstWindowMinutes else config.secondWindowMinutes
            if (!prefs.getBoolean(alarmDoneKey(slot), false)) {
                restoreAlarmEvent(context, manager, napEnd, offset, slot)
            }
            if (AlarmPreferences.notificationsEnabled(context) &&
                !prefs.getBoolean(reminderDoneKey(slot), false)) {
                restoreReminderEvent(context, manager, napEnd, offset, slot, config.reminderLeadMinutes)
            }
        }
        updateSchedulingSummary(context)
        syncKeepAlive(context)
    }

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun exactAlarmSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = android.net.Uri.parse("package:" + context.packageName)
        }

    @Synchronized
    fun schedule(context: Context, napEnd: Long) {
        refreshChannel(context)
        cancelAllEvents(context)
        cancelAllNotifications(context)

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong(KEY_NAP_END, napEnd)
            .putBoolean(KEY_REMINDER_FIRST_DONE, false)
            .putBoolean(KEY_REMINDER_SECOND_DONE, false)
            .putBoolean(KEY_ALARM_FIRST_DONE, false)
            .putBoolean(KEY_ALARM_SECOND_DONE, false)
            .putInt(KEY_ALARM_FIRST_RETRIES, 0)
            .putInt(KEY_ALARM_SECOND_RETRIES, 0)
            .putLong(KEY_ALARM_FIRST_RECEIVED, 0L)
            .putLong(KEY_ALARM_SECOND_RECEIVED, 0L)
            .putLong(KEY_ALARM_FIRST_DEFERRED_AT, 0L)
            .putLong(KEY_ALARM_SECOND_DEFERRED_AT, 0L)
            .putString(KEY_REMINDER_FIRST_SCHEDULE, "In programmazione")
            .putString(KEY_REMINDER_SECOND_SCHEDULE, "In programmazione")
            .putString(KEY_ALARM_FIRST_SCHEDULE, "In programmazione")
            .putString(KEY_ALARM_SECOND_SCHEDULE, "In programmazione")
            .putString(KEY_REMINDER_FIRST_DELIVERY, "In attesa")
            .putString(KEY_REMINDER_SECOND_DELIVERY, "In attesa")
            .putString(KEY_ALARM_FIRST_DELIVERY, "In attesa")
            .putString(KEY_ALARM_SECOND_DELIVERY, "In attesa")
            .commit()

        val manager = context.getSystemService(AlarmManager::class.java)
        if (manager == null) {
            setSchedulingStatus(context, "Impossibile accedere al servizio sveglie")
            return
        }

        val config = effectiveSettings(context)
        scheduleAlarmEvent(context, manager, napEnd, config.firstWindowMinutes, 0)
        scheduleAlarmEvent(context, manager, napEnd, config.secondWindowMinutes, 1)

        if (AlarmPreferences.notificationsEnabled(context)) {
            scheduleReminderEvent(context, manager, napEnd, config.firstWindowMinutes, 0, config.reminderLeadMinutes)
            scheduleReminderEvent(context, manager, napEnd, config.secondWindowMinutes, 1, config.reminderLeadMinutes)
        } else {
            setReminderScheduleStatus(context, 0, "Non programmata · notifiche OFF")
            setReminderScheduleStatus(context, 1, "Non programmata · notifiche OFF")
        }
        updateSchedulingSummary(context)
        syncKeepAlive(context)
    }

    /** True when a completed nap's pending events can safely be retargeted. */
    @Synchronized
    fun canRescheduleHistoryEdit(context: Context, oldNapEnd: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val scheduledEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (scheduledEnd > 0L && scheduledEnd != oldNapEnd) return false
        return !(prefs.getBoolean(KEY_ACTIVE_ALARM, false) &&
            prefs.getLong(KEY_ACTIVE_ALARM_NAP_END, 0L) == oldNapEnd)
    }

    /** Retarget pending events without resetting completed deliveries or replaying past events. */
    @Synchronized
    fun rescheduleAfterHistoryEdit(context: Context, oldNapEnd: Long, newNapEnd: Long): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val scheduledEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (scheduledEnd <= 0L) return true
        if (scheduledEnd != oldNapEnd || !canRescheduleHistoryEdit(context, oldNapEnd)) return false
        val manager = context.getSystemService(AlarmManager::class.java) ?: return false

        cancelAlarmEvents(context)
        cancelReminderEvents(context)
        context.getSystemService(NotificationManager::class.java)?.apply {
            cancel(REMINDER_FIRST_ID)
            cancel(REMINDER_SECOND_ID)
        }
        val config = effectiveSettings(context)
        val now = System.currentTimeMillis()
        prefs.edit().putLong(KEY_NAP_END, newNapEnd)
            .putLong(KEY_ALARM_FIRST_DEFERRED_AT, 0L)
            .putLong(KEY_ALARM_SECOND_DEFERRED_AT, 0L)
            .putInt(KEY_ALARM_FIRST_RETRIES, 0)
            .putInt(KEY_ALARM_SECOND_RETRIES, 0)
            .commit()

        for (slot in 0..1) {
            val offset = if (slot == 0) config.firstWindowMinutes else config.secondWindowMinutes
            if (!prefs.getBoolean(alarmDoneKey(slot), false)) {
                val trigger = newNapEnd + offset * 60_000L
                if (trigger > now) scheduleAlarmEvent(context, manager, newNapEnd, offset, slot)
                else {
                    markEventDone(context, alarmDoneKey(slot))
                    setAlarmDeliveryStatus(context, slot, "Scaduta dopo modifica storico · non riprodotta")
                }
            }
            if (AlarmPreferences.notificationsEnabled(context) &&
                !prefs.getBoolean(reminderDoneKey(slot), false)) {
                val trigger = newNapEnd + (offset - config.reminderLeadMinutes) * 60_000L
                if (trigger > now) scheduleReminderEvent(context, manager, newNapEnd, offset, slot, config.reminderLeadMinutes)
                else {
                    markEventDone(context, reminderDoneKey(slot))
                    setReminderDeliveryStatus(context, slot, "Scaduta dopo modifica storico · non inviata")
                }
            } else if (!AlarmPreferences.notificationsEnabled(context)) {
                setReminderScheduleStatus(context, slot, "Non programmata · notifiche OFF")
            }
        }
        updateSchedulingSummary(context)
        syncKeepAlive(context)
        return true
    }

    @Synchronized
    fun cancel(context: Context) {
        cancelAllEvents(context)
        cancelAllNotifications(context)
        context.sendBroadcast(Intent(PisolinoAlarmActivity.ACTION_STOP).setPackage(context.packageName))
        PisolinoAlarmEngine.stop(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_NAP_END)
            .remove(KEY_REMINDER_FIRST_DONE).remove(KEY_REMINDER_SECOND_DONE)
            .remove(KEY_ALARM_FIRST_DONE).remove(KEY_ALARM_SECOND_DONE)
            .remove(KEY_SCHEDULING_STATUS).remove(KEY_NOTIFICATION_STATUS)
            .remove(KEY_REMINDER_FIRST_SCHEDULE).remove(KEY_REMINDER_SECOND_SCHEDULE)
            .remove(KEY_ALARM_FIRST_SCHEDULE).remove(KEY_ALARM_SECOND_SCHEDULE)
            .remove(KEY_REMINDER_FIRST_DELIVERY).remove(KEY_REMINDER_SECOND_DELIVERY)
            .remove(KEY_ALARM_FIRST_DELIVERY).remove(KEY_ALARM_SECOND_DELIVERY)
            .remove(KEY_ACTIVE_ALARM_NAP_END).remove(KEY_ACTIVE_ALARM_SLOT)
            .remove(KEY_ACTIVE_ALARM_EXPECTED_STOP)
            .remove(KEY_ACTIVE_ALARM_STARTUP_DEADLINE)
            .putBoolean(KEY_ACTIVE_ALARM, false)
            .remove(KEY_ACTIVE_ALARM_STARTED)
            .putLong(KEY_ALARM_FIRST_DEFERRED_AT, 0L)
            .putLong(KEY_ALARM_SECOND_DEFERRED_AT, 0L)
            .commit()
        NapAlarmKeepAliveService.stop(context)
    }

    fun onNotificationPreferenceChanged(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        val config = effectiveSettings(context)
        if (!enabled) {
            cancelReminderEvents(context)
            context.getSystemService(NotificationManager::class.java)?.apply {
                cancel(REMINDER_FIRST_ID)
                cancel(REMINDER_SECOND_ID)
            }
            setReminderScheduleStatus(context, 0, "Non programmata · notifiche OFF")
            setReminderScheduleStatus(context, 1, "Non programmata · notifiche OFF")
            setNotificationStatus(context, "Notifiche Pisolino disattivate")
        } else if (napEnd > 0L) {
            val state = SleepState.snapshot(context)
            if (!state.isRunning && state.end == napEnd) {
                val manager = context.getSystemService(AlarmManager::class.java)
                if (manager != null) {
                    restoreReminderEvent(context, manager, napEnd, config.firstWindowMinutes, 0, config.reminderLeadMinutes)
                    restoreReminderEvent(context, manager, napEnd, config.secondWindowMinutes, 1, config.reminderLeadMinutes)
                }
            }
        }
        runCatching {
            androidx.wear.tiles.TileService.getUpdater(context).requestUpdate(PisolinoTileService::class.java)
        }
        syncKeepAlive(context)
    }

    @Synchronized
    fun restore(context: Context) {
        refreshChannel(context)
        cancelLegacyTestEvents(context)
        // Do not cancel NapAlarmReceiver PendingIntents here: request codes 911/912
        // are also used by the currently scheduled alarms. Extras do not identify a PendingIntent.
        cancelLegacyAlarmActivities(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (napEnd <= 0L) {
            NapAlarmKeepAliveService.stop(context)
            return
        }
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) {
            cancel(context)
            return
        }
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val config = effectiveSettings(context)

        restoreAlarmEvent(context, manager, napEnd, config.firstWindowMinutes, 0)
        restoreAlarmEvent(context, manager, napEnd, config.secondWindowMinutes, 1)
        if (AlarmPreferences.notificationsEnabled(context)) {
            restoreReminderEvent(context, manager, napEnd, config.firstWindowMinutes, 0, config.reminderLeadMinutes)
            restoreReminderEvent(context, manager, napEnd, config.secondWindowMinutes, 1, config.reminderLeadMinutes)
        } else {
            cancelReminderEvents(context)
        }
        syncKeepAlive(context)
    }

    /** Only the early reminders have a notification channel. Alarm playback uses MediaPlayer/Vibrator. */
    fun refreshChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val standardChannel = NotificationChannel(
            STANDARD_NOTIFICATION_CHANNEL,
            "Promemoria Pisolino",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Promemoria inviato prima della finestra prevista del pisolino"
        }
        manager.createNotificationChannel(standardChannel)

        // Remove obsolete alarm-notification channels: alarms are now full-screen activities.
        listOf(
            "nap_alarm_sound_and_vibrate",
            "nap_alarm_sound_only",
            "nap_alarm_vibrate_only",
            "nap_alarm_silent"
        ).forEach { manager.deleteNotificationChannel(it) }
    }

    private fun scheduleReminderEvent(
        context: Context, manager: AlarmManager, napEnd: Long,
        offsetMinutes: Int, slot: Int, leadMinutes: Int
    ) {
        val triggerAt = napEnd + (offsetMinutes - leadMinutes) * 60_000L
        val requestCode = reminderRequestCode(slot)
        val operation = PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, NapReminderReceiver::class.java)
                .putExtra(EXTRA_NAP_END, napEnd)
                .putExtra(EXTRA_OFFSET_MINUTES, offsetMinutes)
                .putExtra(EXTRA_SLOT_INDEX, slot),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        scheduleReminderPending(context, manager, triggerAt, operation, slot)
    }

    private fun scheduleReminderPending(
        context: Context, manager: AlarmManager, triggerAt: Long,
        operation: PendingIntent, slot: Int
    ) {
        try {
            if (canScheduleExact(context)) {
                // The two reminders can be only a few minutes apart. Android rate-limits
                // exact-while-idle alarms per app (up to 9 minutes in Doze); use the
                // alarm-clock priority path so one reminder cannot suppress the other.
                val show = PendingIntent.getActivity(
                    context, 940 + slot, Intent(context, Main::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), operation)
                setReminderScheduleStatus(context, slot, "Reminder puntuale programmato · priorità sveglia")
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                setReminderScheduleStatus(context, slot, "Reminder approssimativo · permesso esatto assente")
            }
        } catch (error: SecurityException) {
            try {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                setReminderScheduleStatus(context, slot, "Reminder approssimativo · permesso esatto revocato")
            } catch (fallback: RuntimeException) {
                setReminderScheduleStatus(context, slot, "Errore reminder: ${fallback.javaClass.simpleName}")
            }
        } catch (error: RuntimeException) {
            setReminderScheduleStatus(context, slot, "Errore programmazione: ${error.javaClass.simpleName}")
        }
    }

    private fun scheduleAlarmEvent(
        context: Context, manager: AlarmManager, napEnd: Long,
        offsetMinutes: Int, slot: Int, triggerOverride: Long? = null
    ) {
        // Keep overdue-but-recoverable events due immediately. Clamping them to now+1s
        // on every onResume() would continuously postpone delivery while the app is opened.
        val triggerAt = triggerOverride ?: (napEnd + offsetMinutes * 60_000L)
        // AlarmManager wakes the device and delivers a broadcast first. The receiver
        // starts the foreground audio engine independently of Activity visibility.
        val operationIntent = Intent(context, NapAlarmReceiver::class.java)
            .putExtra(EXTRA_NAP_END, napEnd)
            .putExtra(EXTRA_OFFSET_MINUTES, offsetMinutes)
            .putExtra(EXTRA_SLOT_INDEX, slot)
        val operation = PendingIntent.getBroadcast(
            context, alarmRequestCode(slot), operationIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val show = PendingIntent.getActivity(
            context, 930 + slot, Intent(context, Main::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (canScheduleExact(context)) {
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), operation)
                setAlarmScheduleStatus(context, slot, "Sveglia a schermo intero programmata")
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                setAlarmScheduleStatus(context, slot, "Sveglia programmata · precisione approssimativa")
            }
        } catch (error: SecurityException) {
            try {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                setAlarmScheduleStatus(context, slot, "Sveglia approssimativa · permesso esatto revocato")
            } catch (fallback: RuntimeException) {
                setAlarmScheduleStatus(context, slot, "Errore sveglia: ${fallback.javaClass.simpleName}")
            }
        } catch (error: RuntimeException) {
            setAlarmScheduleStatus(context, slot, "Errore: ${error.javaClass.simpleName}")
        }
    }

    private fun restoreReminderEvent(
        context: Context, manager: AlarmManager, napEnd: Long,
        offsetMinutes: Int, slot: Int, leadMinutes: Int
    ) {
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(reminderDoneKey(slot), false)) return
        val trigger = napEnd + (offsetMinutes - leadMinutes) * 60_000L
        val now = System.currentTimeMillis()
        when {
            trigger > now -> scheduleReminderEvent(context, manager, napEnd, offsetMinutes, slot, leadMinutes)
            now - trigger <= MAX_ALARM_LATENESS_MS -> {
                // A foreground restore can race an AlarmManager broadcast that is already
                // due but not yet dispatched. Re-arm briefly instead of consuming the event.
                scheduleReminderEvent(context, manager, napEnd, offsetMinutes, slot, leadMinutes)
                setReminderDeliveryStatus(context, slot, "Ripristino reminder in ritardo · nuovo tentativo")
            }
            else -> {
                markEventDone(context, reminderDoneKey(slot))
                setReminderDeliveryStatus(context, slot, "Scaduta · non inviata (oltre 5 minuti)")
            }
        }
    }

    private fun restoreAlarmEvent(
        context: Context, manager: AlarmManager, napEnd: Long, offsetMinutes: Int, slot: Int
    ) {
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(alarmDoneKey(slot), false)) return
        val trigger = napEnd + offsetMinutes * 60_000L
        val now = System.currentTimeMillis()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deferredAt = prefs.getLong(alarmDeferredAtKey(slot), 0L)
        val activeSameEvent = prefs.getBoolean(KEY_ACTIVE_ALARM, false) &&
            AlarmEventPolicy.isSameEvent(
                prefs.getLong(KEY_ACTIVE_ALARM_NAP_END, 0L),
                prefs.getInt(KEY_ACTIVE_ALARM_SLOT, -1), napEnd, slot
            )
        if (activeSameEvent) {
            val startupDeadline = prefs.getLong(KEY_ACTIVE_ALARM_STARTUP_DEADLINE, 0L)
            if (startupDeadline > System.currentTimeMillis()) return
            // The process died before the engine confirmed the start or outlived its lease.
            prefs.edit()
                .putBoolean(KEY_ACTIVE_ALARM, false)
                .remove(KEY_ACTIVE_ALARM_STARTED)
                .remove(KEY_ACTIVE_ALARM_NAP_END)
                .remove(KEY_ACTIVE_ALARM_SLOT)
                .remove(KEY_ACTIVE_ALARM_EXPECTED_STOP)
                .remove(KEY_ACTIVE_ALARM_STARTUP_DEADLINE)
                .putBoolean(alarmDoneKey(slot), false)
                .commit()
        }
        val effectiveTrigger = AlarmEventPolicy.effectiveTrigger(trigger, deferredAt)
        when {
            effectiveTrigger > now -> {
                scheduleAlarmEvent(context, manager, napEnd, offsetMinutes, slot, effectiveTrigger)
                if (deferredAt > 0L) {
                    setAlarmDeliveryStatus(context, slot, "Seconda sveglia rinviata · in attesa")
                }
            }
            now - effectiveTrigger <= MAX_ALARM_LATENESS_MS -> {
                // Preserve the actual deferred deadline across onResume(), settings changes and reboot.
                scheduleAlarmEvent(context, manager, napEnd, offsetMinutes, slot, effectiveTrigger)
                setAlarmDeliveryStatus(context, slot, "Ripristino sveglia in ritardo · nuovo tentativo")
            }
            else -> {
                markEventDone(context, alarmDoneKey(slot))
                setAlarmDeliveryStatus(context, slot, "Scaduta · non riprodotta (oltre 5 minuti)")
            }
        }
    }

    private fun reminderRequestCode(slot: Int) = if (slot == 0) REMINDER_FIRST_ID else REMINDER_SECOND_ID
    private fun alarmRequestCode(slot: Int) = if (slot == 0) ALARM_FIRST_REQUEST else ALARM_SECOND_REQUEST
    private fun reminderDoneKey(slot: Int) = if (slot == 0) KEY_REMINDER_FIRST_DONE else KEY_REMINDER_SECOND_DONE
    private fun alarmDoneKey(slot: Int) = if (slot == 0) KEY_ALARM_FIRST_DONE else KEY_ALARM_SECOND_DONE
    private fun alarmDeferredAtKey(slot: Int) =
        if (slot == 0) KEY_ALARM_FIRST_DEFERRED_AT else KEY_ALARM_SECOND_DEFERRED_AT

    private fun reminderScheduleKey(slot: Int) = if (slot == 0) KEY_REMINDER_FIRST_SCHEDULE else KEY_REMINDER_SECOND_SCHEDULE
    private fun alarmScheduleKey(slot: Int) = if (slot == 0) KEY_ALARM_FIRST_SCHEDULE else KEY_ALARM_SECOND_SCHEDULE
    private fun reminderDeliveryKey(slot: Int) = if (slot == 0) KEY_REMINDER_FIRST_DELIVERY else KEY_REMINDER_SECOND_DELIVERY
    private fun alarmDeliveryKey(slot: Int) = if (slot == 0) KEY_ALARM_FIRST_DELIVERY else KEY_ALARM_SECOND_DELIVERY

    private fun cancelAllEvents(context: Context) {
        cancelReminderEvents(context)
        cancelAlarmEvents(context)
        cancelLegacyAlarmBroadcasts(context)
        cancelLegacyTestEvents(context)
    }

    private fun cancelReminderEvents(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        for (slot in 0..1) {
            val pi = PendingIntent.getBroadcast(
                context, reminderRequestCode(slot), Intent(context, NapReminderReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) { manager.cancel(pi); pi.cancel() }
        }
    }

    private fun cancelAlarmEvents(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        for (slot in 0..1) {
            val broadcast = PendingIntent.getBroadcast(
                context, alarmRequestCode(slot), Intent(context, NapAlarmReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (broadcast != null) { manager.cancel(broadcast); broadcast.cancel() }

            // Cancel the previous release's direct-Activity alarm PendingIntent as well.
            val legacyActivity = PendingIntent.getActivity(
                context, alarmRequestCode(slot), Intent(context, PisolinoAlarmActivity::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (legacyActivity != null) { manager.cancel(legacyActivity); legacyActivity.cancel() }
        }
    }

    private fun cancelLegacyAlarmBroadcasts(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        for (requestCode in listOf(ALARM_FIRST_REQUEST, ALARM_SECOND_REQUEST)) {
            val pi = PendingIntent.getBroadcast(
                context, requestCode, Intent(context, NapAlarmReceiver::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) { manager.cancel(pi); pi.cancel() }
        }
    }

    private fun cancelLegacyAlarmActivities(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        for (requestCode in listOf(ALARM_FIRST_REQUEST, ALARM_SECOND_REQUEST)) {
            val pi = PendingIntent.getActivity(
                context, requestCode, Intent(context, PisolinoAlarmActivity::class.java),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) { manager.cancel(pi); pi.cancel() }
        }
    }

    private fun cancelLegacyTestEvents(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java)
        val targets = listOf(
            981 to NapReminderReceiver::class.java,
            982 to NapAlarmReceiver::class.java,
            983 to NapReminderReceiver::class.java,
            984 to NapAlarmReceiver::class.java
        )
        targets.forEach { (requestCode, receiver) ->
            val pi = PendingIntent.getBroadcast(
                context, requestCode, Intent(context, receiver),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) { manager?.cancel(pi); pi.cancel() }
        }
    }

    private fun cancelAllNotifications(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.apply {
            listOf(REMINDER_FIRST_ID, REMINDER_SECOND_ID, ALARM_FIRST_REQUEST, ALARM_SECOND_REQUEST,
                981, 982, 983, 984).forEach { cancel(it) }
        }
    }

    @Synchronized
    internal fun deliver(context: Context, napEnd: Long, offsetMinutes: Int, slot: Int) {
        if (slot !in 0..1) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val doneKey = reminderDoneKey(slot)
        if (prefs.getBoolean(doneKey, false)) return
        if (!AlarmPreferences.notificationsEnabled(context)) {
            markEventDone(context, doneKey)
            setReminderDeliveryStatus(context, slot, "Saltata · notifiche Pisolino disattivate")
            return
        }
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) {
            markEventDone(context, doneKey)
            setReminderDeliveryStatus(context, slot, "Saltata · ciclo non più attivo")
            return
        }

        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            markEventDone(context, doneKey)
            setReminderDeliveryStatus(context, slot, "Errore: servizio notifiche non disponibile")
            return
        }
        if (!hasNotificationPermission(context)) {
            markEventDone(context, doneKey)
            setReminderDeliveryStatus(context, slot, "Bloccata · permesso notifiche non concesso")
            return
        }
        if (!manager.areNotificationsEnabled()) {
            markEventDone(context, doneKey)
            setReminderDeliveryStatus(context, slot, "Bloccata · notifiche app disattivate")
            return
        }

        refreshChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(STANDARD_NOTIFICATION_CHANNEL)
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) {
                markEventDone(context, doneKey)
                setReminderDeliveryStatus(context, slot, "Bloccata · canale Promemoria disattivato")
                return
            }
        }

        val open = PendingIntent.getActivity(
            context, 910 + slot,
            Intent(context, Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = if (slot == 0) "E il momento del pisolino!"
            else "Sbrigati!la finestra di veglia sta per finire!"
        val notification = NotificationCompat.Builder(context, STANDARD_NOTIFICATION_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Pisolino")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(reminderRequestCode(slot), notification)
            // notify() returning without SecurityException means Android accepted the post.
            // Wear OS bridging/visual presentation is asynchronous and cannot be inferred here.
            markEventDone(context, doneKey)
            setReminderDeliveryStatus(context, slot, "Notifica pubblicata da Android")
            setNotificationStatus(context, "Reminder +$offsetMinutes min pubblicato da Android")
        } catch (_: SecurityException) {
            setReminderDeliveryStatus(context, slot, "Errore: Android ha negato l'invio")
        } catch (error: RuntimeException) {
            setReminderDeliveryStatus(context, slot, "Errore: ${error.javaClass.simpleName}")
        }
    }

    /** Records entry into NapAlarmReceiver immediately after AlarmManager dispatch. */
    fun recordAlarmReceiverReceived(context: Context, slot: Int) {
        if (slot !in 0..1) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(alarmReceivedKey(slot), System.currentTimeMillis())
            .commit()
        setAlarmDeliveryStatus(context, slot, "Broadcast ricevuto da Android · verifica evento")
    }

    @Synchronized
    fun claimAlarm(context: Context, napEnd: Long, slot: Int): Boolean {
        if (slot !in 0..1) return false
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) {
            setAlarmDeliveryStatus(context, slot, "Ricevuta ma ignorata · ciclo non più attivo")
            return false
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val doneKey = alarmDoneKey(slot)
        if (prefs.getBoolean(doneKey, false)) {
            setAlarmDeliveryStatus(context, slot, "Ricevuta ma ignorata · evento già gestito")
            return false
        }

        // Reject stale deliveries. Never replay a missed earlier alarm after the later window has arrived.
        val config = effectiveSettings(context)
        val offsetMinutes = if (slot == 0) config.firstWindowMinutes else config.secondWindowMinutes
        val expectedAt = napEnd + offsetMinutes * 60_000L
        val now = System.currentTimeMillis()
        val deferredAtKey = alarmDeferredAtKey(slot)
        val deferredAt = prefs.getLong(deferredAtKey, 0L)
        if (!AlarmEventPolicy.isDueWithinWindow(
                now, expectedAt, deferredAt, MAX_ALARM_LATENESS_MS
            )) {
            val effectiveTrigger = AlarmEventPolicy.effectiveTrigger(expectedAt, deferredAt)
            if (now < effectiveTrigger) {
                // AlarmManager may dispatch a deferred watchdog slightly early. Re-arm at
                // the persisted deadline instead of consuming the only recovery event.
                context.getSystemService(AlarmManager::class.java)?.let { manager ->
                    scheduleAlarmEvent(context, manager, napEnd, offsetMinutes, slot, effectiveTrigger)
                }
                setAlarmDeliveryStatus(context, slot, "In attesa · controllo avvio sveglia")
            } else {
                setAlarmDeliveryStatus(context, slot, "Scaduta · non riprodotta (ritardo oltre 5 minuti)")
                if (now - effectiveTrigger > MAX_ALARM_LATENESS_MS) markEventDone(context, doneKey)
            }
            return false
        }
        // Only one alarm session may own audio/vibration at a time. Recover a stale lock
        // if Android killed the service without a normal shutdown callback.
        if (prefs.getBoolean(KEY_ACTIVE_ALARM, false)) {
            val activeSince = prefs.getLong(KEY_ACTIVE_ALARM_STARTED, 0L)
            val activeNapEnd = prefs.getLong(KEY_ACTIVE_ALARM_NAP_END, 0L)
            val activeSlot = prefs.getInt(KEY_ACTIVE_ALARM_SLOT, -1)
            if (activeNapEnd != napEnd || activeSlot !in 0..1) {
                prefs.edit().putBoolean(KEY_ACTIVE_ALARM, false)
                    .remove(KEY_ACTIVE_ALARM_STARTED)
                    .remove(KEY_ACTIVE_ALARM_NAP_END)
                    .remove(KEY_ACTIVE_ALARM_SLOT)
                    .remove(KEY_ACTIVE_ALARM_EXPECTED_STOP)
                    .remove(KEY_ACTIVE_ALARM_STARTUP_DEADLINE)
                    .commit()
            } else if (activeSlot == slot) {
                val startupDeadline = prefs.getLong(KEY_ACTIVE_ALARM_STARTUP_DEADLINE, 0L)
                if (startupDeadline > now) return false
                val retryKey = if (slot == 0) KEY_ALARM_FIRST_RETRIES else KEY_ALARM_SECOND_RETRIES
                val nextRetry = AlarmEventPolicy.nextStartupRetryCount(
                    prefs.getInt(retryKey, 0), 2
                )
                prefs.edit().putBoolean(KEY_ACTIVE_ALARM, false)
                    .remove(KEY_ACTIVE_ALARM_STARTED)
                    .remove(KEY_ACTIVE_ALARM_NAP_END)
                    .remove(KEY_ACTIVE_ALARM_SLOT)
                    .remove(KEY_ACTIVE_ALARM_EXPECTED_STOP)
                    .remove(KEY_ACTIVE_ALARM_STARTUP_DEADLINE)
                    .putBoolean(doneKey, nextRetry == null)
                    .apply {
                        if (nextRetry != null) putInt(retryKey, nextRetry)
                    }
                    .commit()
                if (nextRetry == null) {
                    setAlarmDeliveryStatus(context, slot, "Avvio motore non riuscito · tentativi esauriti")
                    return false
                }
            }
            val expectedStop = prefs.getLong(KEY_ACTIVE_ALARM_EXPECTED_STOP, 0L)
            if (prefs.getBoolean(KEY_ACTIVE_ALARM, false) &&
                activeSince > 0L && now <= expectedStop + 10_000L) {
                // Never discard slot 2 just because slot 1 is finishing. Defer it until
                // the first engine's configured timeout, then let it claim the alarm.
                val retryAt = AlarmEventPolicy.nextDeferredTrigger(now, expectedStop)
                val manager = context.getSystemService(AlarmManager::class.java)
                if (manager != null) {
                    scheduleAlarmEvent(context, manager, napEnd, offsetMinutes, slot, retryAt)
                    prefs.edit().putLong(deferredAtKey, retryAt).commit()
                    setAlarmDeliveryStatus(context, slot, "In attesa · prima sveglia in arresto")
                }
                return false
            }
            // The previous engine should have stopped by its configured timeout.
            // A surviving flag is stale and must not suppress the next slot.
            prefs.edit().putBoolean(KEY_ACTIVE_ALARM, false)
                .remove(KEY_ACTIVE_ALARM_STARTED)
                .remove(KEY_ACTIVE_ALARM_NAP_END)
                .remove(KEY_ACTIVE_ALARM_SLOT)
                .remove(KEY_ACTIVE_ALARM_EXPECTED_STOP)
                .commit()
        }

        if (AlarmPreferences.mode(context) == AlarmPreferences.Mode.SILENT) {
            markEventDone(context, doneKey)
            setAlarmDeliveryStatus(context, slot, "Evento raggiunto · modalità silenziosa")
            return false
        }
        prefs.edit()
            .putBoolean(doneKey, false)
            .putBoolean(KEY_ACTIVE_ALARM, true)
            .putLong(KEY_ACTIVE_ALARM_STARTED, now)
            .putLong(KEY_ACTIVE_ALARM_NAP_END, napEnd)
            .putInt(KEY_ACTIVE_ALARM_SLOT, slot)
            .putLong(KEY_ACTIVE_ALARM_EXPECTED_STOP, now + AlarmPreferences.durationMs(context))
            .putLong(KEY_ACTIVE_ALARM_STARTUP_DEADLINE, now + ALARM_STARTUP_TIMEOUT_MS)
            .putLong(deferredAtKey, 0L)
            .commit()
        context.getSystemService(AlarmManager::class.java)?.let { manager ->
            scheduleAlarmEvent(context, manager, napEnd, offsetMinutes, slot, now + ALARM_STARTUP_TIMEOUT_MS)
        }
        setAlarmDeliveryStatus(context, slot, "Motore sveglia in avvio")
        return true
    }

    @Synchronized
    fun markAlarmStarted(context: Context, napEnd: Long, slot: Int) {
        if (slot !in 0..1) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_ACTIVE_ALARM_NAP_END, 0L) != napEnd ||
            prefs.getInt(KEY_ACTIVE_ALARM_SLOT, -1) != slot) return
        prefs.edit().putBoolean(alarmDoneKey(slot), true)
            .remove(KEY_ACTIVE_ALARM_STARTUP_DEADLINE).commit()
        cancelPendingAlarmEvent(context, slot)
        setAlarmDeliveryStatus(context, slot, "Motore sveglia avviato")
        syncKeepAlive(context)
    }

    @Synchronized
    internal fun releaseAlarmClaim(context: Context, napEnd: Long? = null, slot: Int? = null) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (napEnd != null && prefs.getLong(KEY_ACTIVE_ALARM_NAP_END, 0L) != napEnd) return
        if (slot != null && prefs.getInt(KEY_ACTIVE_ALARM_SLOT, -1) != slot) return
        prefs.edit()
            .putBoolean(KEY_ACTIVE_ALARM, false)
            .remove(KEY_ACTIVE_ALARM_STARTED)
            .remove(KEY_ACTIVE_ALARM_NAP_END)
            .remove(KEY_ACTIVE_ALARM_SLOT)
            .remove(KEY_ACTIVE_ALARM_EXPECTED_STOP)
            .remove(KEY_ACTIVE_ALARM_STARTUP_DEADLINE)
            .commit()

        // If the other slot was deferred behind this alarm, move it forward now
        // rather than forcing the user to wait for the old timeout.
        val currentNapEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (currentNapEnd > 0L && (napEnd == null || napEnd == currentNapEnd)) {
            val otherSlot = when (slot) { 0 -> 1; 1 -> 0; else -> -1 }
            if (otherSlot in 0..1 &&
                !prefs.getBoolean(alarmDoneKey(otherSlot), false) &&
                prefs.getLong(alarmDeferredAtKey(otherSlot), 0L) > 0L) {
                val config = effectiveSettings(context)
                val offset = if (otherSlot == 0) config.firstWindowMinutes else config.secondWindowMinutes
                val retryAt = System.currentTimeMillis() + 1_000L
                prefs.edit().putLong(alarmDeferredAtKey(otherSlot), retryAt).commit()
                context.getSystemService(AlarmManager::class.java)?.let { manager ->
                    scheduleAlarmEvent(context, manager, currentNapEnd, offset, otherSlot, retryAt)
                }
            }
        }
    }

    /** Consume the currently ringing slot on an explicit user stop, preventing watchdog replay. */
    @Synchronized
    internal fun dismissActiveAlarm(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE_ALARM, false)) return
        val napEnd = prefs.getLong(KEY_ACTIVE_ALARM_NAP_END, 0L)
        val slot = prefs.getInt(KEY_ACTIVE_ALARM_SLOT, -1)
        if (napEnd <= 0L || slot !in 0..1) return
        if (prefs.getLong(KEY_NAP_END, 0L) != napEnd) return

        markEventDone(context, alarmDoneKey(slot))
        cancelPendingAlarmEvent(context, slot)
        releaseAlarmClaim(context, napEnd, slot)
        setAlarmDeliveryStatus(context, slot, "Fermata dall'utente · evento completato")
        syncKeepAlive(context)
    }

    private fun cancelPendingAlarmEvent(context: Context, slot: Int) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val operation = PendingIntent.getBroadcast(
            context, alarmRequestCode(slot), Intent(context, NapAlarmReceiver::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        manager.cancel(operation)
        operation.cancel()
    }

    @Synchronized
    fun recordAlarmFailure(context: Context, napEnd: Long, slot: Int, error: Throwable) {
        if (slot !in 0..1 || napEnd <= 0L) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val state = SleepState.snapshot(context)
        val currentNapEnd = prefs.getLong(KEY_NAP_END, 0L)
        val activeNapEnd = prefs.getLong(KEY_ACTIVE_ALARM_NAP_END, 0L)
        val activeSlot = prefs.getInt(KEY_ACTIVE_ALARM_SLOT, -1)
        if (currentNapEnd != napEnd || state.isRunning || state.end != napEnd ||
            activeNapEnd != napEnd || activeSlot != slot) {
            // A delayed callback from an older alarm must never mutate a newer nap cycle.
            releaseAlarmClaim(context, napEnd, slot)
            return
        }

        val retryKey = if (slot == 0) KEY_ALARM_FIRST_RETRIES else KEY_ALARM_SECOND_RETRIES
        val retries = prefs.getInt(retryKey, 0) + 1
        releaseAlarmClaim(context, napEnd, slot)
        if (retries <= 2) {
            val retryAt = System.currentTimeMillis() + 15_000L
            prefs.edit()
                .putInt(retryKey, retries)
                .putBoolean(alarmDoneKey(slot), false)
                .putLong(alarmDeferredAtKey(slot), retryAt)
                .commit()
            val config = effectiveSettings(context)
            val offset = if (slot == 0) config.firstWindowMinutes else config.secondWindowMinutes
            val manager = context.getSystemService(AlarmManager::class.java)
            if (manager != null) {
                scheduleAlarmEvent(context, manager, napEnd, offset, slot, retryAt)
                setAlarmDeliveryStatus(context, slot,
                    "Errore ${error.javaClass.simpleName} · nuovo tentativo $retries/2 tra 15 s")
                return
            }
        }
        markEventDone(context, alarmDoneKey(slot))
        setAlarmDeliveryStatus(context, slot, "Errore motore audio: ${error.javaClass.simpleName} · tentativi esauriti")
    }

    fun recordAlarmUiFailure(context: Context, slot: Int, error: Throwable) {
        if (slot in 0..1) setAlarmDeliveryStatus(context, slot,
            "Audio avviato · apertura schermo non riuscita: ${error.javaClass.simpleName}")
    }

    fun notificationStatus(context: Context): String {
        if (!AlarmPreferences.notificationsEnabled(context)) return "Notifiche Pisolino disattivate"
        if (!hasNotificationPermission(context)) return "Permesso notifiche non concesso"
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: return "Servizio notifiche non disponibile"
        if (!manager.areNotificationsEnabled()) return "Notifiche dell'app disattivate"
        refreshChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(STANDARD_NOTIFICATION_CHANNEL)
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return "Canale Promemoria Pisolino disattivato"
            }
        }
        return "Notifiche attive"
    }

    fun diagnosticReport(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        val config = effectiveSettings(context)
        val settingsLine = "Finestre globali: +${config.firstWindowMinutes}/+${config.secondWindowMinutes} min · reminder ${config.reminderLeadMinutes} min prima"
        if (napEnd <= 0L) return listOf(
            "Programmazione: nessun ciclo attivo",
            settingsLine,
            "Reminder: ${if (AlarmPreferences.notificationsEnabled(context)) "ON" else "OFF"}",
            "Ultimo esito: ${lastNotificationStatus(context)}"
        )
        return listOf(
            "Fine pisolino: ${SleepState.formatClock(napEnd)}",
            settingsLine,
            "Reminder +${config.firstWindowMinutes}: ${prefs.getString(KEY_REMINDER_FIRST_SCHEDULE, "—")} · ${prefs.getString(KEY_REMINDER_FIRST_DELIVERY, "In attesa")}",
            "Sveglia +${config.firstWindowMinutes}: ${prefs.getString(KEY_ALARM_FIRST_SCHEDULE, "—")} · ${prefs.getString(KEY_ALARM_FIRST_DELIVERY, "In attesa")}",
            "Ricezione sveglia 1: ${formatReceived(prefs.getLong(KEY_ALARM_FIRST_RECEIVED, 0L))}",
            "Reminder +${config.secondWindowMinutes}: ${prefs.getString(KEY_REMINDER_SECOND_SCHEDULE, "—")} · ${prefs.getString(KEY_REMINDER_SECOND_DELIVERY, "In attesa")}",
            "Sveglia +${config.secondWindowMinutes}: ${prefs.getString(KEY_ALARM_SECOND_SCHEDULE, "—")} · ${prefs.getString(KEY_ALARM_SECOND_DELIVERY, "In attesa")}",
            "Ricezione sveglia 2: ${formatReceived(prefs.getLong(KEY_ALARM_SECOND_RECEIVED, 0L))}",
            "Permesso allarmi esatti: ${if (canScheduleExact(context)) "ATTIVO" else "ASSENTE"}",
            "Modalità sveglia: ${AlarmPreferences.mode(context).label}",
            "Arresto rapido: ${if (Settings.canDrawOverlays(context)) "apertura su riattivazione autorizzata" else "permesso overlay assente · FERMA nella notifica"}",
            "Motore attivo: ${prefs.getBoolean(KEY_ACTIVE_ALARM, false)}",
            "Reminder: ${if (AlarmPreferences.notificationsEnabled(context)) "ON" else "OFF"} · ${lastNotificationStatus(context)}",
            "La pubblicazione Android non certifica la visualizzazione o l'audio sul Watch."
        )
    }

    fun lastNotificationStatus(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NOTIFICATION_STATUS, null) ?: "Nessun invio recente"

    private fun formatReceived(timestamp: Long): String =
        if (timestamp <= 0L) "mai" else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestamp))

    private fun alarmReceivedKey(slot: Int) =
        if (slot == 0) KEY_ALARM_FIRST_RECEIVED else KEY_ALARM_SECOND_RECEIVED

    private fun updateSchedulingSummary(context: Context) {
        val config = effectiveSettings(context)
        setSchedulingStatus(context,
            "Sveglie a schermo intero +${config.firstWindowMinutes}/+${config.secondWindowMinutes}; reminder separati")
    }

    private fun setSchedulingStatus(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SCHEDULING_STATUS, value).commit()
    }
    private fun setNotificationStatus(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_NOTIFICATION_STATUS, value).commit()
    }
    private fun setReminderScheduleStatus(context: Context, slot: Int, value: String) =
        putStatus(context, reminderScheduleKey(slot), value)
    private fun setAlarmScheduleStatus(context: Context, slot: Int, value: String) =
        putStatus(context, alarmScheduleKey(slot), value)
    private fun setReminderDeliveryStatus(context: Context, slot: Int, value: String) =
        putStatus(context, reminderDeliveryKey(slot), value)
    private fun setAlarmDeliveryStatus(context: Context, slot: Int, value: String) =
        putStatus(context, alarmDeliveryKey(slot), value)
    private fun putStatus(context: Context, key: String, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, value).commit()
    }
    private fun markEventDone(context: Context, key: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key, true).commit()
        syncKeepAlive(context)
    }

    /** True while this nap cycle still has at least one valid reminder or alarm pending. */
    fun hasPendingEvents(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (napEnd <= 0L) return false
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) return false
        val config = effectiveSettings(context)
        val now = System.currentTimeMillis()
        for (slot in 0..1) {
            val offset = if (slot == 0) config.firstWindowMinutes else config.secondWindowMinutes
            if (!prefs.getBoolean(alarmDoneKey(slot), false)) {
                val expected = AlarmEventPolicy.effectiveTrigger(
                    napEnd + offset * 60_000L,
                    prefs.getLong(alarmDeferredAtKey(slot), 0L)
                )
                if (expected > 0L && now - expected <= MAX_ALARM_LATENESS_MS) return true
            }
            if (AlarmPreferences.notificationsEnabled(context) &&
                !prefs.getBoolean(reminderDoneKey(slot), false)) {
                val reminderAt = napEnd + (offset - config.reminderLeadMinutes) * 60_000L
                if (reminderAt > 0L && now - reminderAt <= MAX_ALARM_LATENESS_MS) return true
            }
        }
        return false
    }

    private fun syncKeepAlive(context: Context) {
        if (hasPendingEvents(context)) NapAlarmKeepAliveService.start(context)
        else NapAlarmKeepAliveService.stop(context)
    }
    private fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    const val EXTRA_NAP_END = "extra_nap_end"
    const val EXTRA_OFFSET_MINUTES = "extra_offset_minutes"
    const val EXTRA_SLOT_INDEX = "extra_slot_index"
}

class NapReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Old accelerated-test broadcasts are intentionally ignored and cleaned on restore.
        if (intent.getBooleanExtra("extra_is_test", false)) return
        val end = intent.getLongExtra("extra_nap_end", 0L)
        val offset = intent.getIntExtra("extra_offset_minutes", 0)
        val slot = intent.getIntExtra("extra_slot_index", -1)
        if (end > 0L && slot in 0..1) NapReminderScheduler.deliver(context, end, offset, slot)
    }
}

/** Exact alarm entry point. Start sound/vibration before attempting the full-screen UI. */
class NapAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val napEnd = intent.getLongExtra(NapReminderScheduler.EXTRA_NAP_END, 0L)
        val offset = intent.getIntExtra(NapReminderScheduler.EXTRA_OFFSET_MINUTES, 0)
        val slot = intent.getIntExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, -1)
        if (napEnd <= 0L || slot !in 0..1) return
        NapReminderScheduler.recordAlarmReceiverReceived(context, slot)
        if (!NapReminderScheduler.claimAlarm(context, napEnd, slot)) return

        // Exact alarms are an allowed entry point for starting a foreground service.
        // Audio/vibration must not depend on whether Wear OS allows the Activity to surface.
        try {
            PisolinoAlarmEngine.start(context, slot = slot, napEnd = napEnd)
        } catch (error: Exception) {
            NapReminderScheduler.recordAlarmFailure(context, napEnd, slot, error)
            return
        }

        val activityIntent = Intent(context, PisolinoAlarmActivity::class.java)
            .putExtra(NapReminderScheduler.EXTRA_NAP_END, napEnd)
            .putExtra(NapReminderScheduler.EXTRA_OFFSET_MINUTES, offset)
            .putExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, slot)
            .putExtra(PisolinoAlarmActivity.EXTRA_ALARM_CLAIMED, true)
            .putExtra(PisolinoAlarmActivity.EXTRA_ENGINE_ALREADY_STARTED, true)
        val activityOptions = ActivityOptions.makeBasic().apply {
            if (Build.VERSION.SDK_INT >= 34) {
                pendingIntentCreatorBackgroundActivityStartMode =
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
        }
        val activityPendingIntent = PendingIntent.getActivity(
            context, 950 + slot, activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            activityOptions.toBundle()
        )
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val senderOptions = ActivityOptions.makeBasic().apply {
                    pendingIntentBackgroundActivityStartMode =
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                activityPendingIntent.send(senderOptions.toBundle())
            } else {
                activityPendingIntent.send()
            }
        } catch (error: PendingIntent.CanceledException) {
            NapReminderScheduler.recordAlarmUiFailure(context, slot, error)
        } catch (error: RuntimeException) {
            NapReminderScheduler.recordAlarmUiFailure(context, slot, error)
        }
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
        }
    }
}
