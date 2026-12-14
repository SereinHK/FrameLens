package com.framelens.service

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * File and command access for the UserService.
 *
 * It runs as the shell user (uid 2000), so plain java.io reads of /proc and /sys
 * work without any su call, and Runtime.exec runs with shell privileges.
 */
internal object Shell {

    /** Read a small text file. Returns null when unreadable; never throws. */
    fun read(path: String): String? = try {
        val f = File(path)
        if (f.canRead()) f.readText() else null
    } catch (_: Throwable) {
        null
    }

    /**
     * Run a command and capture stdout.
     *
     * Note the stdout-before-waitFor() ordering: waiting first deadlocks as soon
     * as the child fills the pipe buffer (>64 KB). dumpsys output is routinely
     * larger than that, so the stream is drained first.
     */
    fun exec(cmd: String, timeoutSec: Long = 10): String {
        var proc: Process? = null
        return try {
            proc = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(false).start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            if (!proc.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                out
            } else out
        } catch (t: Throwable) {
            try { proc?.destroyForcibly() } catch (_: Throwable) {}
            ""
        }
    }

    /** uid of the current process - 2000 for shell, 0 for root. */
    fun uid(): Int = try {
        android.system.Os.getuid()
    } catch (_: Throwable) {
        -1
    }
}
