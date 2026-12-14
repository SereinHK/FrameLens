package com.framelens.service

import android.content.Context
import android.util.Log
import com.framelens.ISamplerService
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The sampler, executed inside a Shizuku UserService process.
 *
 * Shizuku starts this class in a separate process running as the identity of the
 * Shizuku backend: shell (uid 2000) when Shizuku was started over adb, root
 * (uid 0) when started with root. That identity is what makes
 * `dumpsys SurfaceFlinger --latency` and the /proc reads possible without the app
 * asking for root itself.
 *
 * Bulk data does not cross binder. The frame series and the telemetry series are
 * written straight to files under [SessionStore], and only scalars are returned
 * over AIDL, because a binder round trip here costs hundreds of milliseconds.
 *
 * Construction contract: Shizuku reflectively looks for a no-arg constructor, or
 * from API v13 a constructor taking a Context. Kotlin needs a primary constructor
 * here - a class cannot inherit a Java base with only secondary constructors - so
 * the no-arg case is expressed as a default argument. Both shapes that Shizuku
 * probes therefore exist in the compiled class.
 */
class SamplerUserService(
    @Suppress("UNUSED_PARAMETER") context: Context? = null
) : ISamplerService.Stub() {

    companion object {
        private const val TAG = "FrameLens-Svc"
    }

    init {
        Log.i(TAG, "constructed (context=${context != null}), uid=${Shell.uid()}")
    }

    private val running = AtomicBoolean(false)
    private val sampleCount = AtomicInteger(0)
    private val markerCount = AtomicInteger(0)

    private var session: SessionStore.Session? = null
    private var frameThread: Thread? = null
    private var telemetryThread: Thread? = null

    @Volatile private var markerWriter: BufferedWriter? = null
    @Volatile private var sessionStartNs: Long = 0L

    @Volatile private var frameReader: FrameReader? = null
    @Volatile private var lastError: String = ""

    /** Reserved destroy hook the Shizuku server calls. 16777114 is mandated. */
    override fun destroy() {
        Log.i(TAG, "destroy")
        stop()
        System.exit(0)
    }

    override fun start(packageName: String?, intervalMs: Int): String {
        if (running.get()) return "already running"
        val pkg = packageName.orEmpty()
        lastError = ""
        sampleCount.set(0)

        val reader = FrameReader(pkg)
        frameReader = reader
        reader.reset()

        if (!reader.resolveLayer()) {
            val e = reader.lastError
            lastError = e
            return e
        }

        // Files are opened HERE, on the caller's thread, so that a storage
        // problem is reported as a start() failure instead of killing the
        // process from inside a worker thread - which is exactly what an earlier
        // version did. It passed the app's private path in, the shell process
        // could not open it, and the uncaught EACCES in the telemetry thread took
        // the whole UserService down mid-session.
        val s = SessionStore.create(pkg.ifEmpty { "screen" })
        val samplesWriter: BufferedWriter
        val markersWriter: BufferedWriter
        try {
            samplesWriter = s.samples.bufferedWriter()
            samplesWriter.write(Telemetry.COLS)
            samplesWriter.write("\n")
            samplesWriter.flush()
            SessionStore.publish(s.samples)

            // Markers are opened up front for the same reason telemetry is: a
            // storage failure must surface as a start() error, not as an exception
            // from a thread the user cannot see.
            markersWriter = s.markers.bufferedWriter()
            markersWriter.write("Time,Elapsed")
            markersWriter.write("\n")
            markersWriter.flush()
            SessionStore.publish(s.markers)
        } catch (t: Throwable) {
            lastError = "open session file failed: ${t.message}"
            return lastError
        }
        session = s
        markerWriter = markersWriter
        markerCount.set(0)
        sessionStartNs = System.nanoTime()

        running.set(true)
        Telemetry.begin()

        // Frame polling. It must be far shorter than the ring buffer's span
        // (~128 frames, about 1.07 s at 120 Hz) or frames are missed entirely.
        frameThread = Thread({
            while (running.get()) {
                try {
                    reader.sample()
                } catch (t: Throwable) {
                    lastError = "frame sample: ${t.message}"
                }
                try { Thread.sleep(350) } catch (_: InterruptedException) { break }
            }
        }, "frame-sampler").also { it.isDaemon = true; it.start() }

        // Telemetry polling. Slower on purpose: temperatures and load move slowly
        // and each round costs several hundred milliseconds of file reads.
        val period = intervalMs.coerceIn(500, 5000).toLong()
        telemetryThread = Thread({
            try {
                while (running.get()) {
                    try {
                        samplesWriter.write(Telemetry.sample())
                        samplesWriter.write("\n")
                        samplesWriter.flush()
                        sampleCount.incrementAndGet()
                    } catch (t: Throwable) {
                        lastError = "telemetry: ${t.message}"
                    }
                    try { Thread.sleep(period) } catch (_: InterruptedException) { break }
                }
            } finally {
                try { samplesWriter.close() } catch (_: Throwable) {}
                SessionStore.publish(s.samples)
            }
        }, "telemetry-sampler").also { it.isDaemon = true; it.start() }

        return ""
    }

    override fun stop() {
        if (!running.getAndSet(false)) return
        try { frameThread?.interrupt() } catch (_: Throwable) {}
        try { telemetryThread?.interrupt() } catch (_: Throwable) {}
        try { frameThread?.join(2000) } catch (_: Throwable) {}
        try { telemetryThread?.join(2000) } catch (_: Throwable) {}
        frameThread = null
        telemetryThread = null

        val s = session
        try {
            val r = frameReader
            if (r != null && s != null) {
                r.writeFrames(s.frames)
                SessionStore.publish(s.frames)
            }
        } catch (t: Throwable) {
            lastError = "write frames: ${t.message}"
        }

        // Closed here so a session with no markers still leaves a valid file rather
        // than an empty one that the reader has to special-case.
        try {
            markerWriter?.close()
        } catch (_: Throwable) {
        }
        markerWriter = null
    }

    override fun isRunning(): Boolean = running.get()

    override fun getFps(): Double = frameReader?.fps ?: 0.0

    override fun getFrameTimeMs(): Double = frameReader?.medianFrameMs ?: 0.0

    /**
     * Frame intervals captured so far. This is the running total, not a
     * per-second rate - the UI derives the rate from the difference between two
     * polls when it wants one.
     */
    override fun getFrameCount(): Int = frameReader?.frameCount() ?: 0

    override fun getSampleCount(): Int = sampleCount.get()

    override fun getLayer(): String = frameReader?.layer.orEmpty()

    override fun getRefreshRate(): Double = frameReader?.refreshHz ?: 0.0

    override fun getLastError(): String = lastError

    override fun getUid(): Int = Shell.uid()

    override fun getFramesPath(): String = session?.frames?.absolutePath.orEmpty()

    override fun getSamplesPath(): String = session?.samples?.absolutePath.orEmpty()

    override fun getSessionDir(): String = session?.dir?.absolutePath.orEmpty()

    override fun getFramesInWindow(): Int = frameReader?.framesInWindow ?: 0

    /**
     * Probe every frame-rate source this device might offer, from the identity
     * this service actually runs as.
     *
     * The point is to answer "what can I read here?" empirically. The same probe
     * run over adb is not evidence: adb is shell (uid 2000) while a Shizuku
     * UserService may be root, and on this hardware that difference decides
     * whether every one of these sources works.
     *
     * Evaluated in order of quality. Reading a counter the display driver already
     * maintains is cheaper and steadier than deriving per-frame timing, but only
     * the latter yields percentiles and jank, so the current implementation keeps
     * the latency parser and treats these as cross-checks.
     */
    override fun getMeasuredFpsRaw(): String = try {
        val f = java.io.File("/sys/class/drm/sde-crtc-0/measured_fps")
        if (!f.exists()) "missing" else f.readText().trim()
    } catch (t: Throwable) {
        "denied|" + (t.message ?: t.javaClass.simpleName)
    }

    override fun markEvent(): Int {
        if (!running.get()) return -1
        val w = markerWriter ?: return -1
        return try {
            val elapsed = (System.nanoTime() - sessionStartNs) / 1e9
            // Wall clock alongside elapsed time: elapsed is what lines up with the
            // frame series, wall clock is what a human recognises afterwards.
            w.write(
                String.format(
                    java.util.Locale.US, "%d,%.3f%n",
                    System.currentTimeMillis(), elapsed
                )
            )
            w.flush()
            session?.let { SessionStore.publish(it.markers) }
            markerCount.incrementAndGet()
        } catch (t: Throwable) {
            lastError = "marker write: ${t.message}"
            -1
        }
    }

    override fun getMarkerCount(): Int = markerCount.get()

    override fun getJankPercent(): Double = frameReader?.jankPercent ?: 0.0

    /**
     * Remove one session directory.
     *
     * Runs here because this process has the right SELinux domain for the shared
     * directory; the app does not. See the AIDL declaration for the reasoning.
     */
    override fun deleteSession(dirName: String?): Boolean {
        val name = dirName.orEmpty()
        // A bare name only. Anything with a separator or a parent reference could
        // otherwise reach outside the session root, and this method is reachable from
        // any caller holding the binder.
        if (name.isEmpty() || name.contains('/') || name.contains('\\') || name.contains("..")) {
            Log.w(TAG, "deleteSession rejected: '$name'")
            return false
        }
        val target = File(SessionStore.root(), name)
        if (!target.isDirectory) return !target.exists()
        // Never delete the session currently being written; that would leave the open
        // writers pointing at unlinked files and lose the recording in progress.
        if (running.get() && session?.dir?.name == name) return false
        return try {
            val gone = target.deleteRecursively()
            if (!gone) Log.w(TAG, "deleteSession failed: ${target.absolutePath}")
            gone
        } catch (t: Throwable) {
            Log.w(TAG, "deleteSession threw: ${t.message}")
            false
        }
    }

    override fun getForegroundPackage(): String = try {
        // "topResumedActivity=ActivityRecord{... u0 com.example/.MainActivity t123}"
        // Preferred over window focus: a transient overlay such as a permission
        // dialog or the notification shade takes focus without the user having left
        // the app, and stopping on those would end recordings for no reason.
        fun parse(text: String): String {
            val m = Regex("""\s([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+""").find(text)
            return m?.groupValues?.get(1).orEmpty()
        }
        val raw = Shell.exec("dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity")
        var pkg = parse(raw)
        if (pkg.isEmpty()) {
            // Some releases do not print topResumedActivity; focus is the fallback.
            pkg = parse(Shell.exec("dumpsys window 2>/dev/null | grep -m1 mCurrentFocus"))
        }
        pkg
    } catch (_: Throwable) {
        ""
    }

    override fun probeSources(): String {
        val out = StringBuilder()
        out.append("uid|").append(if (Shell.uid() == 0) "ok" else "warn")
            .append('|').append(Shell.uid()).append('\n')

        // 1/2. GPU-side counters: a single pre-aggregated number, no per-frame data.
        for (p in arrayOf(
            "/sys/class/drm/sde-crtc-0/measured_fps",
            "/sys/class/graphics/fb0/measured_fps"
        )) {
            out.append(p).append('|').append(readable(p)).append('\n')
        }

        // 3. SurfaceFlinger's own frame counter. Requires the caller to hold the
        //    permission the service-call path checks, which is exactly what a root
        //    UserService changes.
        out.append("service call SurfaceFlinger 1013|")
            .append(runCapture("service call SurfaceFlinger 1013")).append('\n')

        // 4. GPU busy counters, useful as an independent load signal.
        for (p in arrayOf("/sys/class/kgsl/kgsl-3d0/gpubusy", "/sys/kernel/gpu/gpu_busy")) {
            out.append(p).append('|').append(readable(p)).append('\n')
        }

        // 6. Battery nodes. These were reported denied earlier, but that probe ran
        //    while the service was still uid 2000 - a root re-check is the only way
        //    to separate "SELinux forbids it" from "the shell user was not allowed".
        for (p in arrayOf(
            "/sys/class/power_supply/battery/current_now",
            "/sys/class/power_supply/battery/voltage_now",
            "/sys/class/power_supply/battery/uevent",
            "/sys/class/power_supply/bms/current_now",
            "/sys/class/power_supply/battery/charge_full_design"
        )) {
            out.append(p).append('|').append(readable(p)).append('\n')
        }

        // 7. Root shell availability, for anything that needs one.
        out.append("su|").append(runCapture("su -c id")).append('\n')
        out.append("id|").append(runCapture("id")).append('\n')

        // 8. Dump every battery attribute in one pass. Enumerating beats guessing:
        //    the first round of this probe checked five hand-picked paths and
        //    concluded the whole tree was denied, when in fact the tree was fine
        //    and only the reading identity was wrong.
        try {
            val dir = java.io.File("/sys/class/power_supply/battery")
            val names = dir.list()?.sorted() ?: emptyList()
            for (n in names) {
                if (n.contains("..")) continue
                val v = readable("$dir/$n")
                // Skip the noisy duplicates to keep the report readable.
                if (v.startsWith("ok|")) {
                    out.append("bat:").append(n).append('|').append(v).append('\n')
                }
            }
        } catch (t: Throwable) {
            out.append("bat:list|error|").append(t.message).append('\n')
        }

        // Also written to the shared drop point. The in-app card can only show what
        // fits on a screen, and this output is long enough that the interesting
        // entries were the ones falling off the bottom.
        try {
            val f = java.io.File("/data/local/tmp/framelens/_sources.txt")
            f.parentFile?.mkdirs()
            f.writeText(out.toString())
            f.setReadable(true, false)
        } catch (_: Throwable) {
        }

        return out.toString()
    }

    private fun readable(path: String): String = try {
        val f = java.io.File(path)
        if (!f.exists()) "missing" else "ok|" + f.readText().trim()
    } catch (t: Throwable) {
        "denied|" + (t.message ?: t.javaClass.simpleName)
    }

    /** Run a command and return its first output line, or the failure. */
    private fun runCapture(cmd: String): String = try {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val line = p.inputStream.bufferedReader().use { it.readLine() }.orEmpty()
        p.waitFor()
        if (line.isBlank()) "empty" else line.trim()
    } catch (t: Throwable) {
        "error|" + (t.message ?: t.javaClass.simpleName)
    }
}
