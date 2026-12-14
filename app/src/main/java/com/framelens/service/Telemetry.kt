package com.framelens.service

// Device telemetry for one sample, formatted as a CSV row.
//
// Everything here is a plain file read under /sys or /proc. The UserService runs
// as the shell user (uid 2000) which holds AID_READPROC, so no root is required.
//
// Two sources verified on a OnePlus Ace 2 Pro / ColorOS 15 that are NOT available
// to an ordinary app but ARE to this service:
//   /proc/stat                             - per-core utilisation (needs readproc)
//   /sys/class/thermal/thermal_zoneN/temp  - sensor temperatures
//
// Known-hard limits on that device, handled by leaving fields empty rather than
// inventing values:
//   /sys/kernel/gpu                        - permission denied even to shell, so
//   /sys/class/kgsl                          GPU frequency and load cannot be read
//   /sys/class/power_supply/battery        - permission denied; battery figures
//                                            come from `dumpsys battery` instead
//
// NOTE: these are line comments on purpose. A block comment cannot contain a
// path ending in a glob star, because the star followed by the closing slash
// terminates the comment early - which silently turns the rest of the file into
// bare code. That mistake cost a build cycle here.
internal object Telemetry {

    const val COLS = "Time,CpuTemp,GpuTemp,DdrTemp,SkinTemp,BattTemp,DDR,L3,LLCC," +
            "BattCurrent,BattVoltage,BattLevel,ChargeCounter," +
            "Freq0,Freq1,Freq2,Freq3,Freq4,Freq5,Freq6,Freq7," +
            "Util0,Util1,Util2,Util3,Util4,Util5,Util6,Util7," +
            "KernelFps,BattMaNow,PowerNowW,BattWh,BattSoh,DumpsysMa"

    /**
     * Column order of the per-zone temperatures we report.
     *
     * The paths come from ThermalZones, which resolves them against what the device
     * actually exposes. A column whose zone cannot be found is written as an empty
     * field rather than dropped, so the CSV keeps a fixed shape across devices and a
     * reader does not have to guess what a missing column means.
     */
    private val ZONE_COLS: List<String> = ThermalZones.columns

    private var prevStat: Map<String, LongArray>? = null
    private var startNs = 0L

    fun begin() {
        startNs = System.nanoTime()
        prevStat = null
        // Reading all ~112 thermal zones costs a few seconds, which would stretch a 1 s
        // sampling interval, so the type->path table is built once up front and each
        // sample then touches only the handful of files it returns.
        ThermalZones.resolve()
    }

    /** One CSV row. Never throws; missing values are written as empty fields. */
    fun sample(): String {
        val now = System.currentTimeMillis()
        val elapsed = (System.nanoTime() - startNs) / 1e9

        val freq = IntArray(8)
        for (c in 0 until 8) {
            freq[c] = Shell.read("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq")
                ?.trim()?.toIntOrNull() ?: 0
        }

        val util = readCoreUtil()

        val ddr = Shell.read("/sys/devices/system/cpu/bus_dcvs/DDR/cur_freq")?.trim()?.toIntOrNull() ?: 0
        val l3 = Shell.read("/sys/devices/system/cpu/bus_dcvs/L3/cur_freq")?.trim()?.toIntOrNull() ?: 0
        val llcc = Shell.read("/sys/devices/system/cpu/bus_dcvs/LLCC/cur_freq")?.trim()?.toIntOrNull() ?: 0

        val temps = HashMap<String, String>()
        for (col in ZONE_COLS) {
            val path = ThermalZones.pathOf(col) ?: continue
            val c = ThermalZones.readCelsius(path)
            if (c == 0.0) continue
            temps[col] = String.format("%.1f", c)
        }

        var battCurrent = ""
        var battVoltage = ""
        var battLevel = ""
        var chargeCounter = ""
        val battery = Shell.exec("dumpsys battery")
        for (line in battery.lineSequence()) {
            val t = line.trim()
            when {
                t.startsWith("Battery current") ->
                    battCurrent = t.substringAfter(':').trim()
                // "voltage:" inside the real Battery Service state is the battery
                // rail; "Charger voltage" is the USB rail and must not be used for power.
                t.startsWith("voltage:") && battVoltage.isEmpty() ->
                    battVoltage = t.substringAfter(':').trim()
                t.startsWith("level:") ->
                    battLevel = t.substringAfter(':').trim()
                t.startsWith("Charge counter:") ->
                    chargeCounter = t.substringAfter(':').trim()
            }
        }

        val sb = StringBuilder()
        sb.append(String.format("%.2f", elapsed))
        for (col in ZONE_COLS) sb.append(',').append(temps[col] ?: "")
        sb.append(',').append(ddr).append(',').append(l3).append(',').append(llcc)
        sb.append(',').append(battCurrent).append(',').append(battVoltage)
        sb.append(',').append(battLevel).append(',').append(chargeCounter)
        for (c in 0 until 8) sb.append(',').append(freq[c])
        for (c in 0 until 8) sb.append(',').append(util.getOrElse(c) { "" })
        sb.append(',').append(readKernelFps())
        appendPower(sb, battCurrent, battVoltage)
        return sb.toString()
    }

