package com.droiddeck.launcher.power

import java.io.File

internal class PowerSensors(private val privileged: SysFs?) {
    internal data class ZoneReading(val zone: String, val type: String, val raw: Int?, val celsius: Double?)
    private data class Zone(val name: String, val type: String, val path: String)
    private val zones: List<Zone>
    private val direct: Boolean

    init {
        val all = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty()
            .mapNotNull { z -> RealSysFs.read("${z.path}/type")?.let { Zone(z.name, it, "${z.path}/temp") } }
            .filter { zone -> SOC.any { zone.type.startsWith(it) } }
        val readable = all.filter { RealSysFs.read(it.path)?.toIntOrNull() != null }
        direct = readable.isNotEmpty()
        zones = if (direct) readable else all
    }

    fun readings(): List<ZoneReading> {
        val values = if (direct) RealSysFs.readMany(zones.map { it.path })
            else privileged?.readMany(zones.map { it.path }).orEmpty()
        return zones.map { zone ->
            val raw = values[zone.path]?.toIntOrNull()
            ZoneReading(zone.name, zone.type, raw, celsius(raw))
        }
    }

    fun socC(): Double? = hottest(readings())

    companion object {
        private val SOC = listOf("cpu-", "cpuss", "cpu", "gpuss", "gpu")

        internal fun celsius(raw: Int?): Double? =
            raw?.takeIf { it in 1..200_000 }?.let { if (it > 1000) it / 1000.0 else it.toDouble() }

        internal fun hottest(readings: List<ZoneReading>): Double? =
            readings.mapNotNull { it.celsius }.maxOrNull()

        // Named hardware trip nodes may report a fixed threshold instead of a live temperature.
        // Classify them for diagnostics only: the privileged safety guard still sees every reading.
        internal fun hardwareTrip(reading: ZoneReading): Boolean =
            reading.type.matches(Regex("^(cpu|gpu)-hw-trip(-[0-9]+)?$"))

        internal fun hottestMeasured(readings: List<ZoneReading>): Double? =
            hottest(readings.filterNot(::hardwareTrip))
    }
}
