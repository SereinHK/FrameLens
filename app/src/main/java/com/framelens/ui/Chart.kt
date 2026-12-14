package com.framelens.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs

/**
 * Line chart drawn on a Compose Canvas.
 *
 * The scaling rules are the interesting part, and they were arrived at by getting
 * them wrong first:
 *
 *  - Percentages are zero-based, everything else is not. Utilisation has a
 *    meaningful zero; temperature does not, and forcing a zero baseline on a
 *    35-45 degree curve flattens it into a band and hides the trend.
 *  - Frame times are zero-based too, because a negative frame time is impossible
 *    and scaling from the observed minimum produced axis labels like
 *    48 / 38 / 27 / 17 / 6.1 that mean nothing to a reader.
 *  - The target budget is drawn as a dashed guide. Without it the curve has no
 *    scale to be judged against, and "is this good" is the whole question.
 */
class ChartSeries(val values: List<Double>, val color: Color, val label: String)

@Composable
fun LineChart(
    series: List<ChartSeries>,
    modifier: Modifier = Modifier,
    reference: Double = Double.NaN,
    zeroBased: Boolean = false,
    axisColor: Color = Color(0xFF8A8A8E),
    gridColor: Color = Color(0x1A000000)
) {
    val labelPaint = rememberAxisPaint(axisColor)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(200.dp)
    ) {
        val count = series.maxOfOrNull { it.values.size } ?: 0
        if (count < 2) return@Canvas

        var top = -Double.MAX_VALUE
        var bottom = Double.MAX_VALUE
        for (s in series) {
            for (v in s.values) {
                if (v > top) top = v
                if (v < bottom) bottom = v
            }
        }
        if (top <= -Double.MAX_VALUE) return@Canvas

        val padL = 46.dp.toPx()
        val padR = 8.dp.toPx()
        val padT = 8.dp.toPx()
        val padB = 8.dp.toPx()
        val plotW = size.width - padL - padR
        val plotH = size.height - padT - padB
        if (plotW <= 0f || plotH <= 0f) return@Canvas

        // The reference line is part of the plot, so it is folded into the range
        // before the axis is scaled. Leaving it out put the target line off the top
        // of the chart on a run that beat its target - which is exactly when the
        // line is most worth seeing.
        var axisTop = top
        var axisBottom = bottom
        if (!reference.isNaN()) {
            if (reference > axisTop) axisTop = reference
            if (reference < axisBottom) axisBottom = reference
        }

        val lo: Double
        val hi: Double
        if (zeroBased) {
            lo = 0.0
            hi = (axisTop.coerceAtLeast(1.0)) * 1.08
        } else {
            val span =
                if (axisTop - axisBottom <= 0.0) abs(axisTop) * 0.1 + 1.0 else axisTop - axisBottom
            lo = (axisBottom - span * 0.15).coerceAtLeast(0.0)
            hi = axisTop + span * 0.12
        }
        val range = if (hi - lo <= 0.0) 1.0 else hi - lo

        fun yAt(v: Double): Float =
            (padT + plotH * (1.0 - ((v - lo) / range).coerceIn(0.0, 1.0))).toFloat()

        // Grid and value labels.
        for (i in 0..4) {
            val v = lo + range * i / 4.0
            val y = yAt(v)
            drawLine(
                color = gridColor,
                start = Offset(padL, y),
                end = Offset(padL + plotW, y),
                strokeWidth = 1f
            )
            val text = axisLabel(v)
            drawContext.canvas.nativeCanvas.drawText(
                text,
                padL - 6.dp.toPx() - labelPaint.measureText(text),
                y + labelPaint.textSize / 3f,
                labelPaint
            )
        }

        if (!reference.isNaN() && reference in lo..hi) {
            val y = yAt(reference)
            drawLine(
                color = Color(0xFF34C759),
                start = Offset(padL, y),
                end = Offset(padL + plotW, y),
                strokeWidth = 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
            )
        }

        for (s in series) {
            if (s.values.size < 2) continue
            val path = Path()
            val n = s.values.size
            for (i in 0 until n) {
                val x = padL + plotW * i / (n - 1).toFloat()
                val y = yAt(s.values[i])
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color = s.color, style = Stroke(width = 2.2f))
        }
    }
}

private fun axisLabel(v: Double): String = when {
    abs(v) >= 1_000_000 -> String.format(Locale.US, "%.1fM", v / 1_000_000.0)
    abs(v) >= 1000 -> String.format(Locale.US, "%.1fk", v / 1000.0)
    abs(v) >= 10 -> String.format(Locale.US, "%.0f", v)
    else -> String.format(Locale.US, "%.1f", v)
}

/**
 * Two series on one plot, each with its own vertical scale.
 *
 * The left axis carries temperature with fixed bounds and the right axis carries
 * frame rate fitted to the data. Fixed temperature bounds are the point: a session
 * that peaked at 55 degrees and one that peaked at 68 should not both fill their
 * chart, or the comparison the chart exists to support becomes impossible.
 *
 * Both series share the same horizontal grid, which is what makes the correlation
 * readable - a drop in the rate sits directly above the temperature crossing.
 */
