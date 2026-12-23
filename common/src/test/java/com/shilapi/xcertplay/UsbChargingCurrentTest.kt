package com.shilapi.xcertplay

import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class UsbChargingCurrentTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun chargingOptionsKeepTheirExistingValues() {
        assertEquals(CarPlayRuntimeConfig.DEFAULT_AVAILABLE_CURRENT_MILLI_AMPS, UsbChargingCurrent.LOW.milliAmps)
        assertEquals(listOf(2400, 1500, 1000, 500), UsbChargingCurrent.entries.map { it.milliAmps })
    }

    @Test fun storedValuesAreStableKeysAndUnknownOnesFallBackToReduced() {
        assertEquals(listOf("normal", "reduced", "medium", "low"), UsbChargingCurrent.entries.map { it.key })
        assertEquals(UsbChargingCurrent.MEDIUM, UsbChargingCurrent.fromKey("medium"))
        assertEquals(UsbChargingCurrent.REDUCED, UsbChargingCurrent.fromKey(null))
        assertEquals(UsbChargingCurrent.REDUCED, UsbChargingCurrent.fromKey("2"))
        assertEquals(UsbChargingCurrent.REDUCED, UsbChargingCurrent.fromKey("custom"))
    }

    @Test fun theChoiceIsSavedAndDefaultsToReduced() {
        assertEquals(UsbChargingCurrent.REDUCED, AirPlayPersistence.loadUsbChargingCurrent(context))
        AirPlayPersistence.saveUsbChargingCurrent(context, UsbChargingCurrent.NORMAL)
        assertEquals(UsbChargingCurrent.NORMAL, AirPlayPersistence.loadUsbChargingCurrent(context))
    }

    @Test fun recommendedReducedCurrentRoundTripsAs1500Milliamps() {
        AirPlayPersistence.saveUsbChargingCurrent(context, UsbChargingCurrent.REDUCED)
        assertEquals(1500, AirPlayPersistence.loadUsbChargingCurrent(context).milliAmps)
        assertEquals(UsbChargingCurrent.REDUCED, UsbChargingCurrent.fromKey("reduced"))
        AirPlayPersistence.saveUsbChargingCurrent(context, UsbChargingCurrent.MEDIUM)
        assertEquals(UsbChargingCurrent.MEDIUM, AirPlayPersistence.loadUsbChargingCurrent(context))
        AirPlayPersistence.saveUsbChargingCurrent(context, UsbChargingCurrent.LOW)
        assertEquals(UsbChargingCurrent.LOW, AirPlayPersistence.loadUsbChargingCurrent(context))
    }
}
