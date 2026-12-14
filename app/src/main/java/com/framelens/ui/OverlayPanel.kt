package com.framelens.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The floating readout, built from plain Android views.
 *
 * This deliberately does NOT use Compose. The Compose version logged correct values
 * and wrote correct sessions while the panel never repainted a pixel: a
 * TYPE_APPLICATION_OVERLAY window has no Activity behind it, so nothing drives a
 * frame clock for the composition. Views have always updated correctly here.
 *
 * ## Why it is this small
 *
 * The overlay sits on top of a game the user is trying to play, so its default state
 * is one number and a status dot in a single-line pill. An earlier version showed six
 * lines at 170x200dp - roughly a quarter of the screen - on the theory that more data
 * is better. It is not. Everything except the rate is detail the user reads when they
 * are NOT playing, and the panel's job during play is to be glanceable and then get
 * out of the way.
 *
 * The full reading is one tap away rather than removed, because the alternative -
 * switching to the app to read it - stops the game rendering, which stops the
 * measurement.
 *
 * ## Light, not dark
 *
 * A dark translucent pill was tried first, on the reasoning that it recedes over game
 * content. In use it was the opposite: on bright scenes - snow, sky, a lit menu - the
 * numerals washed out and the panel could not be read at a glance, which defeats the
 * only thing it is for. A light panel keeps its contrast against bright content, and
 * the colour-coded digit still carries the verdict at a glance.
 */
class OverlayPanel(private val ctx: Context) {

    companion object {
        /**
         * Fixed width, in dp, of the collapsed pill.
         *
         * Fixed rather than wrap-content for two reasons: the readout should not
         * resize as its numbers change length, and a known panel size makes the
         * control's screen rectangle computable. That second point matters because
         * the system repositions a wrap-content overlay window after adding it, so
         * the layout params do not describe where the content ends up.
         */
        const val PANEL_WIDTH_DP = 104

        /**
         * Width once expanded, in dp.
         *
         * Wider than the pill because the detail lines need it. At 104dp the
         * temperature line ("CPU 68° GPU 69° 壳 51°") is 21 characters against roughly
         * 8 that fit, so it wrapped to three rows and the expanded panel read as
         * cramped: the width had been reduced along with the pill without checking
         * what the contents required. 196dp fits every line on one row.
         */
        const val PANEL_EXPANDED_WIDTH_DP = 196

        /** Minimal height: one line of digits plus vertical padding. */
        const val PILL_HEIGHT_DP = 34

        /** Marker strip height when expanded. Full width, so it is easy to hit. */
        const val MARKER_HEIGHT_DP = 26

        /** Expand/collapse handle width, inside the pill. */
        const val CHEVRON_WIDTH_DP = 22

        // Near-opaque white. Slightly transparent so it reads as an overlay rather
        // than as part of the game's own HUD, but opaque enough that the digits keep
        // their contrast over bright scenes - which is where the dark version failed.
        private const val BG = 0xF2FFFFFF.toInt()
        private const val FG = 0xFF1A1A1A.toInt()
        private const val DIM = 0xFF8A8A8E.toInt()
        private const val OK = 0xFF34C759.toInt()
        private const val WARN = 0xFFFF9F0A.toInt()
        private const val BAD = 0xFFFF3B30.toInt()
        private const val IDLE = 0xFF8A8A8E.toInt()
    }

    private val density = ctx.resources.displayMetrics.density

    private fun dp(v: Float): Int = (v * density).toInt()

    /** The window's own layout params, kept so the width can change on expand. */
    private val rootParams = LinearLayout.LayoutParams(
        dp(PANEL_WIDTH_DP.toFloat()),
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    /** Resize the window for the collapsed or expanded state. */
    private fun applyWidth(compact: Boolean) {
        val want = dp(
            (if (compact) PANEL_WIDTH_DP else PANEL_EXPANDED_WIDTH_DP).toFloat()
        )
        if (rootParams.width == want) return
        rootParams.width = want
        root.layoutParams = rootParams
        // Requested explicitly because the panel is not the window root: the overlay
        // window is a container view and this layout sits inside it, so setting the
        // params alone does not schedule a layout pass on the container.
        root.requestLayout()
    }

    val root: LinearLayout

    /** The minimal pill. Its left portion is the start/stop control. */
    val pill: LinearLayout
    private val fpsView: TextView
    val dot: TextView

    /** Expand/collapse handle inside the pill. */
    val chevron: TextView

    /** Everything shown only when expanded. */
    private val detail: LinearLayout

    /** Event-marker strip. Lives inside the detail block. */
    val marker: TextView

    private val frameView: TextView
    private val refreshView: TextView
    private val framesView: TextView

    /**
     * Dropped-frame share.
     *
     * The line that explains "it feels stuttery but says 120": a rate averaged over a
     * second cannot show the individual frames that were held twice as long, and those
     * are what the eye sees.
     */
    private val jankView: TextView
    private val tempsView: TextView

    init {
        root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(BG)
            }
            setPadding(dp(9f), dp(4f), dp(9f), dp(4f))
            layoutParams = rootParams
        }

