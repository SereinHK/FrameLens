package com.framelens

import java.io.File
import java.util.Locale

/**
 * Serialises a [ReportModel.Doc] to a self-contained HTML file.
 *
 * Self-contained on purpose - every style and every chart is inline, with no
 * external assets and no script. That makes the file a single artefact that can
 * be mailed or opened straight from a browser, which is how a report leaves the
 * phone. The on-screen view is [ReportView]; both read the same model, so the two
 * can never disagree about the numbers.
 *
 * Charts are SVG built here rather than drawn by a library: the shapes needed are
 * a polyline and a few labels, and a dependency for that would outweigh the code.
 */
object ReportBuilder {

    // Light, matching the app and the native charts.
    //
    // The export was dark originally, on the reasoning that data reads well against a
    // dark field. That is true in isolation and wrong in context: the app, the overlay
    // and the in-app charts are all light, so the one artefact meant to be shared -
    // opened in a browser, on someone else's machine, possibly printed - was the only
    // dark surface in the product.
    //
    // The greys are slightly blue-tinted rather than neutral, which keeps panels
    // distinguishable from the page without needing a border.
    private const val BG = "#f4f5f7"
    private const val PANEL = "#ffffff"
    private const val FG = "#1a1d24"
    private const val DIM = "#5a6272"
    private const val FAINT = "#8b94a8"
    private const val ACCENT = "#0e9f6e"
    private const val WARN = "#c47f0a"
    private const val BAD = "#c0392b"

    /** Chart grid lines: visible enough to read against, faint enough to ignore. */
    private const val GRID = "#e3e6ec"

    // Series colours, kept in step with the native chart palette so the same session
    // looks the same in both renderings.
    private const val FPS_LINE = "#0e9f6e"
    private const val TEMP_LINE = "#e0720b"
    private const val MARK_LINE = "#7b4bc4"
    private const val TARGET_LINE = "#1a9e4b"

