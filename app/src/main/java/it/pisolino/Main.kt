package it.pisolino

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.wear.tiles.TileService

class Main : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var headline: TextView
    private lateinit var timer: TextView
    private lateinit var detail: TextView
    private lateinit var action: Button

    private val tick = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val compact = resources.configuration.screenWidthDp < 200
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(if (compact) 9 else 12), dp(if (compact) 7 else 10), dp(if (compact) 9 else 12), dp(if (compact) 7 else 10))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(8, 17, 25), Color.rgb(14, 30, 39))
            )
        }

        val icon = TextView(this).apply {
            text = "☾  zZz"
            textSize = if (compact) 18f else 22f
            setTextColor(Color.rgb(125, 226, 211))
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = false
        }
        headline = makeText(if (compact) 11f else 13f, Color.rgb(181, 202, 207), Typeface.NORMAL).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        timer = makeText(if (compact) 26f else 32f, Color.WHITE, Typeface.BOLD).apply {
            letterSpacing = -0.03f
            setPadding(0, dp(3), 0, dp(3))
            maxLines = 1
            includeFontPadding = false
        }
        detail = makeText(if (compact) 9f else 11f, Color.rgb(142, 169, 178), Typeface.NORMAL).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        action = Button(this).apply {
            textSize = if (compact) 12f else 14f
            maxLines = 1
            includeFontPadding = false
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.rgb(4, 25, 28))
            background = rounded(Color.rgb(125, 226, 211), dp(28))
            minHeight = dp(if (compact) 40 else 44)
            minimumWidth = 0
            setPadding(dp(7), 0, dp(7), 0)
            contentDescription = "Avvia o termina il pisolino"
            setOnClickListener { toggleNap() }
        }

        root.addView(icon, centered())
        root.addView(headline, centered(dp(if (compact) 4 else 8)))
        root.addView(timer, centered(dp(2)))
        val buttonWidth = (resources.configuration.screenWidthDp * if (compact) 0.70f else 0.72f).toInt().coerceIn(108, 168)
        root.addView(action, LinearLayout.LayoutParams(dp(buttonWidth), dp(if (compact) 42 else 46)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(if (compact) 5 else 8)
        })
        root.addView(detail, centered(dp(if (compact) 4 else 8)))
        setContentView(root)
    }

    private fun makeText(size: Float, color: Int, style: Int) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif", style)
        includeFontPadding = false
    }

    private fun centered(top: Int = 0) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = top }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun toggleNap() {
        SleepState.toggle(this)
        TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
        render()
    }

    private fun render() {
        val state = SleepState.snapshot(this)
        headline.text = state.headline
        timer.text = if (state.start == 0L && state.end == 0L) "--:--" else SleepState.format(state.elapsed)
        action.text = if (state.isRunning) "■  TERMINA" else "▶  INIZIA"
        detail.text = when {
            state.isRunning -> "Il conteggio continua anche a schermo spento"
            state.end != 0L -> "Ultimo pisolino: ${SleepState.format(state.lastDuration)}"
            else -> "Un piccolo riposo, un grande reset"
        }
    }
}
