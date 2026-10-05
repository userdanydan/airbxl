package com.dan.airbxl

import com.dan.airbxl.logic.Indoor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlatformHelpersTest {
    @Test
    fun indoorFromSensorsNeedsBothValues() {
        assertEquals(Indoor(20.0, 50.0), SensorReading(20.0, 50.0).toIndoorOrNull())
        assertNull(SensorReading(temperature = 20.0).toIndoorOrNull())
    }
}
