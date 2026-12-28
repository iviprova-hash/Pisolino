package it.pisolino

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import androidx.wear.tiles.TileService

/**
 * Lightweight, isolated editor launched directly from the Tile.
 * A separate task affinity means closing it returns to the Tile host,
 * rather than exposing the main application underneath.
 */
class DiaperEditorActivity : Activity() {
    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 17, 25)
        window.navigationBarColor = Color.rgb(8, 17, 25)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        window.setWindowAnimations(0)

        val snapshot = SleepState.snapshot(this)
        val elapsed = if (snapshot.diaperLast > 0L) {
            (snapshot.now - snapshot.diaperLast).coerceAtLeast(0L)
        } else 0L
        val totalMinutes = elapsed / 60_000L
        val initialHours = (totalMinutes / 60L).coerceAtMost(72L).toInt()
        val initialMinutes = (totalMinutes % 60L).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.rgb(14, 30, 39))
                cornerRadius = dp(24).toFloat()
            }
        }
        root.addView(TextView(this).apply {
            text = "Ultimo cambio"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, dp(30)))
        root.addView(TextView(this).apply {
            text = "Modifica il tempo trascorso"
            textSize = 11f
            setTextColor(Color.rgb(181, 202, 207))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, dp(26)))

        val pickers = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val hourPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 72
            value = initialHours
            wrapSelectorWheel = false
            contentDescription = "Ore trascorse"
        }
        val minutePicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 59
            value = initialMinutes
            wrapSelectorWheel = true
            contentDescription = "Minuti trascorsi"
        }
        pickers.addView(hourPicker, LinearLayout.LayoutParams(dp(82), dp(112)))
        pickers.addView(TextView(this).apply {
            text = "h"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(18), dp(112)))
        pickers.addView(minutePicker, LinearLayout.LayoutParams(dp(82), dp(112)))
        pickers.addView(TextView(this).apply {
            text = "min"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(28), dp(112)))
        root.addView(pickers)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actions.addView(actionButton("×", Color.rgb(55, 62, 70), Color.WHITE) {
            finish()
        }, LinearLayout.LayoutParams(dp(46), dp(46)))
        actions.addView(actionButton("✓", Color.rgb(37, 91, 77), Color.rgb(190, 255, 225)) {
            val elapsedMs = (hourPicker.value * 60L + minutePicker.value) * 60_000L
            SleepState.setDiaperElapsed(this, elapsedMs)
            TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
            finish()
        }, LinearLayout.LayoutParams(dp(46), dp(46)).apply {
            marginStart = dp(26)
        })
        root.addView(actions, LinearLayout.LayoutParams(-1, dp(52)).apply {
            topMargin = dp(5)
        })

        setContentView(root)
    }

    private fun actionButton(symbol: String, backgroundColor: Int, foregroundColor: Int, action: () -> Unit): View =
        TextView(this).apply {
            text = symbol
            textSize = 25f
            setTextColor(foregroundColor)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(backgroundColor)
            }
            setOnClickListener { action() }
            contentDescription = if (symbol == "×") "Annulla modifica" else "Conferma modifica"
        }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        finish()
    }
}
