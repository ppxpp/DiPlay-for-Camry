package com.shilapi.xcertplay.hud

import org.junit.Assert.assertEquals
import org.junit.Test

class PioneerDirectionCodesTest {
    @Test fun tencentProtocolUsesTencentVocabulary() {
        assertEquals(2, code(1, 0, false, 0, 0))
        assertEquals(3, code(2, 0, false, 0, 0))
        assertEquals(1, code(3, 0, false, 0, 0))
        assertEquals(4, code(4, 0, false, 0, 0))
        assertEquals(87, code(4, 0, true, 30, 0))
        assertEquals(18, code(13, 0, false, 0, 0))
        assertEquals(28, code(14, 0, false, 0, 0))
        assertEquals(30, code(47, 0, false, 0, 0))
        assertEquals(40, code(48, 0, false, 0, 0))
        assertEquals(10, code(49, 0, false, 0, 0))
        assertEquals(20, code(50, 0, false, 0, 0))
        assertEquals(60, code(10, 0, false, 0, 0))
        assertEquals(52, code(29, 0, false, 0, 0))
        assertEquals(59, code(36, 0, false, 0, 0))
        assertEquals(1011, code(37, 0, false, 0, 0))
        assertEquals(1024, code(19, 0, false, 0, 0))
        assertEquals(1028, code(19, 1, false, 0, 0))
    }

    @Test fun autonaviProtocolUsesAutonaviVocabulary() {
        assertEquals(1002, code(1, 0, false, 0, 1))
        assertEquals(1003, code(2, 0, false, 0, 1))
        assertEquals(1009, code(3, 0, false, 0, 1))
        assertEquals(1008, code(4, 0, false, 0, 1))
        assertEquals(1019, code(4, 0, true, 30, 1))
        assertEquals(1006, code(47, 0, false, 0, 1))
        assertEquals(1007, code(48, 0, false, 0, 1))
        assertEquals(1004, code(49, 0, false, 0, 1))
        assertEquals(1005, code(50, 0, false, 0, 1))
        assertEquals(1015, code(10, 0, false, 0, 1))
        assertEquals(1011, code(29, 0, false, 0, 1))
    }

    @Test fun angleBranchesFollowTheMeterTable() {
        assertEquals(17, code(8, 0, true, -20, 0))
        assertEquals(26, code(8, 0, true, 20, 0))
        assertEquals(14, code(8, 0, true, -60, 0))
        assertEquals(24, code(8, 0, true, 60, 0))
        assertEquals(2, code(9, 0, true, -90, 0))
        assertEquals(3, code(9, 0, true, 90, 0))
        assertEquals(40, code(9, 0, true, 120, 0))
        assertEquals(30, code(9, 0, true, -130, 0))
        assertEquals(28, code(8, 0, false, 0, 0))
        assertEquals(18, code(8, 1, false, 0, 0))
    }

    @Test fun roundaboutExitAndHandednessAreDistinguished() {
        assertEquals(51, code(6, 0, false, 0, 0))
        assertEquals(1012, code(7, 0, false, 0, 0))
        assertEquals(1018, code(7, 1, false, 0, 0))
        assertEquals(1017, code(29, 1, false, 0, 0))
        assertEquals(1011, code(29, 0, false, 0, 1))
        assertEquals(1023, code(6, 0, true, -45, 0))
        assertEquals(1021, code(6, 0, true, -90, 0))
        assertEquals(1024, code(6, 0, true, -135, 0))
    }

    @Test fun protocolSelectionAndNamesMatchMeterConstants() {
        assertEquals(0, PioneerDirectionCodes.protocolForMeterType(2))
        assertEquals(1, PioneerDirectionCodes.protocolForMeterType(1))
        assertEquals("METER_GUIDE_DIRECTION_LEFT", PioneerDirectionCodes.name(2))
        assertEquals("METER_GUIDE_DIRECTION_LEFT_AUTONAVI", PioneerDirectionCodes.name(1002))
        assertEquals("METER_GUIDE_DIRECTION_ISLAND_IN_2", PioneerDirectionCodes.name(52))
    }

    private fun code(type: Int, side: Int, hasAngle: Boolean, angle: Int, protocol: Int): Int =
        PioneerDirectionCodes.code(type, side, hasAngle, angle, protocol)
}
