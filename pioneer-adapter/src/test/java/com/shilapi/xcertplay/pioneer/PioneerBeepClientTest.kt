package com.shilapi.xcertplay.pioneer

import android.os.Binder
import android.os.Parcel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerBeepClientTest {
    private class RecordingBinder(private val result: Boolean = true) : Binder() {
        var calls = 0
        var transactionCode = -1
        var beepType = -1

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            calls++
            transactionCode = code
            data.enforceInterface("voiceplaybackservice")
            beepType = data.readInt()
            assertEquals(0, data.dataAvail())
            return result
        }
    }

    @Test fun slotMappingMatchesFactoryBeepTypes() {
        assertEquals(2, PioneerBeepClient.typeFor(4))
        assertEquals(1, PioneerBeepClient.typeFor(5))
        assertNull(PioneerBeepClient.typeFor(3))
        assertNull(PioneerBeepClient.typeFor(6))
    }

    @Test fun supportedSlotsSendMatchingBeepTypes() {
        val service = RecordingBinder()
        assertTrue(PioneerBeepClient.sendForSlot(4, service))
        assertEquals(2, service.beepType)
        assertTrue(PioneerBeepClient.sendForSlot(5, service))
        assertEquals(1, service.beepType)
        assertEquals(2, service.calls)
    }

    @Test fun unsupportedSlotDoesNotTouchService() {
        val service = RecordingBinder()
        assertFalse(PioneerBeepClient.sendForSlot(3, service))
        assertEquals(0, service.calls)
    }

    @Test fun fakeBinderCapturesExpectedProtocol() {
        val service = RecordingBinder()
        assertTrue(PioneerBeepClient.send(2, service))
        assertEquals(1, service.calls)
        assertEquals(27, service.transactionCode)
        assertEquals(2, service.beepType)
    }

    @Test fun unavailableServiceReturnsFalseWithoutThrowing() {
        assertFalse(PioneerBeepClient.send(2, null))
    }

    @Test fun rejectedTransactionReturnsFalseWithoutThrowing() {
        val service = RecordingBinder(result = false)
        assertFalse(PioneerBeepClient.send(2, service))
        assertEquals(1, service.calls)
        assertEquals(27, service.transactionCode)
        assertEquals(2, service.beepType)
    }
}
