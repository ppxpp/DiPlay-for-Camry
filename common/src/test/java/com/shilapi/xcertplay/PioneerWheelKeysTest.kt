package com.shilapi.xcertplay

import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class PioneerWheelKeysTest {
    private val token = Any()
    private lateinit var controller: CarPlayController
    private val beeps = mutableListOf<Int>()

    @Before fun setUp() {
        PioneerWheelKeys.reset()
        controller = mock(CarPlayController::class.java)
        `when`(controller.activeSessionIdentity()).thenReturn(token)
        `when`(controller.sendMediaButton(anyInt(), anyString(), any())).thenReturn(true)
        `when`(controller.requestSiri(any())).thenReturn(true)
        `when`(controller.answerCall(any())).thenReturn(true)
        `when`(controller.endCall(any())).thenReturn(true)
        PioneerWheelKeys.bind(controller)
        PioneerWheelKeys.sessionChanged(controller, token, true)
        PioneerWheelKeys.beep = { beeps.add(it) }
    }

    @After fun tearDown() {
        PioneerWheelKeys.reset()
    }

    private fun key(code: Int, action: Int = KeyEvent.ACTION_DOWN, down: Long = 100,
                    eventTime: Long? = null, repeat: Int = 0) =
        KeyEvent(down, eventTime ?: (down + 1), action, code, repeat, 0, 1, 0)

    @Test fun keyManagerNextPreviousAndSiriReachTheCurrentSession() {
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(554)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(555, down = 110)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(570, down = 120)))
        verify(controller).sendMediaButton(CarPlayMediaButton.NEXT, "vehicle_key_manager", token)
        verify(controller).sendMediaButton(CarPlayMediaButton.PREVIOUS, "vehicle_key_manager", token)
        verify(controller).requestSiri(token)
        assertEquals(listOf(4, 5, 4), beeps)
    }

    @Test fun accessibilityPlayPauseAndMediaActionsUseTheSameRouter() {
        assertTrue(PioneerWheelKeys.onAccessibilityEvent(key(85)))
        assertTrue(PioneerWheelKeys.onAccessibilityEvent(key(126, down = 110)))
        assertTrue(PioneerWheelKeys.onAccessibilityEvent(key(127, down = 120)))
        verify(controller).sendMediaButton(CarPlayMediaButton.PLAY_PAUSE, "vehicle_key_manager", token)
        verify(controller).sendMediaButton(CarPlayMediaButton.PLAY, "vehicle_key_manager", token)
        verify(controller).sendMediaButton(CarPlayMediaButton.PAUSE, "vehicle_key_manager", token)
    }

    @Test fun phoneKeyShortAndLongRouteToAnswerAndEnd() {
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(561, down = 1_000, eventTime = 1_000)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(561, KeyEvent.ACTION_UP, down = 1_000, eventTime = 1_400)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(561, down = 2_000, eventTime = 2_000)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(561, KeyEvent.ACTION_UP, down = 2_000, eventTime = 2_600)))
        verify(controller).answerCall(token)
        verify(controller).endCall(token)
        assertEquals(listOf(4, 5), beeps)
    }

    @Test fun samePressFromKeyManagerAndAccessibilityRunsOnce() {
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(554, down = 100)))
        assertTrue(PioneerWheelKeys.onAccessibilityEvent(key(87, down = 100)))
        verify(controller, times(1)).sendMediaButton(CarPlayMediaButton.NEXT, "vehicle_key_manager", token)
    }

    @Test fun staleTokenOrEndedSessionDoesNothing() {
        assertFalse(PioneerWheelKeys.onKeyManagerEvent(Any(), key(554)))
        verify(controller, never()).sendMediaButton(CarPlayMediaButton.NEXT, "vehicle_key_manager", token)
        PioneerWheelKeys.sessionChanged(controller, token, false)
        assertFalse(PioneerWheelKeys.onAccessibilityEvent(key(85)))
    }

    @Test fun unbindStopsRouting() {
        PioneerWheelKeys.unbind(controller)
        assertFalse(PioneerWheelKeys.onKeyManagerEvent(token, key(554)))
        assertFalse(PioneerWheelKeys.onAccessibilityEvent(key(85)))
    }

    @Test fun perKeySwitchGatesOnlyTheDisabledKeyLive() {
        val disabled = mutableSetOf(554, 87)
        PioneerWheelKeys.bind(controller, { code -> code !in disabled })
        assertFalse(PioneerWheelKeys.onKeyManagerEvent(token, key(554, down = 200)))
        assertFalse(PioneerWheelKeys.onAccessibilityEvent(key(87, down = 210)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(555, down = 220)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(570, down = 230)))
        verify(controller).sendMediaButton(CarPlayMediaButton.PREVIOUS, "vehicle_key_manager", token)
        verify(controller).requestSiri(token)
        verify(controller, never()).sendMediaButton(CarPlayMediaButton.NEXT, "vehicle_key_manager", token)

        disabled.clear()
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(554, down = 300)))
        verify(controller).sendMediaButton(CarPlayMediaButton.NEXT, "vehicle_key_manager", token)

        disabled += 570
        assertFalse(PioneerWheelKeys.onKeyManagerEvent(token, key(570, down = 310)))
        assertTrue(PioneerWheelKeys.onKeyManagerEvent(token, key(561, down = 320, eventTime = 320)))
    }
}
