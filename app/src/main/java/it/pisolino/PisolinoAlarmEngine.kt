package it.pisolino

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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

/** Alarm-only playback engine: starts at the scheduled event and stops promptly. */
class PisolinoAlarmEngine : Service() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var testRun = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopPlayback("Fermata dall'utente"); return START_NOT_STICKY }
            ACTION_STOP_TEST -> {
                if (testRun) stopPlayback("Test interrotto")
                return START_NOT_STICKY
            }
        }
        if (intent?.action != ACTION_START) return START_NOT_STICKY
        testRun = intent.getBooleanExtra(EXTRA_TEST, false)
        val minutes = intent.getIntExtra(EXTRA_MINUTES, 90)
        val mode = AlarmPreferences.mode(this)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        prefs.edit().putString("engine_state", "Avvio servizio").putString("engine_mode", mode.label)
            .putLong("engine_started", System.currentTimeMillis()).commit()
        try {
            createChannel()
            val notification = buildOngoingNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else startForeground(NOTIFICATION_ID, notification)

            val soundEnabled = mode == AlarmPreferences.Mode.SOUND_ONLY ||
                mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
            val vibrationEnabled = mode == AlarmPreferences.Mode.VIBRATE_ONLY ||
                mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
            if (soundEnabled) startAudio(AlarmPreferences.alarmUri(this), AlarmPreferences.volume(this))
            if (vibrationEnabled) startVibration()
            if (!soundEnabled && !vibrationEnabled) {
                prefs.edit().putString("engine_state", "Modalità silenziosa · nessun suono/vibrazione").commit()
            }
            val durationOverride = intent.getLongExtra(EXTRA_DURATION_OVERRIDE, 0L)\n            val duration = if (durationOverride > 0L) durationOverride else AlarmPreferences.durationMs(this)\n            handler.postDelayed({ stopPlayback("Limite durata raggiunto") }, duration)
            prefs.edit().putString("engine_state", "Motore attivo").putString("engine_event", "+$minutes min").commit()
        } catch (error: Exception) {
            prefs.edit().putString("engine_state", "ERRORE ${error.javaClass.simpleName}: ${error.message ?: ""}").commit()
            stopPlayback("Errore avvio")
        }
        return START_NOT_STICKY
    }

    private fun startAudio(uri: Uri, volume: Float) {
        val mp = MediaPlayer()
        player = mp
        mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        mp.setWakeMode(this, android.os.PowerManager.PARTIAL_WAKE_LOCK)
        mp.setDataSource(this, uri)
        mp.isLooping = true
        mp.setVolume(volume, volume)
        mp.setOnPreparedListener {
            try {
                it.start()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_audio", "PLAYING").commit()
            } catch (e: Exception) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("engine_audio", "START_ERROR ${e.javaClass.simpleName}").commit()
            }
        }
        mp.setOnErrorListener { _, what, extra ->
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_audio", "ERROR what=$what extra=$extra").commit()
            stopPlayback("Errore riproduzione")
            true
        }
        mp.prepareAsync()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_audio", "PREPARING").commit()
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

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Sveglia Pisolino attiva",
            NotificationManager.IMPORTANCE_LOW).apply {
            description = "Controllo della sveglia in riproduzione"
            setSound(null, null)
            enableVibration(false)
        })
    }

    private fun buildOngoingNotification(): Notification {
        val stop = PendingIntent.getService(this, 7701,
            Intent(this, PisolinoAlarmEngine::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Sveglia Pisolino").setContentText("Sveglia in riproduzione")
            .setCategory(Notification.CATEGORY_ALARM).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "FERMA", stop).build()).build()
    }

    private fun stopPlayback(reason: String) {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.stop() }; runCatching { player?.release() }; player = null
        runCatching { vibrator?.cancel() }; vibrator = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_state", reason)
            .putString("engine_audio", "STOPPED").putString("engine_vibration", "STOPPED")
            .putLong("engine_stopped", System.currentTimeMillis()).commit()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.release() }; runCatching { vibrator?.cancel() }
        player = null; vibrator = null
        super.onDestroy()
    }

    companion object {
        private const val PREFS = "nap_alarm_engine"
        private const val CHANNEL_ID = "pisolino_alarm_engine_v1"
        private const val NOTIFICATION_ID = 7791
        private const val ACTION_START = "it.pisolino.alarm.START"
        private const val ACTION_STOP = "it.pisolino.alarm.STOP"
        private const val ACTION_STOP_TEST = "it.pisolino.alarm.STOP_TEST"
        private const val EXTRA_TEST = "extra_engine_test"
        private const val EXTRA_MINUTES = "extra_engine_minutes"\n        private const val EXTRA_DURATION_OVERRIDE = "extra_engine_duration_override"

        fun start(context: Context, minutes: Int, test: Boolean = false, durationOverrideMs: Long = 0L) {
            val intent = Intent(context, PisolinoAlarmEngine::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_MINUTES, minutes).putExtra(EXTRA_TEST, test)\n                .putExtra(EXTRA_DURATION_OVERRIDE, durationOverrideMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }
        fun stop(context: Context) {
            context.startService(Intent(context, PisolinoAlarmEngine::class.java).setAction(ACTION_STOP))
        }
        fun stopTest(context: Context) {
            context.startService(Intent(context, PisolinoAlarmEngine::class.java).setAction(ACTION_STOP_TEST))
        }
        fun diagnostic(context: Context): List<String> {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return listOf(
                "Motore: ${p.getString("engine_state", "Mai avviato")}",
                "Audio: ${p.getString("engine_audio", "—")}",
                "Vibrazione: ${p.getString("engine_vibration", "—")}",
                "Modalità: ${p.getString("engine_mode", AlarmPreferences.mode(context).label)}",
                "Avvio: ${p.getLong("engine_started", 0L)} · stop: ${p.getLong("engine_stopped", 0L)}"
            )
        }
    }
}
