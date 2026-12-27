package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PioneerPhoneSwitchPolicyTest {
    @Test fun keepsTheTargetsConfiguredHfpAndA2dpBits() {
        // Target has HFP+A2DP+Apple serial, the previous phone had HFP so the HFP bit stays eligible.
        assertEquals(
            0x83,
            PioneerPhoneSwitchPolicy.requestedMask(
                targetConfigured = 0x83,
                previousConfigured = 0x03,
                supportedMask = 0xFF,
            ),
        )
    }

    @Test fun dropsHfpWhenThePreviousPhoneHadNoHfp() {
        // Without a previous HFP state only A2DP (+ the supported Apple bit) is requested.
        assertEquals(
            0x82,
            PioneerPhoneSwitchPolicy.requestedMask(
                targetConfigured = 0x83,
                previousConfigured = 0x02,
                supportedMask = 0xFF,
            ),
        )
        assertEquals(
            0x82,
            PioneerPhoneSwitchPolicy.requestedMask(
                targetConfigured = 0x83,
                previousConfigured = null,
                supportedMask = 0xFF,
            ),
        )
    }

    @Test fun addsAPlayableProfileWhenNothingRemains() {
        // Target only carries the Apple bit: a previous HFP-only phone falls back to HFP.
        assertEquals(
            0x01,
            PioneerPhoneSwitchPolicy.requestedMask(
                targetConfigured = 0x80,
                previousConfigured = 0x01,
                supportedMask = 0,
            ),
        )
        // Without a previous HFP link the fallback is A2DP.
        assertEquals(
            0x02,
            PioneerPhoneSwitchPolicy.requestedMask(
                targetConfigured = 0x80,
                previousConfigured = 0x02,
                supportedMask = 0,
            ),
        )
    }

    @Test fun onlyRequestsAppleSerialWhenTheTargetSupportsIt() {
        assertTrue(PioneerPhoneSwitchPolicy.requestedMask(0x03, 0x03, 0x83) and 0x80 != 0)
        assertEquals(0, PioneerPhoneSwitchPolicy.requestedMask(0x03, 0x03, 0x03) and 0x80)
    }

    @Test fun returnsZeroWhenTheSupportedMaskLeavesNoPlayableProfile() {
        // Only the Apple bit is supported: the fallback A2DP bit is filtered out afterwards.
        assertEquals(0, PioneerPhoneSwitchPolicy.requestedMask(0x80, null, 0x80))
    }

    @Test fun rollbackRestoresThePreviousMaskAndDetectsOverlap() {
        assertEquals(0x83, PioneerPhoneSwitchPolicy.rollbackMask(0x183))
        assertFalse(PioneerPhoneSwitchPolicy.clearsPrevious(0x02, 0x01))
        assertTrue(PioneerPhoneSwitchPolicy.clearsPrevious(0x03, 0x01))
    }

    @Test fun bootSyncPrefersAnAlreadyConnectedPhoneThenAnAlreadyPairedOne() {
        assertEquals(
            PioneerPhoneSwitchPolicy.BootSyncAction.ALREADY_CONNECTED,
            PioneerPhoneSwitchPolicy.bootSyncAction(true, true, 2, 0),
        )
        assertEquals(
            PioneerPhoneSwitchPolicy.BootSyncAction.SYNC_SELECTED,
            PioneerPhoneSwitchPolicy.bootSyncAction(true, false, 2, 60_000),
        )
        assertEquals(
            PioneerPhoneSwitchPolicy.BootSyncAction.WAIT_FOR_PAIRED_LIST,
            PioneerPhoneSwitchPolicy.bootSyncAction(false, false, 2, 1_000, 30_000),
        )
        assertEquals(
            PioneerPhoneSwitchPolicy.BootSyncAction.SELECTED_NOT_PAIRED,
            PioneerPhoneSwitchPolicy.bootSyncAction(false, false, 2, 30_000, 30_000),
        )
    }
}
