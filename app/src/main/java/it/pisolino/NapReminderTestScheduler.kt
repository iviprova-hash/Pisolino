package it.pisolino

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Isolated diagnostics for alarm tests. Test alarms and notifications use IDs
 * that never overlap with the real nap reminders.
 */
object NapReminderTestScheduler {
    const val EXTRA_IS_TEST = "extra_is_test"
    const val EXTRA_TEST_SLOT = "extra_test_slot"

    private const val PREFS = "nap_reminder_test"
    private const val SLOT_QUICK = "quick"
    private const val SLOT_90 = "90"
    private const val SLOT_120 = "120"
    private const val ID_QUICK = 990
    private const val ID_90 = 991
    private const val ID_120 = 992

    fun scheduleQuick(context: Context, delayMinutes: Int = 1) {
        val trigger = System.currentTimeMillis() + delayMinutes.coerceAtLeast(1) * 60_000L
        schedule(context, listOf(SLOT_QUICK to trigger), trigger)
    }

    fun scheduleOffsets(context: Context, simulatedNapEnd: Long, offsets: List<Int>) {
        val tests = offsets.distinct().filter { it == 90 || it == 120 }.map { minutes ->
            (if (minutes == 90) SLOT_90 else SLOT_120) to simulatedNapEnd + minutes * 60_000L
        }
        if (tests.isEmpty()) return
        schedule(context, tests, simulatedNapEnd)
    }

    private fun schedule(context: Context, tests: List<Pair<String, Long>>, referenceTime: Long) {
        cancelPendingAlarms(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putLong("started_at", System.currentTimeMillis())
            .putLong("reference_time", referenceTime)
            .putString("mode", AlarmPreferences.mode(context).name)
            .putString("last_test", if (tests.any { it.first == SLOT_QUICK }) "Rapido" else "Intervallo")
            .commit()

        val manager = context.getSystemService(AlarmManager::class.java)
        if (manager == null) {
            put(context, "schedule_error", "ERRORE: AlarmManager non disponibile")
            return
        }
        if (!NapReminderScheduler.canScheduleExact(context)) {
            put(context, "schedule_error", "BLOCCATO: permesso sveglie esatte non disponibile")
            tests.forEach { put(context, "schedule_${it.first}", "Non programmato") }
            return
        }

        tests.forEach { (slot, triggerAt) ->
            try {
                val requestCode = requestCode(slot)
                val alarmIntent = Intent(context, NapReminderReceiver::class.java)
                    .putExtra(EXTRA_IS_TEST, true)
                    .putExtra(EXTRA_TEST_SLOT, slot)
                val pending = PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    alarmIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val show = PendingIntent.getActivity(
                    context,
                    requestCode + 20,
                    Intent(context, Main::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), pending)
                put(context, "schedule_$slot", "Programmato per ${clock(triggerAt)}")
                put(context, "alarm_$slot", "In attesa")
                put(context, "notification_$slot", "In attesa dell'allarme")
            } catch (error: SecurityException) {
                put(context, "schedule_$slot", "ERRORE permesso: ${error.message ?: "SecurityException"}")
            } catch (error: Exception) {
                put(context, "schedule_$slot", "ERRORE: ${error.javaClass.simpleName}: ${error.message ?: "nessun dettaglio"}")
            }
        }
    }

    fun onAlarmReceived(context: Context, slot: String) {
        put(context, "alarm_$slot", "RICEVUTO alle ${clock(System.currentTimeMillis())}")
        deliverTestNotification(context, slot)
    }

    private fun deliverTestNotification(context: Context, slot: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            put(context, "notification_$slot", "BLOCCATA: permesso POST_NOTIFICATIONS assente")
            return
        }

        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null) {
            put(context, "notification_$slot", "ERRORE: NotificationManager non disponibile")
            return
        }
        if (!manager.areNotificationsEnabled()) {
            put(context, "notification_$slot", "BLOCCATA: notifiche disattivate a livello di sistema")
            return
        }

        NapReminderScheduler.refreshChannel(context)
        val channel = manager.getNotificationChannel(AlarmPreferences.channelId(context))
        if (channel == null) {
            put(context, "channel", "ERRORE: canale notifiche non trovato")
            put(context, "notification_$slot", "BLOCCATA: canale non trovato")
            return
        }