@Composable
fun DualLineChart(
    fpsValues: List<Double>,
    tempValues: List<Double>,
    fpsReference: Double,
    tempLo: Double,
    tempHi: Double,
    modifier: Modifier = Modifier,
    markers: List<Float> = emptyList(),
    totalSeconds: Double = 0.0,
    fpsColor: Color = Color(0xFF0E9F6E),
    tempColor: Color = Color(0xFFFF7E00),
    markerColor: Color = Color(0xFF7B4BC4),
    axisColor: Color = Color(0xFF8A8A8E),
    gridColor: Color = Color(0x1A000000)
) {
    val labelPaint = rememberAxisPaint(axisColor)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(220.dp)
    ) {
        val n = minOf(fpsValues.size, tempValues.size)
        if (n < 2) return@Canvas

        val padL = 62f
        val padR = 62f
        val padT = 14f
        val padB = 16f
        val plotW = size.width - padL - padR
        val plotH = size.height - padT - padB
        if (plotW <= 0f || plotH <= 0f) return@Canvas

        // Event markers, drawn before the curves so both stay legible on top. A
        // full-height rule is the only honest way to mark an instant on a time
        // axis; a dot would have to sit on one of the two series and imply a
        // relationship with that one specifically.
        for ((i, m) in markers.withIndex()) {
            val mx = padL + plotW * m.coerceIn(0f, 1f)
            drawLine(
                color = markerColor,
                start = Offset(mx, padT),
                end = Offset(mx, padT + plotH),
                strokeWidth = 1.6f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 3f))
            )
            // Elapsed minutes, so a mark can be matched against the per-minute table
            // further down the report without counting pixels.
            if (totalSeconds > 0) {
                drawContext.canvas.nativeCanvas.drawText(
                    String.format(Locale.US, "%.1f'", m * totalSeconds / 60.0),
                    mx + 2f,
                    padT + 9f,
                    labelPaint
                )
            }
        }

        // Frame-rate axis: fitted to the data, never zero-based. A 120 fps run from
        // a zero base sits flat against the ceiling and its dips vanish.
        var fpsMax = fpsReference.takeIf { !it.isNaN() } ?: 0.0
        var fpsMin = Double.MAX_VALUE
        for (v in fpsValues) {
            if (v > fpsMax) fpsMax = v
            if (v < fpsMin) fpsMin = v
        }
        if (fpsMin == Double.MAX_VALUE) fpsMin = 0.0
        val fpsSpan = if (fpsMax - fpsMin <= 0.0) abs(fpsMax) * 0.1 + 1.0 else fpsMax - fpsMin
        val fpsLo = (fpsMin - fpsSpan * 0.15).coerceAtLeast(0.0)
        val fpsHi = fpsMax + fpsSpan * 0.12

        fun yFps(v: Double): Float =
            (padT + plotH * (1.0 - ((v - fpsLo) / (fpsHi - fpsLo)).coerceIn(0.0, 1.0))).toFloat()

        // Temperature axis: fixed bounds, supplied by the caller.
        val tSpan = (tempHi - tempLo).coerceAtLeast(1.0)
        fun yTemp(v: Double): Float =
            (padT + plotH * (1.0 - ((v - tempLo) / tSpan).coerceIn(0.0, 1.0))).toFloat()

        // Share the horizontal grid; label the left side with temperature and the
        // right side with frame rate so each curve can be read off its own scale.
        for (i in 0..4) {
            val y = padT + plotH * i / 4f
            drawLine(gridColor, Offset(padL, y), Offset(padL + plotW, y), strokeWidth = 1f)

            val t = tempHi - tSpan * i / 4.0
            drawContext.canvas.nativeCanvas.drawText(
                String.format(Locale.US, "%.0f°", t),
                6f, y + 9f, labelPaint
            )
            val fv = fpsHi - (fpsHi - fpsLo) * i / 4.0
            drawContext.canvas.nativeCanvas.drawText(
                String.format(Locale.US, "%.0f", fv),
                padL + plotW + 8f, y + 9f, labelPaint
            )
        }

        // The target line belongs to the frame-rate axis.
        if (!fpsReference.isNaN() && fpsReference in fpsLo..fpsHi) {
            val y = yFps(fpsReference)
            drawLine(
                color = Color(0xFF34C759),
                start = Offset(padL, y),
                end = Offset(padL + plotW, y),
                strokeWidth = 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
            )
        }

        // Temperature first so the frame-rate curve reads as the foreground: the
        // question being asked is what the rate did, with temperature as context.
        val tPath = Path()
        for (i in 0 until n) {
            val x = padL + plotW * i / (n - 1).toFloat()
            val y = yTemp(tempValues[i])
            if (i == 0) tPath.moveTo(x, y) else tPath.lineTo(x, y)
        }
        drawPath(tPath, color = tempColor, style = Stroke(width = 2.4f))

        val fPath = Path()
        for (i in 0 until n) {
            val x = padL + plotW * i / (n - 1).toFloat()
            val y = yFps(fpsValues[i])
            if (i == 0) fPath.moveTo(x, y) else fPath.lineTo(x, y)
        }
        drawPath(fPath, color = fpsColor, style = Stroke(width = 2.2f))
    }
}

@Composable
private fun rememberAxisPaint(color: Color) = remember(color) {
    android.graphics.Paint().apply {
        isAntiAlias = true
        textSize = 26f
        this.color = color.toArgb()
    }
}
