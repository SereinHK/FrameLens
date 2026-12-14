// AIDL surface between the app process and the Shizuku UserService.
//
// Deliberately scalar-only. Every call crosses a binder boundary that costs
// hundreds of milliseconds, and the frame stream produces thousands of
// timestamps per second, so bulk data is NOT marshalled here. The UserService
// (which runs as shell, uid 2000) writes the two CSV series itself and only
// counters/flags travel over binder.
//
// Note the direction of the file paths: they are returned BY the service, not
// passed TO it. The service cannot write into the app's private directory - it
// runs under a different uid and SELinux domain - so it chooses the location.
// See service/SessionStore.
package com.framelens;

interface ISamplerService {

    // Reserved: Shizuku calls this to destroy the service. The value 16777114 is
    // mandated by the Shizuku server (16777115 on the wire, 16777114 in AIDL).
    void destroy() = 16777114;

    /**
     * Begin sampling.
     * @param packageName  target app whose render layer should be watched
     * @param intervalMs   telemetry sampling period for the CPU/temperature poll
     * @return empty string on success, otherwise a human-readable error
     */
    String start(String packageName, int intervalMs) = 1;

    /** Stop sampling and flush both files. */
    void stop() = 2;

    /** True while a capture is running. */
    boolean isRunning() = 3;

    /** 0.0 when nothing has been measured yet. */
    double getFps() = 4;

    /** Median frame interval in ms, the basis for the target cap. */
    double getFrameTimeMs() = 5;

    /** Frame intervals recorded so far in the current session. */
    int getFrameCount() = 6;

    /** Telemetry samples written so far. */
    int getSampleCount() = 7;

    /** Resolved SurfaceFlinger layer name, or empty before start(). */
    String getLayer() = 8;

    /** Panel refresh rate in Hz, 0 when unknown. */
    double getRefreshRate() = 9;

    /** Errors accumulated during capture; cleared on start(). */
    String getLastError() = 10;

    /** uid the service is actually running as (2000 for shell, 0 for root). */
    int getUid() = 11;

    /** Absolute path of the frame-series CSV, empty before start(). */
    String getFramesPath() = 12;

    /** Absolute path of the telemetry CSV, empty before start(). */
    String getSamplesPath() = 13;

    /** Absolute path of this session's directory. */
    String getSessionDir() = 14;

    /**
     * Frames seen in the last completed one-second window.
     *
     * When this is 0 the screen is not updating, which is different from not
     * having measured anything at all - the UI says so rather than showing a
     * blank rate.
     */
    int getFramesInWindow() = 15;

    /**
     * Probe every known device-side frame-rate source and report what works.
     *
     * This exists because the answer is device-specific and cannot be reasoned
     * out from the outside. The same probe run as shell (uid 2000) is denied on
     * this hardware, and the only way to learn whether a source is usable is to
     * try it from the identity this service actually runs as. Returns one line
     * per source, formatted "name|status|value".
     */
    String probeSources() = 16;

    /**
     * The display driver's own frame rate, read as-is.
     *
     * Returns the raw payload (this device reports "fps: N duration:... frame_count:N")
     * or an error marker. It exists to cross-check the latency parser against an
     * independent counter: if the two disagree the parsed series is wrong, and if
     * they agree the measurement is corroborated from outside the app.
     *
     * Only readable as root on this hardware, which is why it is a probe rather
     * than a source.
     */
    String getMeasuredFpsRaw() = 17;

    /**
     * Record an event marker at the current instant.
     *
     * A recording shows that the rate dropped; only the player knows what they were
     * doing when it did. Markers put that context on the timeline so a stall can be
     * attributed - an isolated dip while running across open ground is a different
     * finding from one mid-firefight, and without the distinction the two look
     * identical in the data.
     *
     * Replaces an earlier runDeviceScript() scratch hook, which was removed along
     * with the debug button that drove it; the AIDL surface should not carry unused
     * entry points.
     *
     * @return markers recorded so far, or -1 when no capture is running
     */
    int markEvent() = 18;

    /** Markers recorded in the current session. */
    int getMarkerCount() = 19;

    /**
     * Package name of the app currently in the foreground, or empty if unknown.
     *
     * Used to end a capture when the user leaves the target app. Leaving is not a
     * cosmetic problem: the frame reader follows a layer owned by the target, and
     * once that app is backgrounded the layer stops producing frames while the
     * session keeps recording - so the tail of the file describes whatever is on
     * screen instead, and the session's averages silently include it.
     *
     * Read from `dumpsys activity activities`, which reports the top resumed activity.
     * That is the authoritative record and is reachable from this service's identity;
     * window focus is a weaker signal because transient overlays take it.
     */
    String getForegroundPackage() = 20;

    /**
     * Percentage of frames over the last second that missed their deadline.
     *
     * The frame rate alone cannot express a stutter. One dropped frame out of 120
     * moves the average by about 1 fps - invisible on a readout - while that frame is
     * held on screen for twice as long, which the eye notices at once. A session can
     * therefore feel uneven while reading a steady "120 fps", and this is the number
     * that says so.
     *
     * Uses the same rule as the reports: a frame is janky when its interval exceeds
     * 1.5x the target frame budget.
     */
    double getJankPercent() = 21;

    /**
     * Delete one session directory, by name, under the sampler's own root.
     *
     * The app cannot do this itself. Sessions live in /data/local/tmp/framelens so that
     * a world-readable path can be shared with this service, but the directory carries
     * the shell_data_file SELinux label, which an untrusted app may read through and not
     * write to. Deleting a file needs write permission on its parent, so the app's own
     * deleteRecursively() returns false and changes nothing - while reporting success.
     *
     * Taking a bare directory name rather than a path keeps this from becoming a
     * general-purpose delete: the service rejects anything containing a separator or
     * "..", and joins it onto its own root.
     *
     * @return true when the directory is gone afterwards
     */
    boolean deleteSession(String dirName) = 22;
}
