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
    private var alarmSlotIndex = -1
    private var alarmOffsetMinutes = -1
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopPlayback("Fermata dall'utente")
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START || started) return START_NOT_STICKY

        started = true
        val test = intent.getBooleanExtra(EXTRA_TEST, false)
        alarmSlotIndex = intent.getIntExtra(EXTRA_SLOT_INDEX, -1)
        alarmOffsetMinutes = intent.getIntExtra(EXTRA_OFFSET_MINUTES, -1)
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
            if (sound) {
                try {
                    startAudio(AlarmPreferences.volume(this))
                } catch (error: Exception) {
                    // A ringtone/file error must never prevent the independent vibration channel.
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString("engine_audio", "SOURCE_ERROR " + error.javaClass.simpleName + ": " + (error.message ?: ""))
                        .commit()
                    runCatching { startAudioFromUri(AlarmPreferences.alarmUri(this), AlarmPreferences.volume(this)) }
                        .onFailure { fallback ->
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString("engine_audio", "FALLBACK_ERROR " + fallback.javaClass.simpleName)
                                .commit()
                        }
                }
            }
            if (vibration) startVibration()
            if (!sound && !vibration) {
                stopPlayback("Modalità silenziosa")
                return START_NOT_STICKY
            }
            handler.postDelayed({ stopPlayback("Limite durata raggiunto") }, duration)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean("engine_active", true)
                .putString("engine_state", if (test) "Test allarme attivo" else "Allarme attivo")
                .putLong("engine_duration", duration).commit()
        } catch (error: Exception) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_state", "ERRORE ${error.javaClass.simpleName}: ${error.message ?: ""}").commit()
            stopPlayback("Errore avvio")
        }
        return START_NOT_STICKY
    }

    private fun startAudio(volume: Float) {
        val builtinTone = AlarmPreferences.builtinToneId(this)
        if (builtinTone > 0) {
            val toneFile = AlarmPreferences.builtinToneFile(this, builtinTone)
            if (toneFile != null) startAudioFromFile(toneFile.absolutePath, volume)
            else startAudioFromUri(AlarmPreferences.alarmUri(this), volume)
        } else {
            startAudioFromUri(AlarmPreferences.alarmUri(this), volume)
        }
    }

    private fun startAudioFromFile(path: String, volume: Float) {
        val mp = createPlayer(volume)
        player = mp
        mp.setDataSource(path)
        preparePlayer(mp)
    }

    private fun startAudioFromUri(uri: Uri, volume: Float) {
        val mp = createPlayer(volume)
        player = mp
        mp.setDataSource(this, uri)
        preparePlayer(mp)
    }

    private fun createPlayer(volume: Float): MediaPlayer =
        MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            )
            setWakeMode(this@PisolinoAlarmEngine, PowerManager.PARTIAL_WAKE_LOCK)
            isLooping = true
            setVolume(volume, volume)
        }

    private fun preparePlayer(mp: MediaPlayer) {
        mp.setOnPreparedListener {
            runCatching { it.start() }.onSuccess {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_audio", "PLAYING").commit()
            }.onFailure { error ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("engine_audio", "START_ERROR " + error.javaClass.simpleName).commit()
                releaseAudioOnly()
            }
        }
        mp.setOnErrorListener { _, what, extra ->
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_audio", "ERROR what=" + what + " extra=" + extra).commit()
            releaseAudioOnly()
            true
        }
        mp.prepareAsync()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_audio", "PREPARING").commit()
    }

    private fun releaseAudioOnly() {
        runCatching { player?.release() }
        player = null
    }

    private fun startVibration() {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else @Suppress("DEPRECATION") getSystemService(VIBRATOR_SERVICE) as? Vibrator
        val v = vibrator
        if (v?.hasVibrator() == true) {
            val pattern = longArrayOf(0, 650, 350, 650, 350, 900)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) v.vibrate(VibrationEffect.createWaveform(pattern, 0))
            else @Suppress("DEPRECATION") v.vibrate(pattern, 0)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_vibration", "STARTED").commit()
        } else {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_vibration", "NON DISPONIBILE").commit()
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
            .putExtra(PisolinoAlarmActivity.EXTRA_ALARM_CLAIMED, true)
            .putExtra(PisolinoAlarmActivity.EXTRA_ENGINE_ALREADY_STARTED, true)
            .putExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, alarmSlotIndex)
            .putExtra(NapReminderScheduler.EXTRA_OFFSET_MINUTES, alarmOffsetMinutes)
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

    private fun stopPlayback(reason: String) {
        handler.removeCallbacksAndMessages(null)
        releaseWakeLock()
        NapReminderScheduler.releaseAlarmClaim(this)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("engine_active", false)
            .putString("engine_state", reason)
            .putString("engine_audio", "STOPPED")
            .putString("engine_vibration", "STOPPED")
            .putLong("engine_stopped", System.currentTimeMillis())
            .commit()
        // Keep the UI in sync when the service stops itself (duration limit or playback error).
        sendBroadcast(
            Intent(PisolinoAlarmActivity.ACTION_STOP)
                .setPackage(packageName)
                .putExtra(PisolinoAlarmActivity.EXTRA_STOP_REASON, reason)
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releaseWakeLock()
        NapReminderScheduler.releaseAlarmClaim(this)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("engine_active", false).commit()
        runCatching { player?.release() }
        runCatching { vibrator?.cancel() }
        player = null
        vibrator = null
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
        private const val EXTRA_SLOT_INDEX = "extra_engine_slot_index"
        private const val EXTRA_OFFSET_MINUTES = "extra_engine_offset_minutes"

        fun start(
            context: Context,
            test: Boolean = false,
            durationOverrideMs: Long = 0L,
            slotIndex: Int = -1,
            offsetMinutes: Int = -1
        ) {
            val intent = Intent(context, PisolinoAlarmEngine::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TEST, test)
                .putExtra(EXTRA_DURATION_OVERRIDE, durationOverrideMs)
                .putExtra(EXTRA_SLOT_INDEX, slotIndex)
                .putExtra(EXTRA_OFFSET_MINUTES, offsetMinutes)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context, reason: String = "Fermata dall'utente") {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("engine_active", false)
                .putString("engine_state", reason)
                .putString("engine_audio", "STOPPED")
                .putString("engine_vibration", "STOPPED")
                .putLong("engine_stopped", System.currentTimeMillis())
                .commit()
            NapReminderScheduler.releaseAlarmClaim(context)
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
    }

    companion object {
        const val ACTION_STOP_FROM_NOTIFICATION = "it.pisolino.alarm.STOP_FROM_NOTIFICATION"
    }
}