    /**
     * Battery current and power, preferring sysfs over parsed text.
     *
     * `/sys/class/power_supply/battery/` is readable from this service because it
     * runs as root, and its units are unambiguous:
     *
     *     current_now  214       -> milliamps
     *     voltage_now  3880000   -> microvolts
     *
     * The earlier implementation parsed `dumpsys battery`, whose ColorOS-private
     * "Battery current" line carries no unit at all. That was workable - the two
     * agree closely (214 vs 187 mA) - but sysfs is authoritative and costs one file
     * read instead of spawning a process and scraping text.
     *
     * Note this is NOT the reason Scene uses BatteryManager. Scene runs inside an
     * app process and takes the framework route because it needs no privilege;
     * this service has no Context, and it needs none, because root reaches the same
     * values directly.
     */
    private fun appendPower(sb: StringBuilder, dumpsysCurrent: String, dumpsysVoltage: String) {
        // current_now is milliamps on some platforms and microamps on others, with
        // nothing in the node to say which. The two devices in hand disagree: a ColorOS
        // flagship reports 214 (mA, cross-checked against `dumpsys battery`'s 187), while
        // an Android 10 Snapdragon 660 reports 550292 - the same reading in microamps.
        //
        // Reading that as milliamps produced "488281 mA" and a 1907 W power figure. The
        // error is 1000x but it still looks like a number rather than a failure, which is
        // what makes it worth detecting rather than documenting.
        //
        // The ranges cannot be confused in practice: a phone never draws 10 A, so any
        // magnitude that large must be microamps.
        val rawCurrent = Shell.read("/sys/class/power_supply/battery/current_now")
            ?.trim()?.toDoubleOrNull()
        val ma = rawCurrent?.let { if (Math.abs(it) >= 10_000.0) it / 1000.0 else it }
            ?: dumpsysCurrent.toDoubleOrNull()

        // Microvolts on this platform; the fallback is already millivolts.
        val uv = Shell.read("/sys/class/power_supply/battery/voltage_now")
            ?.trim()?.toDoubleOrNull()
        val mv = uv?.let { it / 1000.0 } ?: dumpsysVoltage.toDoubleOrNull()

        sb.append(',').append(ma?.let { String.format("%.1f", it) } ?: "")

        // P = U x I. The units here are easy to get wrong by 1000x and the mistake is
        // invisible - it just produces a four-figure wattage - so the arithmetic is
        // spelled out: microvolts x milliamps / 1e9 = watts
        //   (1e-6 V) x (1e-3 A) = 1e-9 W
        // With 3.877 V and 304 mA that gives 1.18 W, which is the right order for an
        // idle phone. Dividing by 1e6 instead yields 1179 W.
        val w = if (uv != null && ma != null) uv * ma / 1e9 else null
        sb.append(',').append(w?.let { String.format("%.2f", it) } ?: "")

        // Pack energy from the vendor's own capacity and full-charge voltage, so a
        // reader can check the wattage against the battery spec: 5000 mAh at 4.46 V
        // is about 22 Wh.
        val designUah = Shell.read("/sys/class/power_supply/battery/charge_full_design")
            ?.trim()?.toDoubleOrNull()
        val maxMv = Shell.read("/sys/class/power_supply/battery/voltage_max")
            ?.trim()?.toDoubleOrNull()
        val wh = if (designUah != null && maxMv != null) designUah * maxMv / 1e9 else null
        sb.append(',').append(wh?.let { String.format("%.1f", it) } ?: "")

        // Health, from the vendor node. A degraded pack explains a frame rate that
        // sags under load, so it belongs next to the power figures.
        val soh = Shell.read("/sys/class/oplus_chg/battery/battery_soh")?.trim()
        sb.append(',').append(soh ?: "")

        // The independent dumpsys reading, kept for auditing the above.
        sb.append(',').append(dumpsysCurrent.ifBlank { "" })
    }

