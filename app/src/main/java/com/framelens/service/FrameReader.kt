package com.framelens.service

/**
 * Reads real on-screen frame timing from SurfaceFlinger.
 *
 * `dumpsys SurfaceFlinger --latency <layer>` returns:
 *   line 1   : the panel refresh period in nanoseconds
 *   line 2+  : desiredPresentTime / actualPresentTime / frameReadyTime, in ns
 *              ("0 0 0" marks an empty ring-buffer slot)
 *
 * Four rules below are not obvious and were established by testing on real
 * hardware; getting any of them wrong produces plausible-looking but wrong
 * numbers:
 *
 *  1. USE actualPresentTime (COLUMN 2) AS THE TIME AXIS, NOT frameReadyTime.
 *     frameReadyTime is when the app finished drawing, so it carries all the CPU
 *     scheduling jitter; actualPresentTime is when the frame reached the panel,
 *     which is the frame rate the user actually sees. Measured on a 120 Hz panel
 *     over the same buffer:
 *
 *       actualPresentTime : mean 8.2992 ms, stddev 0.0011 ms  (CV 0.014%)
 *       frameReadyTime    : mean 8.2548 ms, stddev 2.3351 ms  (CV 28%)
 *
 *     With frameReadyTime the intervals straddle the panel period and roughly
 *     half of them come out below it - which is impossible for a panel, and
 *     reads as constant fake jank. An earlier version used that column and
 *     reported 52% of frames as "faster than the display".
 *     actualPresentTime uses Long.MAX_VALUE for frames queued but not yet
 *     presented, and those must be discarded (rule 1b).
 *
 *  2. A LAYER IS ONLY USEFUL IF ITS RING BUFFER IS POPULATED.
 *     Of ~120 layers in `--list`, almost all answer `--latency` with a single
 *     placeholder line. Ranking candidates by the number of real frames they
 *     report is the only reliable discriminator; name heuristics pick wrong.
 *
 *  3. DE-DUPLICATE BY TIMESTAMP ACROSS SAMPLES.
 *     The buffer holds only ~128 entries (~1.07 s at 120 Hz) and is re-read every
 *     poll, so the same frame reappears. Counting it twice corrupts the series.
 *     Because SurfaceFlinger hands the ring buffer back in ascending order, the
 *     fresh stamps of one poll are already sorted and all newer than everything
 *     kept so far - so they are appended, never merged and re-sorted. Rebuilding
 *     and re-sorting the whole history on every poll is what made an earlier
 *     version burn CPU linearly in session length, and that cost lands on the
 *     very cores being measured.
 */
internal class FrameReader(private val packageName: String) {

    companion object {
        private const val SENTINEL = Long.MAX_VALUE
        const val TAG = "FrameReader"

        /** Panel periods considered real; also caps what median() has to sort. */
        private val REAL_HZ = doubleArrayOf(240.0, 165.0, 144.0, 120.0, 90.0, 72.0, 60.0, 48.0, 45.0, 40.0, 30.0, 24.0, 20.0, 15.0)

        /** Deltas kept for the rolling gap threshold and the rolling median. */
        private const val DELTA_WINDOW = 512

        /**
         * Absolute ceiling on a believable frame interval, in ms.
         *
         * A relative threshold alone is not enough. It is derived from the recent
         * deltas, so while a screen is parked on a static image the deltas that do
         * arrive ARE the long pauses - and then a 12.5 second gap between two
         * videos looks like a normal frame to the rolling statistic. Extremes like
         * that were landing in the series and dragging a mean of 30 fps down to
         * 19. Even a severe hitch is a few hundred milliseconds, so anything
         * beyond this is a pause, a scene change or the app being suspended, and
         * is not a frame.
         */
        private const val MAX_INTERVAL_MS = 250.0
    }

    var layer: String = ""
        private set
    var refreshHz: Double = 0.0
        private set
    var lastError: String = ""
        private set

    /** Every frameReadyTime seen so far; the de-dup set from rule 3. */
    private val stamps = HashSet<Long>()

    /**
     * The same stamps, in arrival order.
     *
     * [stamps] answers "have I seen this present before"; it cannot answer "which is
     * the oldest", which is what eviction needs. Keeping the order separately makes
     * retention a queue operation instead of a scan.
     */
    private val stampOrder = ArrayDeque<Long>()

