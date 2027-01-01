package com.shilapi.xcertplay.vehicle.adapters.pioneer

import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.vehicle.api.VehicleWheelAction
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerSteeringKeyRouterTest {
    private fun key(code: Int, action: Int = KeyEvent.ACTION_DOWN, down: Long = 100,
                    eventTime: Long? = null, repeat: Int = 0, device: Int = 1) =
        KeyEvent(down, eventTime ?: (down + 1), action, code, repeat, 0, device, 0)

    @Test fun downRepeatAndUpOnlySkipOnceButAnotherPressSkipsAgain() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        assertTrue(router.onKey(key(554)))
        assertTrue(router.onKey(key(554)))
        assertTrue(router.onKey(key(554, repeat = 1)))
        assertTrue(router.onKey(key(554, KeyEvent.ACTION_UP)))
        assertTrue(router.onKey(key(554, down = 110)))
        assertTrue(router.onKey(key(555, down = 120)))
        assertEquals(listOf(
            VehicleWheelAction.Media(CarPlayMediaButton.NEXT),
            VehicleWheelAction.Media(CarPlayMediaButton.NEXT),
            VehicleWheelAction.Media(CarPlayMediaButton.PREVIOUS),
        ), sent)
    }

    @Test fun disabledUnknownAndRepeatDoNotSend() {
        var count = 0
        val router = PioneerSteeringKeyRouter { count++; true }
        assertFalse(router.onKey(key(554)))
        router.setEnabled(true)
        assertTrue(router.onKey(key(554, repeat = 2)))
        assertTrue(router.onKey(key(555, KeyEvent.ACTION_UP)))
        assertFalse(router.onKey(key(KeyEvent.KEYCODE_VOLUME_UP)))
        assertEquals(0, count)
    }

    @Test fun disconnectClearsPressAndRecognizedKeysStayConsumedWhenSendRejects() {
        var accepts = true
        val router = PioneerSteeringKeyRouter { accepts }
        router.setEnabled(true)
        assertTrue(router.onKey(key(554)))
        router.setEnabled(false)
        assertFalse(router.onKey(key(554, KeyEvent.ACTION_UP)))
        router.setEnabled(true)
        accepts = false
        assertTrue(router.onKey(key(555)))
        assertTrue(router.onKey(key(555, KeyEvent.ACTION_UP)))
    }

    @Test fun mapsPioneerAndStandardMediaKeysAndSiri() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        val media = listOf(
            87 to CarPlayMediaButton.NEXT, 554 to CarPlayMediaButton.NEXT,
            88 to CarPlayMediaButton.PREVIOUS, 555 to CarPlayMediaButton.PREVIOUS,
            85 to CarPlayMediaButton.PLAY_PAUSE, 79 to CarPlayMediaButton.PLAY_PAUSE,
            567 to CarPlayMediaButton.PLAY_PAUSE,
            126 to CarPlayMediaButton.PLAY, 127 to CarPlayMediaButton.PAUSE,
        )
        var down = 1_000L
        for ((code, index) in media) {
            assertTrue(router.onKey(key(code, down = down)))
            down += 10
        }
        assertTrue(router.onKey(key(231, down = down)))
        down += 10
        assertTrue(router.onKey(key(570, down = down)))
        assertEquals(media.map { VehicleWheelAction.Media(it.second) } +
            listOf(VehicleWheelAction.Siri, VehicleWheelAction.Siri), sent)
    }

    @Test fun phoneKeyAnswersOnShortReleaseAndEndsOnLongRelease() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        assertTrue(router.onKey(key(561, down = 1_000, eventTime = 1_000)))
        assertTrue(router.onKey(key(561, KeyEvent.ACTION_UP, down = 1_000, eventTime = 1_499)))
        assertTrue(router.onKey(key(561, down = 2_000, eventTime = 2_000)))
        assertTrue(router.onKey(key(561, repeat = 2, down = 2_000, eventTime = 2_200)))
        assertTrue(router.onKey(key(561, KeyEvent.ACTION_UP, down = 2_000, eventTime = 2_500)))
        assertEquals(listOf(VehicleWheelAction.AnswerCall, VehicleWheelAction.EndCall), sent)
    }

    @Test fun phoneReleaseAfterFiveHundredMillisecondsEndsTheCall() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        assertTrue(router.onKey(key(561, down = 3_000, eventTime = 3_000)))
        assertTrue(router.onKey(key(561, KeyEvent.ACTION_UP, down = 3_000, eventTime = 3_500)))
        assertEquals(listOf<VehicleWheelAction>(VehicleWheelAction.EndCall), sent)
    }

    @Test fun phoneReleaseWithoutDownActsUsingItsHoldTime() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        assertTrue(router.onKey(key(561, KeyEvent.ACTION_UP, down = 1_000, eventTime = 1_600)))
        assertEquals(listOf<VehicleWheelAction>(VehicleWheelAction.EndCall), sent)
    }

    @Test fun zeroDownTimePressesAreNotDeduped() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        assertTrue(router.onKey(key(554, down = 0)))
        assertTrue(router.onKey(key(554, KeyEvent.ACTION_UP, down = 0)))
        assertTrue(router.onKey(key(554, down = 0)))
        assertTrue(router.onKey(key(554, KeyEvent.ACTION_UP, down = 0)))
        assertEquals(listOf(
            VehicleWheelAction.Media(CarPlayMediaButton.NEXT),
            VehicleWheelAction.Media(CarPlayMediaButton.NEXT),
        ), sent)
    }

    @Test fun disabledKeyIsNotConsumedAndOtherKeysStillWork() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        val enabled: (Int) -> Boolean = { code -> code != 554 && code != 87 }
        router.setEnabled(true)
        assertFalse(router.onKey(key(554, down = 100), keyEnabled = enabled))
        assertFalse(router.onKey(key(87, down = 110), keyEnabled = enabled))
        assertTrue(router.onKey(key(555, down = 120), keyEnabled = enabled))
        assertEquals(listOf<VehicleWheelAction>(VehicleWheelAction.Media(CarPlayMediaButton.PREVIOUS)), sent)
    }

    @Test fun samePhysicalPressFromBothEntriesActsOnce() {
        val sent = mutableListOf<VehicleWheelAction>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        assertTrue(router.onKey(key(554, down = 100)))
        assertTrue(router.onKey(key(87, down = 100)))
        assertTrue(router.onKey(key(87, KeyEvent.ACTION_UP, down = 100)))
        assertTrue(router.onKey(key(554, KeyEvent.ACTION_UP, down = 100)))
        assertEquals(listOf<VehicleWheelAction>(VehicleWheelAction.Media(CarPlayMediaButton.NEXT)), sent)
        assertTrue(router.onKey(key(554, down = 110)))
        assertEquals(2, sent.size)
    }
}
