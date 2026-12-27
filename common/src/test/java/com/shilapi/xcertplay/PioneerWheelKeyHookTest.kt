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
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class PioneerWheelKeyHookTest {
    private val token = Any()
    private lateinit var controller: CarPlayController

    @Before fun setUp() {
        PioneerWheelKeys.reset()
        controller = mock(CarPlayController::class.java)
        `when`(controller.activeSessionIdentity()).thenReturn(token)
        `when`(controller.sendMediaButton(anyInt(), anyString(), any())).thenReturn(true)
        PioneerWheelKeys.bind(controller)
        PioneerWheelKeys.sessionChanged(controller, token, true)
        PioneerWheelKeys.beep = {}
    }

    @After fun tearDown() {
        PioneerWheelKeys.reset()
    }

    private fun key(code: Int, down: Boolean, time: Long = 100) =
        KeyEvent(time, time, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, 0, -1, 0)

    private fun event(service: WheelKeyService, code: Int, down: Boolean): Boolean = service.javaClass
        .getDeclaredMethod("onKeyEvent", KeyEvent::class.java).apply { isAccessible = true }
        .invoke(service, key(code, down)) as Boolean

    @Test fun wheelKeyServiceConsumesPioneerKeyWhenSessionActive() {
        val service = Robolectric.buildService(WheelKeyService::class.java).create().get()
        service.javaClass.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        try {
            assertTrue(event(service, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, true))
            assertTrue(event(service, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, false))
            verify(controller).sendMediaButton(CarPlayMediaButton.PLAY_PAUSE, "vehicle_key_manager", token)
        } finally { service.onDestroy() }
    }

    @Test fun joystickSettingKeepsItsKeysAwayFromPioneerHook() {
        val service = Robolectric.buildService(WheelKeyService::class.java).create().get()
        WheelZoomSettings.setJoystick(service, true)
        service.javaClass.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        try {
            event(service, KeyEvent.KEYCODE_MEDIA_NEXT, true)
            event(service, KeyEvent.KEYCODE_MEDIA_NEXT, false)
            verify(controller, never()).sendMediaButton(anyInt(), anyString(), any())
        } finally {
            service.onDestroy()
            WheelZoomSettings.setJoystick(service, false)
        }
    }
}