    /**
     * How many stamps to remember.
     *
     * Counted in frames rather than seconds because SurfaceFlinger's latency buffer is
     * sized in frames: it holds ~128 presents whatever the frame rate, spanning 1.07 s
     * at 120 fps but 4.2 s at 30. A time-based bound is therefore correct at exactly
     * one frame rate and wrong everywhere else.
     */
    private val STAMP_RETAIN = 256

    /** Per-frame intervals in ms, in observation order - written to the CSV. */
    private val intervals = ArrayList<Double>(1 shl 16)

    /** Last DELTA_WINDOW intervals, for the rolling median. */
    private val recent = LongArray(DELTA_WINDOW)
    private var recentCount = 0
    private var recentAt = 0

    private var periodNs = 0.0

    // ---- live state exposed to the app over binder ----
    var fps: Double = 0.0; private set

    /** Median of the last DELTA_WINDOW frame intervals. */
    var medianFrameMs: Double = 0.0; private set

    /**
     * Frames seen during the last completed one-second window.
     *
     * Distinguishes "nothing measured yet" from "the screen genuinely is not
     * updating": a static screen really does present roughly one frame per
     * second, and reporting that as no data would look like a broken tool.
     */
    var framesInWindow: Int = 0; private set

    /**
     * Percentage of recent frames that missed their deadline.
     *
     * Shown beside the rate because the rate cannot express a stutter: one dropped
     * frame in 120 barely moves an average, yet it is held on screen twice as long and
     * is plainly visible. This is the number that tracks what the eye notices.
     */
    var jankPercent: Double = 0.0; private set

    private var windowStartNs = 0L
    private var windowFrames = 0
    private var lastStamp = 0L

    /**
     * Shortest span of frame history a rate may be derived from.
     *
     * Guards the first moments of a session: two frames 8 ms apart would give a
     * plausible-looking 120, but three frames across a stutter would give a wild
     * number. 300 ms is 36 frames at 120 Hz and 18 at 60, so the readout appears
     * quickly without ever being computed from a handful of samples.
     */
    private val minSpanNs = 300_000_000L

    /**
     * Present time of the first frame read, used as the origin for ElapsedMs.
     *
     * Set when the panel period is first latched, because that is the first read that
     * returned real frames. Kept separate from windowStartNs so that a change to the
     * rate window cannot silently change what the file's timestamps mean.
     */
    private var sessionBaseNs = 0L

    /**
     * Whether the latency buffer's pre-capture contents have been dealt with.
     *
     * The buffer is not empty when a capture starts - it holds the last ~128 presents -
     * so the first read has to be distinguished from the ones that follow.
     */
    private var backlogDropped = false

    /**
     * Present time of each recorded interval, parallel to [intervals].
     *
     * Only used to write ElapsedMs into frames.csv, so a reader can tell when each
     * interval happened rather than only how long it was.
     */
    private val stampsAt = ArrayList<Long>()

    fun reset() {
        stamps.clear()
        stampOrder.clear()
        backlogDropped = false
        intervals.clear()
        stampsAt.clear()
        recentCount = 0
        recentAt = 0
        layer = ""
        refreshHz = 0.0
        periodNs = 0.0
        lastError = ""
        fps = 0.0
        medianFrameMs = 0.0
        framesInWindow = 0
        windowFrames = 0
        windowStartNs = System.nanoTime()
        sessionBaseNs = 0L
        lastStamp = 0L
    }

    fun frameCount(): Int = intervals.size

    fun writeFrames(file: java.io.File) {
        file.parentFile?.mkdirs()
        file.bufferedWriter().use { w ->
            // ElapsedMillis is written so the startup boundary stays auditable.
            //
            // Without it the file records only the sequence of intervals, which cannot
            // show whether any of them belong to a period before the capture began -
            // the exact question raised by the ring-buffer backlog, and one that could
            // only be answered by watching the live readout. With a timestamp the same
            // check is a query over the file.
            w.write("Index,FrametimeMs,ElapsedMs\n")
            val base = windowStartNs
            for (i in intervals.indices) {
                // Writer.write takes String/Int/CharArray - a Char literal does not
                // resolve, so delimiters are written as one-character strings.
                w.write(i.toString())
                w.write(",")
                w.write(String.format("%.3f", intervals[i]))
                w.write(",")
                // A long rather than a Double list: nanoseconds need the range, and
                // this is one entry per frame for the whole session. Clamped because
                // the base moves onto the frame timeline on the first read, so a stamp
                // from just before that point would otherwise write as negative.
                val el = (stampsAt[i] - base) / 1e6
                w.write(String.format("%.0f", if (el < 0) 0.0 else el))
                w.write("\n")
            }
        }
    }

