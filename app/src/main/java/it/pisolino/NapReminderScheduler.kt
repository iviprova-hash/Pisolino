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

/**
 * Schedules two independent events for each nap window:
 * 1) a standard Wear OS notification five minutes before the window;
 * 2) the Pisolino alarm event at the actual window time.
 *
 * The notification master switch controls only event 1. Alarm mode controls
 * only the sound/vibration channel used by event 2.
 */
object NapReminderScheduler {
    private const val PREFS = "nap_reminders"
    private const val KEY_NAP_END = "nap_end"

    private const val KEY_REMINDER_90_DONE = "reminder_90_done"
    private const val KEY_REMINDER_120_DONE = "reminder_120_done"
    private const val KEY_ALARM_90_DONE = "alarm_90_done"
    private const val KEY_ALARM_120_DONE = "alarm_120_done"

    private const val KEY_SCHEDULING_STATUS = "scheduling_status"
    private const val KEY_NOTIFICATION_STATUS = "notification_status"
    private const val KEY_REMINDER_90_SCHEDULE = "reminder_90_schedule"
    private const val KEY_REMINDER_120_SCHEDULE = "reminder_120_schedule"
    private const val KEY_ALARM_90_SCHEDULE = "alarm_90_schedule"
    private const val KEY_ALARM_120_SCHEDULE = "alarm_120_schedule"
    private const val KEY_REMINDER_90_DELIVERY = "reminder_90_delivery"
    private const val KEY_REMINDER_120_DELIVERY = "reminder_120_delivery"
    private const val KEY_ALARM_90_DELIVERY = "alarm_90_delivery"
    private const val KEY_ALARM_120_DELIVERY = "alarm_120_delivery"

