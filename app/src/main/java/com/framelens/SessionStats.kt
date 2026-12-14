package com.framelens

import java.io.File

/**
 * Computes the numbers a session report is made of.
 *
 * Deliberately mirrors the rules in service/FrameReader so that what the phone
 * showed live and what the report says afterwards agree:
 *
 *  - intervals above MAX_INTERVAL_MS are render pauses, not frames. A relative
 *    threshold alone is not enough: on a screen parked on a static image the
 *    deltas that do arrive ARE the long pauses, so a 12 second gap between two
 *    videos looked like a normal frame and dragged a 30 fps mean down to 19.
 *  - intervals below half a panel period are ring-buffer wrap artefacts. A
 *    120 Hz panel cannot present two frames inside 4.17 ms, so anything faster
 *    is a mis-ordered timestamp, not a fast frame.
 *
 * The target frame rate is snapped to a real refresh cap rather than taken from
 * the panel: a 30 fps title must not be scored against a 120 Hz display, or
 * every one of its frames counts as jank.
 */
object SessionStats {

    /** Refresh caps consumer devices actually use. */
    private val CAPS = doubleArrayOf(
        240.0, 165.0, 144.0, 120.0, 90.0, 72.0, 60.0, 48.0, 45.0, 40.0, 36.0, 30.0, 24.0, 20.0, 15.0
    )

    private const val MAX_INTERVAL_MS = 250.0
    private const val PANEL_HZ = 120.0

    /**
     * Frame-rate bands for the time-share breakdown, highest first.
     *
     * The top band is "95% of the panel rate and up" rather than an exact 120, because
     * 119 and 121 are both "it held" - splitting them would invent a distinction the
     * player cannot see. The lower edges are round numbers a reader can hold in mind
     * while looking at the rest of the report.
     */
    private val BANDS = listOf(
        Band("≥114 fps", 114.0),
        Band("102–114", 102.0),
        Band("90–102", 90.0),
        Band("60–90", 60.0),
        Band("<60", 0.0)
    )

    private class Band(val label: String, val lo: Double)

    /**
     * Chart window length in ms, and the point ceiling.
     *
     * 34ms keeps a 120 Hz session at about 30 points per second, which is enough
     * resolution for a stall to land in its own window.
     *
     * The ceiling is deliberately close to the number of pixels the plot is wide.
     * At 2000 points a long session was drawn as a dense comb: roughly 400 plot
     * pixels is a 5:1 squeeze, and any point lower than its neighbours renders as a
     * full-height hairline. Those hairlines are real dips rather than a rendering
     * fault, but at 5:1 they merge into a texture that hides the trend - the
     * opposite of what the chart is for. Matching points to pixels keeps genuine
     * dips visible and legible.
     */
    private const val CHART_BUCKET_MS = 34.0
    private const val CHART_MAX_POINTS = 600

    class Frames(
        val count: Int,
        val dropped: Int,
        val meanMs: Double,
        val medianMs: Double,
        val minMs: Double,
        val maxMs: Double,
        val stdDevMs: Double,
        val cvPercent: Double,
        val targetFps: Double,
        val jankCount: Int,
        val jankPercent: Double,
        val low1Fps: Double,
        val percentiles: List<Pair<Int, Double>>,
        /**
         * Frame rate over time, one value per [bucketMs] window, for the chart.
         *
         * Deliberately NOT the per-frame intervals. A peak-preserving reduction of
         * those turns each isolated slow frame into a full-height spike: 34 slow
         * frames out of 8131 rendered as a dense comb that looked like constant
         * stutter, when the run was 120 fps with 0.4% outliers. Bucketing by time
         * and dividing frames by elapsed time gives the rate that was actually
         * sustained, so a stall shows as a dip whose depth matches what a player
         * felt.
         */
        val fpsSeries: List<Double>,
        /** The slowest single frame, in ms - quoted alongside the chart so the
         *  detail a rate curve necessarily smooths away is still reported. */
        val worstMs: Double,
        /** Frames taking at least twice the median - the stutter count. */
        val stallCount: Int,
        /**
         * Percentage of session time spent in each frame-rate band, keyed by label.
         *
         * Answers "did it hold its rate, or did it sag?" - which no single average can,
         * since a run alternating between 120 and 90 averages to something that
         * describes neither.
         */
        val distribution: Map<String, Double> = emptyMap()
    ) {
        val meanFps: Double get() = if (meanMs > 0) 1000.0 / meanMs else 0.0
        val medianFps: Double get() = if (medianMs > 0) 1000.0 / medianMs else 0.0
    }