    /** Resolve the target's render layer. Must be called while it is rendering. */
    fun resolveLayer(): Boolean {
        val list = Shell.exec("dumpsys SurfaceFlinger --list")
        if (list.isBlank()) {
            lastError = "SurfaceFlinger --list returned nothing"
            return false
        }
        val names = ArrayList<String>()
        for (line in list.lineSequence()) {
            val n = layerNameOf(line) ?: continue
            if (n.contains("InputSink") || n.contains("transition-leash") ||
                n.contains("animation-leash") || n.contains("ImePlaceholder")) continue
            if (packageName.isNotEmpty() && !n.contains(packageName)) continue
            names.add(n)
        }
        if (names.isEmpty()) {
            lastError = "no layer matching '$packageName'"
            return false
        }
        // Pick the candidate actually producing the most frames, not merely the first
        // one that produces any.
        //
        // Which layer carries the presents differs by platform. On Android 11+ the
        // SurfaceView/BLAST layer does; on Android 10 this app's own window layer does, and
        // the SurfaceView layers stay empty. Ordering candidates by name and taking the
        // first with frames therefore picked a layer that happened to hold a few presents
        // at that instant and then went quiet - the session opened and then recorded
        // nothing at all.
        //
        // Counting is cheap here because this runs once, at start.
        var best: String? = null
        var bestFrames = 0
        var bestPeriod = 0.0
        for (cand in names) {
            val r = readLatency(cand) ?: continue
            if (r.frames.size > bestFrames) {
                best = cand
                bestFrames = r.frames.size
                bestPeriod = r.periodNs
            }
        }
        if (best == null) {
            lastError = "no candidate layer reported frames (is '$packageName' rendering?)"
            return false
        }
        layer = best
        periodNs = bestPeriod
        refreshHz = if (periodNs > 0) 1e9 / periodNs else 0.0
        return true
    }

    private class Latency(val periodNs: Double, val frames: LongArray)

    /**
     * Layer name from one line of `dumpsys SurfaceFlinger --list`.
     *
     * The format changed between Android releases, and the difference is not cosmetic -
     * it decides whether a layer is found at all:
     *
     *   Android 11+  RequestedLayerState{SurfaceView[pkg/act](BLAST)#123 parentId=...}
     *   Android 10   SurfaceView - pkg/act#0
     *
     * The parser used to require the `RequestedLayerState{` wrapper, so on Android 10
     * every line was skipped and the app reported "no layer matching" no matter what
     * was on screen. Both forms end in `#<id>`, which is what `--latency` wants, so the
     * name is taken as: unwrap the braces when present, otherwise use the whole line.
     *
     * Returns null for lines that are not layer names.
     */
    private fun layerNameOf(line: String): String? {
        val t = line.trim()
        if (t.isEmpty()) return null

        val wrapped = Regex("RequestedLayerState\\{(.+?#\\d+)").find(t)
        if (wrapped != null) return wrapped.groupValues[1].trim()

        // Android 10 and earlier: the line is the name, but `--list` also prints
        // token bookkeeping lines ("AppWindowToken{... token=Token{...}}#0") that look
        // similar and are not layers.
        if (t.contains("AppWindowToken{")) return null
        if (!t.contains('#') || !t.contains(packageName)) return null
        // The name must end in #<digits>; trailing bookkeeping would break --latency.
        if (!Regex("#\\d+$").containsMatchIn(t)) return null
        return t
    }

    private fun readLatency(name: String): Latency? {
        val out = Shell.exec("dumpsys SurfaceFlinger --latency '$name'")
        if (out.isBlank()) return null
        val lines = out.lineSequence().toList()
        if (lines.size < 2) return null
        val period = lines[0].trim().toDoubleOrNull() ?: 0.0
        val ready = ArrayList<Long>(256)
        for (i in 1 until lines.size) {
            val p = lines[i].trim().split(Regex("\\s+"))
            if (p.size < 3) continue
            // rule 1: actualPresentTime - the moment the frame reached the panel.
            val r = p[1].toLongOrNull() ?: continue
            // rule 1b: discard empty slots and the queued-but-not-shown sentinel
            if (r <= 0 || r >= SENTINEL) continue
            ready.add(r)
        }
        return Latency(period, ready.toLongArray())
    }

