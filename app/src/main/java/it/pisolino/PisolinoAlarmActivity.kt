package it.pisolino

import android.app.Activity
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Dedicated full-screen alarm UI. Audio and vibration live while this Activity is visible. */
class PisolinoAlarmActivity : Activity() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var stopped = false
    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { stopAlarm("Interrotta da nuovo pisolino") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stopFilter = IntentFilter(ACTION_STOP)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stopReceiver, stopFilter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(stopReceiver, stopFilter)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        setVolumeControlStream(AudioManager.STREAM_ALARM)

        val isTest = intent.getBooleanExtra(EXTRA_TEST, false)
        val napEnd = intent.getLongExtra(NapReminderScheduler.EXTRA_NAP_END, 0L)
        val slot = intent.getIntExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, -1)
        if (!isTest && !NapReminderScheduler.claimAlarm(this, napEnd, slot)) {
            finish()
            return
        }

        getSharedPreferences("nap_alarm_engine", MODE_PRIVATE).edit()
            .putString("engine_state", if (isTest) "Test Activity avviato" else "Sveglia Activity avviata")
            .putString("engine_mode", AlarmPreferences.mode(this).label)
            .putLong("engine_started", System.currentTimeMillis()).commit()
        renderAlarmUi(isTest)
        try {
            startAlarmOutput()
            val duration = if (isTest) TEST_DURATION_MS else AlarmPreferences.durationMs(this)
            handler.postDelayed({ stopAlarm("Arresto automatico") }, duration)
        } catch (error: Exception) {
            NapReminderScheduler.recordAlarmFailure(this, slot, error)
            stopAlarm("Errore di avvio")
        }
    }

    private fun renderAlarmUi(isTest: Boolean) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(18), dp(20), dp(18))
            setBackgroundColor(0xFF081119.toInt())
        }
        root.addView(TextView(this).apply {
            text = if (isTest) "TEST SVEGLIA" else "È ORA DEL PISOLINO"
            textSize = 19f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(TextView(this).apply {
            text = if (AlarmPreferences.mode(this@PisolinoAlarmActivity) == AlarmPreferences.Mode.VIBRATE_ONLY)
                "Vibrazione attiva" else "Sveglia in corso"
            textSize = 13f
            setTextColor(0xFFB5CACE.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, dp(42)))
        root.addView(Button(this).apply {
            text = "FERMA"
            textSize = 19f
            isAllCaps = true
            setOnClickListener { stopAlarm("Fermata dall'utente") }
        }, LinearLayout.LayoutParams(-1, dp(76)).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })
        setContentView(root)
    }

    private fun startAlarmOutput() {
        val mode = AlarmPreferences.mode(this)
        val sound = mode == AlarmPreferences.Mode.SOUND_ONLY || mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
        val vibration = mode == AlarmPreferences.Mode.VIBRATE_ONLY || mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE
        if (sound) {
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            mp.isLooping = true
            val volume = AlarmPreferences.volume(this)
            mp.setVolume(volume, volume)
            mp.setDataSource(this, AlarmPreferences.alarmUri(this))
            mp.setOnPreparedListener { it.start() }
            mp.setOnErrorListener { _, _, _ -> stopAlarm("Errore riproduzione audio"); true }
            mp.prepareAsync()
        }
        if (vibration) startVibration()
    }

    private fun startVibration() {
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else @Suppress("DEPRECATION") getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        val v = vibrator
        if (v?.hasVibrator() == true) {
            val pattern = longArrayOf(0, 650, 350, 650, 350, 900)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(pattern, 0)
            }
        }
    }

    private fun stopAlarm(reason: String) {
        if (stopped) return
        stopped = true
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        getSharedPreferences("nap_alarm_engine", MODE_PRIVATE).edit()
            .putString("engine_state", reason)
            .putString("engine_audio", "STOPPED")
            .putString("engine_vibration", "STOPPED")
            .putLong("engine_stopped", System.currentTimeMillis())
            .commit()
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        runCatching { unregisterReceiver(stopReceiver) }
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.release() }
        runCatching { vibrator?.cancel() }
        player = null
        vibrator = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TEST = "extra_alarm_activity_test"
        const val ACTION_STOP = "it.pisolino.alarm.STOP_FULLSCREEN"
        private const val TEST_DURATION_MS = 20_000L

        fun launchTest(context: Context) {
            context.startActivity(
                android.content.Intent(context, PisolinoAlarmActivity::class.java)
                    .putExtra(EXTRA_TEST, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
