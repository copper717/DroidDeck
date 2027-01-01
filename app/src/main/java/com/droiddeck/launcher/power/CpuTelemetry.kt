package com.droiddeck.launcher.power

import java.io.File

internal class CpuTelemetry {
    data class Sample(val total: Int, val perCore: Map<Int, Int>, val source: String)
    private data class Ticks(val busy: Long, val idle: Long)
    private data class Snapshot(val source: String, val ticks: Map<String, Ticks>)

    private var previous: Snapshot? = null

    fun sample(proc: File, bridge: File, nowMs: Long, reset: Boolean): Sample? {
        if (reset) previous = null
        val current = read(proc, "proc") ?: bridge.takeIf {
            it.isFile && nowMs - it.lastModified() in 0L..3000L
        }?.let { read(it, "idle_bridge") }
        val before = previous
        previous = current
        if (current == null || before == null || current.source != before.source) return null
        val total = percent(before.ticks["cpu"], current.ticks["cpu"]) ?: return null
        val perCore = current.ticks.mapNotNull { (key, value) ->
            val id = key.removePrefix("cpu").toIntOrNull() ?: return@mapNotNull null
            percent(before.ticks[key], value)?.let { id to it }
        }.toMap()
        return Sample(total, perCore, current.source)
    }

    private fun read(file: File, source: String): Snapshot? = runCatching {
        val ticks = mutableMapOf<String, Ticks>()
        file.bufferedReader().use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (!line.startsWith("cpu")) break
                val fields = line.trim().split(Regex("\\s+"))
                val key = fields.first()
                if (key != "cpu" && key.removePrefix("cpu").toIntOrNull() == null) continue
                if (fields.size < 9) continue
                val values = fields.drop(1).take(8).mapNotNull { it.toLongOrNull()?.takeIf { n -> n >= 0 } }
                if (values.size != 8) continue
                ticks[key] = Ticks(values[0] + values[1] + values[2] + values[5] + values[6] + values[7],
                    values[3] + values[4])
            }
        }
        if ("cpu" in ticks) Snapshot(source, ticks) else null
    }.getOrNull()

    private fun percent(before: Ticks?, current: Ticks?): Int? {
        if (before == null || current == null) return null
        val busy = current.busy - before.busy
        val idle = current.idle - before.idle
        if (busy < 0 || idle < 0 || busy + idle <= 0) return null
        return (100.0 * busy / (busy + idle)).toInt()
    }
}
