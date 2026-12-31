package it.pisolino

import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibrationAttributes
import android.os.Vibrator
import android.os.VibratorManager
import android.os.PowerManager

/**
 * Keeps alarm audio/vibration alive if the full-screen Activity is covered.
 * Its low-importance foreground notification is only the Android-required
 * service indicator; the user-facing alarm is the full-screen Activity.
 */
class PisolinoAlarmEngine : Service() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var alarmSlot = -1
    private var alarmNapEnd = 0L
    private var activeStartId = 0
    private var sessionGeneration = 0L
    private var outputConfirmed = false
    private var outputStartTimeout: Runnable? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopPlayback("Fermata dall'utente")
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) return START_NOT_STICKY

        val incomingSlot = intent.getIntExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, -1)
        val incomingNapEnd = intent.getLongExtra(NapReminderScheduler.EXTRA_NAP_END, 0L)
        val test = intent.getBooleanExtra(EXTRA_TEST, false)
        if (started && alarmSlot == incomingSlot && alarmNapEnd == incomingNapEnd) {
            // Ignore duplicates only after a real output has started. If the previous
            // attempt is still preparing audio, a watchdog retry must replace that attempt.
            if (outputConfirmed) return START_NOT_STICKY
            cleanupPlayback(releaseClaim = false)
            started = false
        }
        if (started) {
            // A newer claimed event may arrive while the previous service instance is
            // completing. Tear down only the old local media; its claim is no longer ours.
            cleanupPlayback(releaseClaim = false)
        }
        started = true
        activeStartId = startId
        sessionGeneration++
        alarmSlot = incomingSlot
        alarmNapEnd = incomingNapEnd
        outputConfirmed = false
        outputStartTimeout = null
        val mode = AlarmPreferences.mode(this)
        val durationOverride = intent.getLongExtra(EXTRA_DURATION_OVERRIDE, 0L)
        val duration = if (durationOverride > 0L) durationOverride else AlarmPreferences.durationMs(this)

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("engine_state", "Avvio motore allarme")
            .putString("engine_mode", mode.label)
            .putLong("engine_started", System.currentTimeMillis())
            .commit()

        try {
            createChannel()
            val notification = buildOngoingNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            acquireWakeLock(duration)

            val sound = mode == AlarmPreferences.Mode.SOUND_ONLY || mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
            val vibration = mode == AlarmPreferences.Mode.VIBRATE_ONLY || mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
            if (!sound && !vibration) {
                stopPlayback("Modalità silenziosa")
                return START_NOT_STICKY
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("engine_active", true)
                .putBoolean("engine_output_confirmed", false)
                .putString("engine_state", if (test) "Test in preparazione" else "Allarme in preparazione")
                .putLong("engine_duration", duration).commit()
            if (sound) {
                scheduleOutputStartTimeout(sessionGeneration, alarmNapEnd, alarmSlot)
                startAudio(AlarmPreferences.alarmUri(this), AlarmPreferences.volume(this))
            }
            val vibrationStarted = if (vibration) startVibration() else false
            if (!sound && vibrationStarted) {
                confirmOutputStarted(sessionGeneration, alarmNapEnd, alarmSlot)
            } else if (!sound && !vibrationStarted) {
                val error = IllegalStateException("Vibrazione non disponibile sul dispositivo")
                if (!test && alarmNapEnd > 0L) {
                    NapReminderScheduler.recordAlarmFailure(this, alarmNapEnd, alarmSlot, error)
                }
                stopPlayback("Vibrazione non disponibile")
                return START_NOT_STICKY
            }
            handler.postDelayed({ stopPlayback("Limite durata raggiunto") }, duration)
        } catch (error: Exception) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_state", "ERRORE ${error.javaClass.simpleName}: ${error.message ?: ""}").commit()
            if (!test) NapReminderScheduler.recordAlarmFailure(this, alarmNapEnd, alarmSlot, error)
            stopPlayback("Errore avvio")
        }
        return START_NOT_STICKY
    }

    private fun startAudio(uri: Uri, volume: Float) {
        val mp = MediaPlayer()
        val callbackGeneration = sessionGeneration
        val callbackNapEnd = alarmNapEnd
        val callbackSlot = alarmSlot
        player = mp
        mp.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        )
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
        mp.isLooping = true
        mp.setVolume(volume, volume)
        val selectedUriReadable = runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
        }.getOrDefault(false)
        val defaultUri = AlarmPreferences.defaultAlarmUri()
        val sourceUri = if (selectedUriReadable) uri else defaultUri
        if (sourceUri == Uri.EMPTY) throw IllegalStateException("Nessuna suoneria di sistema disponibile")
        mp.setDataSource(this, sourceUri)
        mp.setOnPreparedListener {
            if (callbackGeneration != sessionGeneration) return@setOnPreparedListener
            runCatching { it.start() }.onSuccess {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_audio", "PLAYING").commit()
                confirmOutputStarted(callbackGeneration, callbackNapEnd, callbackSlot)
            }.onFailure { error ->
                if (callbackGeneration != sessionGeneration) return@onFailure
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("engine_audio", "START_ERROR ${error.javaClass.simpleName}").commit()
                if (callbackSlot in 0..1) NapReminderScheduler.recordAlarmFailure(this, callbackNapEnd, callbackSlot, error)
                stopPlayback("Errore riproduzione audio")
            }
        }
        mp.setOnErrorListener { _, what, extra ->
            if (callbackGeneration != sessionGeneration) return@setOnErrorListener true
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_audio", "ERROR what=$what extra=$extra").commit()
            if (callbackSlot in 0..1) NapReminderScheduler.recordAlarmFailure(this, callbackNapEnd, callbackSlot, IllegalStateException("MediaPlayer error what=$what extra=$extra"))
            stopPlayback("Errore riproduzione audio")
            true
        }
        mp.prepareAsync()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_audio", "PREPARING").commit()
    }

    private fun startVibration(): Boolean {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as? Vibrator
        val v = vibrator
        if (v?.hasVibrator() == true) {
            val pattern = longArrayOf(0, 650, 350, 650, 350, 900)
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(
                    VibrationEffect.createWaveform(pattern, 0),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(
                    VibrationEffect.createWaveform(pattern, 0),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                )
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, 0)
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_vibration", "STARTED").commit()
            return true
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_vibration", "NON DISPONIBILE").commit()
        return false
    }

    private fun scheduleOutputStartTimeout(generation: Long, napEnd: Long, slot: Int) {
        val timeout = Runnable {
            if (generation != sessionGeneration || !started || outputConfirmed) return@Runnable
            val error = IllegalStateException("Timeout durante la preparazione audio")
            if (napEnd > 0L && slot in 0..1) {
                NapReminderScheduler.recordAlarmFailure(this, napEnd, slot, error)
            }
            stopPlayback("Timeout avvio audio")
        }
        outputStartTimeout = timeout
        handler.postDelayed(timeout, ALARM_OUTPUT_START_TIMEOUT_MS)
    }

    private fun confirmOutputStarted(generation: Long, napEnd: Long, slot: Int) {
        if (generation != sessionGeneration || !started || outputConfirmed) return
        outputConfirmed = true
        outputStartTimeout?.let(handler::removeCallbacks)
        outputStartTimeout = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("engine_active", true)
            .putBoolean("engine_output_confirmed", true)
            .putString("engine_state", "Allarme attivo · uscita confermata")
            .putLong("engine_output_started", System.currentTimeMillis())
            .commit()
        if (napEnd > 0L && slot in 0..1) {
            NapReminderScheduler.markAlarmStarted(this, napEnd, slot)
        }
    }

    private fun acquireWakeLock(duration: Long) {
        releaseWakeLock()
        val power = getSystemService(PowerManager::class.java) ?: return
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:AlarmEngine").apply {
            setReferenceCounted(false)
            acquire(duration + 15_000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Attività sveglia Pisolino", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Notifica tecnica silenziosa collegata all'attività sveglia sul quadrante"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    private fun buildOngoingNotification(): Notification {
        val stopIntent = Intent(this, NapAlarmStopReceiver::class.java)
            .setAction(NapAlarmStopReceiver.ACTION_STOP_FROM_NOTIFICATION)
        val stopPendingIntent = PendingIntent.getBroadcast(
            this, NOTIFICATION_STOP_REQUEST, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_close_clear_cancel, "FERMA", stopPendingIntent
        ).build()
        val openIntent = Intent(this, PisolinoAlarmActivity::class.java)
            .putExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, alarmSlot)
            .putExtra(PisolinoAlarmActivity.EXTRA_ALARM_CLAIMED, true)
            .putExtra(PisolinoAlarmActivity.EXTRA_ENGINE_ALREADY_STARTED, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPendingIntent = PendingIntent.getActivity(
            this, NOTIFICATION_OPEN_REQUEST, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Wear OS Ongoing Activity is linked to the required foreground-service notification.
        // Keep this notification silent and low priority; it is not a second user-facing alert.
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ongoing_pisolino)
            .setContentTitle("Pisolino")
            .setContentText("Sveglia attiva · tocca per aprire")
            .setContentIntent(openPendingIntent)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(stopAction)

        runCatching {
            OngoingActivity.Builder(this, NOTIFICATION_ID, builder)
                .setStaticIcon(R.drawable.ic_ongoing_pisolino)
                .setTouchIntent(openPendingIntent)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setTitle("Pisolino")
                .setStatus(Status.Builder().addTemplate("Sveglia attiva").build())
                .build()
                .apply(this)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("ongoing_activity_published", true)
                .putString("engine_ui", "Ongoing Activity pubblicata").commit()
        }.onFailure { error ->
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("ongoing_activity_published", false)
                .putString("engine_ui", "Ongoing Activity non disponibile: ${error.javaClass.simpleName}").commit()
        }
        return builder.build()
    }

    private fun cleanupPlayback(releaseClaim: Boolean) {
        handler.removeCallbacksAndMessages(null)
        outputStartTimeout = null
        releaseWakeLock()
        if (releaseClaim && alarmNapEnd > 0L && alarmSlot in 0..1) {
            NapReminderScheduler.releaseAlarmClaim(this, alarmNapEnd, alarmSlot)
        }
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun stopPlayback(reason: String) {
        if (!started) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        cleanupPlayback(releaseClaim = true)
        started = false
        sessionGeneration++
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("engine_active", false)
            .putBoolean("engine_output_confirmed", false)
            .putString("engine_state", reason)
            .putString("engine_audio", "STOPPED")
            .putString("engine_vibration", "STOPPED")
            .putLong("engine_stopped", System.currentTimeMillis())
            .commit()
        sendBroadcast(
            Intent(PisolinoAlarmActivity.ACTION_STOP)
                .setPackage(packageName)
                .putExtra(PisolinoAlarmActivity.EXTRA_STOP_REASON, reason)
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(activeStartId)
    }

    override fun onDestroy() {
        cleanupPlayback(releaseClaim = true)
        started = false
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("engine_active", false).commit()
        super.onDestroy()
    }

    companion object {
        private const val PREFS = "nap_alarm_engine"
        private const val CHANNEL_ID = "pisolino_alarm_engine_v1"
        private const val NOTIFICATION_ID = 7791
        private const val NOTIFICATION_STOP_REQUEST = 7792
        private const val NOTIFICATION_OPEN_REQUEST = 7793
        private const val ACTION_START = "it.pisolino.alarm.START"
        private const val ACTION_STOP = "it.pisolino.alarm.STOP"
        private const val EXTRA_TEST = "extra_engine_test"
        private const val EXTRA_DURATION_OVERRIDE = "extra_engine_duration_override"
        private const val ALARM_OUTPUT_START_TIMEOUT_MS = 15_000L

        fun start(context: Context, test: Boolean = false, durationOverrideMs: Long = 0L, slot: Int = 0, napEnd: Long = 0L) {
            val intent = Intent(context, PisolinoAlarmEngine::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TEST, test)
                .putExtra(EXTRA_DURATION_OVERRIDE, durationOverrideMs)
                .putExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, slot.coerceIn(0, 1))
                .putExtra(NapReminderScheduler.EXTRA_NAP_END, napEnd)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context, reason: String = "Fermata dall'utente") {
            // A manual stop consumes the event so the startup watchdog cannot replay it.
            NapReminderScheduler.dismissActiveAlarm(context)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("engine_active", false)
                .putBoolean("engine_output_confirmed", false)
                .putString("engine_state", reason)
                .putString("engine_audio", "STOPPED")
                .putString("engine_vibration", "STOPPED")
                .putLong("engine_stopped", System.currentTimeMillis())
                .commit()
            // The live service releases only the claim it owns in onDestroy().
            // Do not clear a newer alarm's claim from a stale stop request.
            context.stopService(Intent(context, PisolinoAlarmEngine::class.java))
        }

        fun diagnostic(context: Context): List<String> {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return listOf(
                "Motore: ${p.getString("engine_state", "Mai avviato")}",
                "Ongoing Activity: ${p.getString("engine_ui", "Non ancora avviata")}",
                "Audio: ${p.getString("engine_audio", "—")}",
                "Vibrazione: ${p.getString("engine_vibration", "—")}",
                "Modalità: ${p.getString("engine_mode", AlarmPreferences.mode(context).label)}",
                "Avvio: ${p.getLong("engine_started", 0L)} · stop: ${p.getLong("engine_stopped", 0L)}"
            )
        }
    }
}


/** Notification action: stop playback without requiring the alarm Activity to be open. */
class NapAlarmStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_STOP_FROM_NOTIFICATION) return
        val reason = "Fermata dalla notifica"
        PisolinoAlarmEngine.stop(context, reason)
        context.sendBroadcast(
            Intent(PisolinoAlarmActivity.ACTION_STOP)
                .setPackage(context.packageName)
                .putExtra(PisolinoAlarmActivity.EXTRA_STOP_REASON, reason)
        )
        PisolinoAlarmActivity.returnToMain(context)
    }

    companion object {
        const val ACTION_STOP_FROM_NOTIFICATION = "it.pisolino.alarm.STOP_FROM_NOTIFICATION"
    }
}