    class Telemetry(
        val count: Int,
        val durationS: Double,
        val columns: List<String>,
        /** column -> (min, avg, max) */
        val ranges: Map<String, DoubleArray>,
        /**
         * column -> downsampled values in sample order, for charting.
         *
         * Kept alongside the ranges because a chart needs the shape, not the
         * summary: a temperature that ramps steadily and one that spikes once
         * have the same min/avg/max.
         */
        val series: Map<String, List<Double>>
    )

    class Session(
        val dir: File,
        val label: String,
        val timestamp: Long,
        val frames: Frames?,
        val telemetry: Telemetry?,
        /**
         * Event markers, in seconds from the start of the capture.
         *
         * Placed by the user from the overlay while playing, to record what they
         * were doing. A recording shows that the rate dropped; only the player knows
         * why, and without this the cause cannot be attributed.
         */
        val markers: List<Double> = emptyList()
    )

    /** Parses one session directory. Returns null only if it holds no data at all. */
    fun load(dir: File): Session? {
        val framesFile = File(dir, "frames.csv")
        val telemetryFile = File(dir, "telemetry.csv")
        val frames = if (framesFile.isFile) parseFrames(framesFile) else null
        val telemetry = if (telemetryFile.isFile) parseTelemetry(telemetryFile) else null
        if (frames == null && telemetry == null) return null

        // Directory name is "<package>_<epochMillis>"; the stamp is what makes it
        // sortable, the package is what makes it readable.
        val name = dir.name
        val stamp = name.substringAfterLast('_', "").toLongOrNull() ?: dir.lastModified()
        val label = name.substringBeforeLast('_', name)
        return Session(dir, label, stamp, frames, telemetry, parseMarkers(File(dir, "markers.csv")))
    }

