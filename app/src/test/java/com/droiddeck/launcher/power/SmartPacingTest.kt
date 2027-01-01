package com.droiddeck.launcher.power

import org.junit.Assert.assertEquals
import org.junit.Test

class SmartPacingTest {
    @Test fun learnsThenDropsOnlyAfterThreeMissedWindows() {
        val p = SmartPacing(60)
        repeat(2) { assertEquals(0, p.sample(56.0, 38.0, 0)) }
        assertEquals(60, p.sample(56.0, 38.0, 0))
        repeat(2) { assertEquals(60, p.sample(38.0, 41.0, 0)) }
        assertEquals(40, p.sample(38.0, 41.0, 0))
        repeat(10) { assertEquals(40, p.sample(55.0, 38.0, 0)) }
    }

    @Test fun missingWindowBreaksMissedStreak() {
        val p = SmartPacing(40)
        repeat(3) { p.sample(38.0, 40.0, 0) }
        repeat(2) { p.sample(25.0, 40.0, 0) }
        p.sample(null, 40.0, 0)
        repeat(2) { assertEquals(40, p.sample(25.0, 40.0, 0)) }
        assertEquals(30, p.sample(25.0, 40.0, 0))
    }

    @Test fun thermalWarningLowersTargetAndDelaysRecovery() {
        val p = SmartPacing(60)
        assertEquals(30, p.sample(null, 43.0, 0))
        repeat(10) { assertEquals(30, p.sample(55.0, 39.0, 0)) }
        assertEquals(30, SmartPacing(60).sample(null, null, 3))
    }

    @Test fun recoversOneTierAfterTwelveCoolWindows() {
        val p = SmartPacing(60)
        assertEquals(30, p.sample(null, 43.0, 0))
        repeat(11) { assertEquals(30, p.sample(30.0, 39.0, 0)) }
        assertEquals(40, p.sample(30.0, 39.0, 0))
        repeat(11) { assertEquals(40, p.sample(40.0, 39.0, 0)) }
        assertEquals(60, p.sample(40.0, 39.0, 0))
    }

    @Test fun missingThermalDataBreaksRecovery() {
        val p = SmartPacing(40)
        p.sample(null, 43.0, 0)
        repeat(11) { p.sample(30.0, 39.0, 0) }
        assertEquals(30, p.sample(30.0, 39.0, null))
        repeat(11) { assertEquals(30, p.sample(30.0, 39.0, 0)) }
        assertEquals(40, p.sample(30.0, 39.0, 0))
        repeat(20) { assertEquals(40, p.sample(40.0, 39.0, 0)) }
    }

    @Test fun predictedThermalPressureDropsOneTierAfterTwoWindows() {
        val p = SmartPacing(60)
        repeat(3) { p.sample(60.0, 38.0, 0) }
        assertEquals(60, p.sample(60.0, 38.0, 0, 0.9))
        assertEquals(40, p.sample(60.0, 38.0, 0, 0.9))
        repeat(11) { assertEquals(40, p.sample(40.0, 38.0, 0, 0.75)) }
        assertEquals(40, p.sample(40.0, 38.0, 0, 0.75))
    }

    @Test fun unsupportedHeadroomRetainsBatteryFallback() {
        val p = SmartPacing(60)
        assertEquals(30, p.sample(null, 43.0, 0, Double.NaN))
        repeat(11) { assertEquals(30, p.sample(30.0, 39.0, 0, Double.NaN)) }
        assertEquals(40, p.sample(30.0, 39.0, 0, Double.NaN))
    }

    @Test fun saturatedGpuPreventsRecoveryEvenWhenFramesMeetTarget() {
        val p = SmartPacing(60)
        assertEquals(30, p.sample(null, 43.0, 0))
        repeat(11) { assertEquals(30, p.sample(30.0, 38.0, 0, gpuBusyPct = 70)) }
        repeat(20) { assertEquals(30, p.sample(30.0, 38.0, 0, gpuBusyPct = 95)) }
        repeat(11) { assertEquals(30, p.sample(30.0, 38.0, 0, gpuBusyPct = 89)) }
        assertEquals(40, p.sample(30.0, 38.0, 0, gpuBusyPct = 89))
    }

    @Test fun memoryPressureBreaksRecoveryButDoesNotForceLowerTarget() {
        val p = SmartPacing(60)
        repeat(3) { p.sample(60.0, 38.0, 0) }
        repeat(20) { assertEquals(60, p.sample(60.0, 38.0, 0, memoryPressure = true)) }
        p.sample(null, 43.0, 0)
        repeat(11) { assertEquals(30, p.sample(30.0, 38.0, 0)) }
        assertEquals(30, p.sample(30.0, 38.0, 0, memoryPressure = true))
        repeat(11) { assertEquals(30, p.sample(30.0, 38.0, 0)) }
        assertEquals(40, p.sample(30.0, 38.0, 0))
    }

    @Test fun manualAndSteamKeepTheirLimit() {
        assertEquals(45, SmartPacing.sessionLimit(45, 30, true))
        assertEquals(0, SmartPacing.sessionLimit(0, 30, false))
        assertEquals(30, SmartPacing.sessionLimit(0, 30, true))
        assertEquals(0, SmartPacing.sessionLimit(0, 0, true))
    }
    @Test fun `measured SoC stress lowers pacing and blocks recovery until cool`() {
        val pacing = SmartPacing(60)
        repeat(3) { pacing.sample(60.0, 35.0, 0, measuredSocC = 75.0) }
        assertEquals(60, pacing.target)
        repeat(2) { pacing.sample(60.0, 35.0, 0, measuredSocC = 90.0) }
        assertEquals(40, pacing.target)
        repeat(15) { pacing.sample(40.0, 35.0, 0, measuredSocC = 85.0) }
        assertEquals(40, pacing.target)
        repeat(12) { pacing.sample(40.0, 35.0, 0, measuredSocC = 80.0) }
        assertEquals(60, pacing.target)
    }
}