    /**
     * The display driver's own frame rate, for cross-checking the latency parser.
     *
     * The payload is a structured string on this device:
     *
     *     fps: 0.0 duration:500000 frame_count:0
     *
     * The rate is recomputed from frame_count and duration rather than read from
     * the `fps` field: the driver's own figure lags by a window during transients,
     * and the two counters are what the measurement should actually agree with.
     *
     * Readable only as root, so the field is simply left blank when the file is
     * absent or denied - a blank column is honest, a fabricated zero is not.
     */
    private fun readKernelFps(): String {
        val text = Shell.read("/sys/class/drm/sde-crtc-0/measured_fps") ?: return ""
        var frames = -1L
        var durationUs = -1L
        var direct = ""
        for (tok in text.split(' ', '\n', '\t')) {
            val t = tok.trim()
            when {
                t.startsWith("frame_count:") ->
                    frames = t.substringAfter(':').toLongOrNull() ?: -1L
                t.startsWith("duration:") ->
                    durationUs = t.substringAfter(':').toLongOrNull() ?: -1L
                t.startsWith("fps:") ->
                    direct = t.substringAfter(':').trim()
            }
        }
        if (frames >= 0 && durationUs > 0) {
            return String.format("%.1f", frames * 1_000_000.0 / durationUs)
        }
        // Older kernels publish the bare rate instead of the counters.
        return direct.toDoubleOrNull()?.let { String.format("%.1f", it) } ?: ""
    }

    /**
     * Per-core utilisation from /proc/stat deltas.
     *
     * A single instantaneous read carries no utilisation information - the file
     * holds cumulative jiffies - so the previous snapshot is kept and only the
     * change between two reads yields a percentage. The aggregate "cpu " line is
     * skipped; only "cpuN" lines describe individual cores.
     */
    private fun readCoreUtil(): List<String> {
        val cur = HashMap<String, LongArray>()
        val text = Shell.read("/proc/stat") ?: return emptyList()
        for (line in text.lineSequence()) {
            if (!line.startsWith("cpu")) continue
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 6) continue
            val name = parts[0]
            if (name == "cpu") continue           // aggregate, not a core
            val idx = name.removePrefix("cpu").toIntOrNull() ?: continue
            val v = LongArray(5)
            // fields: user nice system idle iowait ...
            for (i in 0 until 5) v[i] = parts[i + 1].toLongOrNull() ?: 0
            cur[idx.toString()] = v
        }
        val prev = prevStat
        prevStat = cur
        if (prev == null) return emptyList()

        val out = ArrayList<String>(8)
        for (c in 0 until 8) {
            // Plain null checks rather than `?: run { ...; continue }`: jumping out
            // of an inline lambda is a Kotlin 2.2 language feature and this module
            // targets 2.1.
            val a = cur[c.toString()]
            val b = prev[c.toString()]
            if (a == null || b == null) { out.add(""); continue }
            var dTotal = 0L
            var dIdle = 0L
            for (i in 0 until 5) dTotal += a[i] - b[i]
            dIdle = (a[3] - b[3]) + (a[4] - b[4])   // idle + iowait
            if (dTotal <= 0) { out.add("0"); continue }
            val u = 100.0 * (dTotal - dIdle) / dTotal
            out.add(String.format("%.1f", u.coerceIn(0.0, 100.0)))
        }
        return out
    }
}
