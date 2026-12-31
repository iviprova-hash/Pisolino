package it.pisolino

import android.app.Activity
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Dedicated full-screen alarm UI; the foreground engine keeps output alive behind it. */
class PisolinoAlarmActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var stopped = false
    private var alarmView: AlarmScreenView? = null
    private var isTestScreen = false
    private var alarmSlot = 0

    private val clockTick = object : Runnable {
        override fun run() {
            alarmView?.invalidate()
            handler.postDelayed(this, 1_000L)
        }
    }

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // The sender already stopped the engine. Only close this screen;
            // the sender owns navigation when the stop originates in a notification.
            stopAlarm(
                intent.getStringExtra(EXTRA_STOP_REASON) ?: "Interrotta da nuovo pisolino",
                stopEngine = false,
                navigateHome = false
            )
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

        isTestScreen = intent.getBooleanExtra(EXTRA_TEST, false)
        val napEnd = intent.getLongExtra(NapReminderScheduler.EXTRA_NAP_END, 0L)
        val slot = intent.getIntExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, -1)
        if (slot in 0..1) alarmSlot = slot
        val alreadyClaimed = intent.getBooleanExtra(EXTRA_ALARM_CLAIMED, false)
        if (!isTestScreen && !alreadyClaimed && !NapReminderScheduler.claimAlarm(this, napEnd, slot)) {
            finish()
            return
        }

        getSharedPreferences("nap_alarm_engine", MODE_PRIVATE).edit()
            .putString("engine_state", if (isTestScreen) "Test Activity avviato" else "Sveglia Activity avviata")
            .putString("engine_mode", AlarmPreferences.mode(this).label)
            .putLong("engine_started", System.currentTimeMillis()).commit()
        renderAlarmUi(isTestScreen, alarmSlot)
        handler.post(clockTick)
        try {
            val engineAlreadyStarted = intent.getBooleanExtra(EXTRA_ENGINE_ALREADY_STARTED, false)
            if (!engineAlreadyStarted) {
                PisolinoAlarmEngine.start(this, test = isTestScreen, durationOverrideMs = if (isTestScreen) TEST_DURATION_MS else 0L, slot = alarmSlot, napEnd = napEnd)
            }
            // The foreground engine owns the real alarm timeout. A screen-wake reopen
            // must not restart that timeout and extend the ringing session.
            if (isTestScreen) handler.postDelayed({ stopAlarm("Arresto automatico") }, TEST_DURATION_MS)
        } catch (error: Exception) {
            if (!isTestScreen) NapReminderScheduler.recordAlarmFailure(this, napEnd, alarmSlot, error)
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

    private fun renderAlarmUi(isTest: Boolean, slot: Int) {
        isTestScreen = isTest
        alarmSlot = slot.coerceIn(0, 1)
        if (alarmView == null) {
            alarmView = AlarmScreenView(this, alarmSlot) {
                stopAlarm("Fermata dall'utente")
            }
            setContentView(alarmView)
        } else {
            alarmView?.updateSlot(alarmSlot)
            alarmView?.invalidate()
        }
    }

    private fun stopAlarm(
        reason: String,
        stopEngine: Boolean = true,
        navigateHome: Boolean = true
    ) {
        if (stopped) return
        stopped = true
        handler.removeCallbacksAndMessages(null)
        if (stopEngine) PisolinoAlarmEngine.stop(this, reason)
        if (navigateHome) returnToMain(this)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val incomingSlot = intent.getIntExtra(NapReminderScheduler.EXTRA_SLOT_INDEX, -1)
        if (incomingSlot in 0..1) alarmSlot = incomingSlot
        if (!stopped) renderAlarmUi(intent.getBooleanExtra(EXTRA_TEST, false), alarmSlot)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(stopReceiver) }
        handler.removeCallbacksAndMessages(null)
        alarmView = null
        super.onDestroy()
    }

    private inner class AlarmScreenView(
        context: Context,
        initialSlot: Int,
        private val onStop: () -> Unit
    ) : View(context) {
        private var slot: Int = initialSlot.coerceIn(0, 1)

        fun updateSlot(value: Int) {
            if (value in 0..1) slot = value
        }
        private val white = Color.rgb(248, 248, 250)
        private val blue = Color.rgb(38, 145, 255)
        private val red = Color.rgb(239, 62, 70)
        private val grey = Color.rgb(55, 55, 58)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        private var stopCenterX = 200f
        private var stopCenterY = 242f
        private var stopRadius = 53f

        init {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            contentDescription = "Sveglia Pisolino. Tocca il pulsante centrale per fermare."
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val side = minOf(width, height).toFloat()
            if (side <= 0f) return
            val save = canvas.save()
            canvas.translate((width - side) / 2f, (height - side) / 2f)
            val scale = side / 400f
            canvas.scale(scale, scale)

            // Compact layout designed for the 40 mm circular Wear OS display.
            paint.style = Paint.Style.FILL
            paint.color = white
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
            paint.textSize = 32f
            canvas.drawText(clockFormat.format(Date()), 200f, 38f, paint)

            val ringColor = if (slot == 1) red else blue
            val babySave = canvas.save()
            canvas.translate(0f, 3f)
            canvas.scale(0.78f, 0.78f, 196f, 82f)
            drawSleepingBaby(canvas, 196f, 82f, ringColor)
            canvas.restoreToCount(babySave)

            drawSleepTitle(canvas, ringColor)

            stopCenterX = 200f
            stopCenterY = 242f
            stopRadius = 53f
            paint.color = Color.rgb(24, 24, 26)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(stopCenterX, stopCenterY, stopRadius - 2f, paint)
            paint.color = ringColor
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 5f
            canvas.drawCircle(stopCenterX, stopCenterY, stopRadius, paint)
            drawMutedAlarmClock(canvas, stopCenterX, stopCenterY)

            val vibrationEnabled = when (AlarmPreferences.mode(this@PisolinoAlarmActivity)) {
                AlarmPreferences.Mode.VIBRATE_ONLY, AlarmPreferences.Mode.SOUND_AND_VIBRATE -> true
                else -> false
            }
            val vibrationSave = canvas.save()
            canvas.scale(0.72f, 0.72f, 150f, 320f)
            drawWatchVibration(canvas, 150f, 320f)
            canvas.restoreToCount(vibrationSave)
            paint.style = Paint.Style.FILL
            paint.color = white
            paint.textAlign = Paint.Align.LEFT
            paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
            paint.textSize = 18f
            canvas.drawText("Vibrazione: ${if (vibrationEnabled) "ON" else "OFF"}", 171f, 326f, paint)

            canvas.restoreToCount(save)
        }

        private fun drawCenteredMessage(canvas: Canvas, message: String, textSize: Float, centerY: Float, maxWidth: Float) {
            paint.color = white
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            paint.textSize = textSize
            val words = message.split(" ")
            val lines = mutableListOf<String>()
            var line = ""
            for (word in words) {
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (line.isNotEmpty() && paint.measureText(candidate) > maxWidth) {
                    lines.add(line)
                    line = word
                } else line = candidate
            }
            if (line.isNotEmpty()) lines.add(line)
            val lineHeight = textSize * 1.12f
            val firstBaseline = centerY - (lines.size - 1) * lineHeight / 2f
            lines.forEachIndexed { index, value ->
                canvas.drawText(value, 200f, firstBaseline + index * lineHeight, paint)
            }
        }

        private fun drawSleepTitle(canvas: Canvas, accentColor: Int) {
            paint.style = Paint.Style.FILL
            paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            paint.textSize = 32f
            paint.textAlign = Paint.Align.LEFT
            val leftText = "zZz "
            val title = "Pisolino"
            val rightText = " zZz"
            val leftWidth = paint.measureText(leftText)
            val titleWidth = paint.measureText(title)
            val rightWidth = paint.measureText(rightText)
            var x = 200f - (leftWidth + titleWidth + rightWidth) / 2f
            paint.color = accentColor
            canvas.drawText(leftText, x, 157f, paint)
            x += leftWidth
            paint.color = white
            canvas.drawText(title, x, 157f, paint)
            x += titleWidth
            paint.color = accentColor
            canvas.drawText(rightText, x, 157f, paint)
        }

        private fun drawSleepingBaby(canvas: Canvas, cx: Float, cy: Float, accentColor: Int) {
            paint.color = white
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND

            // Head outline, ears and small curl.
            val head = Path().apply {
                moveTo(cx - 27f, cy + 2f)
                cubicTo(cx - 25f, cy - 19f, cx - 13f, cy - 29f, cx, cy - 29f)
                cubicTo(cx + 16f, cy - 29f, cx + 27f, cy - 17f, cx + 27f, cy + 2f)
                cubicTo(cx + 28f, cy + 19f, cx + 15f, cy + 27f, cx, cy + 27f)
                cubicTo(cx - 16f, cy + 27f, cx - 28f, cy + 18f, cx - 27f, cy + 2f)
                close()
            }
            canvas.drawPath(head, paint)
            canvas.drawCircle(cx - 27f, cy + 1f, 5f, paint)
            canvas.drawCircle(cx + 27f, cy + 1f, 5f, paint)
            val curl = Path().apply {
                moveTo(cx - 2f, cy - 27f)
                cubicTo(cx - 9f, cy - 37f, cx + 6f, cy - 39f, cx + 5f, cy - 30f)
                cubicTo(cx + 4f, cy - 25f, cx - 3f, cy - 24f, cx - 4f, cy - 29f)
            }
            canvas.drawPath(curl, paint)

            // Closed eyes and tiny mouth.
            canvas.drawArc(cx - 18f, cy - 5f, cx - 8f, cy + 4f, 5f, 170f, false, paint)
            canvas.drawArc(cx + 8f, cy - 5f, cx + 18f, cy + 4f, 5f, 170f, false, paint)
            canvas.drawLine(cx - 2f, cy + 14f, cx + 2f, cy + 14f, paint)

            // Blue sleep marks.
            paint.color = accentColor
            paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            paint.textAlign = Paint.Align.CENTER
            paint.style = Paint.Style.FILL
            paint.textSize = 18f
            canvas.drawText("z", cx + 43f, cy - 2f, paint)
            paint.textSize = 22f
            canvas.drawText("z", cx + 54f, cy - 12f, paint)
            paint.textSize = 26f
            canvas.drawText("Z", cx + 66f, cy - 22f, paint)
        }

        private fun drawMutedAlarmClock(canvas: Canvas, cx: Float, cy: Float) {
            paint.color = Color.rgb(224, 224, 226)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 4f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            // Round alarm body, two bells, feet and hands, crossed out.
            canvas.drawCircle(cx, cy + 1f, 20f, paint)
            canvas.drawArc(cx - 27f, cy - 31f, cx - 7f, cy - 13f, 190f, 155f, false, paint)
            canvas.drawArc(cx + 7f, cy - 31f, cx + 27f, cy - 13f, 195f, 155f, false, paint)
            canvas.drawLine(cx - 13f, cy + 19f, cx - 19f, cy + 27f, paint)
            canvas.drawLine(cx + 13f, cy + 19f, cx + 19f, cy + 27f, paint)
            canvas.drawLine(cx, cy + 1f, cx, cy - 11f, paint)
            canvas.drawLine(cx, cy + 1f, cx + 10f, cy + 7f, paint)
            canvas.drawLine(cx - 31f, cy - 31f, cx + 31f, cy + 31f, paint)
        }

        private fun drawWatchVibration(canvas: Canvas, cx: Float, cy: Float) {
            paint.color = white
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.4f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            // One small, continuous white zig-zag with three peaks.
            val shock = Path().apply {
                moveTo(cx - 15f, cy + 5f)
                lineTo(cx - 10f, cy - 5f)
                lineTo(cx - 5f, cy + 5f)
                lineTo(cx, cy - 5f)
                lineTo(cx + 5f, cy + 5f)
                lineTo(cx + 10f, cy - 5f)
                lineTo(cx + 15f, cy + 5f)
            }
            canvas.drawPath(shock, paint)
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.action == android.view.MotionEvent.ACTION_UP) {
                val side = minOf(width, height).toFloat()
                val scale = side / 400f
                val left = (width - side) / 2f
                val top = (height - side) / 2f
                val x = (event.x - left) / scale
                val y = (event.y - top) / scale
                val dx = x - stopCenterX
                val dy = y - stopCenterY
                if (dx * dx + dy * dy <= (stopRadius + 14f) * (stopRadius + 14f)) {
                    onStop()
                    performClick()
                    return true
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    companion object {
        const val EXTRA_TEST = "extra_alarm_activity_test"
        const val ACTION_STOP = "it.pisolino.alarm.STOP_FULLSCREEN"
        const val EXTRA_ALARM_CLAIMED = "extra_alarm_claimed"
        const val EXTRA_ENGINE_ALREADY_STARTED = "extra_alarm_engine_already_started"
        const val EXTRA_STOP_REASON = "extra_alarm_stop_reason"
        private const val TEST_DURATION_MS = 20_000L

        /** Return to Pisolino home after a user-visible alarm stop and refresh the Tile. */
        fun returnToMain(context: Context) {
            runCatching {
                androidx.wear.tiles.TileService.getUpdater(context)
                    .requestUpdate(PisolinoTileService::class.java)
            }
            val home = Intent(context, Main::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            runCatching { context.startActivity(home) }
        }

        fun launchTest(context: Context) {
            context.startActivity(
                android.content.Intent(context, PisolinoAlarmActivity::class.java)
                    .putExtra(EXTRA_TEST, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
