package com.framelens.service

import java.io.File

/**
 * Finding the temperature sensors worth reporting.
 *
 * ## Why this is not a fixed list
 *
 * The first version named three zones literally - "cpuss-0", "gpuss-0",
 * "skin-msm-therm" - which happened to be right on the development device and is
 * wrong almost everywhere else. Zone names come from the vendor's thermal driver:
 * MediaTek uses "mtktscpu", Samsung "exynos-therm", and even within Qualcomm the
 * numbering varies by platform (this device exposes cpuss-0..3, cpu-0-0..2 and
 * cpu-1-0..10, any of which is a defensible CPU reading).
 *
 * A hardcoded list fails in the worst possible way: the reading comes back empty,
 * which looks exactly like a permissions problem or a broken build. Naming the
 * candidates and matching by pattern means a device that uses none of them still
 * degrades to "no temperature" rather than to "wrong temperature".
 *
 * ## Resolution order
 *
 * Exact names first, in the order listed - these are what the current device
 * actually exposes, so the known-good case keeps its current numbers. Then a
 * prefix match, which is how an unlisted vendor gets a reading instead of a blank.
 */
object ThermalZones {

    /**
     * Zone name candidates per reported column, most specific first.
     *
     * A suffix wildcard ("cpuss") means "any zone whose type starts with this",
     * with the lowest remaining index winning, so cpuss-0 is preferred over
     * cpuss-3 without needing every index enumerated.
     *
     * A leading slash is an explicit sysfs path rather than a zone type. The battery
     * temperature lives under power_supply, not thermal, so it has to be expressible
     * here - otherwise it would need a second lookup path and the units handling
     * would diverge.
     */
    private val CANDIDATES: List<Pair<String, List<String>>> = listOf(
        "CpuTemp" to listOf(
            "cpuss-0", "cpuss", "cpu-0-0", "cpu-1-0", "cpu",
            // Snapdragon 660 and its contemporaries expose one sensor per tsens line
            // and no aggregate "cpu" zone at all; the lowest index is the usual
            // stand-in. msm_therm is the SoC case sensor, used when tsens is absent.
            "tsens_tz_sensor", "msm_therm",
            "mtktscpu", "cpu_therm", "soc_therm", "exynos-therm", "cpu-0-0-usr"
        ),
        "GpuTemp" to listOf(
            "gpuss-0", "gpuss", "gpu-0-0", "gpu",
            "mtktsgpu", "gpu_therm", "exynos-gpu", "gpu-0-0-usr"
        ),
        "DdrTemp" to listOf(
            "ddr-therm", "ddr", "mtktsddr", "exynos-ddr"
        ),
        "SkinTemp" to listOf(
            "skin-msm-therm", "skin-therm", "skin",
            // quiet_therm is the conventional body-temperature sensor on older
            // Qualcomm platforms; pmic sensors track the board rather than the skin.
            "quiet_therm", "quiet-therm", "xo_therm",
            "mtktswmt", "shell_front", "shell_back", "shell_frame", "board_therm"
        ),
        "BattTemp" to listOf(
            "/sys/class/power_supply/battery/temp",
            "batt-therm", "battery", "bms"
        )
    )

    /** Column name -> absolute path to that zone's temp file. */
    private var resolved: Map<String, String> = emptyMap()

    /** Column names this device can actually report, in display order. */
    val columns: List<String> get() = CANDIDATES.map { it.first }

    /** Resolved path for one column, or null when the device has no such sensor. */
    fun pathOf(column: String): String? = resolved[column]

    /** True once resolve() has run and found at least one sensor. */
    fun resolved(): Boolean = resolved.isNotEmpty()

    /**
     * Scan every zone once and map the candidates onto it.
     *
     * Reads 200 `type` files, which costs a few seconds, so callers do this once at
     * startup and then only touch the handful of paths it returns.
     */
    @Synchronized
    fun resolve() {
        if (resolved.isNotEmpty()) return

        // type name -> temp path, skipping zones with no readable type.
        val found = LinkedHashMap<String, String>()
        for (i in 0 until 200) {
            val dir = File("/sys/class/thermal/thermal_zone$i")
            val type = try {
                File(dir, "type").readText().trim()
            } catch (_: Throwable) {
                continue
            }
            if (type.isEmpty()) continue
            val temp = File(dir, "temp")
            if (temp.isFile) found[type] = temp.absolutePath
        }

        val out = LinkedHashMap<String, String>()
        for ((col, names) in CANDIDATES) {
            out[col] = pick(found, names) ?: continue
        }
        resolved = out
    }

    /** Exact name, then explicit path, then a numbered family with the lowest index. */
    private fun pick(found: Map<String, String>, names: List<String>): String? {
        for (n in names) {
            found[n]?.let { return it }
        }
        for (n in names) {
            if (!n.startsWith("/")) continue
            if (File(n).isFile) return n
        }
        for (n in names) {
            // A candidate names a family, and the members may be numbered with or
            // without a separator: cpuss-0 (Qualcomm 8-series) and tsens_tz_sensor0
            // (Snapdragon 660) are both "the first of its kind". Matching only the
            // dashed form silently found nothing on the 660, so every temperature
            // column came back empty on that device even though the sensors were
            // there and readable.
            val matches = found.filterKeys { it == n || it.startsWith("$n-") || it.startsWith("$n") && it.getOrNull(n.length)?.isDigit() == true }
            if (matches.isEmpty()) continue
            val best = matches.keys.minByOrNull { suffixNumber(it, n) } ?: continue
            return matches[best]
        }
        return null
    }

    /** Trailing integer after [prefix], or a large number when there is none. */
    private fun suffixNumber(name: String, prefix: String): Int {
        val tail = name.removePrefix(prefix).trimStart('-')
        return tail.toIntOrNull() ?: Int.MAX_VALUE
    }

    /**
     * Temperature in degrees Celsius, or 0 when unreadable.
     *
     * Three scales are in use, and one device can mix all of them - this Snapdragon 660
     * exposes millidegrees (pm660_tz 41438), tenths (tsens_tz_sensor0 458) and plain
     * degrees (msm_therm 40) side by side. The scale is therefore inferred per value:
     *
     *     >= 1000   millidegrees   41438 -> 41.4
     *     >= 200    tenths          458 -> 45.8
     *     else      already °C       40 -> 40.0
     *
     * The boundaries come from what is physically possible: 458 cannot be degrees and
     * 40 cannot be tenths, so the magnitudes separate themselves.
     *
     * A large negative value marks an absent sensor (-40 or -273000 depending on the
     * driver); both are returned as 0 so the caller treats them as missing.
     */
    fun readCelsius(path: String): Double = try {
        val raw = File(path).readText().trim().toDoubleOrNull() ?: 0.0
        when {
            raw < 0.0 -> 0.0                      // absent / disconnected sensor
            raw >= 1000.0 -> raw / 1000.0         // millidegrees
            raw >= 200.0 -> raw / 10.0            // tenths of a degree
            raw > 0.0 -> raw                      // already Celsius
            else -> 0.0
        }
    } catch (_: Throwable) {
        0.0
    }
}
