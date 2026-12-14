package com.framelens

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The report, as data rather than as a string.
 *
 * It exists so the same figures can be shown two ways without being computed
 * twice: [ReportView] draws it natively on the phone, [ReportBuilder] serialises
 * it to a self-contained HTML file. An earlier version only produced HTML, which
 * meant looking at a result you had just recorded required generating a file,
 * leaving the app and opening a browser - far too much work for the common case.
 * The HTML export stays, because a file is what you send to someone else.
 *
 * Nothing here is Android-specific, so both renderers consume it unchanged.
 */
object ReportModel {

    private val stampFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /**
     * Short stamp for tabular views.
     *
     * The full stamp is 19 characters and wraps onto three lines in a phone-width
     * column; minute precision is all a comparison row needs, and the section
     * heading above it carries the full value anyway.
     */
    private val shortFmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

    sealed class Block {
        /** A row of figures. */
        class Cards(val items: List<Card>) : Block()

        /** A single-series line chart with a reference line. */
        class Chart(
            val caption: String,
            val values: List<Double>,
            val reference: Double,
            val unit: String,
            /**
             * Anchor the vertical scale at zero.
             *
             * True for frame times: a frame time cannot be negative, and scaling
             * from the observed minimum produced axis labels like 48 / 38 / 27 /
             * 17 / 6.1 that carry no meaning to a reader. With a zero base the
             * gridlines land on round numbers and the reference line still shows.
             */
            val zeroBased: Boolean = false
        ) : Block()

        /**
         * A multi-series chart. Series are aligned by sample index, which is what
         * telemetry rows are: evenly spaced in time.
         */
        class MultiChart(
            val caption: String,
            val series: List<Series>,
            val unit: String
        ) : Block()

        /**
         * Frame rate and temperature on one pair of axes, each with its own scale.
         *
         * The two series come from different clocks - frames accumulate per frame,
         * telemetry per second - so both are resampled onto a common time grid before
         * plotting. Without that they cannot be overlaid at all, which is why this is
         * its own block rather than two series in a MultiChart.
         *
         * A shared axis is neither possible nor desirable: frame rate spans roughly
         * 0-120 while skin temperature spans roughly 40-70, so one scale would flatten
         * both into unreadable bands. Two axes is what makes a throttle visible - the
         * rate drops at the moment the temperature crosses a threshold.
         *
         * @param tempLo tempHi fixed temperature bounds. Fixed rather than fitted, so
         *   two sessions can be compared by eye; a self-scaling axis makes a cool run
         *   and a hot one look identical.
         */
        class DualChart(
            val caption: String,
            val fpsValues: List<Double>,
            val fpsLabel: String,
            val tempValues: List<Double>,
            val tempLabel: String,
            val fpsReference: Double,
            val tempLo: Double,
            val tempHi: Double,
            /**
             * Marker positions as fractions along the x axis, 0..1.
             *
             * Already converted from elapsed seconds, because only the caller knows
             * how the series maps to time; passing seconds would duplicate that
             * mapping in two places and let them drift apart.
             */
            val markers: List<Float> = emptyList(),
            /** Session length, so a marker can be labelled with its own timestamp. */
            val totalSeconds: Double = 0.0
        ) : Block()

        class Rows(
            val caption: String,
            val header: List<String>,
            val rows: List<List<String>>,
            /**
             * Render stacked (name on one line, figures on the next) instead of
             * as a grid.
             *
             * A seven-column grid does not fit a phone: the numbers get clipped
             * to "11 ..." while a package name still needs two lines. Stacking
             * gives each figure a fair share of the width. The HTML export keeps
             * the grid, because a browser window is wide enough for it.
             */
            val compact: Boolean = false
        ) : Block()

        class Note(val text: String) : Block()
    }

    class Card(val label: String, val value: String, val unit: String)

    class Series(val label: String, val values: List<Double>, val colorArgb: Int)

