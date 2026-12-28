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

/** Isolated alarm diagnostics; test IDs never overlap real reminders. */
object NapReminderTestScheduler {
    const val EXTRA_IS_TEST = "extra_is_test"
    const val EXTRA_TEST_SLOT = "extra_test_slot"
    private const val PREFS = "nap_reminder_test"
    private const val QUICK = "quick"
    private const val NINETY = "90"
    private const val ONE_TWENTY = "120"
    private const val ID_QUICK = 990
    private const val ID_90 = 991
    private const val ID_120 = 992

    fun scheduleQuick(context: Context, delayMinutes: Int = 1) {
        val trigger = System.currentTimeMillis() + delayMinutes.coerceAtLeast(1) * 60_000L
        schedule(context, listOf(QUICK to trigger), trigger)
    }

    fun scheduleOffsets(context: Context, simulatedNapEnd: Long, offsets: List<Int>) {
        val tests = offsets.distinct().filter { it == 90 || it == 120 }.map { (if (it == 90) NINETY else ONE_TWENTY) to simulatedNapEnd + it * 60_000L }
        if (tests.isNotEmpty()) schedule(context, tests, simulatedNapEnd)
    }

    private fun schedule(context: Context, tests: List<Pair<String, Long>>, reference: Long) {
        cancelPending(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().putLong("started", System.currentTimeMillis()).putLong("reference", reference)
            .putString("mode", AlarmPreferences.mode(context).name)
            .putString("type", if (tests.any { it.first == QUICK }) "Rapido" else "Intervallo").commit()
        val manager = context.getSystemService(AlarmManager::class.java)
        if (manager == null) { put(context, "error", "ERRORE: AlarmManager non disponibile"); return }
        if (!NapReminderScheduler.canScheduleExact(context)) {
            put(context, "error", "BLOCCATO: permesso sveglie esatte non disponibile")
            tests.forEach { put(context, "scheduled_${it.first}", "Non programmato") }
            return
        }
        tests.forEach { (slot, trigger) ->
            try {
                val pi = PendingIntent.getBroadcast(context, code(slot),
                    Intent(context, NapReminderReceiver::class.java).putExtra(EXTRA_IS_TEST, true).putExtra(EXTRA_TEST_SLOT, slot),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val show = PendingIntent.getActivity(context, code(slot) + 20, Intent(context, Main::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(trigger, show), pi)
                put(context, "scheduled_$slot", "Programmato per ${clock(trigger)}")
                put(context, "alarm_$slot", "In attesa")
                put(context, "notification_$slot", "In attesa dell'allarme")
            } catch (e: Exception) {
                put(context, "scheduled_$slot", "ERRORE ${e.javaClass.simpleName}: ${e.message ?: "nessun dettaglio"}")
            }
        }
    }

    fun onAlarmReceived(context: Context, slot: String) {
        put(context, "alarm_$slot", "RICEVUTO alle ${clock(System.currentTimeMillis())}")
        publish(context, slot)
    }

    private fun publish(context: Context, slot: String) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            put(context, "notification_$slot", "BLOCCATA: permesso notifiche assente"); return
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager == null || !manager.areNotificationsEnabled()) {
            put(context, "notification_$slot", "BLOCCATA: NotificationManager/notifiche di sistema non disponibili"); return
        }
        NapReminderScheduler.refreshChannel(context)
        val channel = manager.getNotificationChannel(AlarmPreferences.channelId(context))
        if (channel == null) { put(context, "channel", "Canale non trovato"); put(context, "notification_$slot", "BLOCCATA: canale assente"); return }
        val mode = AlarmPreferences.mode(context)
        val sound = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE || mode == AlarmPreferences.Mode.SOUND_ONLY
        val vibration = mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE || mode == AlarmPreferences.Mode.VIBRATE_ONLY
        put(context, "channel", "Importanza ${channel.importance} · suono ${if (channel.sound != null) "attivo" else "spento"} · vibrazione ${if (channel.shouldVibrate()) "attiva" else "spenta"}" +
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) " · DISATTIVATO" else if (sound && channel.sound == null) " · SUONO NON ABILITATO" else if (vibration && !channel.shouldVibrate()) " · VIBRAZIONE NON ABILITATA" else "")
        val open = PendingIntent.getActivity(context, code(slot) + 40, Intent(context, Main::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = when (slot) { NINETY -> "Test avviso +90 minuti"; ONE_TWENTY -> "Test avviso +120 minuti"; else -> "Test rapido sveglia" }
        val notification = Notification.Builder(context, AlarmPreferences.channelId(context)).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("TEST · Pisolino").setContentText(title).setCategory(Notification.CATEGORY_ALARM)
            .setAutoCancel(false).setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE).build()
        try {
            val id = code(slot)
            manager.notify(id, notification)
            put(context, "notification_$slot", if (manager.activeNotifications.any { it.id == id })
                "PUBBLICATA · presente tra le notifiche attive" else "PUBBLICAZIONE RICHIESTA · non rilevata tra le notifiche attive")
        } catch (e: Exception) { put(context, "notification_$slot", "ERRORE ${e.javaClass.simpleName}: ${e.message ?: "nessun dettaglio"}") }
    }

    fun cancel(context: Context) {
        cancelPending(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        listOf(QUICK, NINETY, ONE_TWENTY).forEach { manager?.cancel(code(it)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun cancelPending(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        listOf(QUICK, NINETY, ONE_TWENTY).forEach { slot ->
            val pi = PendingIntent.getBroadcast(context, code(slot),
                Intent(context, NapReminderReceiver::class.java).putExtra(EXTRA_IS_TEST, true).putExtra(EXTRA_TEST_SLOT, slot),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (pi != null) { manager.cancel(pi); pi.cancel() }
        }
    }

    fun report(context: Context): List<String> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getLong("started", 0L) == 0L) return listOf("Nessun test eseguito.")
        val lines = mutableListOf("Tipo: ${p.getString("type", "—")}", "Modalità: ${p.getString("mode", "—")}", "Riferimento: ${clock(p.getLong("reference", 0L))}")
        p.getString("error", null)?.let { lines += it }
        listOf(QUICK, NINETY, ONE_TWENTY).forEach { s ->
            p.getString("scheduled_$s", null)?.let { lines += "Programmazione $s: $it" }
            p.getString("alarm_$s", null)?.let { lines += "Allarme $s: $it" }
            p.getString("notification_$s", null)?.let { lines += "Notifica $s: $it" }
        }
        p.getString("channel", null)?.let { lines += "Canale: $it" }
        lines += "La percezione fisica di suono/vibrazione va confermata sul Watch."
        return lines
    }

    private fun put(c: Context, k: String, v: String) { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(k, v).commit() }
    private fun code(s: String) = when (s) { NINETY -> ID_90; ONE_TWENTY -> ID_120; else -> ID_QUICK }
    private fun clock(t: Long) = if (t <= 0L) "—" else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(t))
}
