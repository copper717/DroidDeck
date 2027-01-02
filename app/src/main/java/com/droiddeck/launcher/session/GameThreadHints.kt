package com.droiddeck.launcher.session

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.PowerManager
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.droiddeck.launcher.core.KernelFile
import com.droiddeck.launcher.gpu.SocNames
import com.droiddeck.launcher.power.PowerManager as DeckPowerManager
import com.droiddeck.launcher.wayland.WaylandCompositor
import java.io.File
import kotlin.math.abs

object GameThreadHints {
    private const val TAG = "GameThreadHints"
    private const val REPORT_MS = 50L
    private const val SCAN_EVERY = 20
    private const val ENTER = 0.6
    private const val LEAVE = 0.15
    private const val MAX_THREADS = 2
    private const val COOL_SOC_C = 82.0
    private const val HOT_SOC_C = 88.0
    private const val TOP_PROCESSES = 3
    private const val PACE_WINDOW_S = 3
    private const val PACE_LEAVE_S = 10
    private const val PACE_TOLERANCE = 0.08
    private const val PACED_SCAN_EVERY = 10

    private val NOT_GAMES = setOf("steam", "steamwebhelper")
    private const val MIN_PACED_FPS = 59.0
    private const val MIN_MEASURED_FPS = 10.0

    private val SOCS = setOf("CQ8725S", "SM8750", "SM8750P", "SM8550", "QCS8550", "SM8850")

    internal data class Timing(val targetNs: Long, val actualNs: Long)

    /** Programs that draw nothing, such as a headless benchmark, still need the boost. */
    private val UNMEASURED = Timing(targetNs = 10_000_000L, actualNs = 15_000_000L)

    private var worker: Thread? = null

    @Synchronized
    fun start(context: Context): String {
        if (!SessionPrefs.gameThreadHints(context)) return "game thread hints: off"
        if (!SessionState.running) return "game thread hints: stopped"
        if (SessionState.suspended) return "game thread hints: suspended"
        if (Build.VERSION.SDK_INT < 31 || !supported(SocNames.model())) return "game thread hints: not on this chip"
        val hm = context.getSystemService(PerformanceHintManager::class.java)
            ?: return "game thread hints: no PerformanceHintManager"
        val pm = context.getSystemService(PowerManager::class.java)
        worker?.interrupt()
        worker = Thread({ run(hm, pm, SocNames.normalizedModel(SocNames.model()) == "SM8850") }, "game-thread-hints").apply { isDaemon = true; start() }
        return "game thread hints: watching"
    }

    @Synchronized
    fun stop() {
        worker?.interrupt()
        worker = null
    }