    /**
     * Resample a per-second telemetry series onto the frame-rate chart's time grid.
     *
     * The two series are recorded on different clocks: the frame series is built by
     * accumulating frame intervals, so its points are unevenly spaced in time, while
     * telemetry is one row per second. Overlaying them requires a shared axis, so
     * each fps point is given the temperature that was in effect at that instant by
     * linear interpolation.
     *
     * Interpolation rather than nearest-sample: at 30 fps points per second a
     * nearest-sample mapping would draw temperature as a staircase with visible
     * steps, and the eye would read those steps as real thermal events.
     *
     * @param samples the telemetry values, one per second
     * @param sampleCount how many samples exist
     * @param durationS the session length those samples span
     * @param points how many fps points to produce values for
     */
    private fun alignToFps(
        samples: List<Double>,
        sampleCount: Int,
        durationS: Double,
        points: Int
    ): List<Double> {
        if (samples.isEmpty() || points <= 0) return emptyList()
        // Telemetry rows are evenly spaced, so the sample interval is just the span
        // divided by the number of intervals. Falling back to 1 s keeps this sane for
        // a session whose timestamps are missing.
        val span = if (durationS > 0) durationS else sampleCount.toDouble()
        val step = if (samples.size > 1) span / (samples.size - 1) else 1.0

        val out = ArrayList<Double>(points)
        for (i in 0 until points) {
            // fps points are evenly spaced, so position i maps to this fraction of
            // the session.
            val t = if (points > 1) i.toDouble() / (points - 1) * span else 0.0
            val pos = if (step > 0) t / step else 0.0
            val i0 = pos.toInt().coerceIn(0, samples.size - 1)
            val i1 = (i0 + 1).coerceAtMost(samples.size - 1)
            val frac = (pos - i0).coerceIn(0.0, 1.0)
            val a = samples[i0]
            val b = samples[i1]
            // A zero means the column was absent for that row, not a real reading.
            out.add(
                when {
                    a <= 0.0 -> b
                    b <= 0.0 -> a
                    else -> a + (b - a) * frac
                }
            )
        }
        return out
    }

    class Section(val title: String, val subtitle: String, val blocks: List<Block>)

    class Doc(val heading: String, val generated: String, val sections: List<Section>)

    // Palette shared by the native charts; ReportBuilder carries the same values
    // as hex so both views of one report look alike.
    const val COLOR_CPU = 0xFFE06C6C.toInt()
    const val COLOR_GPU = 0xFF5AD1A0.toInt()
    const val COLOR_DDR = 0xFFE0B341.toInt()
    const val COLOR_SKIN = 0xFF6C9BE0.toInt()
    const val COLOR_BATT = 0xFFB98BE0.toInt()

    fun build(
        sessions: List<SessionStats.Session>,
        /**
         * Maps a session's stored package name to something readable.
         *
         * A package name is an identifier, not a name: "com.example.puzzle" tells a
         * reader nothing, while the application label does. Resolution needs
         * PackageManager, so it cannot happen here - this file stays free of Android
         * dependencies on purpose, and the caller already has a Context.
         *
         * Defaults to the identity, so a caller that cannot resolve a name still
         * produces a correct report showing package names rather than a broken one.
         */
        displayName: (String) -> String = { it }
    ): Doc {
        resolver = displayName
        val sections = ArrayList<Section>(sessions.size + 1)
        if (sessions.size > 1) sections.add(comparison(sessions))
        for (s in sessions) sections.add(one(s))
        return Doc("FrameLens 帧率报表", stampFmt.format(Date()), sections)
    }

    /**
     * The resolver passed to the most recent build().
     *
     * Held in a field because comparison() and one() are separate functions and
     * threading the lambda through both would add a parameter to each purely to pass
     * it along. Building a report is single-threaded and the value is set before any
     * use, so there is no race to guard against.
     */
    private var resolver: (String) -> String = { it }

    /** Readable name for a session, falling back to its package name. */
    private fun nameOf(s: SessionStats.Session): String =
        resolver(s.label).ifBlank { s.label }

    // ---------------- comparison ----------------

    private fun comparison(sessions: List<SessionStats.Session>): Section {
        val rows = ArrayList<List<String>>(sessions.size)
        for (s in sessions) {
            val f = s.frames
            rows.add(
                listOf(
                    nameOf(s),
                    shortFmt.format(Date(s.timestamp)),
                    if (f != null) fmt(durationOf(s), 1) + " s" else "-",
                    if (f != null) fmt(f.meanFps, 1) else "-",
                    if (f != null) fmt(f.medianMs, 2) + " ms" else "-",
                    if (f != null) fmt(f.low1Fps, 1) else "-",
                    if (f != null) fmt(f.jankPercent, 2) + "%" else "-"
                )
            )
        }
        return Section(
            "对比",
            "${sessions.size} 个会话",
            listOf(
                Block.Rows(
                    "",
                    // Short headers on purpose. Column widths are derived from the
                    // longest cell, and a four-character header like "平均帧率" makes
                    // its column wider than the five-character value it labels
                    // ("120.0") - so on a phone every header wrapped onto two lines
                    // while the numbers stayed short. Two-character labels fit.
                    listOf("会话", "时间", "时长", "帧率", "帧时", "1%low", "卡顿"),
                    rows,
                    compact = true
                )
            )
        )
    }

    // ---------------- one session ----------------

