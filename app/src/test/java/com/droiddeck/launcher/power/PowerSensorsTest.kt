package com.droiddeck.launcher.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PowerSensorsTest {
    @Test fun mixedUnitsAreNormalizedBeforeSelectingTheHottest() {
        val values = listOf(
            PowerSensors.ZoneReading("thermal_zone1", "cpu", 73000, PowerSensors.celsius(73000)),
            PowerSensors.ZoneReading("thermal_zone2", "gpu", 105, PowerSensors.celsius(105)),
        )
        assertEquals(105.0, PowerSensors.hottest(values)!!, 0.0)
    }

    @Test fun highReadingIsNotSilentlyDiscarded() {
        assertEquals(105.0, PowerSensors.celsius(105000)!!, 0.0)
        assertEquals(65.5, PowerSensors.celsius(65500)!!, 0.0)
        assertNull(PowerSensors.celsius(null))
        assertNull(PowerSensors.celsius(-1))
        assertNull(PowerSensors.celsius(200001))
    }
}