        pill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(PILL_HEIGHT_DP.toFloat())
            )
        }

        // 17sp is the largest that fits a 104dp pill beside the dot while staying
        // readable at arm's length during play.
        fpsView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(FG)
            text = "--"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        dot = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setTextColor(DIM)
            gravity = Gravity.CENTER
            text = "fps"
            setPadding(dp(3f), 0, dp(4f), 0)
        }

        // Expand handle.
        //
        // A separate region rather than a double-tap on the pill: recognising a
        // double tap means delaying the single-tap action by the double-tap timeout,
        // so starting a capture would lag behind the press. Two explicit regions have
        // no timing ambiguity, and each is large enough to hit without aiming.
        chevron = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(DIM)
            gravity = Gravity.CENTER
            text = "▾"
            val lp = LinearLayout.LayoutParams(dp(CHEVRON_WIDTH_DP.toFloat()), dp(PILL_HEIGHT_DP.toFloat()))
            layoutParams = lp
        }

        pill.addView(fpsView)
        pill.addView(dot)
        pill.addView(chevron)
        root.addView(pill)

        detail = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(2f), 0, 0)
        }

        frameView = detailLine("-- ms")
        refreshView = detailLine("-- Hz")
        framesView = detailLine("0 帧")
        jankView = detailLine("")
        tempsView = detailLine("")
        detail.addView(frameView)
        detail.addView(refreshView)
        detail.addView(framesView)
        detail.addView(jankView)
        detail.addView(tempsView)

        // Event marker. Kept in the expanded block rather than the pill: it is used a
        // handful of times per session, and giving it permanent space would undo the
        // point of the compact default.
        marker = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(FG)
            gravity = Gravity.CENTER
            text = "标记事件"
            background = GradientDrawable().apply {
                cornerRadius = dp(7f).toFloat()
                setColor(0x14000000)
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(MARKER_HEIGHT_DP.toFloat())
            )
            lp.topMargin = dp(5f)
            layoutParams = lp
        }
        detail.addView(marker)
        root.addView(detail)
    }

    private fun detailLine(initial: String): TextView = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setTextColor(DIM)
        text = initial
        // One row each. The expanded width is sized so every line fits, and a line
        // that wraps would make the panel taller than the space it was checked
        // against - better to clip than to grow unexpectedly over a game.
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    /**
     * Push a new reading into the views.
     *
     * @param compact true for the minimal pill, false for the expanded block
     * @param markers how many event markers have been placed this session
     */
    fun update(
        fps: Double,
        frameMs: Double,
        refreshHz: Double,
        frames: Int,
        inWindow: Int,
        capturing: Boolean,
        temps: String,
        compact: Boolean,
        markers: Int,
        jank: Double = 0.0
    ) {
        // One decimal place always, including above 100.
        //
        // A fixed format was tried first - whole numbers at or above 100, one decimal
        // below - on the reasoning that a tenth of a frame is imperceptible at 120Hz.
        // The reasoning was fine and the result was still wrong: the display switched
        // format as the value crossed 100, so the pill flickered between "99.8" and
        // "120" during ordinary play. A readout that changes shape is harder to read at
        // a glance than one that is consistently a character wider, and the main
        // screen's numbers are all one-decimal anyway.
        fpsView.text = when {
            fps > 0 -> String.format(java.util.Locale.US, "%.1f", fps)
            capturing && inWindow == 0 && frames > 0 -> "静止"
            else -> "--"
        }

        // Colour carries the verdict, so the pill needs no caption. The dot doubles
        // as the unit label when idle and as the state when recording - which is what
        // keeps the control one line tall.
        val colour = when {
            fps <= 0 -> IDLE
            refreshHz > 0 && fps >= refreshHz * 0.97 -> OK
            refreshHz > 0 && fps >= refreshHz * 0.85 -> WARN
            else -> BAD
        }
        fpsView.setTextColor(if (fps > 0) colour else DIM)
        dot.text = if (capturing) "●" else "fps"
        dot.setTextColor(if (capturing) colour else DIM)

        frameView.text =
            if (frameMs > 0) String.format(java.util.Locale.US, "%.2f ms", frameMs) else "-- ms"
        // "面板 120 Hz" beside "30.9 fps" reads as a contradiction unless the ratio is
        // spelled out. Both numbers are true - the screen refreshes 120 times a second
        // while the game produces 30 new frames - so each frame is shown four times.
        // Naming that factor turns two confusing numbers into one statement: the screen
        // is not what is limiting the rate here.
        refreshView.text = when {
            refreshHz <= 0 -> "-- Hz"
            fps > 1.0 && refreshHz / fps >= 1.9 ->
                String.format(java.util.Locale.US, "面板 %.0f Hz · 每帧 ×%.0f", refreshHz, refreshHz / fps)
            else -> String.format(java.util.Locale.US, "面板 %.0f Hz", refreshHz)
        }
        framesView.text = "$frames 帧"

        // Colour-coded because the threshold is what matters, not the digits: below
        // about 1% a session looks smooth, and past a few percent the stutter is the
        // dominant impression regardless of what the rate says.
        jankView.text = if (capturing) String.format(java.util.Locale.US, "卡顿 %.2f%%", jank) else ""
        jankView.setTextColor(
            when {
                jank >= 5.0 -> BAD
                jank >= 1.0 -> WARN
                else -> DIM
            }
        )
        jankView.visibility = if (capturing) View.VISIBLE else View.GONE

        tempsView.text = temps
        tempsView.visibility = if (temps.isEmpty()) View.GONE else View.VISIBLE

        marker.text = if (markers > 0) "标记事件（$markers）" else "标记事件"
        chevron.text = if (compact) "▾" else "▴"

        detail.visibility = if (compact) View.GONE else View.VISIBLE
        applyWidth(compact)
    }
}
