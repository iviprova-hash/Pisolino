package it.pisolino

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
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
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return

        val prefs = getSharedPreferences("notification_permission", MODE_PRIVATE)
        if (prefs.getBoolean("requested", false)) return
        prefs.edit().putBoolean("requested", true).commit()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    override fun onBackPressed() {
        if (showingHistory) {
            showingHistory = false
            render()
        } else {
            super.onBackPressed()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun compact(): Boolean = resources.configuration.screenWidthDp < 200

    private fun makeText(size: Float, color: Int, style: Int = Typeface.NORMAL): TextView =
        TextView(this).apply {
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", style)
            includeFontPadding = false
            maxLines = 1
        }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun baseRoot(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(8, 17, 25), Color.rgb(14, 30, 39))
        )
    }

    private fun render() {
        if (showingHistory) renderHistory() else renderHome()
    }

    private fun renderHome() {
        val state = SleepState.snapshot(this)
        val small = compact()
        val root = baseRoot()

        val status = makeText(if (small) 16f else 19f, Color.WHITE, Typeface.BOLD).apply {
            text = if (state.isRunning) "Dorme" else "Sveglio"
            setPadding(0, 0, 0, dp(7))
        }
        root.addView(status, LinearLayout.LayoutParams(-1, dp(if (small) 28 else 34)))

        val infoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val moonColumn = infoColumn(
            icon = "☾",
            value = if (state.end == 0L || state.isRunning) "—" else
                "${SleepState.formatClock(state.nextNapEarly)} / ${SleepState.formatClock(state.nextNapLate)}",
            small = small
        )
        val sunColumn = infoColumn(
            icon = "☀",
            value = if (state.end == 0L || state.isRunning) "—" else
                SleepState.formatSince(state.timeSinceLastNap),
            small = small
        )
        infoRow.addView(moonColumn, LinearLayout.LayoutParams(0, -2, 1f))
        infoRow.addView(sunColumn, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(infoRow, LinearLayout.LayoutParams(-1, dp(if (small) 68 else 78)))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val toggle = Button(this).apply {
            text = if (state.isRunning) "■" else "▶"
            textSize = if (small) 17f else 19f
            isAllCaps = false
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.rgb(4, 25, 28))
            background = rounded(Color.rgb(125, 226, 211), 28)
            minHeight = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            contentDescription = if (state.isRunning) "Termina pisolino" else "Avvia pisolino"
            setOnClickListener { toggleNap() }
        }
        val book = Button(this).apply {
            text = "▤"
            textSize = if (small) 22f else 24f
            isAllCaps = false
            includeFontPadding = false
            setTextColor(Color.rgb(181, 202, 207))
            background = rounded(Color.rgb(34, 57, 67), 28)
            minHeight = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
            contentDescription = "Storico riposini"
            setOnClickListener {
                showingHistory = true
                render()
            }
        }
        val buttonSize = if (small) 46 else 52
        controls.addView(toggle, LinearLayout.LayoutParams(dp(buttonSize), dp(buttonSize)).apply {
            marginEnd = dp(12)
        })
        controls.addView(book, LinearLayout.LayoutParams(dp(buttonSize), dp(buttonSize)))
        root.addView(controls, LinearLayout.LayoutParams(-1, dp(buttonSize)).apply {
            topMargin = dp(if (small) 7 else 10)
        })

        setContentView(root)
    }

    private fun infoColumn(icon: String, value: String, small: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(makeText(if (small) 25f else 29f, Color.rgb(125, 226, 211)).apply {
                text = icon
                setPadding(0, 0, 0, dp(4))
            })
            addView(makeText(if (small) 11f else 13f, Color.WHITE, Typeface.NORMAL).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                text = value
            })
        }

    private fun renderHistory() {
        val root = baseRoot().apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val back = Button(this).apply {
            text = "‹"
            textSize = 28f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(34, 57, 67), 24)
            minHeight = 0
            minimumWidth = 0
            setPadding(0, 0, 0, dp(3))
            setOnClickListener {
                showingHistory = false
                render()
            }
        }
        header.addView(back, LinearLayout.LayoutParams(dp(42), dp(42)))
        header.addView(makeText(16f, Color.WHITE, Typeface.BOLD).apply {
            text = "Storico"
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, 0, 0)
        })
        root.addView(header, LinearLayout.LayoutParams(-1, dp(46)))

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val records = SleepState.snapshot(this).history
        if (records.isEmpty()) {
            list.addView(makeText(13f, Color.rgb(181, 202, 207)).apply {
                text = "Nessun riposino"
                setPadding(0, dp(24), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
        } else {
            records.forEach { nap ->
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(9), dp(8), dp(9))
                    background = rounded(Color.rgb(22, 42, 51), 12)
                }
                val date = SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(nap.end))
                item.addView(makeText(12f, Color.WHITE, Typeface.BOLD).apply {
                    text = date
                    gravity = Gravity.START
                })
                item.addView(makeText(11f, Color.rgb(181, 202, 207)).apply {
                    text = "${SleepState.formatClock(nap.start)} – ${SleepState.formatClock(nap.end)}   ·   ${SleepState.formatDuration(nap.duration)}"
                    gravity = Gravity.START
                    setPadding(0, dp(4), 0, 0)
                })
                list.addView(item, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(7)
                })
            }
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(list)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun toggleNap() {
        SleepState.toggle(this)
        TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
        render()
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
    }
}
