package com.droiddeck.launcher.power

/**
 * Opt-in software pacing. Only the session's own display/limiter is in scope; no sysfs writes.
 * Ten-second samples are already available from performance telemetry. A target is lowered only
 * after sustained missed frames (or a thermal warning). Recovery requires two minutes of
 * stable, cool samples and advances one tier at a time.
 * A restart or an explicit change of the requested target starts a fresh trial.
 */
internal class SmartPacing(maxFps: Int) {
    private val ceiling = supportedTarget(maxFps)
    var target: Int = 0
        private set
    private var warming = 0
    private var missed = 0
    private var recovery = 0
    private var predictedHot = 0

    fun sample(
        fps: Double?,
        batteryC: Double?,
        thermalStatus: Int?,
        headroom: Double? = null,
        gpuBusyPct: Int? = null,
        memoryPressure: Boolean = false,
        measuredSocC: Double? = null,
    ): Int {
        // Android reports SEVERE as 3. A conservative battery trigger is additional, not a replacement.
        if ((thermalStatus != null && thermalStatus >= 3) || (batteryC != null && batteryC >= 43.0)) {
            predictedHot = 0
            target = minOf(ceiling, 30)
            missed = 0
            recovery = 0
            return target
        }
        val forecast = headroom?.takeIf { it.isFinite() && it >= 0.0 }
        val soc = measuredSocC?.takeIf { it.isFinite() }
        if ((forecast != null && forecast >= 0.85) || (soc != null && soc >= 88.0)) {
            recovery = 0
            if (++predictedHot >= 2) {
                target = when (target) {
                    0 -> minOf(ceiling, 40)
                    60 -> 40
                    40 -> 30
                    else -> target
                }
                predictedHot = 0
                missed = 0
                return target
            }
        } else predictedHot = 0
        if (fps == null || !fps.isFinite() || fps < 1.0) {
            warming = 0
            missed = 0
            recovery = 0
            return target
        }
        if (target == 0) {
            if (++warming >= 3) target = ceiling
            return target
        }
        if (fps < target * 0.85) {
            recovery = 0
            if (++missed >= 3) {
                target = when (target) {
                    60 -> 40
                    40 -> 30
                    else -> target
                }
                missed = 0
            }
        } else {
            missed = 0
            val cool = batteryC != null && batteryC.isFinite() && batteryC <= 39.0 &&
                thermalStatus != null && thermalStatus in 0..1 &&
                (forecast == null || forecast <= 0.65) && (soc == null || soc <= 82.0)
            val hasHeadroom = (gpuBusyPct == null || gpuBusyPct < 90) && !memoryPressure
            if (target < ceiling && cool && hasHeadroom && fps >= target * 0.97) {
                if (++recovery >= 12) {
                    target = minOf(ceiling, if (target == 30) 40 else 60)
                    recovery = 0
                }
            } else recovery = 0
        }
        return target
    }

    companion object {
        val targets = listOf(30, 40, 60)
        fun supportedTarget(fps: Int): Int = fps.takeIf { it in targets } ?: 60

        /** Existing manual limit wins. Steam retains ownership of its own frame limiter. */
        fun sessionLimit(manual: Int, smart: Int, noSteam: Boolean): Int =
            if (manual > 0 || !noSteam) manual else smart
    }
}

