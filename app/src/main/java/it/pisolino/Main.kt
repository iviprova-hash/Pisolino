package it.pisolino

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.wear.tiles.TileService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Main : Activity() {
    private var showingHistory = false
    private var showingAlarmSettings = false
    private var previewRingtone: Ringtone? = null
    private var exactPermissionDialogShown = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        requestNotificationPermissionIfNeeded()
        render()
    }

    override fun onResume() {
        super.onResume()
        NapReminderScheduler.restore(this)
        render()
        promptExactAlarmPermissionIfNeeded()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("notification_permission", MODE_PRIVATE)
        if (prefs.getBoolean("requested", false)) return
        prefs.edit().putBoolean("requested", true).commit()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    override fun onBackPressed() {
        when {
            showingAlarmSettings -> { showingAlarmSettings = false; stopPreview(); render() }
            showingHistory -> { showingHistory = false; render() }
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
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(8, 17, 25), Color.rgb(14, 30, 39)))
    }

    private fun render() {
        when {
            showingHistory -> renderHistory()
            showingAlarmSettings -> renderAlarmSettings()
            else -> renderHome()
        }
    }

    private fun makeRoundButton(symbol: String, description: String, color: Int, textColor: Int, action: () -> Unit): Button =
        Button(this).apply {
            text = symbol; textSize = 23f; isAllCaps = false; includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textColor); background = rounded(color, 40)
            minHeight = 0; minimumHeight = 0; minimumWidth = 0; setPadding(0, 0, 0, 0)
            contentDescription = description; setOnClickListener { action() }
        }

    private fun renderHome() {
        val state = SleepState.snapshot(this)
        val small = compact()
        val root = baseRoot()
        root.addView(makeText(if (small) 16f else 19f, Color.WHITE, Typeface.BOLD).apply {
            text = if (state.isRunning) "Dorme" else "Sveglio"
            setPadding(0, 0, 0, dp(7))
        }, LinearLayout.LayoutParams(-1, dp(if (small) 28 else 34)))

        val infoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        infoRow.addView(infoColumn("☾", if (state.end == 0L || state.isRunning) "—" else
            "${SleepState.formatClock(state.nextNapEarly)} / ${SleepState.formatClock(state.nextNapLate)}", small),
            LinearLayout.LayoutParams(0, -2, 1f))
        infoRow.addView(infoColumn("☀", if (state.end == 0L || state.isRunning) "—" else
            SleepState.formatSince(state.timeSinceLastNap), small), LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(infoRow, LinearLayout.LayoutParams(-1, dp(if (small) 68 else 78)))

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val size = if (small) 43 else 49
        val gap = if (small) 7 else 10
        val buttons = listOf(
            makeRoundButton(if (state.isRunning) "■" else "▶", if (state.isRunning) "Termina pisolino" else "Avvia pisolino",
                Color.rgb(125, 226, 211), Color.rgb(4, 25, 28)) { toggleNap() },
            makeRoundButton("▤", "Storico riposini", Color.rgb(34, 57, 67), Color.rgb(181, 202, 207)) {
                showingHistory = true; render()
            },
            makeRoundButton("♫", "Impostazioni suonerie", Color.rgb(34, 57, 67), Color.rgb(181, 202, 207)) {
                showingAlarmSettings = true; render()
            }
        )
        buttons.forEachIndexed { index, button ->
            controls.addView(button, LinearLayout.LayoutParams(dp(size), dp(size)).apply {
                if (index < buttons.lastIndex) marginEnd = dp(gap)
            })
        }
        root.addView(controls, LinearLayout.LayoutParams(-1, dp(size)).apply { topMargin = dp(if (small) 7 else 10) })
        setContentView(root)
    }

    private fun infoColumn(icon: String, value: String, small: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(makeText(if (small) 25f else 29f, Color.rgb(125, 226, 211)).apply {
                text = icon; setPadding(0, 0, 0, dp(4))
            })
            addView(makeText(if (small) 11f else 13f, Color.WHITE).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text = value
            })
        }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label; textSize = 12f; isAllCaps = false; setTextColor(Color.WHITE)
            background = rounded(Color.rgb(34, 57, 67), 18); minHeight = dp(42)
            setOnClickListener { action() }
        }

    private fun renderAlarmSettings() {
        stopPreview()
        val root = baseRoot().apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        root.addView(makeText(16f, Color.WHITE, Typeface.BOLD).apply { text = "♫  Sveglia" },
            LinearLayout.LayoutParams(-1, dp(34)))
        val scrollContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        scrollContent.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
            text = "Modalità avviso"; setPadding(0, dp(5), 0, dp(4))
        })
        AlarmPreferences.Mode.values().forEach { mode ->
            val selected = AlarmPreferences.mode(this) == mode
            scrollContent.addView(actionButton((if (selected) "✓  " else "") + mode.label) {
                AlarmPreferences.setMode(this, mode); renderAlarmSettings()
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(5) })
        }
        scrollContent.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
            text = "Suoneria: ${AlarmPreferences.selectedName(this@Main)}"
            setPadding(0, dp(8), 0, dp(5))
        })
        scrollContent.addView(actionButton("Scegli suono Galaxy Watch") { pickSystemRingtone() },
            LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })
        scrollContent.addView(actionButton("Importa suoneria personale") { pickCustomRingtone() },
            LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })
        scrollContent.addView(actionButton("▶  Ascolta anteprima") { previewSelectedSound() },
            LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })
        scrollContent.addView(actionButton("■  Ferma anteprima") { stopPreview() },
            LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })

        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        scrollContent.addView(makeText(11f, if (notificationsGranted) Color.rgb(125, 226, 211) else Color.rgb(255, 190, 120)).apply {
            text = if (notificationsGranted) "✓ Notifiche autorizzate" else "Permesso notifiche necessario"
            setPadding(0, dp(8), 0, dp(5))
        })
        if (!notificationsGranted) {
            scrollContent.addView(actionButton("Abilita notifiche") {
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            }, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })
        }

        val exactGranted = NapReminderScheduler.canScheduleExact(this)
        scrollContent.addView(makeText(11f, if (exactGranted) Color.rgb(125, 226, 211) else Color.rgb(255, 190, 120)).apply {
            text = if (exactGranted) "✓ Sveglie esatte autorizzate" else "Permesso sveglie e promemoria necessario"
            setPadding(0, dp(8), 0, dp(5))
        })
        if (!exactGranted) {
            scrollContent.addView(actionButton("Concedi permesso sveglie") {
                runCatching { startActivity(NapReminderScheduler.exactAlarmSettingsIntent(this@Main)) }
                    .onFailure { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
            }, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(5) })
        }
        scrollContent.addView(actionButton("‹  Indietro") { showingAlarmSettings = false; stopPreview(); render() },
            LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(5) })

        val scroll = ScrollView(this).apply { isFillViewport = true; addView(scrollContent) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun pickSystemRingtone() {
        val ringtoneManager = RingtoneManager(this).apply {
            setType(RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_NOTIFICATION)
        }
        val cursor = ringtoneManager.cursor
        val choices = mutableListOf<Pair<String, Uri>>()
        try {
            while (cursor.moveToNext()) {
                val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX) ?: "Suoneria"
                ringtoneManager.getRingtoneUri(cursor.position)?.let { choices.add(title to it) }
            }
        } finally { cursor.close() }
        if (choices.isEmpty()) {
            AlarmPreferences.setSystemUri(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            renderAlarmSettings()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Suoni disponibili")
            .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
                AlarmPreferences.setSystemUri(this, choices[which].second)
                renderAlarmSettings()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }
    private fun pickCustomRingtone() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_CUSTOM_RINGTONE)
    }

    @Deprecated("Legacy activity result used for broad Wear OS compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        when (requestCode) {
            REQUEST_SYSTEM_RINGTONE -> {
                val picked = data.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                if (picked != null) AlarmPreferences.setSystemUri(this, picked)
            }
            REQUEST_CUSTOM_RINGTONE -> {
                runCatching {
                    val displayName = displayName(uri)
                    val mime = contentResolver.getType(uri) ?: "audio/mpeg"
                    val values = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, "Pisolino_${System.currentTimeMillis()}_${displayName}")
                        put(MediaStore.Audio.Media.MIME_TYPE, mime)
                        put(MediaStore.Audio.Media.RELATIVE_PATH, "Alarms/Pisolino")
                        put(MediaStore.Audio.Media.IS_ALARM, 1)
                        put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
                        put(MediaStore.Audio.Media.IS_RINGTONE, 1)
                    }
                    val mediaUri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                        ?: error("Impossibile importare la suoneria")
                    try {
                        contentResolver.openInputStream(uri).use { input ->
                            requireNotNull(input) { "File audio non leggibile" }
                            contentResolver.openOutputStream(mediaUri).use { output ->
                                requireNotNull(output) { "Destinazione audio non disponibile" }
                                input.copyTo(output)
                            }
                        }
                        AlarmPreferences.setCustom(this, mediaUri, displayName)
                    } catch (error: Exception) {
                        contentResolver.delete(mediaUri, null, null)
                        throw error
                    }
                }.onFailure {
                    AlertDialog.Builder(this).setMessage("Non è stato possibile importare il file audio.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }
        renderAlarmSettings()
    }

    private fun displayName(uri: Uri): String {
        var name = "Suoneria personalizzata"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        return name
    }

    private fun previewSelectedSound() {
        stopPreview()
        val uri = AlarmPreferences.selectedUri(this) ?: return
        previewRingtone = RingtoneManager.getRingtone(this, uri)
        previewRingtone?.play()
    }

    private fun stopPreview() {
        runCatching { previewRingtone?.stop() }
        previewRingtone = null
    }

    private fun renderHistory() {
        val root = baseRoot().apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        root.addView(actionButton("‹  Storico") { showingHistory = false; render() },
            LinearLayout.LayoutParams(-1, dp(42)))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val records = SleepState.snapshot(this).history
        if (records.isEmpty()) list.addView(makeText(13f, Color.rgb(181, 202, 207)).apply {
            text = "Nessun riposino"; setPadding(0, dp(24), 0, 0)
        }) else records.forEach { nap ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(9), dp(8), dp(9)); background = rounded(Color.rgb(22, 42, 51), 12)
            }
            val date = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(nap.end))
            item.addView(makeText(12f, Color.WHITE, Typeface.BOLD).apply { text = date; gravity = Gravity.START })
            item.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
                text = "${SleepState.formatClock(nap.start)} – ${SleepState.formatClock(nap.end)}   ·   ${SleepState.formatDuration(nap.duration)}"
                gravity = Gravity.START; setPadding(0, dp(4), 0, 0)
            })
            list.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
        root.addView(ScrollView(this).apply { isFillViewport = true; addView(list) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun toggleNap() {
        val wasRunning = SleepState.snapshot(this).isRunning
        SleepState.toggle(this)
        TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
        render()
        if (wasRunning) promptExactAlarmPermissionIfNeeded(force = true)
    }

    private fun promptExactAlarmPermissionIfNeeded(force: Boolean = false) {
        if (exactPermissionDialogShown || NapReminderScheduler.canScheduleExact(this)) return
        val state = SleepState.snapshot(this)
        if (state.end <= 0L || state.isRunning) return
        exactPermissionDialogShown = true
        AlertDialog.Builder(this)
            .setTitle("Abilita le sveglie precise")
            .setMessage("Per ricevere gli avvisi di Pisolino all'orario previsto, autorizza «Sveglie e promemoria» nelle impostazioni.")
            .setPositiveButton("Apri impostazioni") { _, _ ->
                runCatching { startActivity(NapReminderScheduler.exactAlarmSettingsIntent()) }
            }
            .setNegativeButton("Più tardi", null)
            .show()
    }

    override fun onDestroy() {
        stopPreview()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
        private const val REQUEST_SYSTEM_RINGTONE = 1002
        private const val REQUEST_CUSTOM_RINGTONE = 1003
    }
}