package it.pisolino

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopPlayback("Fermata dall'utente")
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START || started) return START_NOT_STICKY

        started = true
        val test = intent.getBooleanExtra(EXTRA_TEST, false)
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

            val sound = mode == AlarmPreferences.Mode.SOUND_ONLY || mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
            val vibration = mode == AlarmPreferences.Mode.VIBRATE_ONLY || mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
            if (sound) startAudio(AlarmPreferences.alarmUri(this), AlarmPreferences.volume(this))
            if (vibration) startVibration()
            if (!sound && !vibration) {
                stopPlayback("Modalità silenziosa")
                return START_NOT_STICKY
            }
            handler.postDelayed({ stopPlayback("Limite durata raggiunto") }, duration)
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_state", if (test) "Test allarme attivo" else "Allarme attivo")
                .putLong("engine_duration", duration).commit()
        } catch (error: Exception) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_state", "ERRORE ${error.javaClass.simpleName}: ${error.message ?: ""}").commit()
            stopPlayback("Errore avvio")
        }
        return START_NOT_STICKY
    }

    private fun startAudio(uri: Uri, volume: Float) {
        val mp = MediaPlayer()
        player = mp
        mp.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        )
        mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
        mp.isLooping = true
        mp.setVolume(volume, volume)
        mp.setDataSource(this, uri)
        mp.setOnPreparedListener {
            runCatching { it.start() }.onSuccess {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("engine_audio", "PLAYING").commit()
            }.onFailure { error ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("engine_audio", "START_ERROR ${error.javaClass.simpleName}").commit()
                stopPlayback("Errore riproduzione audio")
            }
        }
        mp.setOnErrorListener { _, what, extra ->
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("engine_audio", "ERROR what=$what extra=$extra").commit()
            stopPlayback("Errore riproduzione audio")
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
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Servizio sveglia Pisolino", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Indicatore tecnico silenzioso mentre la sveglia a schermo intero è attiva"
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private fun buildOngoingNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Sveglia Pisolino attiva")
            .setContentText("Controllo audio in corso")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()

    private fun stopPlayback(reason: String) {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("engine_state", reason)
            .putString("engine_audio", "STOPPED")
            .putString("engine_vibration", "STOPPED")
            .putLong("engine_stopped", System.currentTimeMillis())
            .commit()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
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
        private const val ACTION_START = "it.pisolino.alarm.START"
        private const val ACTION_STOP = "it.pisolino.alarm.STOP"
        private const val EXTRA_TEST = "extra_engine_test"
        private const val EXTRA_DURATION_OVERRIDE = "extra_engine_duration_override"

        fun start(context: Context, test: Boolean = false, durationOverrideMs: Long = 0L) {
            val intent = Intent(context, PisolinoAlarmEngine::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_TEST, test)
                .putExtra(EXTRA_DURATION_OVERRIDE, durationOverrideMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PisolinoAlarmEngine::class.java))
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
