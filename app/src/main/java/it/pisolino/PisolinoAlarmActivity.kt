package it.pisolino

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Circular, touch-first alarm screen for small Wear OS displays. */
class PisolinoAlarmActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var stopped = false
    private var clockView: TextView? = null
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val clockTick = object : Runnable {
        override fun run() {
            clockView?.text = clockFormat.format(Date())
            handler.postDelayed(this, 30_000L)
        }
    }
    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            stopAlarm(intent.getStringExtra(EXTRA_STOP_REASON) ?: "Interrotta")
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
                PisolinoAlarmEngine.start(
                    this,
                    test = isTest,
                    durationOverrideMs = if (isTest) TEST_DURATION_MS else 0L,
                    slotIndex = slot,
                    offsetMinutes = intent.getIntExtra(NapReminderScheduler.EXTRA_OFFSET_MINUTES, -1)
                )
            }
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
        val configuredWindows = NapReminderScheduler.configuredWindowMinutes(this)
        val offset = intent.getIntExtra(NapReminderScheduler.EXTRA_OFFSET_MINUTES, -1)
        val slotExtra = intent.getIntExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, -1)
        // Recover the slot when an Ongoing Activity entry point omitted its extras.
        val slot = when {
            slotExtra in 0..1 -> slotExtra
            offset == configuredWindows.second -> 1
            offset == configuredWindows.first -> 0
            else -> -1
        }
        val accent = if (slot == 1) Color.rgb(245, 76, 82) else Color.rgb(40, 145, 255)
        val mode = AlarmPreferences.mode(this)
        val vibrationOn = mode == AlarmPreferences.Mode.VIBRATE_ONLY ||
            mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(5), dp(9), dp(5))
            setBackgroundColor(Color.BLACK)
        }
        clockView = TextView(this).apply {
            text = clockFormat.format(Date())
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        root.addView(clockView, LinearLayout.LayoutParams(-1, dp(18)))
        handler.removeCallbacks(clockTick)
        handler.post(clockTick)

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        titleRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_baby_face)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Bambino"
        }, LinearLayout.LayoutParams(dp(19), dp(19)))
        titleRow.addView(TextView(this).apply {
            text = "Pisolino"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(5), 0, 0, 0)
        }, LinearLayout.LayoutParams(-2, dp(21)))
        root.addView(titleRow, LinearLayout.LayoutParams(-1, dp(21)))

        val divider = View(this).apply { setBackgroundColor(0xFF26343C.toInt()) }
        root.addView(divider, LinearLayout.LayoutParams(dp(112), dp(1)).apply {
            gravity = Gravity.CENTER
            topMargin = dp(2)
            bottomMargin = dp(3)
        })

        root.addView(TextView(this).apply {
            text = if (isTest) "Test sveglia" else "È ora del pisolino!"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(-1, dp(25)))

        val stopButton = ImageButton(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(dp(3), accent)
            }
            setImageDrawable(AlarmOffDrawable())
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(22), dp(22), dp(22), dp(22))
            contentDescription = "Ferma la sveglia e torna a Pisolino"
            isFocusable = true
            setOnClickListener { stopAlarm("Fermata dall'utente") }
        }
        root.addView(stopButton, LinearLayout.LayoutParams(dp(88), dp(88)).apply {
            gravity = Gravity.CENTER
            topMargin = dp(3)
            bottomMargin = dp(4)
        })

        root.addView(TextView(this).apply {
            text = "〰  Vibrazione: " + if (vibrationOn) "ON" else "OFF"
            textSize = 11f
            setTextColor(0xFFB5CACE.toInt())
            gravity = Gravity.CENTER
            includeFontPadding = false
        }, LinearLayout.LayoutParams(-1, dp(18)))

        setContentView(root)
    }

    private fun stopAlarm(reason: String) {
        if (stopped) return
        stopped = true
        handler.removeCallbacksAndMessages(null)
        PisolinoAlarmEngine.stop(this, reason)
        // Return to the app home (the PLAY control), not the watch face or tile.
        startActivity(
            Intent(this, Main::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        )
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!stopped) renderAlarmUi(intent.getBooleanExtra(EXTRA_TEST, false))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        clockView = null
        runCatching { unregisterReceiver(stopReceiver) }
        super.onDestroy()
    }

    private class AlarmOffDrawable : android.graphics.drawable.Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val side = minOf(b.width(), b.height()).toFloat()
            if (side <= 0f) return
            val save = canvas.save()
            canvas.translate(b.centerX() - side / 2f, b.centerY() - side / 2f)
            canvas.scale(side / 48f, side / 48f)
            val p = Path()
            // Alarm clock body, bells and feet.
            canvas.drawCircle(24f, 27f, 14f, paint)
            canvas.drawArc(RectF(5f, 2f, 20f, 16f), 205f, 130f, false, paint)
            canvas.drawArc(RectF(28f, 2f, 43f, 16f), 205f, 130f, false, paint)
            canvas.drawLine(15f, 41f, 11f, 46f, paint)
            canvas.drawLine(33f, 41f, 37f, 46f, paint)
            // Clock hands.
            canvas.drawLine(24f, 27f, 24f, 17f, paint)
            canvas.drawLine(24f, 27f, 32f, 31f, paint)
            // Diagonal strike-through.
            paint.strokeWidth = 3.2f
            canvas.drawLine(5f, 44f, 43f, 6f, paint)
            paint.strokeWidth = 2.0f
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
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
                Intent(context, PisolinoAlarmActivity::class.java)
                    .putExtra(EXTRA_TEST, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