    fun build(doc: ReportModel.Doc): String {
        val sb = StringBuilder(1 shl 16)
        sb.append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n")
        sb.append("<meta charset=\"utf-8\">\n")
        sb.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n")
        sb.append("<title>").append(esc(doc.heading)).append("</title>\n")
        sb.append("<style>").append(css()).append("</style>\n")
        sb.append("</head>\n<body>\n")

        sb.append("<h1>").append(esc(doc.heading)).append("</h1>\n")
        sb.append("<p class=\"sub\">").append(doc.sections.size).append(" 个区块 · 生成于 ")
            .append(esc(doc.generated)).append("</p>\n")

        for (s in doc.sections) {
            sb.append("<h2>").append(esc(s.title)).append("</h2>\n")
            if (s.subtitle.isNotEmpty()) {
                sb.append("<p class=\"sub\">").append(esc(s.subtitle)).append("</p>\n")
            }
            for (b in s.blocks) sb.append(block(b))
        }

        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    fun write(file: File, doc: ReportModel.Doc) {
        file.parentFile?.mkdirs()
        file.writeText(build(doc))
    }

    /** Convenience for callers that hold sessions rather than a model. */
    fun write(file: File, sessions: List<SessionStats.Session>) {
        write(file, ReportModel.build(sessions))
    }

    // ---------------- blocks ----------------

    private fun block(b: ReportModel.Block): String = when (b) {
        is ReportModel.Block.Cards -> cards(b)
        is ReportModel.Block.Chart -> panel(b.caption, chart(b.values, b.reference, b.zeroBased))
        is ReportModel.Block.MultiChart -> panel(b.caption, multiChart(b))
        is ReportModel.Block.DualChart -> panel(b.caption, dualChart(b))
        is ReportModel.Block.Rows -> panel(b.caption, table(b))
        is ReportModel.Block.Note -> "<p class=\"sub\">" + esc(b.text) + "</p>\n"
    }

    private fun panel(caption: String, body: String): String {
        val sb = StringBuilder()
        sb.append("<div class=\"panel\">\n")
        if (caption.isNotEmpty()) sb.append("<div class=\"cap\">").append(esc(caption)).append("</div>\n")
        sb.append(body).append("</div>\n")
        return sb.toString()
    }

    private fun cards(b: ReportModel.Block.Cards): String {
        val sb = StringBuilder("<div class=\"kpis\">\n")
        for (c in b.items) {
            val color = if (c.label == "卡顿率") jankColor(c.value) else null
            sb.append("<div class=\"kpi\"><div class=\"k\">").append(esc(c.label)).append("</div>")
            sb.append("<div class=\"v\"")
            if (color != null) sb.append(" style=\"color:").append(color).append("\"")
            sb.append(">").append(esc(c.value))
            if (c.unit.isNotEmpty()) sb.append("<span class=\"u\">").append(esc(c.unit)).append("</span>")
            sb.append("</div></div>\n")
        }
        sb.append("</div>\n")
        return sb.toString()
    }

    /** "1.23%" -> a colour band, so a bad run reads as bad at a glance. */
    private fun jankColor(value: String): String {
        val p = value.removeSuffix("%").toDoubleOrNull() ?: return FG
        return when {
            p < 1.0 -> ACCENT
            p < 5.0 -> WARN
            else -> BAD
        }
    }

    private fun table(b: ReportModel.Block.Rows): String {
        val sb = StringBuilder("<table>\n<tr>")
        for (h in b.header) sb.append("<th>").append(esc(h)).append("</th>")
        sb.append("</tr>\n")
        for (row in b.rows) {
            sb.append("<tr>")
            for ((i, cell) in row.withIndex()) {
                val cls = if (i == 0) "" else " class=\"mono\""
                sb.append("<td").append(cls).append(">").append(esc(cell)).append("</td>")
            }
            sb.append("</tr>\n")
        }
        sb.append("</table>\n")
        return sb.toString()
    }

    // ---------------- charts ----------------

    private const val W = 1000.0
    private const val H = 220.0
    private const val PAD_L = 52.0
    private const val PAD_R = 14.0
    private const val PAD_T = 12.0
    private const val PAD_B = 24.0
    private const val PLOT_W = W - PAD_L - PAD_R
    private const val PLOT_H = H - PAD_T - PAD_B

    /**
     * Single-series line with the target budget as a dashed guide.
     *
     * The guide matters: frames slower than the budget are what a player feels,
     * and without the line the curve has no scale to judge against.
     *
     * @param zeroBased anchor the vertical axis at zero instead of at the smallest
     *   observed value. Used for frame times, where a negative value is impossible
     *   and scaling from the minimum only produces meaningless gridline labels.
     */
    private fun chart(values: List<Double>, reference: Double, zeroBased: Boolean): String {
        if (values.size < 2) return "<p class=\"sub\">数据不足</p>"

        // The reference line is part of the plot, so it is folded into the range
        // before scaling. Leaving it out put the target line off the top of the
        // chart on a run that beat its target - exactly when it is most worth
        // seeing.
        var maxValue = values.max()
        var minValue = values.min()
        if (!reference.isNaN()) {
            if (reference > maxValue) maxValue = reference
            if (reference < minValue) minValue = reference
        }

        val lo: Double
        val hi: Double
        if (zeroBased) {
            lo = 0.0
            hi = Math.max(maxValue, 1.0) * 1.08
        } else {
            val span = if (maxValue - minValue <= 0.0) Math.abs(maxValue) * 0.1 + 1.0 else maxValue - minValue
            lo = Math.max(0.0, minValue - span * 0.15)
            hi = maxValue + span * 0.12
        }

        val sb = open(hi, lo)
        sb.append(dash(reference, hi, ACCENT, lo))
        sb.append(polyline(values, hi, ACCENT, 1.4, lo))
        sb.append(footer(values.size, hi, lo))
        sb.append("</svg>\n")
        return sb.toString()
    }

    /**
     * Several series on one pair of axes, scaled so every series is comparable.
     *
     * A shared scale is the point: core frequencies only mean anything relative
     * to each other, and per-series scaling would hide exactly that.
     */
    private fun multiChart(b: ReportModel.Block.MultiChart): String {
        var top = 0.0
        var bottom = Double.MAX_VALUE
        var total = 0
        for (s in b.series) {
            for (v in s.values) {
                if (v > top) top = v
                if (v < bottom) bottom = v
            }
            total += s.values.size
        }
        if (total == 0 || top <= 0.0) return "<p class=\"sub\">数据不足</p>"

        // Utilisation starts at zero by definition; temperature and frequency do
        // not, and forcing a zero baseline would flatten them into a band.
        val zeroBased = b.unit == "%"
        val lo = if (zeroBased) 0.0 else Math.max(0.0, bottom - (top - bottom) * 0.15)
        val hi = top * 1.06

        val sb = open(hi, lo)
        for (s in b.series) {
            sb.append(polyline(s.values, hi, hex(s.colorArgb), 1.3, lo))
        }
        sb.append(footer(b.series.maxOf { it.values.size }, hi, lo))
        sb.append("</svg>\n")

        sb.append("<div class=\"legend\">")
        for (s in b.series) {
            sb.append("<span class=\"lg\"><i style=\"background:").append(hex(s.colorArgb)).append("\"></i>")
                .append(esc(s.label)).append("</span>")
        }
        sb.append("</div>\n")
        return sb.toString()
    }

    /**
     * Frame rate and temperature overlaid, one axis each.
     *
     * Built as its own SVG rather than reusing [open], because the two series need
     * different scales: the left axis carries temperature over fixed bounds and the
     * right axis carries frame rate fitted to the data. The shared horizontal grid
     * is the point - a drop in the rate sits directly above the temperature that
     * caused it.
     *
     * Fixed temperature bounds mean a cool session and a hot one do not both fill
     * their chart, which is what makes two reports comparable side by side.
     */
    private fun dualChart(b: ReportModel.Block.DualChart): String {
        val nPts = Math.min(b.fpsValues.size, b.tempValues.size)
        if (nPts < 2) return "<p class=\"sub\">数据不足</p>"

        var fpsMax = if (b.fpsReference.isNaN()) 0.0 else b.fpsReference
        var fpsMin = Double.MAX_VALUE
        for (v in b.fpsValues) {
            if (v > fpsMax) fpsMax = v
            if (v < fpsMin) fpsMin = v
        }
        if (fpsMin == Double.MAX_VALUE) fpsMin = 0.0
        val span = if (fpsMax - fpsMin <= 0.0) Math.abs(fpsMax) * 0.1 + 1.0 else fpsMax - fpsMin
        val fpsLo = Math.max(0.0, fpsMin - span * 0.15)
        val fpsHi = fpsMax + span * 0.12
        val tSpan = Math.max(1.0, b.tempHi - b.tempLo)

        val rightPad = 62.0
        val plotW = W - PAD_L - rightPad
        val fpsScale = if (fpsHi - fpsLo <= 0.0) 1.0 else PLOT_H / (fpsHi - fpsLo)
        val tempScale = PLOT_H / tSpan

        fun yFps(v: Double) = PAD_T + PLOT_H - (v - fpsLo) * fpsScale
        fun yTemp(v: Double) = PAD_T + PLOT_H - (v - b.tempLo) * tempScale

        val sb = StringBuilder()
        sb.append("<svg viewBox=\"0 0 ").append(n(W)).append(' ').append(n(H))
            .append("\" preserveAspectRatio=\"none\" class=\"chart\">\n")

        // Grid and both label columns.
        for (i in 0..4) {
            val y = PAD_T + PLOT_H * i / 4.0
            sb.append("<line x1=\"").append(n(PAD_L)).append("\" y1=\"").append(n(y))
                .append("\" x2=\"").append(n(W - rightPad)).append("\" y2=\"").append(n(y))
                .append("\" stroke=\"$GRID\" stroke-width=\"1\"/>\n")
            val t = b.tempHi - tSpan * i / 4.0
            sb.append("<text x=\"").append(n(PAD_L - 6)).append("\" y=\"").append(n(y + 3))
                .append("\" fill=\"").append(FAINT).append("\" font-size=\"9\" text-anchor=\"end\">")
                .append(String.format(java.util.Locale.US, "%.0f°C", t)).append("</text>\n")
            val fv = fpsHi - (fpsHi - fpsLo) * i / 4.0
            sb.append("<text x=\"").append(n(W - rightPad + 6)).append("\" y=\"").append(n(y + 3))
                .append("\" fill=\"").append(FAINT).append("\" font-size=\"9\">")
                .append(String.format(java.util.Locale.US, "%.0f", fv)).append("</text>\n")
        }

        // Target rate, on the frame-rate axis.
        if (!b.fpsReference.isNaN() && b.fpsReference in fpsLo..fpsHi) {
            val y = yFps(b.fpsReference)
            sb.append("<line x1=\"").append(n(PAD_L)).append("\" y1=\"").append(n(y))
                .append("\" x2=\"").append(n(W - rightPad)).append("\" y2=\"").append(n(y))
                .append("\" stroke=\"$TARGET_LINE\" stroke-width=\"1.4\" stroke-dasharray=\"6 5\"/>\n")
        }

        // Event markers, drawn before the curves so both stay readable over them.
        //
        // Labelled with elapsed minutes: a bare rule says "something happened here"
        // but not when, and correlating it with the report's own per-minute table
        // requires knowing the time.
        for (m in b.markers) {
            val mx = PAD_L + plotW * m.coerceIn(0f, 1f)
            sb.append("<line x1=\"").append(n(mx)).append("\" y1=\"").append(n(PAD_T))
                .append("\" x2=\"").append(n(mx)).append("\" y2=\"").append(n(PAD_T + PLOT_H))
                .append("\" stroke=\"$MARK_LINE\" stroke-width=\"1.6\" stroke-dasharray=\"5 3\"/>\n")
            val mins = (m * b.totalSeconds / 60.0)
            sb.append("<text x=\"").append(n(mx + 2)).append("\" y=\"").append(n(PAD_T + 8))
                .append("\" fill=\"$MARK_LINE\" font-size=\"9\">")
                .append(String.format(java.util.Locale.US, "%.1f'", mins)).append("</text>\n")
        }

        fun poly(values: List<Double>, yOf: (Double) -> Double, color: String, width: String) {
            val pts = StringBuilder()
            for (i in 0 until nPts) {
                val x = PAD_L + plotW * i / (nPts - 1).toDouble()
                if (i > 0) pts.append(' ')
                pts.append(n(x)).append(',').append(n(yOf(values[i])))
            }
            sb.append("<polyline points=\"").append(pts).append("\" fill=\"none\" stroke=\"")
                .append(color).append("\" stroke-width=\"").append(width).append("\"/>\n")
        }
        // Temperature beneath, frame rate on top: the rate answers the question and
        // the temperature is the explanation.
        poly(b.tempValues, ::yTemp, TEMP_LINE, "1.8")
        poly(b.fpsValues, ::yFps, FPS_LINE, "1.8")

        sb.append("</svg>\n")
        sb.append("<div class=\"legend\">")
        sb.append("<span class=\"lg\"><i style=\"background:$FPS_LINE\"></i>").append(esc(b.fpsLabel)).append("</span>")
        sb.append("<span class=\"lg\"><i style=\"background:$TEMP_LINE\"></i>").append(esc(b.tempLabel)).append("</span>")
        sb.append("</div>\n")
        return sb.toString()
    }

    private fun open(top: Double, bottom: Double = 0.0): StringBuilder {
        val sb = StringBuilder()
        sb.append("<svg viewBox=\"0 0 ").append(n(W)).append(' ').append(n(H))
            .append("\" preserveAspectRatio=\"none\" class=\"chart\">\n")
        for (i in 0..4) {
            val v = bottom + (top - bottom) * i / 4.0
            val y = yAt(v, top, bottom)
            sb.append("<line x1=\"").append(n(PAD_L)).append("\" y1=\"").append(n(y))
                .append("\" x2=\"").append(n(W - PAD_R)).append("\" y2=\"").append(n(y))
                .append("\" stroke=\"$GRID\" stroke-width=\"1\"/>\n")
            sb.append("<text x=\"").append(n(PAD_L - 6)).append("\" y=\"").append(n(y + 3))
                .append("\" fill=\"").append(FAINT).append("\" font-size=\"9\" text-anchor=\"end\">")
                .append(axisLabel(v)).append("</text>\n")
        }
        return sb
    }

    private fun footer(count: Int, top: Double, bottom: Double = 0.0): String {
        val y = H - 8
        return "<text x=\"" + n(PAD_L) + "\" y=\"" + n(y) +
            "\" fill=\"" + FAINT + "\" font-size=\"9\">开始</text>\n" +
            "<text x=\"" + n(W - PAD_R) + "\" y=\"" + n(y) +
            "\" fill=\"" + FAINT + "\" font-size=\"9\" text-anchor=\"end\">" + count + " 点</text>\n"
    }

    private fun dash(reference: Double, top: Double, color: String, bottom: Double = 0.0): String {
        if (reference < bottom || reference > top) return ""
        val y = yAt(reference, top, bottom)
        return "<line x1=\"" + n(PAD_L) + "\" y1=\"" + n(y) + "\" x2=\"" + n(W - PAD_R) +
            "\" y2=\"" + n(y) + "\" stroke=\"" + color +
            "\" stroke-width=\"1\" stroke-dasharray=\"5 4\" opacity=\"0.75\"/>\n"
    }

    private fun polyline(
        values: List<Double>,
        top: Double,
        color: String,
        width: Double,
        bottom: Double = 0.0
    ): String {
        val n = values.size
        val pts = StringBuilder()
        for (i in 0 until n) {
            if (i > 0) pts.append(' ')
            val x = PAD_L + (if (n <= 1) 0.0 else PLOT_W * i / (n - 1))
            pts.append(n(x)).append(',').append(n(yAt(values[i], top, bottom)))
        }
        return "<polyline fill=\"none\" stroke=\"" + color + "\" stroke-width=\"" + width +
            "\" points=\"" + pts + "\"/>\n"
    }

    private fun yAt(v: Double, top: Double, bottom: Double): Double {
        val span = if (top - bottom <= 0.0) 1.0 else top - bottom
        return PAD_T + PLOT_H * (1.0 - ((v - bottom) / span).coerceIn(0.0, 1.0))
    }

    private fun axisLabel(v: Double): String = when {
        Math.abs(v) >= 1_000_000 -> String.format(Locale.US, "%.1fM", v / 1_000_000.0)
        Math.abs(v) >= 1000 -> String.format(Locale.US, "%.1fk", v / 1000.0)
        Math.abs(v) >= 100 -> String.format(Locale.US, "%.0f", v)
        else -> String.format(Locale.US, "%.1f", v)
    }

    // ---------------- helpers ----------------

    private fun n(v: Double): String = String.format(Locale.US, "%.1f", v)

    private fun hex(argb: Int): String = String.format("#%06X", argb and 0xFFFFFF)

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun css(): String = """
        *{box-sizing:border-box}
        body{background:$BG;color:$FG;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,"Helvetica Neue",Arial,"PingFang SC","Microsoft YaHei",sans-serif;margin:0;padding:24px 18px 60px;line-height:1.5}
        h1{font-size:20px;margin:0 0 4px}
        h2{font-size:15px;margin:26px 0 6px;color:$FG;border-left:3px solid $ACCENT;padding-left:8px}
        .sub{color:$DIM;font-size:12px;margin:0 0 12px}
        .panel{background:$PANEL;border-radius:10px;padding:14px;margin:10px 0;overflow-x:auto}
        .cap{color:$DIM;font-size:11px;margin-bottom:8px}
        .kpis{display:flex;flex-wrap:wrap;gap:8px;margin:10px 0}
        .kpi{background:$PANEL;border-radius:8px;padding:10px 12px;min-width:104px;flex:1 1 104px}
        .kpi .k{color:$DIM;font-size:11px}
        .kpi .v{color:$FG;font-size:18px;font-weight:600}
        .kpi .u{color:$FAINT;font-size:11px;font-weight:400;margin-left:3px}
        table{border-collapse:collapse;width:100%;font-size:12px}
        th{text-align:left;color:$DIM;font-weight:500;padding:6px 10px 6px 0;border-bottom:1px solid $GRID;white-space:nowrap}
        td{padding:5px 10px 5px 0;border-bottom:1px solid $GRID;white-space:nowrap}
        tr:last-child td{border-bottom:none}
        .mono{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace}
        .chart{width:100%;height:220px;display:block}
        .legend{display:flex;flex-wrap:wrap;gap:12px;margin-top:8px;font-size:11px;color:$DIM}
        .lg{display:inline-flex;align-items:center;gap:5px}
        .lg i{width:10px;height:3px;border-radius:2px;display:inline-block}
    """.trimIndent()
}