    /**
     * Read the marker file: "wallClockMillis,elapsedSeconds" per line.
     *
     * The elapsed column is the one that matters - it shares a time base with the
     * frame series, so a marker can be drawn at the right place. Wall clock is kept
     * for a human reading the file afterwards.
     *
     * A missing or malformed file yields an empty list rather than an error: every
     * session recorded before markers existed has no such file, and those must keep
     * loading.
     */
    private fun parseMarkers(file: File): List<Double> {
        if (!file.isFile) return emptyList()
        val out = ArrayList<Double>(16)
        try {
            file.bufferedReader().use { r ->
                var first = true
                while (true) {
                    val line = r.readLine() ?: break
                    if (first) { first = false; continue }   // header
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    val comma = t.lastIndexOf(',')
                    if (comma < 0) continue
                    t.substring(comma + 1).toDoubleOrNull()?.let { out.add(it) }
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun parseFrames(file: File): Frames? {
        val raw = ArrayList<Double>(1 shl 14)
        try {
            file.bufferedReader().use { r ->
                r.readLine() // header
                while (true) {
                    val line = r.readLine() ?: break
                    // Field 2, not the last field. The format gained a trailing
                    // ElapsedMs column, and reading from the end would then have
                    // silently parsed timestamps as frame times - every median, 1% low
                    // and jank rate would still compute, just from the wrong numbers,
                    // with nothing to indicate it. Both column counts are accepted so
                    // sessions recorded before the change still load.
                    val c1 = line.indexOf(',')
                    if (c1 <= 0) continue
                    val c2 = line.indexOf(',', c1 + 1)
                    val field = if (c2 < 0) line.substring(c1 + 1) else line.substring(c1 + 1, c2)
                    val v = field.trim().toDoubleOrNull() ?: continue
                    raw.add(v)
                }
            }
        } catch (_: Throwable) {
            return null
        }
        if (raw.isEmpty()) return null

        val floor = (1000.0 / PANEL_HZ) * 0.5
        val kept = ArrayList<Double>(raw.size)
        var dropped = 0
        for (v in raw) {
            if (v > MAX_INTERVAL_MS || v < floor) dropped++ else kept.add(v)
        }
        if (kept.isEmpty()) return null

        val sorted = kept.toDoubleArray().also { it.sort() }
        var sum = 0.0
        for (v in kept) sum += v
        val mean = sum / kept.size
        var acc = 0.0
        for (v in kept) acc += (v - mean) * (v - mean)
        val sd = Math.sqrt(acc / kept.size)

        val median = sorted[sorted.size / 2]

        // Snap to the nearest real cap, so jank is measured against what the
        // title can actually reach.
        var target = CAPS[0]
        var best = Double.MAX_VALUE
        val implied = if (median > 0) 1000.0 / median else 60.0
        for (c in CAPS) {
            val d = Math.abs(c - implied)
            if (d < best) {
                best = d
                target = c
            }
        }
        val budget = 1000.0 / target
        val jankLimit = budget * 1.5
        var jank = 0
        for (v in kept) if (v > jankLimit) jank++

        // 1% low: mean of the slowest 1%.
        val n1 = Math.max(1, (kept.size * 0.01).toInt())
        var tailSum = 0.0
        for (i in sorted.size - n1 until sorted.size) tailSum += sorted[i]
        val low1Ms = tailSum / n1

        val pcts = ArrayList<Pair<Int, Double>>(4)
        for (p in intArrayOf(50, 90, 95, 99)) {
            var idx = (kept.size * p / 100.0).toInt()
            if (idx >= sorted.size) idx = sorted.size - 1
            pcts.add(p to sorted[idx])
        }

        // Share of the session's TIME spent in each frame-rate band.
        //
        // Every headline figure averages the session away: mean 118 fps and 1% low 79
        // describe a run that spent some of its time at 120 and some at 90, but never
        // say how much. That is the question a player actually has - "did it hold, or
        // did it sag?" - and a single number cannot answer it.
        //
        // Bundled by time rather than by frame count, because a dropped frame occupies
        // the screen for two periods: weighting by frames would make the slow bands
        // look twice as common as the player experienced them.
        val dist = LinkedHashMap<String, Double>()
        for (b in BANDS) dist[b.label] = 0.0
        for (v in kept) {
            val fps = if (v > 0) 1000.0 / v else 0.0
            for (b in BANDS) {
                if (fps >= b.lo) {
                    dist[b.label] = (dist[b.label] ?: 0.0) + v
                    break
                }
            }
        }
        val distTotal = dist.values.sum()
        val distPct = dist.mapValues { (_, ms) -> if (distTotal > 0) 100.0 * ms / distTotal else 0.0 }

        return Frames(
            count = kept.size,
            dropped = dropped,
            meanMs = mean,
            medianMs = median,
            minMs = sorted[0],
            maxMs = sorted[sorted.size - 1],
            stdDevMs = sd,
            cvPercent = if (mean > 0) 100.0 * sd / mean else 0.0,
            targetFps = target,
            jankCount = jank,
            jankPercent = 100.0 * jank / kept.size,
            low1Fps = if (low1Ms > 0) 1000.0 / low1Ms else 0.0,
            percentiles = pcts,
            fpsSeries = fpsOverTime(kept, median),
            worstMs = sorted[sorted.size - 1],
            stallCount = kept.count { it >= median * 2 },
            distribution = distPct
        )
    }

    /**
     * Frame rate over time, in fixed windows of about [CHART_BUCKET_MS].
     *
     * The value plotted for each window is derived from the MEDIAN frame interval in
     * that window, not from frames divided by elapsed time.
     *
     * The difference is the whole reason this chart is readable. A 34ms window at
     * 120 Hz holds about four frames; if one of them takes 16.6ms instead of 8.3ms,
     * the window total is 41.5ms and the mean-based rate reads 96 fps. Because those
     * isolated slow frames occur in only a few percent of windows, a mean produced a
     * green band with hundreds of full-height hairlines that buried the trend - while
     * the session's own 1% low (63.5 fps) said the run was essentially clean. The two
     * figures were computed with different statistics and disagreed on screen.
     *
     * A median is robust to an isolated outlier, so it reports the cadence the device
     * actually held. A real throttle moves most frames at once and still shows up.
     * The isolated stalls are not lost by this: they are counted in [stallCount] and
     * reported beneath the chart.
     */
    private fun fpsOverTime(intervals: List<Double>, medianMs: Double): List<Double> {
        if (intervals.isEmpty()) return emptyList()
        val windowMs = Math.max(medianMs * 4, CHART_BUCKET_MS)
        val out = ArrayList<Double>(Math.min(intervals.size, CHART_MAX_POINTS))
        val bucket = ArrayList<Double>(16)
        var acc = 0.0
        for (v in intervals) {
            bucket.add(v)
            acc += v
            if (acc >= windowMs) {
                out.add(rateOf(bucket))
                bucket.clear()
                acc = 0.0
            }
        }
        if (bucket.isNotEmpty()) out.add(rateOf(bucket))
        // A very long session would still produce more points than a chart can show;
        // a plain mean is fine here because the values are already rates.
        return if (out.size <= CHART_MAX_POINTS) out else downsampleMean(out, CHART_MAX_POINTS)
    }

    /** Frame rate implied by the median interval of one window. */
    private fun rateOf(bucket: List<Double>): Double {
        if (bucket.isEmpty()) return 0.0
        val sorted = bucket.sorted()
        val mid = sorted.size / 2
        val med = if (sorted.size % 2 == 1) sorted[mid]
        else (sorted[mid - 1] + sorted[mid]) / 2.0
        return if (med > 0) 1000.0 / med else 0.0
    }

    private fun downsample(src: List<Double>, target: Int): List<Double> {
        if (src.size <= target) return src
        val out = ArrayList<Double>(target)
        val step = src.size.toDouble() / target
        for (i in 0 until target) {
            // Peak-preserving: take the worst frame in each bucket so spikes
            // survive the reduction instead of being averaged away.
            val from = (i * step).toInt()
            var to = ((i + 1) * step).toInt()
            if (to > src.size) to = src.size
            if (to <= from) continue
            var mx = src[from]
            for (j in from + 1 until to) if (src[j] > mx) mx = src[j]
            out.add(mx)
        }
        return out
    }

    /**
     * Mean-preserving reduction, for telemetry.
     *
     * Deliberately not the peak-preserving one used for frame times: a single
     * hot sample among ten is noise in a temperature curve, whereas in a frame
     * series it is exactly the hitch the report exists to show.
     */
    private fun downsampleMean(src: List<Double>, target: Int): List<Double> {
        if (src.size <= target) return src
        val out = ArrayList<Double>(target)
        val step = src.size.toDouble() / target
        for (i in 0 until target) {
            val from = (i * step).toInt()
            var to = ((i + 1) * step).toInt()
            if (to > src.size) to = src.size
            if (to <= from) continue
            var sum = 0.0
            for (j in from until to) sum += src[j]
            out.add(sum / (to - from))
        }
        return out
    }

    private fun parseTelemetry(file: File): Telemetry? {
        try {
            file.bufferedReader().use { r ->
                val header = r.readLine() ?: return null
                val cols = header.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (cols.isEmpty()) return null

                val sums = DoubleArray(cols.size)
                val mins = DoubleArray(cols.size) { Double.MAX_VALUE }
                val maxs = DoubleArray(cols.size) { -Double.MAX_VALUE }
                val seen = IntArray(cols.size)
                val all = Array(cols.size) { ArrayList<Double>() }
                var rows = 0
                var firstT = Double.NaN
                var lastT = Double.NaN

                while (true) {
                    val line = r.readLine() ?: break
                    if (line.isBlank()) continue
                    val parts = line.split(',')
                    rows++
                    for (i in cols.indices) {
                        if (i >= parts.size) continue
                        val s = parts[i].trim()
                        if (s.isEmpty()) continue
                        val v = s.toDoubleOrNull() ?: continue
                        if (i == 0) {
                            if (firstT.isNaN()) firstT = v
                            lastT = v
                            continue
                        }
                        sums[i] += v
                        if (v < mins[i]) mins[i] = v
                        if (v > maxs[i]) maxs[i] = v
                        seen[i]++
                        all[i].add(v)
                    }
                }
                if (rows == 0) return null

                val ranges = HashMap<String, DoubleArray>()
                val series = HashMap<String, List<Double>>()
                for (i in cols.indices) {
                    if (i == 0 || seen[i] == 0) continue
                    ranges[cols[i]] = doubleArrayOf(mins[i], sums[i] / seen[i], maxs[i])
                    // ~240 points is enough shape for a phone-width chart and keeps
                    // a ten-minute session from carrying 600 rows per column.
                    series[cols[i]] = downsampleMean(all[i], 240)
                }
                val dur = if (!firstT.isNaN() && !lastT.isNaN()) lastT - firstT else 0.0
                return Telemetry(rows, dur, cols, ranges, series)
            }
        } catch (_: Throwable) {
            return null
        }
    }
}
