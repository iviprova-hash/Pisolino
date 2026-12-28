package it.pisolino

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.NumberPicker
import android.widget.TextView
import androidx.wear.tiles.TileService

/**
 * Compact editor launched directly by the Tile's LaunchAction.
 * It avoids re-entering TileService.onTileRequest just to open this screen.
 */
class DiaperEditorActivity : Activity() {
    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 17, 25)
        window.navigationBarColor = Color.rgb(8, 17, 25)
        window.setBackgroundDrawableResource(android.R.color.black)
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
            setPadding(dp(3), dp(3), dp(3), dp(3))
            setBackgroundColor(Color.rgb(8, 17, 25))
            clipChildren = false
            clipToPadding = false
        }

        root.addView(TextView(this).apply {
            text = "Ultimo cambio"
            textSize = 15f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }, LinearLayout.LayoutParams(-1, dp(18)))

        root.addView(TextView(this).apply {
            text = "Tempo trascorso"
            textSize = 10f
            setTextColor(Color.rgb(181, 202, 207))
            gravity = Gravity.CENTER
            includeFontPadding = false
        }, LinearLayout.LayoutParams(-1, dp(14)))

        val pickers = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
        }
        val hourPicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 72
            value = initialHours
            wrapSelectorWheel = false
            contentDescription = "Ore trascorse"
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
            setOnLongClickListener { false }
        }
        val minutePicker = NumberPicker(this).apply {
            minValue = 0
            maxValue = 59
            value = initialMinutes
            wrapSelectorWheel = true
            contentDescription = "Minuti trascorsi"
            descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        }
        pickers.addView(hourPicker, LinearLayout.LayoutParams(dp(48), dp(68)))
        pickers.addView(TextView(this).apply {
            text = "h"
            textSize = 11f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }, LinearLayout.LayoutParams(dp(10), dp(68)))
        val minutePickerFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        minutePickerFrame.addView(minutePicker, FrameLayout.LayoutParams(dp(74), dp(68), Gravity.CENTER))
        minutePickerFrame.addView(TextView(this).apply {
            text = "min"
            textSize = 10f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setBackgroundColor(Color.rgb(8, 17, 25))
        }, FrameLayout.LayoutParams(dp(18), dp(24), Gravity.END or Gravity.CENTER_VERTICAL))
        pickers.addView(minutePickerFrame, LinearLayout.LayoutParams(dp(74), dp(68)))
        root.addView(pickers, LinearLayout.LayoutParams(-2, dp(68)).apply {
            topMargin = dp(1)
            bottomMargin = dp(1)
        })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actions.addView(actionButton("×", Color.rgb(55, 62, 70), Color.WHITE) {
            finish()
        }, LinearLayout.LayoutParams(dp(34), dp(34)))
        actions.addView(actionButton("✓", Color.rgb(37, 91, 77), Color.rgb(190, 255, 225)) {
            val elapsedMs = (hourPicker.value * 60L + minutePicker.value) * 60_000L
            SleepState.setDiaperElapsed(this, elapsedMs)
            TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
            finish()
        }, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            marginStart = dp(16)
        })
        root.addView(actions, LinearLayout.LayoutParams(-1, dp(36)).apply {
            topMargin = dp(2)
        })

        setContentView(root)
    }

    private fun actionButton(
        symbol: String,
        backgroundColor: Int,
        foregroundColor: Int,
        action: () -> Unit
    ): View =
        TextView(this).apply {
            text = symbol
            textSize = 20f
            setTextColor(foregroundColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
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
