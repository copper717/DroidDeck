package com.droiddeck.launcher.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CpuTelemetryTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun write(file: File, busy: Int, idle: Int, coreBusy: Int = busy, coreIdle: Int = idle) {
        file.writeText("cpu  $busy 0 0 $idle 0 0 0 0 0 0\ncpu2 $coreBusy 0 0 $coreIdle 0 0 0 0 0 0\nintr 0\n")
    }

    @Test fun cpuUsesWindowDeltasAndKeepsCoreIds() {
        val proc = tmp.newFile()
        val bridge = File(tmp.root, "missing")
        val telemetry = CpuTelemetry()
        write(proc, 100, 100, 50, 50)
        assertNull(telemetry.sample(proc, bridge, 0, true))
        write(proc, 150, 250, 90, 60)
        val sample = telemetry.sample(proc, bridge, 10000, false)!!
        assertEquals(25, sample.total)
        assertEquals(mapOf(2 to 80), sample.perCore)
        assertEquals("proc", sample.source)
    }

    @Test fun bridgeMustBeFreshAndSourceChangesNeedNewBaseline() {
        val proc = File(tmp.root, "proc")
        val bridge = tmp.newFile()
        val telemetry = CpuTelemetry()
        write(bridge, 100, 100)
        assertTrue(bridge.setLastModified(10000))
        assertNull(telemetry.sample(proc, bridge, 10000, true))
        write(bridge, 175, 125)
        assertTrue(bridge.setLastModified(20000))
        assertEquals("idle_bridge", telemetry.sample(proc, bridge, 20000, false)!!.source)
        assertNull(telemetry.sample(proc, bridge, 30000, false))
        write(bridge, 200, 200)
        assertTrue(bridge.setLastModified(30000))
        assertNull(telemetry.sample(proc, bridge, 30000, false))
        write(proc, 1000, 1000)
        assertNull(telemetry.sample(proc, bridge, 40000, false))
    }

    @Test fun resetAndUnchangedCountersDoNotInventLoad() {
        val proc = tmp.newFile()
        val bridge = File(tmp.root, "missing")
        val telemetry = CpuTelemetry()
        write(proc, 100, 100)
        assertNull(telemetry.sample(proc, bridge, 0, true))
        assertNull(telemetry.sample(proc, bridge, 10000, false))
        write(proc, 10, 10)
        assertNull(telemetry.sample(proc, bridge, 20000, false))
        write(proc, 500, 500)
        assertNull(telemetry.sample(proc, bridge, 30000, true))
        write(proc, 550, 650)
        assertEquals(25, telemetry.sample(proc, bridge, 40000, false)!!.total)
    }
}