    private fun run(hm: PerformanceHintManager, pm: PowerManager, conservative: Boolean) {
        val scanner = Scanner()
        var session: PerformanceHintManager.Session? = null
        var boosted = emptySet<Int>()
        var targetNs = 0L
        val frames = ArrayDeque<Pair<Long, Long>>()
        var pacedFor = 0
        val thermalGate = HintThermalGate(conservative)
        try {
            while (!Thread.currentThread().isInterrupted) {
                frames.addLast(WaylandCompositor.gameFrameCount() to System.nanoTime())
                if (frames.size > PACE_WINDOW_S + 1) frames.removeFirst()
                val fps = measuredFps(frames.first().first, frames.first().second, frames.last().first, frames.last().second)
                val refreshHz = SessionState.refreshHz.toDouble()
                val limit = frameLimit()
                val paced = frames.size > PACE_WINDOW_S && holdsPace(fps, refreshHz, limit)
                val timing = timing(fps, refreshHz, limit)
                pacedFor = if (paced) pacedFor + 1 else 0
                val soc = DeckPowerManager.recentMeasuredSoc()
                val now = android.os.SystemClock.elapsedRealtime()
                val safe = !pm.isPowerSaveMode && pm.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE
                val spare = !thermalGate.allowsHints(now, safe, soc, fps)
                val busy = if (!spare && scanDue(pacedFor, boosted)) scanner.sample(boosted) else {
                    if (spare) scanner.reset()
                    emptyMap()
                }
                val maxThreads = thermalGate.threadBudget(soc)
                val next = when {
                    spare || pacedFor >= PACE_LEAVE_S -> emptySet()
                    paced -> pick(boosted, busy.filterKeys { it in boosted }, maxThreads)
                    else -> pick(boosted, busy, maxThreads)
                }
                if (next != boosted) {
                    session = update(hm, session, next, timing.targetNs, targetNs)
                    targetNs = timing.targetNs
                    boosted = if (session == null) emptySet() else next
                    Log.i(TAG, (if (session == null && next.isNotEmpty()) "no session for " else "boosting ") +
                        next.joinToString { "${readName("/proc/$it/comm")}/$it ${((busy[it] ?: 0.0) * 100).toInt()}%" }.ifEmpty { "nothing" } +
                        " (game ${fps.toInt()} fps${if (paced) ", holding pace" else ""})")
                }

                val active = session
                if (active == null) {
                    Thread.sleep(REPORT_MS * SCAN_EVERY)
                } else {
                    if (timing.targetNs != targetNs) {
                        active.updateTargetWorkDuration(timing.targetNs)
                        targetNs = timing.targetNs
                    }
                    repeat(SCAN_EVERY) {
                        if (Thread.currentThread().isInterrupted) return
                        active.reportActualWorkDuration(timing.actualNs)
                        Thread.sleep(REPORT_MS)
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            Log.w(TAG, "stopped", t)
        } finally {
            session?.close()
            scanner.close()
        }
    }

    private fun update(hm: PerformanceHintManager, session: PerformanceHintManager.Session?, tids: Set<Int>,
                       targetNs: Long, previousTargetNs: Long): PerformanceHintManager.Session? =
        updateSession(session, tids,
            reuse = { active, threads ->
                if (Build.VERSION.SDK_INT >= 34) {
                    try {
                        active.setThreads(threads)
                        if (targetNs != previousTargetNs) active.updateTargetWorkDuration(targetNs)
                        true
                    } catch (t: RuntimeException) {
                        Log.w(TAG, "setThreads", t)
                        false
                    }
                } else false
            },
            close = { it.close() },
            create = { threads ->
                try {
                    hm.createHintSession(threads, targetNs)
                } catch (t: RuntimeException) {
                    Log.w(TAG, "createHintSession", t)
                    null
                }
            })

    internal class HintThermalGate(private val conservative: Boolean) {
        private var coolSince: Long? = null
        private var ready = false

        fun threadBudget(soc: Double?): Int =
            if (conservative && soc != null && soc > COOL_SOC_C) 1 else MAX_THREADS

        fun allowsHints(now: Long, safe: Boolean, soc: Double?, fps: Double): Boolean {
            val temp = soc?.takeIf { it.isFinite() }
            if (!safe || (temp != null && temp >= HOT_SOC_C) ||
                (conservative && (temp == null || !fps.isFinite() || fps < MIN_MEASURED_FPS))) {
                coolSince = null
                ready = false
                return false
            }
            if (!conservative || ready) return true
            if (temp == null || temp > COOL_SOC_C) {
                coolSince = null
                return false
            }
            val since = coolSince ?: now.also { coolSince = it }
            if (now - since >= 20_000L) ready = true
            return ready
        }
    }

    internal fun <S : Any> updateSession(session: S?, tids: Set<Int>, reuse: (S, IntArray) -> Boolean,
                                         close: (S) -> Unit, create: (IntArray) -> S?): S? {
        if (tids.isEmpty()) {
            session?.let(close)
            return null
        }
        val threads = tids.toIntArray()
        if (session != null && reuse(session, threads)) return session
        session?.let(close)
        return create(threads)
    }

    internal fun supported(soc: String): Boolean = SocNames.normalizedModel(soc) in SOCS

    internal fun holdsPace(fps: Double, refreshHz: Double, limit: Int = 0): Boolean {
        if (fps < MIN_MEASURED_FPS || refreshHz <= 0) return false
        if (limitApplies(limit, refreshHz)) return near(fps, limit.toDouble())
        if (fps < MIN_PACED_FPS) return false
        return (1..4).any { k -> refreshHz / k >= MIN_PACED_FPS && near(fps, refreshHz / k) }
    }

    internal fun timing(fps: Double, refreshHz: Double, limit: Int = 0): Timing {
        if (!(fps >= MIN_MEASURED_FPS) || refreshHz <= 0) return UNMEASURED
        val targetNs = frameNs(targetFps(fps, refreshHz, limit))
        val actualNs = frameNs(fps)
        return Timing(targetNs, if (holdsPace(fps, refreshHz, limit)) minOf(actualNs, targetNs) else actualNs)
    }

    internal fun measuredFps(firstCount: Long, firstNs: Long, lastCount: Long, lastNs: Long): Double =
        if (lastNs <= firstNs || lastCount <= firstCount) 0.0 else (lastCount - firstCount) * 1e9 / (lastNs - firstNs)

    private fun targetFps(fps: Double, refreshHz: Double, limit: Int): Double =
        if (limitApplies(limit, refreshHz)) limit.toDouble()
        else (4 downTo 1).map { refreshHz / it }
            .firstOrNull { it >= MIN_PACED_FPS && fps < it * (1 + PACE_TOLERANCE) } ?: refreshHz

    private fun limitApplies(limit: Int, refreshHz: Double) = limit > 0 && limit <= refreshHz + 0.5

    private fun frameNs(fps: Double) = (1e9 / fps).toLong()

    /** While the game holds its pace nothing gets boosted; a rare scan keeps the share each thread is compared with. */
    internal fun scanDue(pacedFor: Int, boosted: Set<Int>): Boolean =
        pacedFor < PACE_LEAVE_S || boosted.isNotEmpty() || pacedFor % PACED_SCAN_EVERY == 0

    internal fun frameLimit(): Int = SessionState.fpsLimit.takeIf { it > 0 && SessionState.noSteam }
        ?: WaylandCompositor.refreshTargetFrameRate().coerceAtLeast(0)

    private fun near(fps: Double, rate: Double) = abs(fps - rate) < PACE_TOLERANCE * rate

    internal fun pick(boosted: Set<Int>, busy: Map<Int, Double>, maxThreads: Int = MAX_THREADS): Set<Int> {
        val ranked = busy.entries
            .filter { (tid, share) -> share >= if (tid in boosted) LEAVE else ENTER }
            .sortedWith(compareByDescending<Map.Entry<Int, Double>> { it.key in boosted }.thenByDescending { it.value })
            .take(maxThreads)
            .toMutableList()
        if (ranked.isNotEmpty() && ranked.size == maxThreads && ranked.all { it.key in boosted }) {
            val weakest = ranked.minByOrNull { it.value }!!
            val challenger = busy.entries.filter { it.key !in boosted && it.value >= ENTER }.maxByOrNull { it.value }
            if (challenger != null && challenger.value - weakest.value >= 0.35) {
                ranked.remove(weakest)
                ranked.add(challenger)
            }
        }
        return ranked.map { it.key }.toSet()
    }

    internal fun threadShare(delta: Long, hz: Double, seconds: Double, previous: Double?): Double? {
        if (delta < 0 || !hz.isFinite() || hz <= 0 || !seconds.isFinite() || seconds <= 0) return null
        val share = (delta / hz / seconds).coerceIn(0.0, 1.0)
        return if (previous == null) share else (share + previous) / 2
    }

    private fun readName(path: String) = try { File(path).readText().trim() } catch (_: Exception) { "?" }

    internal fun retainedThreads(boosted: Set<Int>, owners: Map<Int, Int>, top: Set<Int>, live: Set<Int>): Map<Int, Int> =
        buildMap {
            for (tid in boosted) {
                val pid = owners[tid] ?: continue
                if (pid !in top && pid in live) put(tid, pid)
            }
        }

    private class Scanner : AutoCloseable {
        private val self = Process.myPid()
        private val hz = Os.sysconf(OsConstants._SC_CLK_TCK).toDouble()
        private var lastNs = 0L
        private var lastProcess = HashMap<Int, Long>()
        private var lastThread = HashMap<Int, Long>()
        private var lastOwners = HashMap<Int, Int>()
        private var lastBusy = HashMap<Int, Double>()
        private var processStats = HashMap<Int, KernelFile>()
        private var threadStats = HashMap<Int, KernelFile>()
        private val stat = ByteArray(2048)

        fun sample(boosted: Set<Int>): Map<Int, Double> {
            val now = System.nanoTime()
            val seconds = (now - lastNs) / 1e9
            lastNs = now
            val process = HashMap<Int, Long>()
            val openProcesses = HashMap<Int, KernelFile>()
            File("/proc").list()?.forEach { entry ->
                val pid = entry.toIntOrNull() ?: return@forEach
                // Android hint sessions may only target threads belonging to our UID.
                if (pid == self || runCatching { Os.stat("/proc/$pid").st_uid }.getOrNull() != Process.myUid()) return@forEach
                val file = processStats.remove(pid) ?: KernelFile("/proc/$pid/stat")
                cpuTicks(file)?.let { process[pid] = it; openProcesses[pid] = file }
            }
            processStats.values.forEach { it.close() }
            processStats = openProcesses
            val top = process.entries
                .map { (pid, ticks) -> pid to ticks - (lastProcess[pid] ?: ticks) }
                .filter { (pid, delta) -> delta > 0 && pid != self }
                .sortedByDescending { it.second }
                .asSequence()
                .filter { (pid, _) -> readName("/proc/$pid/comm") !in NOT_GAMES }
                .take(TOP_PROCESSES)
                .toList()
            lastProcess = process
            val thread = HashMap<Int, Long>()
            val busy = HashMap<Int, Double>()
            val openThreads = HashMap<Int, KernelFile>()
            val owners = HashMap<Int, Int>()
            fun sampleThread(pid: Int, tid: Int) {
                val previousOwner = lastOwners[tid] == pid
                val file = (if (previousOwner) threadStats.remove(tid) else null) ?: KernelFile("/proc/$pid/task/$tid/stat")
                val ticks = cpuTicks(file) ?: return
                openThreads[tid] = file
                owners[tid] = pid
                thread[tid] = ticks
                if (previousOwner) lastThread[tid]?.let { before ->
                    threadShare(ticks - before, hz, seconds, lastBusy[tid])?.let { busy[tid] = it }
                }
            }
            for ((pid, _) in top) {
                File("/proc/$pid/task").list()?.forEach { entry ->
                    val tid = entry.toIntOrNull() ?: return@forEach
                    sampleThread(pid, tid)
                }
            }
            val topIds = top.mapTo(HashSet()) { it.first }
            for ((tid, pid) in retainedThreads(boosted, lastOwners, topIds, process.keys)) {
                if (readName("/proc/$pid/comm") !in NOT_GAMES) sampleThread(pid, tid)
            }
            threadStats.values.forEach { it.close() }
            threadStats = openThreads
            lastThread = thread
            lastOwners = owners
            lastBusy = busy
            return busy
        }

        private fun cpuTicks(file: KernelFile): Long? = parseCpuTicks(stat, file.read(stat)).also { if (it == null) file.close() }

        fun reset() {
            if (lastNs == 0L) return
            close()
            processStats.clear(); threadStats.clear()
            lastProcess.clear(); lastThread.clear(); lastOwners.clear(); lastBusy.clear()
            lastNs = 0L
        }

        override fun close() {
            processStats.values.forEach { it.close() }
            threadStats.values.forEach { it.close() }
        }
    }

    internal fun parseCpuTicks(stat: ByteArray, size: Int): Long? {
        if (size <= 0 || size > stat.size) return null
        // The task name can contain spaces and closing parentheses. Fields 14 and 15 are utime and stime.
        var pos = size - 1
        while (pos >= 0 && stat[pos] != ')'.code.toByte()) pos--
        if (pos < 0) return null
        pos += 2
        repeat(11) {
            while (pos < size && stat[pos] != ' '.code.toByte()) pos++
            pos++
        }
        var total = 0L
        repeat(2) {
            val start = pos
            var ticks = 0L
            while (pos < size && stat[pos] != ' '.code.toByte()) {
                val digit = stat[pos++].toInt() - '0'.code
                if (digit !in 0..9 || ticks > (Long.MAX_VALUE - digit) / 10) return null
                ticks = ticks * 10 + digit
            }
            if (pos == start || pos >= size || total > Long.MAX_VALUE - ticks) return null
            total += ticks
            pos++
        }
        return total
    }
}