    private fun one(s: SessionStats.Session): Section {
        val blocks = ArrayList<Block>(8)
        val f = s.frames
        val sub = StringBuilder(stampFmt.format(Date(s.timestamp)))
        if (f != null) sub.append(" · 目标 ").append(fmt(f.targetFps, 0)).append(" fps")

        if (f != null) {
            blocks.add(
                Block.Cards(
                    listOf(
                        Card("平均帧率", fmt(f.meanFps, 1), ""),
                        Card("中位帧时", fmt(f.medianMs, 2), "ms"),
                        Card("1% low", fmt(f.low1Fps, 1), "fps"),
                        Card("卡顿率", fmt(f.jankPercent, 2), "%"),
                        Card("最小帧时", fmt(f.minMs, 2), "ms"),
                        Card("最大帧时", fmt(f.maxMs, 2), "ms"),
                        Card("标准差", fmt(f.stdDevMs, 3), "ms"),
                        Card("变异系数", fmt(f.cvPercent, 2), "%"),
                        Card("帧数", f.count.toString(), ""),
                        Card("时长", fmt(durationOf(s), 1), "s")
                    )
                )
            )
            blocks.add(
                Block.Rows(
                    "帧率时间占比",
                    listOf("区间", "占比"),
                    f.distribution.map { (band, pct) -> listOf(band, fmt(pct, 2) + "%") }
                )
            )

            blocks.add(
                Block.Chart(
                    // A rate curve, not a frame-time curve. Plotting per-frame
                    // intervals with peak preservation drew 34 slow frames out of
                    // 8131 as a dense comb that read as constant stutter; a rate
                    // per time window shows the same events as dips whose depth is
                    // proportional to what was actually sustained.
                    "帧率曲线（每秒约 30 个采样点，目标 ${fmt(f.targetFps, 0)} fps）",
                    f.fpsSeries,
                    f.targetFps,
                    "fps",
                    // NOT zero-based: a 120 fps run plotted from 0 sits flat against
                    // the top of the chart and its dips become invisible. Fitting
                    // the axis to the data is what makes the shape readable.
                    zeroBased = false
                )
            )

            // The detail a rate curve necessarily smooths away, quoted so it is not
            // lost: the single worst frame, and how many frames were outright slow.
            val stallPct = if (f.count > 0) f.stallCount * 100.0 / f.count else 0.0
            blocks.add(
                Block.Note(
                    "最慢单帧 ${fmt(f.worstMs, 2)} ms　·　" +
                        "超时帧（≥ 中位数 2 倍）${f.stallCount} 帧（${fmt(stallPct, 2)}%）"
                )
            )

            // Frame rate against temperature. This is the chart the whole tool is
            // for: whether a long session held its rate or sagged as it heated is
            // invisible in every summary figure above, and the two runs look
            // identical there.
            //
            // When the temperature series is unreadable the chart is not drawn at all,
            // which is correct - there is nothing to plot. What was missing is the
            // reason. On a device without root the thermal sysfs nodes are unreadable,
            // so this chart silently vanishes from every report and the reader has no
            // way to tell "this device cannot measure temperature" from "this session
            // recorded nothing", or from a bug. The note below says which.
            val skin = s.telemetry?.series?.get("SkinTemp")
            if (skin != null && skin.size > 2 && f.fpsSeries.size > 2) {
                val aligned = alignToFps(skin, s.telemetry.count, s.telemetry.durationS, f.fpsSeries.size)
                val hot = aligned.filter { it > 0 }
                if (hot.size > 2) {
                    // Markers are stored as seconds from the start of the capture and
                    // the plot's x axis is the frame series, so they are converted
                    // here where both time bases are known.
                    val chartSpan = durationOf(s)
                    val marks = if (chartSpan > 0)
                        s.markers.map { it }.filter { it in 0.0..chartSpan }
                            .map { (it / chartSpan).toFloat() }
                    else emptyList()

                    blocks.add(
                        Block.DualChart(
                            "帧率 × 机身温度",
                            f.fpsSeries,
                            "帧率 (fps)",
                            aligned,
                            "机身温度 (°C)",
                            f.targetFps,
                            // Fixed bounds, matching how Scene pins its temperature
                            // axis: a self-scaling axis would make a 55°C run and a
                            // 68°C run look the same, which defeats the comparison.
                            30.0,
                            75.0,
                            marks,
                            chartSpan
                        )
                    )
                }
            } else if (f.fpsSeries.size > 2) {
                blocks.add(Block.Note(if (s.telemetry == null) {
                    "本次没有遥测数据，无法绘制「帧率 × 温度」图。"
                } else {
                    "本次读不到机身温度，无法绘制「帧率 × 温度」图。" +
                        "温度传感器节点需要 root 权限才能读取；" +
                        "帧率、卡顿与百分位数据不受影响。"
                }))
            }

            val pcts = f.percentiles
            blocks.add(
                Block.Rows(
                    "分位数",
                    listOf("分位") + pcts.map { "P" + it.first },
                    listOf(
                        listOf("帧时") + pcts.map { fmt(it.second, 3) + " ms" },
                        listOf("帧率") + pcts.map { if (it.second > 0) fmt(1000.0 / it.second, 1) else "-" }
                    )
                )
            )
            if (f.dropped > 0) {
                blocks.add(Block.Note("已剔除 ${f.dropped} 个非帧间隔（渲染停顿或缓冲区错位）"))
            }
        } else {
            blocks.add(Block.Note("该会话没有帧数据"))
        }

        s.telemetry?.let { t ->
            // Temperature is the series that explains a frame-time cliff, so it
            // gets a chart rather than a table row.
            val tempSeries = ArrayList<Series>(5)
            tempSeries.addIfPresent(t, "CpuTemp", "CPU", COLOR_CPU)
            tempSeries.addIfPresent(t, "GpuTemp", "GPU", COLOR_GPU)
            tempSeries.addIfPresent(t, "DdrTemp", "DDR", COLOR_DDR)
            tempSeries.addIfPresent(t, "SkinTemp", "机身", COLOR_SKIN)
            tempSeries.addIfPresent(t, "BattTemp", "电池", COLOR_BATT)
            if (tempSeries.isNotEmpty()) {
                blocks.add(Block.MultiChart("温度曲线（${t.count} 次采样 / ${fmt(t.durationS, 0)} s）", tempSeries, "°C"))
            }

            val freq = ArrayList<Series>(8)
            for (i in 0..7) freq.addIfPresent(t, "Freq$i", "cpu$i", coreColor(i))
            if (freq.isNotEmpty()) {
                blocks.add(Block.MultiChart("核心频率", freq, "MHz"))
            }

            val util = ArrayList<Series>(8)
            for (i in 0..7) util.addIfPresent(t, "Util$i", "cpu$i", coreColor(i))
            if (util.isNotEmpty()) {
                blocks.add(Block.MultiChart("核心利用率", util, "%"))
            }

            blocks.add(
                Block.Rows(
                    "供电",
                    listOf("项目", "最小", "平均", "最大"),
                    listOf(
                        listOf("BattCurrent", "电流", "", ""),
                        listOf("BattVoltage", "电压", "", ""),
                        listOf("ChargeCounter", "电荷计数", "", ""),
                        listOf("BattLevel", "电量", "", "")
                    ).mapNotNull { spec ->
                        val r = t.ranges[spec[0]] ?: return@mapNotNull null
                        listOf(spec[1], fmtShort(r[0]), fmtShort(r[1]), fmtShort(r[2]))
                    }
                )
            )

            blocks.add(
                Block.Note("遥测共 ${t.count} 次采样，跨度 ${fmt(t.durationS, 0)} s")
            )
        }

        return Section(nameOf(s), sub.toString(), blocks)
    }