        val mode = AlarmPreferences.mode(context)
        val wantsSound = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE ||
            mode == AlarmPreferences.Mode.SOUND_ONLY
        val wantsVibration = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE ||
            mode == AlarmPreferences.Mode.VIBRATE_ONLY
        val channelReport = buildString {
            append("Importanza ${channel.importance}")
            append(" · suono ${if (channel.sound != null) "attivo" else "spento"}")
            append(" · vibrazione ${if (channel.shouldVibrate()) "attiva" else "spenta"}")
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) append(" · CANALE DISATTIVATO")
            else if (wantsSound && channel.sound == null) append(" · SUONO NON ABILITATO")
            else if (wantsVibration && !channel.shouldVibrate()) append(" · VIBRAZIONE NON ABILITATA")
        }
        put(context, "channel", channelReport)

        val open = PendingIntent.getActivity(
            context,
            requestCode(slot) + 40,
            Intent(context, Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, AlarmPreferences.channelId(context))
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("TEST · Sveglia Pisolino")
            .setContentText(
                when (slot) {
                    SLOT_90 -> "Test dell'avviso previsto dopo 90 minuti."
                    SLOT_120 -> "Test dell'avviso previsto dopo 120 minuti."
                    else -> "Test rapido della sveglia."
                }
            )
            .setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(false)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()

        try {
            val id = notificationId(slot)
            manager.notify(id, notification)
            val active = manager.activeNotifications.any { it.id == id }
            put(
                context,
                "notification_$slot",
                if (active) "PUBBLICATA · presente tra le notifiche attive" else "PUBBLICAZIONE RICHIESTA · non rilevata tra le notifiche attive"
            )
        } catch (error: SecurityException) {
            put(context, "notification_$slot", "ERRORE permesso: ${error.message ?: "SecurityException"}")
        } catch (error: Exception) {
            put(context, "notification_$slot", "ERRORE: ${error.javaClass.simpleName}: ${error.message ?: "nessun dettaglio"}")
        }
    }

    fun cancel(context: Context) {
        cancelPendingAlarms(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        listOf(SLOT_QUICK, SLOT_90, SLOT_120).forEach { slot ->
            manager?.cancel(notificationId(slot))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun cancelPendingAlarms(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(SLOT_QUICK, SLOT_90, SLOT_120).forEach { slot ->
            val pending = PendingIntent.getBroadcast(
                context,
                requestCode(slot),
                Intent(context, NapReminderReceiver::class.java)
                    .putExtra(EXTRA_IS_TEST, true)
                    .putExtra(EXTRA_TEST_SLOT, slot),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pending != null) {
                manager.cancel(pending)
                pending.cancel()
            }
        }
    }

    fun report(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong("started_at", 0L) == 0L) return listOf("Nessun test eseguito.")
        val result = mutableListOf<String>()
        result += "Tipo: ${prefs.getString("last_test", "—")}"
        result += "Modalità avviso: ${prefs.getString("mode", "—")}"
        result += "Riferimento: ${clock(prefs.getLong("reference_time", 0L))}"
        prefs.getString("schedule_error", null)?.let { result += it }
        listOf(SLOT_QUICK, SLOT_90, SLOT_120).forEach { slot ->
            prefs.getString("schedule_$slot", null)?.let { result += "Programmazione $slot: $it" }
            prefs.getString("alarm_$slot", null)?.let { result += "Allarme $slot: $it" }
            prefs.getString("notification_$slot", null)?.let { result += "Notifica $slot: $it" }
        }
        prefs.getString("channel", null)?.let { result += "Canale: $it" }
        result += "La pubblicazione è verificabile via Android; la percezione fisica di suono/vibrazione va confermata sul Watch."
        return result
    }

    private fun put(context: Context, key: String, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(key, value).commit()
    }

    private fun requestCode(slot: String): Int = when (slot) {
        SLOT_90 -> ID_90
        SLOT_120 -> ID_120
        else -> ID_QUICK
    }

    private fun notificationId(slot: String): Int = requestCode(slot)

    private fun clock(time: Long): String =
        if (time <= 0L) "—" else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(time))
}