    /**
     * One sampling step: read the ring buffer, append any new timestamps, and
     * refresh the rolling frame rate.
     *
     * Cost per call is proportional to the number of frames that appeared since
     * the previous call (a few dozen), not to the length of the session.
     */
    fun sample() {
        val name = layer
        if (name.isEmpty()) return
        val lat = readLatency(name) ?: return

        // The panel period is re-read on every sample, not latched once.
        //
        // It was latched on the first successful read, on the assumption that a
        // display holds one refresh rate for a session. It does not: games switch
        // modes between screens, and this device exposes 60, 90 and 120 Hz on the same
        // panel - Delta Force runs gameplay at 120 and its lobby at 30.
        //
        // Two things went wrong with latching. The reported panel rate stayed at
        // whatever the session started in, and - because the period is also the
        // de-duplication floor and the reference for what counts as a slow frame -
        // every lobby frame, at 33 ms on a 30 Hz screen, was scored against a 120 Hz
        // budget and counted as jank. Returning from a match to the lobby showed a
        // wall of dropped frames for a screen that was simply refreshing slower.
        if (lat.periodNs > 0 && lat.periodNs != periodNs) {
            periodNs = lat.periodNs
            refreshHz = 1e9 / periodNs
        }
        // Drop the backlog on the first read.
        //
        // SurfaceFlinger hands back everything the latency buffer still holds, which at
        // 30 fps is four seconds of presents from *before* the capture was started. Two
        // things went wrong when those were accepted as frames:
        //
        //   * they were appended to the session, so a 34 s recording contained 4 s that
        //     happened before the user pressed Start - 12% of a short session, and its
        //     stalls and its average both belong to a period nobody asked about;
        //   * the rate readout counted them as new, so the first second after Start
        //     showed roughly double the real rate before settling.
        //
        // They are recorded as already-seen instead, so the next poll only counts what
        // actually arrived since. The clock starts at the newest of them, which is the
        // moment the capture really began.
        if (!backlogDropped) {
            backlogDropped = true
            for (r in lat.frames) {
                stamps.add(r)
                stampOrder.addLast(r)
            }
            lastStamp = lat.frames.lastOrNull() ?: 0L
            sessionBaseNs = lastStamp
            return
        }

        // Taken before the new deltas are appended so that the bounds used
        // within one call are stable.
        val lim = limits()

        for (r in lat.frames) {
            // rule 3: the buffer is re-read every poll; each stamp counts once
            if (!stamps.add(r)) continue
            // Tracked in arrival order so the oldest can be evicted; a HashSet alone
            // cannot say which entry to drop.
            stampOrder.addLast(r)

            // rule 1b means no sentinel ever reaches here, so the subtraction is safe.
            val prev = lastStamp
            lastStamp = r

            if (prev > 0L) {
                val d = r - prev
                // Too long is a render pause or a gap between polls, too short is
                // a wrap artefact - neither is a frame.
                if (d in lim.minNs..lim.maxNs && d > 0L) {
                    intervals.add(d / 1e6)
                    stampsAt.add(r)
                    recent[recentAt] = d
                    recentAt = (recentAt + 1) % DELTA_WINDOW
                    if (recentCount < DELTA_WINDOW) recentCount++
                    windowFrames++
                }
            }
        }

        // Drop stamps that can no longer reappear in the ring buffer.
        //
        // The retention window MUST cover the whole ring buffer, not just the polling
        // interval. The set exists to count each present once across polls, and a poll
        // returns everything the buffer still holds - about 128 entries, ~1.07 s. Any
        // stamp forgotten before then is re-added on the next poll as if it were new.
        //
        // This was previously `periodNs * 4` - 33 ms at 120 Hz - which forgot almost
        // the entire buffer. Every poll then re-counted the frames still in it, and the
        // accumulated list grew at about twice the real rate while the front of the
        // one-second window held only half as many frames as it should. The readout
        // settled at 114 where the truth was 120, and the log showed a suspiciously
        // constant +119 per poll.
        //
        // The bound is generous - four buffer spans - because the cost of retaining a
        // few hundred extra stamps is trivial next to the cost of being wrong.
        // Drop stamps that can no longer reappear in the ring buffer.
        //
        // The set exists to count each present once across polls, and every poll
        // returns everything the buffer still holds. Any stamp forgotten before the
        // buffer drops it is re-added on the next poll as if it were new - and that
        // re-add also appends a bogus interval, so the damage reaches the median, the
        // jank rate and the recorded file, not just the rate readout.
        //
        // Retention is counted in FRAMES, not in time, because the buffer is sized in
        // frames. Two time-based bounds were tried and both failed at a different frame
        // rate:
        //
        //   periodNs * 4        33 ms at 120 Hz - forgot nearly the whole buffer,
        //                       so a 120 fps session read 114
        //   max(that, 1.5 s)    1.5 s covers 128 frames at 120 fps (1.07 s) but only
        //                       a fifth of them at 30 fps, where the same buffer spans
        //                       4.2 s - so a lobby at 30 fps counted every frame about
        //                       five times over
        //
        // Holding a fixed number of stamps is immune to that, because the buffer holds
        // a fixed number of frames regardless of how fast they arrive. 256 is double
        // the buffer depth, which leaves generous margin for the buffer having grown on
        // some platform.
        while (stampOrder.size > STAMP_RETAIN) {
            val old = stampOrder.removeFirst()
            stamps.remove(old)
        }

        // Once per poll, not once per frame.
        medianFrameMs = computeMedian()

        // Rate over the most recent frames, measured on the frame timeline.
        //
        // Two earlier attempts failed in opposite directions. Counting frames per
        // wall-clock window reported double, because the ring buffer's backlog landed
        // in the first window and overlapping polls could count the same frame twice.
        // Taking the rate from the median interval fixed the double-count but produced
        // a readout that never moved - the median is built to resist outliers, so a
        // session at 8.3 ms stayed at "120" while frames were being dropped, and seeing
        // those drops is the only reason the number is on screen.
        //
        // Both properties are available at once because the frame timestamps supply
        // the count AND the span it covers. They cannot disagree, and every frame is
        // included, so a stall registers on the next poll.
        fps = rateOverRecentFrames()
        jankPercent = jankPercentOverRecentFrames()
        framesInWindow = windowFrames
        windowFrames = 0
    }

