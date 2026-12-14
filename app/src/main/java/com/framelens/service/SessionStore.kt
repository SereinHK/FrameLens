package com.framelens.service

import android.system.Os
import java.io.File

/**
 * Where a session's CSV files live.
 *
 * This is not a free choice. The sampler runs as a Shizuku UserService, i.e. in
 * its own process under the shell identity (uid 2000), NOT as the app. Its
 * `Context.filesDir` is therefore /data/user/2000/... and the app's private
 * directory /data/user/0/<app> is off limits to it - an earlier version passed
 * the app's path into the service and the service died with
 * `EACCES (Permission denied)` the moment the telemetry thread opened the file.
 *
 * So the writer picks the location, and it picks the one both sides can reach:
 * /data/local/tmp is writable by shell, and its files are world readable, which
 * lets the app pull the series back for display.
 *
 * A side benefit: `adb pull` can read these directly, so a session can be taken
 * off the device and analysed on a PC without the app's help.
 */
internal object SessionStore {

    /** Root of all sessions. Created on demand by the sampler. */
    private const val ROOT = "/data/local/tmp/framelens"

    /** 0666 so the app and adb can read what the shell user wrote. */
    private const val FILE_MODE = 438 // 0o666

    class Session(val dir: File, val frames: File, val samples: File, val markers: File)

    fun create(label: String): Session {
        val root = File(ROOT)
        if (!root.exists()) root.mkdirs()
        try {
            Os.chmod(ROOT, 511) // 0o777: anyone may traverse and add entries
        } catch (_: Throwable) {
        }

        val safe = label.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val stamp = System.currentTimeMillis()
        val dir = File(root, "${safe}_$stamp")
        dir.mkdirs()
        try {
            Os.chmod(dir.absolutePath, 511)
        } catch (_: Throwable) {
        }

        return Session(
            dir = dir,
            frames = File(dir, "frames.csv"),
            samples = File(dir, "telemetry.csv"),
            markers = File(dir, "markers.csv")
        )
    }

    /**
     * Relax a file's mode after it has been written.
     *
     * The process umask leaves new files at 0644; opening them up afterwards is
     * what makes them readable across the uid boundary.
     */
    fun publish(file: File) {
        try {
            if (file.exists()) Os.chmod(file.absolutePath, FILE_MODE)
        } catch (_: Throwable) {
        }
    }

    /** Sessions currently on disk, newest first. */
    fun list(): List<File> {
        val dirs = File(ROOT).listFiles() ?: return emptyList()
        return dirs.filter { it.isDirectory }.sortedByDescending { it.name }
    }

    /** The directory sessions live in, for callers that must build a path from a name. */
    fun root(): String = ROOT
}
