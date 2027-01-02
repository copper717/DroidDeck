package com.droiddeck.launcher.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerGovernorTest {
    private fun governor() = AutoGovernor(bounds = intArrayOf(10, 10, 8), floors = intArrayOf(0, 0, 0))

    private fun ok(pressure: Double = 0.3) = AutoSample(60.0, 0.0, doubleArrayOf(pressure, pressure, pressure), 60.0)
    private fun slow(pressure: DoubleArray = doubleArrayOf(0.9, 0.5, 0.5)) = AutoSample(40.0, 0.0, pressure, 60.0)

    @Test fun startsAtTheBounds() {
        assertEquals(listOf(10, 10, 8), governor().ceilings.toList())
    }

    @Test fun lowersOneResourceOnceTheGameHasBeenSteady() {
        val g = governor()
        repeat(Bias.COOL.holdSeconds - 1) { assertEquals(false, g.tick(ok(), 60, Bias.COOL)) }
        assertTrue(g.tick(ok(), 60, Bias.COOL))
        assertEquals(1, g.ceilings.indices.count { g.ceilings[it] < intArrayOf(10, 10, 8)[it] })
        assertEquals(AutoStatus.LOWERING, g.status)
    }

    @Test fun cutsTwoStepsWhereThereIsPlentyOfRoom() {
        val g = governor()
        repeat(Bias.COOL.holdSeconds) { g.tick(AutoSample(60.0, 0.0, doubleArrayOf(0.1, 0.9, 0.9), 60.0), 60, Bias.COOL) }
        assertEquals(8, g.ceilings[0])
    }

    @Test fun undoesACutThatCostFramesAndDoesNotRepeatIt() {
        val g = governor()
        repeat(Bias.COOL.holdSeconds) { g.tick(ok(0.45), 60, Bias.COOL) }
        val cut = g.ceilings.indices.first { g.ceilings[it] < intArrayOf(10, 10, 8)[it] }
        val before = intArrayOf(10, 10, 8)[cut]
        assertTrue(g.tick(slow(), 60, Bias.COOL))
        assertEquals(before, g.ceilings[cut])
        assertEquals(AutoStatus.RAISING, g.status)
        repeat(60) { g.tick(ok(0.45), 60, Bias.COOL) }
        assertTrue(g.ceilings[cut] >= before)
    }

    @Test fun raisesTheMostPressedResourceWhenBehind() {
        val g = AutoGovernor(intArrayOf(10, 10, 8), intArrayOf(0, 0, 0), initial = intArrayOf(4, 4, 4))
        assertTrue(g.tick(AutoSample(40.0, 0.0, doubleArrayOf(0.2, 0.99, 0.3), 60.0), 60, Bias.COOL))
        assertEquals(listOf(4, 5, 4), g.ceilings.toList())
    }

    @Test fun maxBiasRaisesTwoSteps() {
        val g = AutoGovernor(intArrayOf(10, 10, 8), intArrayOf(0, 0, 0), initial = intArrayOf(4, 4, 4))
        g.tick(AutoSample(40.0, 0.0, doubleArrayOf(0.2, 0.99, 0.3), 60.0), 60, Bias.MAX)
        assertEquals(6, g.ceilings[1])
    }

    @Test fun lateFramesCountAsBehindEvenAtTheTargetRate() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(0), initial = intArrayOf(4))
        assertTrue(g.tick(AutoSample(60.0, 0.5, doubleArrayOf(0.9), 60.0), 60, Bias.COOL))
        assertEquals(5, g.ceilings[0])
    }

    @Test fun anUnreachableTargetIsReportedAndNothingMoves() {
        val g = AutoGovernor(intArrayOf(3, 3), intArrayOf(0, 0))
        repeat(AutoGovernor.UNREACHABLE_S + 2) { g.tick(slow(doubleArrayOf(1.0, 1.0)), 60, Bias.COOL) }
        assertEquals(AutoStatus.UNREACHABLE, g.status)
        assertEquals(listOf(3, 3), g.ceilings.toList())
    }

    @Test fun neverLeavesItsBounds() {
        val g = AutoGovernor(intArrayOf(5, 5), intArrayOf(2, 2))
        repeat(400) { g.tick(ok(0.05), 60, Bias.MAX) }
        assertTrue(g.ceilings.all { it in 2..5 })
        assertEquals(listOf(2, 2), g.ceilings.toList())
        repeat(100) { g.tick(slow(doubleArrayOf(1.0, 1.0)), 60, Bias.MAX) }
        assertTrue(g.ceilings.all { it in 2..5 })
    }

    @Test fun menusAndLoadingScreensAreIgnored() {
        val g = governor()
        repeat(50) { assertEquals(false, g.tick(AutoSample(0.0, 0.0, doubleArrayOf(0.0, 0.0, 0.0), 60.0), 60, Bias.COOL)) }
        assertEquals(listOf(10, 10, 8), g.ceilings.toList())
    }

    @Test fun aHotChipLosesAStepEvenWhileFramesHold() {
        val g = governor()
        var moved = false
        repeat(AutoGovernor.THERMAL_HOLD_S + 1) { moved = g.tick(AutoSample(60.0, 0.0, doubleArrayOf(0.5, 0.5, 0.5), 92.0), 60, Bias.COOL) || moved }
        assertTrue(moved)
        assertEquals(AutoStatus.THERMAL, g.status)
        assertEquals(1, g.ceilings.indices.count { g.ceilings[it] < intArrayOf(10, 10, 8)[it] })
    }

    @Test fun hotChipNeverRaisesClocksEvenWhenFramesAreLate() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(2), initial = intArrayOf(6))
        val hot = AutoSample(40.0, 0.5, doubleArrayOf(1.0), 92.0)
        repeat(AutoGovernor.THERMAL_HOLD_S - 1) { assertEquals(false, g.tick(hot, 60, Bias.MAX)) }
        assertEquals(6, g.ceilings[0])
        assertTrue(g.tick(hot, 60, Bias.MAX))
        repeat(30) { g.tick(hot, 60, Bias.MAX) }
        assertEquals(2, g.ceilings[0])
        assertEquals(AutoStatus.THERMAL, g.status)
        repeat(AutoGovernor.RECOVERY_HOLD_S - 1) { assertEquals(false, g.tick(slow(), 60, Bias.MAX)) }
        assertTrue(g.tick(slow(), 60, Bias.MAX))
    }

    @Test fun thermalProtectionContinuesWithoutFrames() {
        val g = governor()
        repeat(AutoGovernor.THERMAL_HOLD_S) {
            g.tick(AutoSample(0.0, 0.0, doubleArrayOf(0.0), 92.0), 60, Bias.COOL)
        }
        assertEquals(AutoStatus.THERMAL, g.status)
        assertEquals(27, g.ceilings.sum())
    }

    @Test fun aWarmBatteryLowersClocksAndBlocksRaising() {
        val g = AutoGovernor(intArrayOf(10, 10), intArrayOf(0, 0), initial = intArrayOf(6, 6))
        var moved = false
        repeat(AutoGovernor.THERMAL_HOLD_S + 1) {
            moved = g.tick(AutoSample(40.0, 0.5, doubleArrayOf(1.0, 1.0), 60.0, batteryC = 41.0), 60, Bias.MAX, batteryLimitC = 40) || moved
        }
        assertTrue(moved)
        assertEquals(AutoStatus.THERMAL, g.status)
        assertTrue(g.ceilings.all { it <= 6 })
        val cool = AutoSample(40.0, 0.5, doubleArrayOf(1.0, 1.0), 60.0, batteryC = 38.0)
        repeat(AutoGovernor.RECOVERY_HOLD_S - 1) { assertEquals(false, g.tick(cool, 60, Bias.MAX, batteryLimitC = 40)) }
        assertTrue(g.tick(cool, 60, Bias.MAX, batteryLimitC = 40))
    }

    @Test fun androidSevereThermalStatusBlocksRaisingWithoutSensorTemperature() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(2), initial = intArrayOf(6))
        repeat(AutoGovernor.THERMAL_HOLD_S) {
            g.tick(AutoSample(20.0, 1.0, doubleArrayOf(1.0), 0.0, systemThermalHot = true), 60, Bias.MAX)
        }
        assertEquals(AutoStatus.THERMAL, g.status)
        assertEquals(5, g.ceilings[0])
    }

    @Test fun learningRequiresSustainedFramesAndClearsOnHeat() {
        val g = AutoGovernor(intArrayOf(2), intArrayOf(2))
        repeat(AutoGovernor.LEARNING_STEADY_S - 1) { g.tick(ok(), 60, Bias.EVEN) }
        assertEquals(false, g.learningReady)
        g.tick(ok(), 60, Bias.EVEN)
        assertTrue(g.learningReady)
        g.tick(AutoSample(60.0, 0.0, doubleArrayOf(1.0), 92.0), 60, Bias.EVEN)
        assertEquals(false, g.learningReady)
    }

    @Test fun actualGpuPressurePrioritizesGpuWhileBehind() {
        val g = AutoGovernor(intArrayOf(10, 10, 8), intArrayOf(0, 0, 0), initial = intArrayOf(4, 4, 4))
        g.tick(slow(doubleArrayOf(0.2, 0.6, 0.98)), 60, Bias.EVEN)
        assertEquals(listOf(4, 4, 5), g.ceilings.toList())
        assertEquals(0.5, AutoGovernor.pressure(null, 100), 0.0)
        assertEquals(0.8, AutoGovernor.pressure(80, 100), 0.001)
    }

    @Test fun thermalRecoveryRequiresConsecutiveCoolSamples() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(2), initial = intArrayOf(6))
        val hot = AutoSample(30.0, 1.0, doubleArrayOf(1.0), 92.0)
        val nearLimit = AutoSample(30.0, 1.0, doubleArrayOf(1.0), 87.0)
        val cooled = AutoSample(30.0, 1.0, doubleArrayOf(1.0), 80.0)
        repeat(3) { g.tick(hot, 60, Bias.EVEN) }
        repeat(AutoGovernor.RECOVERY_HOLD_S - 1) { assertEquals(false, g.tick(cooled, 60, Bias.EVEN)) }
        assertEquals(false, g.tick(nearLimit, 60, Bias.EVEN))
        repeat(AutoGovernor.RECOVERY_HOLD_S - 1) { assertEquals(false, g.tick(cooled, 60, Bias.EVEN)) }
        assertTrue(g.tick(cooled, 60, Bias.EVEN))
    }

    @Test fun missingThermalReadingsNeverAuthorizeARaise() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(2), initial = intArrayOf(6))
        val unknown = AutoSample(30.0, 1.0, doubleArrayOf(1.0), 0.0, thermalReadable = false)
        repeat(20) { assertEquals(false, g.tick(unknown, 60, Bias.EVEN)) }
        assertEquals(6, g.ceilings[0])
        assertEquals(false, g.learningReady)
    }

    @Test fun missingChipReadingDoesNotClearAnExistingChipThermalTrip() {
        val g = AutoGovernor(intArrayOf(10), intArrayOf(2), initial = intArrayOf(6))
        g.tick(AutoSample(30.0, 1.0, doubleArrayOf(1.0), 105.0), 60, Bias.EVEN)
        val missing = AutoSample(30.0, 1.0, doubleArrayOf(1.0), 0.0, chipTempKnown = false)
        repeat(20) { assertEquals(false, g.tick(missing, 60, Bias.EVEN)) }
        assertEquals(AutoStatus.THERMAL, g.status)
    }
    @Test fun busyResourcesKeepTheirCeilingsEvenAtTarget() {
        val g = governor()
        repeat(100) { g.tick(ok(0.9), 60, Bias.EVEN) }
        assertEquals(listOf(10, 10, 8), g.ceilings.toList())
    }

    @Test fun busiestCorePreventsMisreadingLowClockAsHeadroom() {
        assertEquals(0.98, AutoGovernor.cpuPressure(30, 100, 98), 0.001)
        assertEquals(0.8, AutoGovernor.cpuPressure(80, 100, 20), 0.001)
        assertEquals(0.5, AutoGovernor.cpuPressure(null, 100, null), 0.001)
    }
}