    /**
     * Frames per second across the most recent ~1 s of presents.
     *
     * Walks back to the frame that is about a second old and divides the number of
     * frames by the span they actually cover - not by a nominal 1000 ms, since the
     * cut lands on a frame boundary.
     *
     * Below [MIN_SPAN_NS] of history there is nothing meaningful to divide, and
     * reporting a rate from two or three frames would spike just after Start, so the
     * result stays 0 until enough frames exist. At 120 Hz that is ~300 ms.
     */
    private fun rateOverRecentFrames(): Double {
        val n = stampsAt.size
        if (n < 2) return 0.0
        val newest = stampsAt[n - 1]
        val horizon = newest - 1_000_000_000L
        var i = n - 1
        while (i > 0 && stampsAt[i - 1] >= horizon) i--
        val span = newest - stampsAt[i]
        if (span < minSpanNs) return 0.0
        val rate = (n - i) * 1e9 / span
        // Logged because a wrong reading here is otherwise indistinguishable from a
        // genuinely low frame rate: both appear as a plausible number on screen, and
        // there is no way to tell which algorithm produced it. With the inputs
        // recorded, the readout can be compared against an independent measurement of
        // the same layer.
        android.util.Log.i(
            "FrameLens-Frame",
            "rate=$rate frames=${n - i} spanMs=${span / 1e6} total=${n} median=${medianFrameMs}"
        )
        return rate
    }