    private fun MutableList<Series>.addIfPresent(
        t: SessionStats.Telemetry,
        column: String,
        label: String,
        color: Int
    ) {
        val v = t.series[column] ?: return
        if (v.size < 2) return
        add(Series(label, v, color))
    }

    /** Distinct hues for eight cores, kept readable on the dark surface. */
    private fun coreColor(i: Int): Int = when (i) {
        0 -> 0xFFE06C6C.toInt()
        1 -> 0xFFE0985A.toInt()
        2 -> 0xFFE0C85A.toInt()
        3 -> 0xFF9BD15A.toInt()
        4 -> 0xFF5AD1A0.toInt()
        5 -> 0xFF5AC4D1.toInt()
        6 -> 0xFF6C9BE0.toInt()
        else -> 0xFFB98BE0.toInt()
    }

    fun durationOf(s: SessionStats.Session): Double {
        val f = s.frames
        if (f != null && f.meanMs > 0) return f.count * f.meanMs / 1000.0
        return s.telemetry?.durationS ?: 0.0
    }

    fun fmt(v: Double, decimals: Int): String = String.format(Locale.US, "%.${decimals}f", v)

    /** Telemetry spans orders of magnitude; keep tables narrow. */
    fun fmtShort(v: Double): String = when {
        Math.abs(v) >= 1_000_000 -> String.format(Locale.US, "%.2fM", v / 1_000_000.0)
        Math.abs(v) >= 10_000 -> String.format(Locale.US, "%.0f", v)
        Math.abs(v) >= 100 -> String.format(Locale.US, "%.1f", v)
        else -> String.format(Locale.US, "%.2f", v)
    }
}
