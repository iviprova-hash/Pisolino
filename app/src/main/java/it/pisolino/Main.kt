package it.pisolino

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.graphics.drawable.ColorDrawable
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.SystemClock
import android.widget.SeekBar
import android.os.Vibrator
import android.os.VibratorManager
import android.os.VibrationEffect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.TextView
import androidx.wear.tiles.TileService
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class Main : Activity() {
    private var showingHistory = false
    private var editingHistory = false
    private var showingAlarmSettings = false
    private var showingAlarmTest = false
    private var showingRingtoneSettings = false
    private var exactPermissionDialogShown = false
    private var soundTapHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingSoundTap: Runnable? = null
    private var previewPlayer: MediaPlayer? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        requestNotificationPermissionIfNeeded()
        NapHistoryCleanup.schedule(this)
        SleepState.cleanupExpiredHistory(this)
        render()
    }

    override fun onResume() {
        super.onResume()
        NapReminderScheduler.restore(this)
        render()
        requestTileUpdate()
        promptExactAlarmPermissionIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // An alarm stop must always return to the app's home screen, not a stale
        // history/settings screen that happened to be open before the alarm.
        showingHistory = false
        editingHistory = false
        showingAlarmSettings = false
        showingAlarmTest = false
        showingRingtoneSettings = false
        render()
        requestTileUpdate()
    }

    private fun requestTileUpdate() {
        runCatching {
            TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("notification_permission", MODE_PRIVATE)
        if (prefs.getBoolean("requested", false)) return
        prefs.edit().putBoolean("requested", true).commit()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_NOTIFICATIONS) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            NapReminderScheduler.restore(this)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Reminder disattivati")
            .setMessage("Senza il permesso notifiche Android blocca i due reminder. Le sveglie sonore restano indipendenti. Puoi riattivare i reminder dalle impostazioni dell'app.")
            .setPositiveButton("Apri impostazioni") { _, _ ->
                val appSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                runCatching { startActivity(appSettings) }.onFailure {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$packageName")))
                }
            }
            .setNegativeButton("Non ora", null)
            .show()
    }

    override fun onBackPressed() {
        when {
            showingAlarmTest -> { showingAlarmTest = false; showingAlarmSettings = true; render() }
            showingRingtoneSettings -> { showingRingtoneSettings = false; render() }
            showingAlarmSettings -> { showingAlarmSettings = false; render() }
            showingHistory -> { showingHistory = false; editingHistory = false; render() }
            else -> super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun compact(): Boolean = resources.configuration.screenWidthDp < 200

    private fun makeText(size: Float, color: Int, style: Int = Typeface.NORMAL): TextView =
        TextView(this).apply {
            textSize = size; setTextColor(color); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", style); includeFontPadding = false; maxLines = 2
        }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }

    private fun baseRoot(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        setPadding(dp(if (compact()) 14 else 20), dp(7), dp(if (compact()) 14 else 20), dp(7))
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(8, 17, 25), Color.rgb(14, 30, 39)))
    }

    private fun render() {
        when {
            showingHistory -> renderHistory()
            showingAlarmTest -> renderAlarmTest()
            showingRingtoneSettings -> renderRingtoneSettings()
            showingAlarmSettings -> renderAlarmSettings()
            else -> renderHome()
        }
    }

    private enum class AppIcon { PLAY, STOP, HISTORY, MUSIC, MOON, SUN, TRASH, EDIT, DIAPER, BACK, CLOSE, CHECK, SOUND, SOUND_VIBRATE, VIBRATE, BELL, BELL_OFF, ACTIVITY }

    private fun makeRoundButton(icon: AppIcon, description: String, color: Int, iconColor: Int, action: () -> Unit): ImageButton =
        ImageButton(this).apply {
            background = rounded(color, 40)
            setImageDrawable(LineIconDrawable(icon, iconColor))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            minimumHeight = 0; minimumWidth = 0
            contentDescription = description
            isFocusable = true
            setOnClickListener { action() }
        }

    private class LineIconDrawable(icon: AppIcon, color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = 1.9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            style = Paint.Style.STROKE
        }
        private val kind = icon

        override fun draw(canvas: Canvas) {
            val b = bounds
            val side = minOf(b.width(), b.height()).toFloat()
            if (side <= 0f) return
            val save = canvas.save()
            canvas.translate(b.centerX() - side / 2f, b.centerY() - side / 2f)
            canvas.scale(side / 24f, side / 24f)
            val path = Path()
            when (kind) {
                AppIcon.PLAY -> {
                    paint.style = Paint.Style.FILL
                    path.moveTo(7f, 4f); path.lineTo(20f, 12f); path.lineTo(7f, 20f); path.close()
                    canvas.drawPath(path, paint)
                }
                AppIcon.STOP -> {
                    paint.style = Paint.Style.FILL
                    canvas.drawRoundRect(RectF(5f, 5f, 19f, 19f), 2f, 2f, paint)
                }
                AppIcon.HISTORY -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(3f, 5f); path.lineTo(9f, 6f); path.lineTo(12f, 8f)
                    path.lineTo(15f, 6f); path.lineTo(21f, 5f); path.lineTo(21f, 19f)
                    path.lineTo(15f, 20f); path.lineTo(12f, 22f); path.lineTo(9f, 20f)
                    path.lineTo(3f, 19f); path.close()
                    canvas.drawPath(path, paint)
                    canvas.drawLine(12f, 8f, 12f, 22f, paint)
                    canvas.drawLine(6f, 9f, 9f, 10f, paint)
                    canvas.drawLine(15f, 10f, 18f, 9f, paint)
                }
                AppIcon.MUSIC -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawLine(7f, 17f, 7f, 4f, paint)
                    canvas.drawLine(17f, 15f, 17f, 2f, paint)
                    canvas.drawLine(7f, 4f, 19f, 2f, paint)
                    canvas.drawLine(19f, 2f, 19f, 5f, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawOval(RectF(3f, 16f, 9f, 21f), paint)
                    canvas.drawOval(RectF(13f, 14f, 19f, 19f), paint)
                }
                AppIcon.MOON -> {
                    paint.style = Paint.Style.FILL
                    path.moveTo(17.8f, 4.2f)
                    path.cubicTo(16.2f, 5.3f, 15.2f, 7.3f, 15.2f, 9.5f)
                    path.cubicTo(15.2f, 14.2f, 18.8f, 17.8f, 23f, 18f)
                    path.cubicTo(21.3f, 20f, 18.8f, 21f, 16.2f, 21f)
                    path.cubicTo(10.2f, 21f, 5.5f, 16.3f, 5.5f, 10.5f)
                    path.cubicTo(5.5f, 5.8f, 9f, 2f, 13.8f, 2f)
                    path.cubicTo(15.2f, 2f, 16.7f, 2.8f, 17.8f, 4.2f)
                    path.close()
                    canvas.drawPath(path, paint)
                }
                AppIcon.SUN -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawCircle(12f, 12f, 4.2f, paint)
                    for (i in 0 until 8) {
                        val angle = Math.toRadians(i * 45.0)
                        val x1 = 12f + (6.7 * kotlin.math.cos(angle)).toFloat()
                        val y1 = 12f + (6.7 * kotlin.math.sin(angle)).toFloat()
                        val x2 = 12f + (9.2 * kotlin.math.cos(angle)).toFloat()
                        val y2 = 12f + (9.2 * kotlin.math.sin(angle)).toFloat()
                        canvas.drawLine(x1, y1, x2, y2, paint)
                    }
                }
                AppIcon.TRASH -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawLine(5f, 7f, 19f, 7f, paint)
                    canvas.drawLine(9f, 4f, 15f, 4f, paint)
                    canvas.drawRoundRect(RectF(7f, 8f, 17f, 21f), 1.5f, 1.5f, paint)
                    canvas.drawLine(10f, 11f, 10f, 18f, paint)
                    canvas.drawLine(14f, 11f, 14f, 18f, paint)
                }
                AppIcon.EDIT -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(4f, 20f); path.lineTo(8.5f, 19f); path.lineTo(19.5f, 8f)
                    path.cubicTo(21f, 6.5f, 17.5f, 3f, 16f, 4.5f)
                    path.lineTo(5f, 15.5f); path.close()
                    canvas.drawPath(path, paint)
                    canvas.drawLine(14.5f, 6f, 18f, 9.5f, paint)
                }
                AppIcon.DIAPER -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(4.2f, 6.5f)
                    path.cubicTo(6.8f, 7.3f, 9.2f, 7.7f, 12f, 7.7f)
                    path.cubicTo(14.8f, 7.7f, 17.2f, 7.3f, 19.8f, 6.5f)
                    path.lineTo(18.3f, 16.7f)
                    path.cubicTo(16.5f, 18.7f, 14.3f, 20f, 12f, 20f)
                    path.cubicTo(9.7f, 20f, 7.5f, 18.7f, 5.7f, 16.7f)
                    path.close()
                    canvas.drawPath(path, paint)
                    path.reset()
                    path.moveTo(4.7f, 8.5f); path.cubicTo(6.2f, 10.3f, 7.5f, 11.3f, 9.1f, 11.8f)
                    path.moveTo(19.3f, 8.5f); path.cubicTo(17.8f, 10.3f, 16.5f, 11.3f, 14.9f, 11.8f)
                    path.moveTo(9.1f, 11.8f); path.cubicTo(10.2f, 12.5f, 10.9f, 12.8f, 12f, 12.8f)
                    path.cubicTo(13.1f, 12.8f, 13.8f, 12.5f, 14.9f, 11.8f)
                    canvas.drawPath(path, paint)
                    path.reset()
                    path.moveTo(10.2f, 15.2f); path.cubicTo(10.2f, 14.4f, 11.2f, 14f, 12f, 14.8f)
                    path.cubicTo(12.8f, 14f, 13.8f, 14.4f, 13.8f, 15.2f)
                    path.cubicTo(13.8f, 16.1f, 12f, 17.1f, 12f, 17.1f)
                    path.cubicTo(12f, 17.1f, 10.2f, 16.1f, 10.2f, 15.2f)
                    canvas.drawPath(path, paint)
                }
                AppIcon.SOUND -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(4f, 9f); path.lineTo(8f, 9f); path.lineTo(14f, 4f); path.lineTo(14f, 20f); path.lineTo(8f, 15f); path.lineTo(4f, 15f); path.close()
                    canvas.drawPath(path, paint)
                    canvas.drawArc(RectF(12f, 7f, 20f, 17f), -55f, 110f, false, paint)
                }
                AppIcon.SOUND_VIBRATE -> {
                    paint.style = Paint.Style.STROKE
                    // Speaker body.
                    path.moveTo(7f, 9f); path.lineTo(10f, 9f); path.lineTo(13f, 6f)
                    path.lineTo(13f, 18f); path.lineTo(10f, 15f); path.lineTo(7f, 15f); path.close()
                    canvas.drawPath(path, paint)

                    // Sound wave, immediately to the right of the speaker.
                    path.reset()
                    path.moveTo(15f, 9f)
                    path.cubicTo(17.5f, 10.5f, 17.5f, 13.5f, 15f, 15f)
                    canvas.drawPath(path, paint)

                    // Outer vibration marks: mirrored curves, opening toward the center.
                    path.reset()
                    path.moveTo(4.5f, 5f)
                    path.cubicTo(1.5f, 8f, 1.5f, 16f, 4.5f, 19f)
                    canvas.drawPath(path, paint)

                    path.reset()
                    path.moveTo(19.5f, 5f)
                    path.cubicTo(22.5f, 8f, 22.5f, 16f, 19.5f, 19f)
                    canvas.drawPath(path, paint)
                }
                AppIcon.VIBRATE -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawRoundRect(RectF(8f, 4f, 16f, 20f), 2f, 2f, paint)
                    canvas.drawLine(4f, 7f, 4f, 17f, paint); canvas.drawLine(20f, 7f, 20f, 17f, paint)
                    canvas.drawLine(2f, 9f, 2f, 15f, paint); canvas.drawLine(22f, 9f, 22f, 15f, paint)
                }
                AppIcon.BELL -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(5f, 17f); path.cubicTo(7f, 15f, 7f, 12f, 7f, 10f)
                    path.cubicTo(7f, 3f, 17f, 3f, 17f, 10f); path.cubicTo(17f, 12f, 17f, 15f, 19f, 17f)
                    path.close(); canvas.drawPath(path, paint)
                    canvas.drawLine(4f, 18f, 20f, 18f, paint); canvas.drawArc(RectF(9f, 18f, 15f, 23f), 0f, 180f, false, paint)
                }
                AppIcon.BELL_OFF -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(5f, 17f); path.cubicTo(7f, 15f, 7f, 12f, 7f, 10f)
                    path.cubicTo(7f, 3f, 17f, 3f, 17f, 10f); path.cubicTo(17f, 12f, 17f, 15f, 19f, 17f)
                    path.close(); canvas.drawPath(path, paint)
                    canvas.drawLine(4f, 18f, 20f, 18f, paint)
                    canvas.drawLine(4f, 4f, 20f, 20f, paint)
                }
                AppIcon.ACTIVITY -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(2f, 12f); path.lineTo(6f, 12f); path.lineTo(9f, 5f); path.lineTo(14f, 19f); path.lineTo(17f, 12f); path.lineTo(22f, 12f)
                    canvas.drawPath(path, paint)
                }
                AppIcon.BACK -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(19f, 12f); path.lineTo(5f, 12f)
                    path.moveTo(5f, 12f); path.lineTo(11f, 6f)
                    path.moveTo(5f, 12f); path.lineTo(11f, 18f)
                    canvas.drawPath(path, paint)
                }
                AppIcon.CLOSE -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawLine(6f, 6f, 18f, 18f, paint)
                    canvas.drawLine(18f, 6f, 6f, 18f, paint)
                }
                AppIcon.CHECK -> {
                    paint.style = Paint.Style.STROKE
                    path.moveTo(4f, 12f); path.lineTo(9f, 17f); path.lineTo(20f, 6f)
                    canvas.drawPath(path, paint)
                }
            }
            paint.style = Paint.Style.STROKE
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Android")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun renderHome() {
        val state = SleepState.snapshot(this)
        val small = compact()
        val root = baseRoot()
        root.addView(makeText(if (small) 16f else 19f, Color.WHITE, Typeface.BOLD).apply {
            text = if (state.isRunning) "Dorme" else "Sveglio"
            setPadding(0, 0, 0, dp(2))
        }, LinearLayout.LayoutParams(-1, dp(if (small) 25 else 30)))

        val infoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        infoRow.addView(infoColumn(AppIcon.MOON, if (state.end == 0L || state.isRunning) "—" else
            "${SleepState.formatClock(state.nextNapEarly)} / ${SleepState.formatClock(state.nextNapLate)}", small),
            LinearLayout.LayoutParams(0, -2, 1f))
        infoRow.addView(infoColumn(AppIcon.SUN, if (state.end == 0L || state.isRunning) "—" else
            SleepState.formatSince(state.timeSinceLastNap), small), LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(infoRow, LinearLayout.LayoutParams(-1, dp(if (small) 64 else 72)))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val sideSize = if (small) 38 else 42
        val playSize = if (small) 48 else 54
        val gap = if (small) 8 else 10
        val buttons = listOf(
            Triple(AppIcon.HISTORY, sideSize, {
                makeRoundButton(AppIcon.HISTORY, "Storico riposini", Color.rgb(34, 57, 67), Color.rgb(181, 202, 207)) {
                    showingHistory = true; render()
                }
            }),
            Triple(if (state.isRunning) AppIcon.STOP else AppIcon.PLAY, playSize, {
                makeRoundButton(if (state.isRunning) AppIcon.STOP else AppIcon.PLAY,
                    if (state.isRunning) "Termina pisolino" else "Avvia pisolino",
                    Color.rgb(125, 226, 211), Color.rgb(4, 25, 28)) { toggleNap() }
            }),
            Triple(AppIcon.MUSIC, sideSize, {
                makeRoundButton(AppIcon.MUSIC, "Impostazioni sveglia", Color.rgb(34, 57, 67), Color.rgb(181, 202, 207)) {
                    showingAlarmSettings = true; render()
                }
            })
        )
        buttons.forEachIndexed { index, item ->
            val button = item.third()
            controls.addView(button, LinearLayout.LayoutParams(dp(item.second), dp(item.second)).apply {
                if (index < buttons.lastIndex) marginEnd = dp(gap)
            })
        }
        root.addView(controls, LinearLayout.LayoutParams(-1, dp(playSize)).apply { topMargin = dp(if (small) 4 else 7) })
        setContentView(root)
    }

    private fun infoColumn(icon: AppIcon, value: String, small: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(ImageView(this@Main).apply {
                setImageDrawable(LineIconDrawable(icon, Color.rgb(125, 226, 211)))
                contentDescription = if (icon == AppIcon.MOON) "Prossimo pisolino" else "Tempo dall'ultimo pisolino"
            }, LinearLayout.LayoutParams(dp(if (small) 23 else 27), dp(if (small) 23 else 27)).apply {
                bottomMargin = dp(2)
            })
            addView(makeText(if (small) 10f else 12f, Color.WHITE).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text = value
            })
        }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label; textSize = 12f; isAllCaps = false; setTextColor(Color.WHITE)
            background = rounded(Color.rgb(34, 57, 67), 18); minHeight = dp(42)
            setOnClickListener { action() }
        }

    private fun alarmIconButton(
        icon: AppIcon,
        description: String,
        selected: Boolean = false,
        color: Int = Color.rgb(34, 57, 67),
        action: () -> Unit
    ): ImageButton = ImageButton(this).apply {
        val shape = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(if (selected) 2 else 1), if (selected) Color.rgb(125, 226, 211) else Color.rgb(74, 96, 106))
        }
        background = shape
        setImageDrawable(LineIconDrawable(icon, Color.WHITE))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(13), dp(13), dp(13), dp(13))
        contentDescription = description
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun renderAlarmSettings() {
        val root = baseRoot().apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        root.addView(makeText(16f, Color.WHITE, Typeface.BOLD).apply { text = "♫  Sveglia" },
            LinearLayout.LayoutParams(-1, dp(34)))
        val scrollContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        scrollContent.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
            text = "Modalità sveglia"; setPadding(0, dp(3), 0, dp(5))
        })
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val mode = AlarmPreferences.mode(this)
        val notificationOn = AlarmPreferences.notificationsEnabled(this)
        val cell = if (compact()) 52 else 56
        val rowGap = if (compact()) 7 else 9
        fun addGridRow(left: ImageButton, right: ImageButton) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            row.addView(left, LinearLayout.LayoutParams(dp(cell), dp(cell)))
            row.addView(right, LinearLayout.LayoutParams(dp(cell), dp(cell)).apply { marginStart = dp(18) })
            grid.addView(row, LinearLayout.LayoutParams(-1, dp(cell)).apply { bottomMargin = dp(rowGap) })
        }
        addGridRow(
            alarmIconButton(AppIcon.SOUND, "Solo suono · doppio tocco per suoneria", mode == AlarmPreferences.Mode.SOUND_ONLY) {
                pendingSoundTap?.let { soundTapHandler.removeCallbacks(it) }
                val action = Runnable {
                    AlarmPreferences.setMode(this, AlarmPreferences.Mode.SOUND_ONLY)
                    renderAlarmSettings()
                    pendingSoundTap = null
                }
                if (pendingSoundTap != null) {
                    soundTapHandler.removeCallbacks(action)
                    pendingSoundTap?.let { soundTapHandler.removeCallbacks(it) }
                    pendingSoundTap = null
                    showingRingtoneSettings = true
                    render()
                } else {
                    pendingSoundTap = action
                    soundTapHandler.postDelayed(action, 450L)
                }
            },
            alarmIconButton(AppIcon.SOUND_VIBRATE, "Suono e vibrazione", mode == AlarmPreferences.Mode.SOUND_AND_VIBRATE) {
                AlarmPreferences.setMode(this, AlarmPreferences.Mode.SOUND_AND_VIBRATE); renderAlarmSettings()
            }
        )
        addGridRow(
            alarmIconButton(AppIcon.VIBRATE, "Solo vibrazione", mode == AlarmPreferences.Mode.VIBRATE_ONLY) {
                AlarmPreferences.setMode(this, AlarmPreferences.Mode.VIBRATE_ONLY); renderAlarmSettings()
            },
            alarmIconButton(AppIcon.BELL_OFF, "Silenziosa", mode == AlarmPreferences.Mode.SILENT) {
                AlarmPreferences.setMode(this, AlarmPreferences.Mode.SILENT); renderAlarmSettings()
            }
        )
        addGridRow(
            alarmIconButton(AppIcon.ACTIVITY, "Test e diagnostica", color = Color.rgb(36, 105, 190)) {
                showingAlarmTest = true; showingAlarmSettings = false; render()
            },
            alarmIconButton(
                if (notificationOn) AppIcon.BELL else AppIcon.BELL_OFF,
                if (notificationOn) "Notifiche attive: disattiva" else "Notifiche disattivate: attiva",
                color = if (notificationOn) Color.rgb(205, 48, 58) else Color.rgb(75, 79, 86)
            ) {
                AlarmPreferences.setNotificationsEnabled(this, !AlarmPreferences.notificationsEnabled(this))
                renderAlarmSettings()
            }
        )
        scrollContent.addView(grid, LinearLayout.LayoutParams(-1, -2))
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val notificationStatus = NapReminderScheduler.notificationStatus(this)
        scrollContent.addView(makeText(10f,
            if (notificationOn && notificationStatus == "Notifiche attive") Color.rgb(125, 226, 211) else Color.rgb(181, 202, 207)
        ).apply {
            text = if (!notificationOn) "Notifiche Pisolino disattivate" else notificationStatus
            setPadding(0, dp(1), 0, dp(5))
        })
        if (notificationOn && !notificationsGranted) {
            scrollContent.addView(actionButton("Abilita permesso notifiche") {
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(4) })
        } else if (notificationOn && notificationStatus != "Notifiche attive") {
            scrollContent.addView(actionButton("Impostazioni notifiche") {
                val settingsIntent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                runCatching { startActivity(settingsIntent) }
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(4) })
        }
        val exactGranted = NapReminderScheduler.canScheduleExact(this)
        scrollContent.addView(makeText(10f, Color.rgb(181, 202, 207)).apply {
            text = if (exactGranted) "✓ Sveglie precise autorizzate" else "Avvisi approssimativi · permesso sveglie precise consigliato"
            setPadding(0, dp(4), 0, dp(4))
        })
        if (!exactGranted) {
            scrollContent.addView(actionButton("Abilita sveglie precise") {
                runCatching { startActivity(NapReminderScheduler.exactAlarmSettingsIntent(this@Main)) }
                    .onFailure { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(4) })
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(scrollContent) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(makeRoundButton(AppIcon.BACK, "Indietro", Color.rgb(34, 57, 67), Color.rgb(181, 202, 207)) {
            showingAlarmSettings = false; render()
        }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { topMargin = dp(3); bottomMargin = dp(2) })
        setContentView(root)
    }


    private fun renderRingtoneSettings() {
        val root = baseRoot().apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        root.addView(makeText(15f, Color.WHITE, Typeface.BOLD).apply { text = "♫  Suoneria" },
            LinearLayout.LayoutParams(-1, dp(32)))
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val cursor = RingtoneManager(this).apply { setType(RingtoneManager.TYPE_ALARM) }.cursor
        val entries = mutableListOf<Pair<String, Uri>>()
        val defaultUri = AlarmPreferences.defaultAlarmUri()
        entries += "Predefinita" to defaultUri
        if (cursor != null) {
            val titleColumn = cursor.getColumnIndex("title")
            val uriColumn = cursor.getColumnIndex("uri")
            val idColumn = cursor.getColumnIndex("_id")
            while (cursor.moveToNext()) {
                val title = if (titleColumn >= 0) cursor.getString(titleColumn) else "Suoneria"
                val base = if (uriColumn >= 0) cursor.getString(uriColumn) else null
                val id = if (idColumn >= 0) cursor.getString(idColumn) else null
                if (!base.isNullOrBlank() && !id.isNullOrBlank()) {
                    entries += title to Uri.parse("$base/$id")
                }
            }
            cursor.close()
        }
        val selected = AlarmPreferences.alarmUri(this)
        val selectedTitle = entries.firstOrNull { it.second == selected }?.first ?: "Suoneria personalizzata"
        content.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
            text = "Selezionata: $selectedTitle"; setPadding(0, dp(4), 0, dp(8))
        })
        entries.distinctBy { it.second }.forEach { (title, uri) ->
            content.addView(actionButton(if (uri == selected) "✓  $title" else title) {
                AlarmPreferences.setAlarmUri(this, uri)
                stopPreview()
                renderRingtoneSettings()
            }, LinearLayout.LayoutParams(-1, dp(36)).apply { bottomMargin = dp(4) })
        }
        content.addView(actionButton("▶  Anteprima suoneria") { previewAlarmTone() },
            LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(5); bottomMargin = dp(8) })
        content.addView(makeText(11f, Color.WHITE).apply {
            text = "Volume sveglia · ${(AlarmPreferences.volume(this@Main) * 100).toInt()}%"
        })
        val volume = SeekBar(this).apply {
            max = 100
            progress = (AlarmPreferences.volume(this@Main) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) AlarmPreferences.setVolume(this@Main, progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        content.addView(volume, LinearLayout.LayoutParams(-1, dp(32)))
        content.addView(makeText(11f, Color.WHITE).apply {
            text = "Durata massima · ${AlarmPreferences.durationSeconds(this@Main)} secondi"
            setPadding(0, dp(6), 0, 0)
        })
        val duration = SeekBar(this).apply {
            max = 170
            progress = AlarmPreferences.durationSeconds(this@Main) - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) AlarmPreferences.setDurationSeconds(this@Main, progress + 10)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        content.addView(duration, LinearLayout.LayoutParams(-1, dp(32)))
        content.addView(makeText(9f, Color.rgb(181, 202, 207)).apply {
            text = "La sveglia si arresta automaticamente al termine della durata impostata."
            setPadding(0, dp(3), 0, dp(5))
        })
        root.addView(ScrollView(this).apply { isFillViewport = true; addView(content) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(makeRoundButton(AppIcon.BACK, "Indietro", Color.rgb(34, 57, 67), Color.rgb(181, 202, 207)) {
            stopPreview()
            showingRingtoneSettings = false
            render()
        }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { topMargin = dp(3); bottomMargin = dp(2) })
        setContentView(root)
    }

    private fun previewAlarmTone() {
        stopPreview()
        try {
            val mp = MediaPlayer()
            previewPlayer = mp
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            mp.setDataSource(this, AlarmPreferences.alarmUri(this))
            mp.setVolume(AlarmPreferences.volume(this), AlarmPreferences.volume(this))
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener { stopPreview() }
            mp.setOnErrorListener { _, _, _ -> stopPreview(); true }
            mp.prepareAsync()
        } catch (_: Exception) { stopPreview() }
    }

    private fun stopPreview() {
        runCatching { previewPlayer?.stop() }
        runCatching { previewPlayer?.release() }
        previewPlayer = null
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_RINGTONE && resultCode == RESULT_OK) {
            val uri = data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            AlarmPreferences.setAlarmUri(this, uri)
            renderRingtoneSettings()
        }
    }

    private fun renderAlarmTest() {
        val root = baseRoot().apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        root.addView(makeText(16f, Color.WHITE, Typeface.BOLD).apply {
            text = "Finestre e test sveglia"
        }, LinearLayout.LayoutParams(-1, dp(34)))

        val current = NapReminderScheduler.debugSettings(this)
        val firstPicker = NumberPicker(this).apply {
            minValue = 2; maxValue = 240; value = current.firstWindowMinutes
            wrapSelectorWheel = false
        }
        val secondPicker = NumberPicker(this).apply {
            minValue = maxOf(3, current.firstWindowMinutes + 1); maxValue = 360
            value = current.secondWindowMinutes.coerceAtLeast(minValue)
            wrapSelectorWheel = false
        }
        val leadPicker = NumberPicker(this).apply {
            minValue = 0; maxValue = 30; value = current.reminderLeadMinutes
            wrapSelectorWheel = false
        }
        firstPicker.setOnValueChangedListener { _, _, value ->
            secondPicker.minValue = value + 1
            if (secondPicker.value <= value) secondPicker.value = value + 1
            leadPicker.maxValue = (value - 1).coerceAtLeast(0)
            if (leadPicker.value > leadPicker.maxValue) leadPicker.value = leadPicker.maxValue
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        content.addView(makeText(10f, Color.rgb(181, 202, 207)).apply {
            text = "Impostazioni globali dell'app: dopo ogni STOP le sveglie saranno programmate agli intervalli scelti. I reminder, se attivi, arriveranno in anticipo del tempo indicato."
            setPadding(0, dp(3), 0, dp(6))
        })
        fun pickerRow(label: String, picker: NumberPicker) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(makeText(11f, Color.WHITE).apply {
                    text = label
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(picker, LinearLayout.LayoutParams(dp(82), dp(48)))
            }
            content.addView(row, LinearLayout.LayoutParams(-1, dp(50)))
        }
        pickerRow("Prima finestra · minuti", firstPicker)
        pickerRow("Seconda finestra · minuti", secondPicker)
        pickerRow("Reminder anticipato · minuti", leadPicker)

        content.addView(actionButton("Salva impostazioni per tutta l'app") {
            val ok = NapReminderScheduler.saveDebugSettings(
                this,
                true,
                firstPicker.value,
                secondPicker.value,
                leadPicker.value
            )
            if (!ok) {
                android.widget.Toast.makeText(this, "Valori non validi: controlla finestre e anticipo", android.widget.Toast.LENGTH_LONG).show()
            } else {
                android.widget.Toast.makeText(this, "Impostazioni salvate e applicate", android.widget.Toast.LENGTH_SHORT).show()
            }
            renderAlarmTest()
        }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(5); bottomMargin = dp(4) })

        content.addView(actionButton("Anteprima sveglia a schermo intero · 20 secondi") {
            PisolinoAlarmActivity.launchTest(this)
        }, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(5) })

        content.addView(actionButton("Ripristina valori predefiniti · 1h 30m / 2h") {
            NapReminderScheduler.resetDebugSettings(this)
            renderAlarmTest()
        }, LinearLayout.LayoutParams(-1, dp(38)).apply { bottomMargin = dp(7) })

        content.addView(makeText(11f, Color.WHITE, Typeface.BOLD).apply {
            text = "Diagnostica reale"; setPadding(0, dp(4), 0, dp(3))
        })
        (NapReminderScheduler.diagnosticReport(this) + PisolinoAlarmEngine.diagnostic(this)).forEach { line ->
            content.addView(makeText(9f, Color.rgb(181, 202, 207)).apply {
                text = line
                gravity = Gravity.START
                setPadding(dp(4), dp(3), dp(4), dp(3))
            }, LinearLayout.LayoutParams(-1, -2))
        }
        content.addView(makeText(9f, Color.rgb(181, 202, 207)).apply {
            text = "Per verificare il percorso reale: avvia un pisolino e poi fermalo. Le impostazioni qui sopra valgono anche per il normale utilizzo; l'anteprima resta un test separato."
            gravity = Gravity.START
            setPadding(dp(4), dp(6), dp(4), dp(6))
        })
        content.addView(actionButton("Aggiorna diagnostica") { renderAlarmTest() },
            LinearLayout.LayoutParams(-1, dp(36)).apply { topMargin = dp(5); bottomMargin = dp(5) })

        root.addView(ScrollView(this).apply { isFillViewport = true; addView(content) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(makeRoundButton(AppIcon.BACK, "Indietro", Color.rgb(34, 57, 67), Color.rgb(181, 202, 207)) {
            showingAlarmTest = false
            showingAlarmSettings = true
            render()
        }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { topMargin = dp(3); bottomMargin = dp(2) })
        setContentView(root)
    }

    private fun renderHistory() {
        val root = baseRoot().apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        val state = SleepState.snapshot(this)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        header.addView(makeRoundButton(
            AppIcon.BACK,
            "Indietro",
            Color.rgb(34, 57, 67),
            Color.rgb(181, 202, 207)
        ) { showingHistory = false; editingHistory = false; render() },
            LinearLayout.LayoutParams(dp(32), dp(32)))
        header.addView(makeText(15f, Color.WHITE, Typeface.BOLD).apply {
            text = "Storico"
        }, LinearLayout.LayoutParams(-2, dp(32)).apply {
            marginStart = dp(6)
        })
        root.addView(header, LinearLayout.LayoutParams(-1, dp(36)).apply {
            topMargin = dp(13)
        })

        val total = SleepState.totalSleepInCurrentWindow(state)
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(Color.rgb(22, 42, 51), 12)
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }
        summary.addView(makeText(9f, Color.rgb(181, 202, 207)).apply {
            text = "TOTALE 24H · 07:00–07:00"; letterSpacing = 0.04f
        })
        summary.addView(makeText(if (compact()) 18f else 20f, Color.rgb(125, 226, 211), Typeface.BOLD).apply {
            text = SleepState.formatDuration(total)
        })
        root.addView(summary, LinearLayout.LayoutParams(-1, dp(if (compact()) 48 else 52)).apply {
            topMargin = dp(5); bottomMargin = dp(6)
        })

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val records = state.history
        if (records.isEmpty()) list.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
            text = "Nessun riposino nelle ultime 48 ore"; setPadding(0, dp(18), 0, 0)
        }) else records.forEach { nap ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6)); background = rounded(
                    if (editingHistory) Color.rgb(28, 54, 64) else Color.rgb(22, 42, 51), 12
                )
                if (editingHistory) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { editHistoryRecord(nap) }
                }
            }
            val date = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(nap.end))
            item.addView(makeText(10f, Color.WHITE, Typeface.BOLD).apply {
                text = date; gravity = Gravity.START
            })
            item.addView(makeText(9f, Color.rgb(181, 202, 207)).apply {
                text = "${SleepState.formatClock(nap.start)}–${SleepState.formatClock(nap.end)}  ·  ${SleepState.formatDuration(nap.duration)}"
                gravity = Gravity.START; setPadding(0, dp(2), 0, 0)
            })
            list.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }
        root.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(list)
        }, LinearLayout.LayoutParams(-1, 0, 1f))

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        footer.addView(makeRoundButton(AppIcon.TRASH, "Cancella tutto lo storico",
            Color.rgb(74, 43, 48), Color.rgb(255, 190, 190)) { confirmClearHistory() },
            LinearLayout.LayoutParams(dp(30), dp(30)))
        footer.addView(makeRoundButton(AppIcon.EDIT,
            if (editingHistory) "Esci dalla modifica" else "Modifica orari dello storico",
            if (editingHistory) Color.rgb(37, 91, 77) else Color.rgb(34, 57, 67),
            if (editingHistory) Color.rgb(190, 255, 225) else Color.rgb(181, 202, 207)
        ) { editingHistory = !editingHistory; renderHistory() },
            LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginStart = dp(22) })
        root.addView(footer, LinearLayout.LayoutParams(-1, dp(34)).apply {
            topMargin = dp(3); bottomMargin = dp(2)
        })
        setContentView(root)
    }

    private fun editHistoryRecord(nap: SleepState.NapRecord) {
        val startCalendar = Calendar.getInstance().apply { timeInMillis = nap.start }
        val endCalendar = Calendar.getInstance().apply { timeInMillis = nap.end }
        var startHour = startCalendar.get(Calendar.HOUR_OF_DAY)
        var startMinute = startCalendar.get(Calendar.MINUTE)
        var endHour = endCalendar.get(Calendar.HOUR_OF_DAY)
        var endMinute = endCalendar.get(Calendar.MINUTE)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        content.addView(makeText(14f, Color.WHITE, Typeface.BOLD).apply {
            text = "Modifica riposino"
        })
        content.addView(makeText(10f, Color.rgb(181, 202, 207)).apply {
            text = "Seleziona i nuovi orari, poi conferma."
            setPadding(0, dp(5), 0, dp(8))
        })

        lateinit var startButton: Button
        lateinit var endButton: Button
        startButton = actionButton("Inizio · %02d:%02d".format(startHour, startMinute)) {
            TimePickerDialog(this, { _, hour, minute ->
                startHour = hour; startMinute = minute
                startButton.text = "Inizio · %02d:%02d".format(startHour, startMinute)
            }, startHour, startMinute, true).show()
        }
        endButton = actionButton("Fine · %02d:%02d".format(endHour, endMinute)) {
            TimePickerDialog(this, { _, hour, minute ->
                endHour = hour; endMinute = minute
                endButton.text = "Fine · %02d:%02d".format(endHour, endMinute)
            }, endHour, endMinute, true).show()
        }
        content.addView(startButton, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })
        content.addView(endButton, LinearLayout.LayoutParams(-1, dp(42)))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val dialog = AlertDialog.Builder(this).setView(content).create()
        controls.addView(makeRoundButton(AppIcon.CLOSE, "Annulla modifiche",
            Color.rgb(55, 62, 70), Color.WHITE) { dialog.dismiss() },
            LinearLayout.LayoutParams(dp(44), dp(44)))
        controls.addView(makeRoundButton(AppIcon.CHECK, "Conferma modifica",
            Color.rgb(37, 91, 77), Color.rgb(190, 255, 225)) {
            val newStart = Calendar.getInstance().apply {
                timeInMillis = nap.start
                set(Calendar.HOUR_OF_DAY, startHour)
                set(Calendar.MINUTE, startMinute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val endCal = Calendar.getInstance().apply {
                timeInMillis = nap.end
                set(Calendar.HOUR_OF_DAY, endHour)
                set(Calendar.MINUTE, endMinute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= newStart) add(Calendar.DAY_OF_YEAR, 1)
            }
            val newEnd = endCal.timeInMillis
            val updated = SleepState.NapRecord(newStart, newEnd, (newEnd - newStart).coerceAtLeast(0L))
            if (SleepState.updateHistoryRecord(this, nap, updated)) {
                TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
                dialog.dismiss()
                editingHistory = false
                renderHistory()
            } else {
                dialog.dismiss()
                renderHistory()
            }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(22) })
        content.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        dialog.show()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.rgb(14, 30, 39)))
    }

    private fun confirmClearHistory() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(10), dp(18), dp(8))
        }
        content.addView(makeText(14f, Color.WHITE, Typeface.BOLD).apply {
            text = "Cancellare tutto lo storico?"
        })
        content.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
            text = "Il pisolino in corso non verrà interrotto."
            setPadding(0, dp(7), 0, dp(12))
        })
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val dialog = AlertDialog.Builder(this).setView(content).create()
        controls.addView(makeRoundButton(AppIcon.CLOSE, "Annulla", Color.rgb(55, 62, 70),
            Color.WHITE) { dialog.dismiss() }, LinearLayout.LayoutParams(dp(46), dp(46)))
        controls.addView(makeRoundButton(AppIcon.CHECK, "Conferma cancellazione",
            Color.rgb(37, 91, 77), Color.rgb(190, 255, 225)) {
            SleepState.clearHistory(this)
            TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
            dialog.dismiss()
            renderHistory()
        }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(24) })
        content.addView(controls)
        dialog.show()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.rgb(14, 30, 39)))
    }

    private fun toggleNap() {
        val wasRunning = SleepState.snapshot(this).isRunning
        SleepState.toggle(this)
        TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
        render()
        if (wasRunning) promptExactAlarmPermissionIfNeeded()
    }

    private fun promptExactAlarmPermissionIfNeeded() {
        if (exactPermissionDialogShown || NapReminderScheduler.canScheduleExact(this)) return
        val state = SleepState.snapshot(this)
        if (state.end <= 0L || state.isRunning) return
        exactPermissionDialogShown = true
        AlertDialog.Builder(this)
            .setTitle("Abilita le sveglie precise")
            .setMessage("Gli avvisi restano programmati in modalità approssimativa. Per renderli più puntuali, autorizza «Sveglie e promemoria» nelle impostazioni.")
            .setPositiveButton("Apri impostazioni") { _, _ ->
                runCatching { startActivity(NapReminderScheduler.exactAlarmSettingsIntent(this@Main)) }
            }
            .setNegativeButton("Più tardi", null)
            .show()
    }

    override fun onDestroy() {
        pendingSoundTap?.let { soundTapHandler.removeCallbacks(it) }
        stopPreview()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
        private const val REQUEST_RINGTONE = 1002
    }
}