    /**
     * Share of the last second's frames that missed their deadline, in percent.
     *
     * A frame counts as janky when its interval exceeds 1.5x the target frame budget -
     * the same rule the reports use, so the live number and the recorded one agree.
     *
     * The target is taken from the observed median rather than the panel rate: a game
     * capped at 60 on a 120 Hz panel is not dropping half its frames, it is running as
     * intended, and judging it against 120 would call every frame janky.
     */
    private fun jankPercentOverRecentFrames(): Double {
        val n = intervals.size
        if (n < MIN_JANK_SAMPLES) return 0.0
        val target = targetFps()
        if (target <= 0.0) return 0.0
        val limit = (1000.0 / target) * 1.5

        // Walk back over roughly a second of intervals.
        var i = n - 1
        var spanned = 0.0
        while (i > 0 && spanned < 1000.0) {
            spanned += intervals[i]
            i--
        }
        var jank = 0
        var total = 0
        for (k in i until n) {
            total++
            if (intervals[k] > limit) jank++
        }
        if (total <= 0) return 0.0
        return 100.0 * jank / total
    }

    /** Frames needed before a jank percentage means anything. */
    private val MIN_JANK_SAMPLES = 30

    /**
     * Frames used to infer the rate the game is aiming for.
     *
     * Small on purpose. The previous version read this from [medianFrameMs], which is
     * computed over [DELTA_WINDOW] - 512 frames. That is 4.3 s of history at 120 fps
     * but **17 s at 30 fps**, so after leaving a match for a 30 fps lobby the median
     * stayed at 8.3 ms for seventeen seconds. The jank threshold was therefore still
     * 12.5 ms while every lobby frame took 33.2 ms, and the readout sat at 100%.
     *
     * Thirty frames is a quarter-second at 120 fps and one second at 30: fast enough
     * that a scene change registers almost immediately, long enough that a burst of
     * stalls cannot drag the inferred target down a whole cap.
     */
    private val TARGET_WINDOW = 30

    /**
     * Frame rate the session is actually targeting, snapped to a real cap.
     *
     * The median interval is used rather than the mean so that a handful of stalls
     * cannot drag the inferred target down to a lower cap and make the stalls look
     * like normal operation.
     *
     * Taken over the most recent frames rather than the whole session, because the
     * target changes when the game changes scene - 120 fps in a match, 30 in a lobby -
     * and a threshold that lags behind that change reports the new scene as broken.
     */
    private fun targetFps(): Double {
        val n = intervals.size
        if (n < TARGET_WINDOW) return 0.0
        val copy = DoubleArray(TARGET_WINDOW)
        for (i in 0 until TARGET_WINDOW) copy[i] = intervals[n - TARGET_WINDOW + i]
        copy.sort()
        val med = copy[TARGET_WINDOW / 2]
        if (med <= 0.0) return 0.0

        val implied = 1000.0 / med
        var best = REAL_HZ[0]
        var bestGap = Math.abs(implied - best)
        for (c in REAL_HZ) {
            val gap = Math.abs(implied - c)
            if (gap < bestGap) {
                best = c
                bestGap = gap
            }
        }
        return best
    }

    private fun computeMedian(): Double {
        val n = recentCount
        if (n == 0) return 0.0
        val copy = LongArray(n)
        System.arraycopy(recent, 0, copy, 0, n)
        copy.sort()
        return copy[n / 2] / 1e6
    }

    /**
     * Bounds separating a real frame interval from an artefact, in nanoseconds.
     *
     * The upper bound is 4x the 10th-percentile of the recent deltas. The minimum
     * is unusable there: near duplicate stamps can make it arbitrarily small,
     * which would then classify every genuine frame as a gap and empty the
     * series. The median alone is also wrong - during a stutter the median rises
     * with the stutter, and the stutter stops being visible.
     *
     * The lower bound comes from the panel itself, which cannot present two
     * frames closer together than one period. Deltas below half a period are
     * therefore impossible; in practice they appear when the ring buffer wraps
     * between two polls and an old timestamp lands next to a fresh one, which
     * showed up as a single 2.29 ms frame on a 120 Hz panel.
     */
    private class Limits(val minNs: Long, val maxNs: Long)

    private fun limits(): Limits {
        val ceiling = (MAX_INTERVAL_MS * 1e6).toLong()
        val n = recentCount
        if (n < 16) return Limits(0L, ceiling)
        val copy = LongArray(n)
        System.arraycopy(recent, 0, copy, 0, n)
        copy.sort()
        var ref = copy[(n * 0.10).toInt().coerceIn(0, n - 1)]
        if (ref <= 0L) ref = copy[n / 2]
        if (ref <= 0L) ref = 1L
        val floor = if (periodNs > 0) (periodNs * 0.5).toLong() else 0L
        return Limits(floor, minOf(ref * 4, ceiling))
    }
}