    private const val REMINDER_90 = 901
    private const val REMINDER_120 = 902
    private const val ALARM_90 = 911
    private const val ALARM_120 = 912
    private const val MINUTES_90 = 90
    private const val MINUTES_120 = 120
    private const val REMINDER_LEAD_MINUTES = 5
    private const val RECENT_DELIVERY_WINDOW_MS = 30L * 60L * 1000L
    private const val STANDARD_NOTIFICATION_CHANNEL = "nap_standard_notification_v1"

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun exactAlarmSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = android.net.Uri.parse("package:" + context.packageName)
        }

    fun schedule(context: Context, napEnd: Long) {
        cancelAllEvents(context)
        cancelAllNotifications(context)

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong(KEY_NAP_END, napEnd)
            .putBoolean(KEY_REMINDER_90_DONE, false)
            .putBoolean(KEY_REMINDER_120_DONE, false)
            .putBoolean(KEY_ALARM_90_DONE, false)
            .putBoolean(KEY_ALARM_120_DONE, false)
            .putString(KEY_REMINDER_90_SCHEDULE, "In programmazione")
            .putString(KEY_REMINDER_120_SCHEDULE, "In programmazione")
            .putString(KEY_ALARM_90_SCHEDULE, "In programmazione")
            .putString(KEY_ALARM_120_SCHEDULE, "In programmazione")
            .putString(KEY_REMINDER_90_DELIVERY, "In attesa")
            .putString(KEY_REMINDER_120_DELIVERY, "In attesa")
            .putString(KEY_ALARM_90_DELIVERY, "In attesa")
            .putString(KEY_ALARM_120_DELIVERY, "In attesa")
            .commit()

        val manager = context.getSystemService(AlarmManager::class.java)
        if (manager == null) {
            setSchedulingStatus(context, "Impossibile accedere al servizio sveglie")
            return
        }

        // Alarm events are always scheduled, independently from the notification switch.
        scheduleAlarmEvent(context, manager, napEnd, MINUTES_90)
        scheduleAlarmEvent(context, manager, napEnd, MINUTES_120)

        // The standard notification is a separate event, exactly five minutes earlier.
        if (AlarmPreferences.notificationsEnabled(context)) {
            scheduleReminderEvent(context, manager, napEnd, MINUTES_90)
            scheduleReminderEvent(context, manager, napEnd, MINUTES_120)
        } else {
            setOneReminderScheduleStatus(context, MINUTES_90, "Non programmata · notifiche OFF")
            setOneReminderScheduleStatus(context, MINUTES_120, "Non programmata · notifiche OFF")
        }
    }

    @Synchronized
    fun cancel(context: Context) {
        cancelAllEvents(context)
        cancelAllNotifications(context)
        PisolinoAlarmEngine.stop(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_NAP_END)
            .remove(KEY_REMINDER_90_DONE)
            .remove(KEY_REMINDER_120_DONE)
            .remove(KEY_ALARM_90_DONE)
            .remove(KEY_ALARM_120_DONE)
            .remove(KEY_SCHEDULING_STATUS)
            .remove(KEY_NOTIFICATION_STATUS)
            .remove(KEY_REMINDER_90_SCHEDULE)
            .remove(KEY_REMINDER_120_SCHEDULE)
            .remove(KEY_ALARM_90_SCHEDULE)
            .remove(KEY_ALARM_120_SCHEDULE)
            .remove(KEY_REMINDER_90_DELIVERY)
            .remove(KEY_REMINDER_120_DELIVERY)
            .remove(KEY_ALARM_90_DELIVERY)
            .remove(KEY_ALARM_120_DELIVERY)
            .commit()
    }

    /** Changes only the early-notification events; alarm events are untouched. */
    fun onNotificationPreferenceChanged(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val napEnd = prefs.getLong(KEY_NAP_END, 0L)
        if (!enabled) {
            cancelReminderEvents(context)
            context.getSystemService(NotificationManager::class.java)?.apply {
                cancel(REMINDER_90)
                cancel(REMINDER_120)
            }
            setOneReminderScheduleStatus(context, MINUTES_90, "Non programmata · notifiche OFF")
            setOneReminderScheduleStatus(context, MINUTES_120, "Non programmata · notifiche OFF")
            setNotificationStatus(context, "Notifiche Pisolino disattivate")
        } else if (napEnd > 0L) {
            val state = SleepState.snapshot(context)
            if (!state.isRunning && state.end == napEnd) {
                val manager = context.getSystemService(AlarmManager::class.java)
                if (manager != null) {
                    restoreReminderEvent(context, manager, napEnd, MINUTES_90)
                    restoreReminderEvent(context, manager, napEnd, MINUTES_120)
                }
            }
        }
        androidx.wear.tiles.TileService.getUpdater(context)
            .requestUpdate(PisolinoTileService::class.java)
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

        // Restore the two event streams independently.
        restoreAlarmEvent(context, manager, napEnd, MINUTES_90)
        restoreAlarmEvent(context, manager, napEnd, MINUTES_120)
        if (AlarmPreferences.notificationsEnabled(context)) {
            restoreReminderEvent(context, manager, napEnd, MINUTES_90)
            restoreReminderEvent(context, manager, napEnd, MINUTES_120)
        } else {
            cancelReminderEvents(context)
        }
    }

    /** Creates/refreshes only the alarm channel. The early notification uses a separate standard channel. */
    fun refreshChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val mode = AlarmPreferences.mode(context)
        val soundEnabled = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE ||
            mode == AlarmPreferences.Mode.SOUND_ONLY
        val vibrationEnabled = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE ||
            mode == AlarmPreferences.Mode.VIBRATE_ONLY

        val alarmChannel = NotificationChannel(
            AlarmPreferences.channelId(context),
            "Sveglia Pisolino · ${mode.label}",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Avviso all'orario previsto del pisolino"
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
        manager.createNotificationChannel(alarmChannel)

        val standardChannel = NotificationChannel(
            STANDARD_NOTIFICATION_CHANNEL,
            "Promemoria Pisolino",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifica inviata cinque minuti prima della sveglia"
            // Deliberately leave sound and vibration at normal Wear OS notification defaults.
        }
        manager.createNotificationChannel(standardChannel)
    }

    private fun scheduleReminderEvent(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int) {
        val triggerAt = napEnd + (minutes - REMINDER_LEAD_MINUTES) * 60_000L
        schedulePendingEvent(context, manager, triggerAt, minutes, isAlarm = false)
    }

    private fun scheduleAlarmEvent(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int) {
        val triggerAt = napEnd + minutes * 60_000L
        schedulePendingEvent(context, manager, triggerAt, minutes, isAlarm = true)
    }

    private fun schedulePendingEvent(
        context: Context,
        manager: AlarmManager,
        triggerAt: Long,
        minutes: Int,
        isAlarm: Boolean
    ) {
        val receiver = if (isAlarm) NapAlarmReceiver::class.java else NapReminderReceiver::class.java
        val requestCode = eventRequestCode(minutes, isAlarm)
        val intent = Intent(context, receiver)
            .putExtra("extra_nap_end", context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_NAP_END, 0L))
            .putExtra("extra_offset_minutes", minutes)
        val operation = PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (isAlarm && canScheduleExact(context)) {
                val show = PendingIntent.getActivity(
                    context, 930 + minutes,
                    Intent(context, Main::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), operation)
                setOneScheduleStatus(context, minutes, "Sveglia programmata all'orario previsto")
            } else if (!isAlarm && canScheduleExact(context)) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                setOneReminderScheduleStatus(context, minutes, "Notifica programmata 5 min prima")
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                if (isAlarm) setOneScheduleStatus(context, minutes, "Sveglia programmata · precisione approssimativa")
                else setOneReminderScheduleStatus(context, minutes, "Notifica programmata · precisione approssimativa")
            }
        } catch (_: SecurityException) {
            try {
                manager.set(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                if (isAlarm) setOneScheduleStatus(context, minutes, "Sveglia programmata · precisione ridotta")
                else setOneReminderScheduleStatus(context, minutes, "Notifica programmata · precisione ridotta")
            } catch (error: RuntimeException) {
                val message = "Errore: ${error.javaClass.simpleName}"
                if (isAlarm) setOneScheduleStatus(context, minutes, message)
                else setOneReminderScheduleStatus(context, minutes, message)
            }
        } catch (error: RuntimeException) {
            val message = "Errore: ${error.javaClass.simpleName}"
            if (isAlarm) setOneScheduleStatus(context, minutes, message)
            else setOneReminderScheduleStatus(context, minutes, message)
        }
        updateSchedulingSummary(context)
    }

    private fun restoreReminderEvent(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int) {
        val key = reminderDoneKey(minutes)
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, false)) return
        val trigger = napEnd + (minutes - REMINDER_LEAD_MINUTES) * 60_000L
        if (trigger > System.currentTimeMillis()) {
            scheduleReminderEvent(context, manager, napEnd, minutes)
        } else if (System.currentTimeMillis() - trigger <= RECENT_DELIVERY_WINDOW_MS) {
            deliver(context, napEnd, minutes)
        } else {
            markEventDone(context, key)
            setOneReminderDeliveryStatus(context, minutes, "Scaduta · non inviata")
        }
    }

    private fun restoreAlarmEvent(context: Context, manager: AlarmManager, napEnd: Long, minutes: Int) {
        val key = alarmDoneKey(minutes)
        if (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, false)) return
        val trigger = napEnd + minutes * 60_000L
        if (trigger > System.currentTimeMillis()) {
            scheduleAlarmEvent(context, manager, napEnd, minutes)
        } else if (System.currentTimeMillis() - trigger <= RECENT_DELIVERY_WINDOW_MS) {
            deliverAlarm(context, napEnd, minutes)
        } else {
            markEventDone(context, key)
            setOneAlarmDeliveryStatus(context, minutes, "Scaduta · non inviata")
        }
    }

    private fun eventRequestCode(minutes: Int, isAlarm: Boolean): Int =
        if (isAlarm) alarmRequestCode(minutes) else reminderRequestCode(minutes)

    private fun reminderRequestCode(minutes: Int): Int = if (minutes == MINUTES_90) REMINDER_90 else REMINDER_120
    private fun alarmRequestCode(minutes: Int): Int = if (minutes == MINUTES_90) ALARM_90 else ALARM_120

    private fun reminderDoneKey(minutes: Int): String =
        if (minutes == MINUTES_90) KEY_REMINDER_90_DONE else KEY_REMINDER_120_DONE

    private fun alarmDoneKey(minutes: Int): String =
        if (minutes == MINUTES_90) KEY_ALARM_90_DONE else KEY_ALARM_120_DONE

    private fun reminderIntent(context: Context, napEnd: Long, minutes: Int): PendingIntent =
        makeEventIntent(context, NapReminderReceiver::class.java, reminderRequestCode(minutes), napEnd, minutes)

    private fun alarmIntent(context: Context, napEnd: Long, minutes: Int): PendingIntent =
        makeEventIntent(context, NapAlarmReceiver::class.java, alarmRequestCode(minutes), napEnd, minutes)

    private fun makeEventIntent(
        context: Context, receiver: Class<out BroadcastReceiver>, code: Int, napEnd: Long, minutes: Int
    ): PendingIntent = PendingIntent.getBroadcast(
        context, code,
        Intent(context, receiver)
            .putExtra("extra_nap_end", napEnd)
            .putExtra("extra_offset_minutes", minutes),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun cancelAllEvents(context: Context) {
        cancelReminderEvents(context)
        cancelAlarmEvents(context)
    }

    private fun cancelReminderEvents(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(MINUTES_90, MINUTES_120).forEach { minutes ->
            val pending = reminderIntentIfExists(context, minutes)
            if (pending != null) {
                manager.cancel(pending)
                pending.cancel()
            }
        }
    }

    private fun cancelAlarmEvents(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(MINUTES_90, MINUTES_120).forEach { minutes ->
            val pending = alarmIntentIfExists(context, minutes)
            if (pending != null) {
                manager.cancel(pending)
                pending.cancel()
            }
        }
    }

    private fun reminderIntentIfExists(context: Context, minutes: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, reminderRequestCode(minutes), Intent(context, NapReminderReceiver::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )

    private fun alarmIntentIfExists(context: Context, minutes: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, alarmRequestCode(minutes), Intent(context, NapAlarmReceiver::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )

    private fun cancelAllNotifications(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.apply {
            cancel(REMINDER_90)
            cancel(REMINDER_120)
            cancel(ALARM_90)
            cancel(ALARM_120)
        }
    }

    @Synchronized
    internal fun deliver(context: Context, napEnd: Long, minutes: Int) {
        if (!AlarmPreferences.notificationsEnabled(context)) return
        deliverNotification(
            context, napEnd, minutes, isAlarm = false,
            notificationId = reminderRequestCode(minutes)
        )
    }

    @Synchronized
    internal fun deliverAlarm(context: Context, napEnd: Long, minutes: Int) {
        if (minutes != MINUTES_90 && minutes != MINUTES_120) return
        val state = SleepState.snapshot(context)
        if (state.isRunning || state.end != napEnd) return
        val doneKey = alarmDoneKey(minutes)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(doneKey, false)) return
        if (AlarmPreferences.mode(context) == AlarmPreferences.Mode.SILENT) {
            markEventDone(context, doneKey)
            setOneAlarmDeliveryStatus(context, minutes, "Evento raggiunto · modalità silenziosa")
            return
        }
        try {
            PisolinoAlarmEngine.start(context, minutes, test = false)
            markEventDone(context, doneKey)
            setOneAlarmDeliveryStatus(context, minutes, "Motore audio/vibrazione avviato · verifica nel report motore")
        } catch (error: Exception) {
            setOneAlarmDeliveryStatus(context, minutes, "ERRORE avvio motore: ${error.javaClass.simpleName}")
        }
    }

    private fun deliverNotification(
        context: Context,
        napEnd: Long,
        minutes: Int,
        isAlarm: Boolean,
        notificationId: Int,
        isTest: Boolean = false
    ) {
        if (minutes != MINUTES_90 && minutes != MINUTES_120) return
        if (!isTest) {
            val state = SleepState.snapshot(context)
            if (state.isRunning || state.end != napEnd) return
        }

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val doneKey = if (isAlarm) alarmDoneKey(minutes) else reminderDoneKey(minutes)
        if (!isTest && prefs.getBoolean(doneKey, false)) return

        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            if (isTest) setTestDeliveryStatus(context, minutes, isAlarm, "BLOCCATO · servizio notifiche")
            else setEventDeliveryStatus(context, minutes, isAlarm, "Errore: servizio notifiche non disponibile")
            return
        }
        if (!hasNotificationPermission(context)) {
            if (isTest) setTestDeliveryStatus(context, minutes, isAlarm, "BLOCCATO · permesso notifiche")
            else setEventDeliveryStatus(context, minutes, isAlarm, "Bloccata: permesso notifiche non concesso")
            return
        }
        if (!manager.areNotificationsEnabled()) {
            if (isTest) setTestDeliveryStatus(context, minutes, isAlarm, "BLOCCATO · notifiche app disattivate")
            else setEventDeliveryStatus(context, minutes, isAlarm, "Bloccata: notifiche app disattivate")
            return
        }

        refreshChannel(context)
        val channelId = if (isAlarm) AlarmPreferences.channelId(context) else STANDARD_NOTIFICATION_CHANNEL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(channelId)
            if (channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE) {
                if (isTest) setTestDeliveryStatus(context, minutes, isAlarm, "BLOCCATO · canale disattivato")
                else setEventDeliveryStatus(context, minutes, isAlarm, "Bloccata: canale notifiche disattivato")
                return
            }
        }

        val open = PendingIntent.getActivity(
            context, (if (isAlarm) 940 else 910) + minutes + if (isTest) 100 else 0,
            Intent(context, Main::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = if (minutes == MINUTES_90) "È tempo del pisolino"
            else "La finestra di tempo per iniziare il pisolino sta per scadere"
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle((if (isTest) "TEST · " else "") + if (isAlarm) "Sveglia Pisolino" else "Pisolino")
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)

        if (isAlarm) builder.setCategory(Notification.CATEGORY_ALARM)
        else builder.setCategory(Notification.CATEGORY_REMINDER)

        try {
            manager.notify(notificationId, builder.build())
            val isActive = manager.activeNotifications.any { it.id == notificationId }
            if (isActive) {
                if (isTest) setTestDeliveryStatus(context, minutes, isAlarm, "PUBBLICATO · attivo in Android")
                else {
                    markEventDone(context, doneKey)
                    setEventDeliveryStatus(
                        context, minutes, isAlarm,
                        if (isAlarm) "Sveglia attivata · notifica all'orario previsto"
                        else "Notifica anticipata inviata"
                    )
                    if (!isAlarm) setNotificationStatus(context, "Notifica anticipata pubblicata")
                }
            } else if (isTest) {
                setTestDeliveryStatus(context, minutes, isAlarm, "INVIO richiesto · non rilevato attivo")
            } else {
                setEventDeliveryStatus(context, minutes, isAlarm, "Non verificata: non rilevata tra le notifiche attive")
            }
        } catch (_: SecurityException) {
            if (isTest) setTestDeliveryStatus(context, minutes, isAlarm, "ERRORE · Android ha negato l'invio")
            else setEventDeliveryStatus(context, minutes, isAlarm, "Errore: Android ha negato l'invio")
        } catch (error: RuntimeException) {
            if (isTest) setTestDeliveryStatus(context, minutes, isAlarm, "ERRORE · ${error.javaClass.simpleName}")
            else setEventDeliveryStatus(context, minutes, isAlarm, "Errore: ${error.javaClass.simpleName}")
        }
    }


    // Accelerated test events share the production receiver and Android channels.
    private const val TEST_PREFS = "nap_reminder_test"
    private const val TEST_ACTIVE = "active"
    private const val TEST_NAP_STARTED = "new_nap_started"
    private const val TEST_REMINDER_90 = 981
    private const val TEST_ALARM_90 = 982
    private const val TEST_REMINDER_120 = 983
    private const val TEST_ALARM_120 = 984
    private const val EXTRA_IS_TEST = "extra_is_test"
    private const val EXTRA_TEST_SLOT = "extra_test_slot"

    @Synchronized
    fun scheduleTestCycle(context: Context) {
        clearTest(context)
        val p = context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        p.edit().putBoolean(TEST_ACTIVE, true).putBoolean(TEST_NAP_STARTED, false)
            .putLong("started", now).putString("result", "Test avviato").commit()
        val manager = context.getSystemService(AlarmManager::class.java) ?: run {
            p.edit().putString("result", "ERRORE: AlarmManager non disponibile").commit(); return
        }
        val events = listOf(
            Triple("reminder_90", TEST_REMINDER_90, false),
            Triple("alarm_90", TEST_ALARM_90, true),
            Triple("reminder_120", TEST_REMINDER_120, false),
            Triple("alarm_120", TEST_ALARM_120, true)
        )
        events.forEachIndexed { index, (slot, requestCode, isAlarm) ->
            val trigger = now + (index + 1) * 60_000L
            val receiver = if (isAlarm) NapAlarmReceiver::class.java else NapReminderReceiver::class.java
            val pi = PendingIntent.getBroadcast(context, requestCode,
                Intent(context, receiver)
                    .putExtra(EXTRA_IS_TEST, true).putExtra(EXTRA_TEST_SLOT, slot),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            try {
                if (isAlarm && canScheduleExact(context)) {
                    val show = PendingIntent.getActivity(context, requestCode + 20,
                        Intent(context, Main::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    manager.setAlarmClock(AlarmManager.AlarmClockInfo(trigger, show), pi)
                } else if (canScheduleExact(context)) {
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
                } else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
                p.edit().putString("scheduled_$slot", "Programmato a " +
                    java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(trigger))).commit()
            } catch (e: RuntimeException) {
                p.edit().putString("scheduled_$slot", "ERRORE " + e.javaClass.simpleName).commit()
            }
        }
        androidx.wear.tiles.TileService.getUpdater(context).requestUpdate(PisolinoTileService::class.java)
    }

    @Synchronized
    fun simulateTestNapStart(context: Context) {
        PisolinoAlarmEngine.stopTest(context)
        val p = context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean(TEST_ACTIVE, false)) {
            p.edit().putString("result", "Nessun test attivo").commit(); return
        }
        val started = p.getLong("started", 0L)
        val elapsed = System.currentTimeMillis() - started
        val slots = listOf("reminder_90", "alarm_90", "reminder_120", "alarm_120")
        val edit = p.edit().putBoolean(TEST_NAP_STARTED, true)
            .putString("result", "Nuovo pisolino simulato: eventi successivi soppressi")
        slots.forEachIndexed { index, slot ->
            if (elapsed < (index + 1) * 60_000L) {
                edit.putString("delivery_$slot", "SOPPRESSO · nuovo pisolino prima dell'evento")
            }
        }
        edit.commit()
        cancelPendingTestEvents(context)
        androidx.wear.tiles.TileService.getUpdater(context).requestUpdate(PisolinoTileService::class.java)
    }

    @Synchronized
    fun cancelTestCycle(context: Context) {
        PisolinoAlarmEngine.stop(context)
        val p = context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean(TEST_ACTIVE, false)) {
            p.edit().putBoolean(TEST_ACTIVE, false)
                .putString("result", "Soppresso: avviato un nuovo pisolino reale").commit()
            cancelPendingTestEvents(context)
        }
    }

    fun clearTest(context: Context) {
        PisolinoAlarmEngine.stopTest(context)
        cancelPendingTestEvents(context)
        context.getSystemService(NotificationManager::class.java)?.apply {
            cancel(TEST_REMINDER_90); cancel(TEST_ALARM_90)
            cancel(TEST_REMINDER_120); cancel(TEST_ALARM_120)
        }
        context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Synchronized
    internal fun deliverTestEvent(context: Context, slot: String) {
        val p = context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean(TEST_ACTIVE, false)) {
            p.edit().putString("delivery_$slot", "SOPPRESSO · test non attivo").commit()
            return
        }
        if (p.getBoolean(TEST_NAP_STARTED, false) || SleepState.snapshot(context).isRunning) {
            p.edit().putString("delivery_$slot", "SOPPRESSO · nuovo pisolino").commit()
            return
        }
        val alarm = slot == "alarm_90" || slot == "alarm_120"
        if (!alarm && !AlarmPreferences.notificationsEnabled(context)) {
            p.edit().putString("delivery_$slot", "SOPPRESSO · notifiche OFF").commit()
            return
        }
        val minutes = if (slot.endsWith("90")) MINUTES_90 else MINUTES_120
        val id = when (slot) {
            "reminder_90" -> TEST_REMINDER_90
            "alarm_90" -> TEST_ALARM_90
            "reminder_120" -> TEST_REMINDER_120
            else -> TEST_ALARM_120
        }
        // Test alarms invoke the same production playback engine; test duration is capped to 20 seconds.
        if (alarm) {
            if (AlarmPreferences.mode(context) == AlarmPreferences.Mode.SILENT) {
                setTestDeliveryStatus(context, minutes, true, "RAGGIUNTO · modalità silenziosa")
            } else {
                try {
                    PisolinoAlarmEngine.start(context, minutes, test = true, durationOverrideMs = 20_000L)
                    setTestDeliveryStatus(context, minutes, true, "MOTORE AVVIATO · controllare audio/vibrazione nel report")
                } catch (error: Exception) {
                    setTestDeliveryStatus(context, minutes, true, "ERRORE MOTORE · ${error.javaClass.simpleName}")
                }
            }
        } else {
            deliverNotification(context, System.currentTimeMillis(), minutes, false, id, isTest = true)
        }
        androidx.wear.tiles.TileService.getUpdater(context).requestUpdate(PisolinoTileService::class.java)
    }

    private fun setTestDeliveryStatus(context: Context, minutes: Int, alarm: Boolean, status: String) {
        val slot = when {
            alarm && minutes == MINUTES_90 -> "alarm_90"
            alarm -> "alarm_120"
            minutes == MINUTES_90 -> "reminder_90"
            else -> "reminder_120"
        }
        context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE).edit()
            .putString("delivery_$slot", status).commit()
    }

    @Synchronized
    fun testAlarmEngineNow(context: Context) {
        val p = context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
        p.edit().putBoolean(TEST_ACTIVE, true).putBoolean(TEST_NAP_STARTED, false)
            .putLong("started", System.currentTimeMillis())
            .putString("result", "Test motore audio manuale · massimo 20 secondi").commit()
        if (AlarmPreferences.mode(context) == AlarmPreferences.Mode.SILENT) {
            p.edit().putString("result", "Modalità silenziosa: nessuna emissione prevista").commit()
            return
        }
        try {
            PisolinoAlarmEngine.start(context, 90, test = true, durationOverrideMs = 20_000L)
            p.edit().putString("engine_test", "Avvio richiesto · 20 secondi").commit()
        } catch (error: Exception) {
            p.edit().putString("engine_test", "ERRORE · ${error.javaClass.simpleName}").commit()
        }
        androidx.wear.tiles.TileService.getUpdater(context).requestUpdate(PisolinoTileService::class.java)
    }

    fun testReport(context: Context): List<String> {
        val p = context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
        if (p.getLong("started", 0L) == 0L) {
            return listOf("Nessun test sequenziale eseguito.", "Motore audio:") +
                PisolinoAlarmEngine.diagnostic(context)
        }
        val lines = mutableListOf(
            "Sequenza: notifica +1 · sveglia +2 · notifica +3 · sveglia +4 min",
            "Modalità sveglia: " + AlarmPreferences.mode(context).label,
            "Notifiche: " + if (AlarmPreferences.notificationsEnabled(context)) "ON" else "OFF",
            p.getString("result", "Test in corso") ?: "Test in corso"
        )
        listOf("reminder_90", "alarm_90", "reminder_120", "alarm_120").forEach { slot ->
            lines += slot + ": " + (p.getString("scheduled_$slot", "—") ?: "—") +
                " · " + (p.getString("delivery_$slot", "In attesa") ?: "In attesa")
        }
        lines += "Test su stessi receiver/canali; ID e preferenze separati dalla produzione."
        lines += "Test motore: " + (p.getString("engine_test", "Sequenza non avviata") ?: "Sequenza non avviata")\n        lines += PisolinoAlarmEngine.diagnostic(context)
        lines += "La riproduzione effettiva resta da verificare fisicamente sul Galaxy Watch."
        return lines
    }

    private fun cancelPendingTestEvents(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(
            TEST_REMINDER_90 to NapReminderReceiver::class.java,
            TEST_ALARM_90 to NapAlarmReceiver::class.java,
            TEST_REMINDER_120 to NapReminderReceiver::class.java,
            TEST_ALARM_120 to NapAlarmReceiver::class.java
        ).forEach { (id, receiver) ->
            val pi = PendingIntent.getBroadcast(context, id,
                Intent(context, receiver),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (pi != null) { am.cancel(pi); pi.cancel() }
        }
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
        if (napEnd <= 0L) {
            return listOf(
                "Programmazione: nessun evento reale attivo",
                "Notifiche anticipate: ${if (AlarmPreferences.notificationsEnabled(context)) "attive" else "OFF"}",
                "Ultimo esito notifica: ${lastNotificationStatus(context)}"
            )
        }
        return listOf(
            "Fine pisolino registrata: ${SleepState.formatClock(napEnd)}",
            "Notifiche anticipate: ${if (AlarmPreferences.notificationsEnabled(context)) "ON" else "OFF"}",
            "Notifica +90 min (a +85): ${prefs.getString(KEY_REMINDER_90_SCHEDULE, "Stato non disponibile")} · ${prefs.getString(KEY_REMINDER_90_DELIVERY, "In attesa")}",
            "Sveglia +90 min: ${prefs.getString(KEY_ALARM_90_SCHEDULE, "Stato non disponibile")} · ${prefs.getString(KEY_ALARM_90_DELIVERY, "In attesa")}",
            "Notifica +120 min (a +115): ${prefs.getString(KEY_REMINDER_120_SCHEDULE, "Stato non disponibile")} · ${prefs.getString(KEY_REMINDER_120_DELIVERY, "In attesa")}",
            "Sveglia +120 min: ${prefs.getString(KEY_ALARM_120_SCHEDULE, "Stato non disponibile")} · ${prefs.getString(KEY_ALARM_120_DELIVERY, "In attesa")}",
            "Modalità sveglia: ${AlarmPreferences.mode(context).label}",
            "Ultimo esito notifica: ${lastNotificationStatus(context)}",
            "La verifica tra le notifiche attive conferma la pubblicazione lato Android, non la visualizzazione sullo schermo."
        )
    }

    fun schedulingStatus(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SCHEDULING_STATUS, null) ?: "Nessun evento programmato"

    fun lastNotificationStatus(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NOTIFICATION_STATUS, null) ?: "Nessun tentativo di invio recente"

    private fun updateSchedulingSummary(context: Context) {
        setSchedulingStatus(
            context,
            if (AlarmPreferences.notificationsEnabled(context))
                "Sveglie e notifiche anticipate programmate separatamente"
            else "Sveglie programmate · notifiche anticipate disattivate"
        )
    }

    private fun setSchedulingStatus(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SCHEDULING_STATUS, value).commit()
    }

    private fun setNotificationStatus(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_NOTIFICATION_STATUS, value).commit()
    }

    private fun setOneReminderScheduleStatus(context: Context, minutes: Int, value: String) =
        putStatus(context, reminderScheduleKey(minutes), value)

    private fun setOneScheduleStatus(context: Context, minutes: Int, value: String) =
        putStatus(context, alarmScheduleKey(minutes), value)

    private fun setOneReminderDeliveryStatus(context: Context, minutes: Int, value: String) =
        putStatus(context, reminderDeliveryKey(minutes), value)

    private fun setOneAlarmDeliveryStatus(context: Context, minutes: Int, value: String) =
        putStatus(context, alarmDeliveryKey(minutes), value)

    private fun setEventDeliveryStatus(context: Context, minutes: Int, isAlarm: Boolean, value: String) {
        if (isAlarm) setOneAlarmDeliveryStatus(context, minutes, value)
        else {
            setOneReminderDeliveryStatus(context, minutes, value)
            setNotificationStatus(context, value)
        }
    }

    private fun putStatus(context: Context, key: String, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, value).commit()
    }

    private fun reminderScheduleKey(minutes: Int) = if (minutes == MINUTES_90) KEY_REMINDER_90_SCHEDULE else KEY_REMINDER_120_SCHEDULE
    private fun alarmScheduleKey(minutes: Int) = if (minutes == MINUTES_90) KEY_ALARM_90_SCHEDULE else KEY_ALARM_120_SCHEDULE
    private fun reminderDeliveryKey(minutes: Int) = if (minutes == MINUTES_90) KEY_REMINDER_90_DELIVERY else KEY_REMINDER_120_DELIVERY
    private fun alarmDeliveryKey(minutes: Int) = if (minutes == MINUTES_90) KEY_ALARM_90_DELIVERY else KEY_ALARM_120_DELIVERY

    private fun markEventDone(context: Context, key: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key, true).commit()
    }

    private fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

class NapReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("extra_is_test", false)) {
            NapReminderScheduler.deliverTestEvent(context, intent.getStringExtra("extra_test_slot") ?: return)
            return
        }
        val end = intent.getLongExtra("extra_nap_end", 0L)
        val minutes = intent.getIntExtra("extra_offset_minutes", 0)
        if (end > 0L) NapReminderScheduler.deliver(context, end, minutes)
    }
}

class NapAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.getBooleanExtra("extra_is_test", false)) {
            NapReminderScheduler.deliverTestEvent(context, intent.getStringExtra("extra_test_slot") ?: return)
            return
        }
        val end = intent.getLongExtra("extra_nap_end", 0L)
        val minutes = intent.getIntExtra("extra_offset_minutes", 0)
        if (end > 0L) NapReminderScheduler.deliverAlarm(context, end, minutes)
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
