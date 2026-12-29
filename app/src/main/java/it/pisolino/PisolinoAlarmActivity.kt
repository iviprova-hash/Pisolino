package it.pisolino

import android.app.Activity
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.KeyEvent

/** Dedicated full-screen alarm UI; the foreground engine keeps output alive behind it. */
class PisolinoAlarmActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var stopped = false
    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            stopAlarm(intent.getStringExtra(EXTRA_STOP_REASON) ?: "Interrotta da nuovo pisolino")
        }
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
        window.decorView.isFocusableInTouchMode = true
        window.decorView.requestFocus()

        val isTest = intent.getBooleanExtra(EXTRA_TEST, false)
        val napEnd = intent.getLongExtra(NapReminderScheduler.EXTRA_NAP_END, 0L)
        val slot = intent.getIntExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, -1)
        val alreadyClaimed = intent.getBooleanExtra(EXTRA_ALARM_CLAIMED, false)
        if (!isTest && !alreadyClaimed && !NapReminderScheduler.claimAlarm(this, napEnd, slot)) {
            finish()
            return
        }

        getSharedPreferences("nap_alarm_engine", MODE_PRIVATE).edit()
            .putString("engine_state", if (isTest) "Test Activity avviato" else "Sveglia Activity avviata")
            .putString("engine_mode", AlarmPreferences.mode(this).label)
            .putLong("engine_started", System.currentTimeMillis()).commit()
        renderAlarmUi(isTest)
        try {
            val engineAlreadyStarted = intent.getBooleanExtra(EXTRA_ENGINE_ALREADY_STARTED, false)
            if (!engineAlreadyStarted) {
                PisolinoAlarmEngine.start(this, test = isTest, durationOverrideMs = if (isTest) TEST_DURATION_MS else 0L)
            }
            // The foreground engine owns the real alarm timeout. A screen-wake reopen
            // must not restart that timeout and extend the ringing session.
            if (isTest) handler.postDelayed({ stopAlarm("Arresto automatico") }, TEST_DURATION_MS)
        } catch (error: Exception) {
            NapReminderScheduler.recordAlarmFailure(this, slot, error)
            stopAlarm("Errore di avvio")
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val audio = getSystemService(AudioManager::class.java)
            val direction = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            audio?.adjustStreamVolume(AudioManager.STREAM_ALARM, direction, AudioManager.FLAG_SHOW_UI)
            return true
        }
        return super.onKeyDown(keyCode, event)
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

    private fun stopAlarm(reason: String) {
        if (stopped) return
        stopped = true
        handler.removeCallbacksAndMessages(null)
        PisolinoAlarmEngine.stop(this, reason)
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!stopped) renderAlarmUi(intent.getBooleanExtra(EXTRA_TEST, false))
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(stopReceiver) }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TEST = "extra_alarm_activity_test"
        const val ACTION_STOP = "it.pisolino.alarm.STOP_FULLSCREEN"
        const val EXTRA_ALARM_CLAIMED = "extra_alarm_claimed"
        const val EXTRA_ENGINE_ALREADY_STARTED = "extra_alarm_engine_already_started"
        const val EXTRA_STOP_REASON = "extra_alarm_stop_reason"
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
