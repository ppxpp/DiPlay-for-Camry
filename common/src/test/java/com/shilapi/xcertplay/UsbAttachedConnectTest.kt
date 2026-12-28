package com.shilapi.xcertplay

import android.content.Intent
import android.os.Looper
import com.shilapi.xcertplay.analytics.ConnectionAnalytics
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

/** A USB_DEVICE_ATTACHED launch (source usb_attached) starts the cable (wired) connection from Home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en", manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class UsbAttachedConnectTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun usbAttachedLaunchConnectsWiredEvenWhenWirelessIsTheSavedDefault() {
        app.getSharedPreferences("diplay", 0).edit().clear().commit()
        app.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        DiPlayPreferences.saveAutoConnect(app, true)
        DiPlayPreferences.savePhone(app, "00:11:22:33:44:55", "Test iPhone")
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.WIFI_P2P)
        AirPlayPersistence.saveWirelessEnabled(app, true)
        app.getSharedPreferences("diplay", 0).edit().putBoolean("notification_asked", true).commit()

        val intent = Intent(Intent.ACTION_MAIN).putExtra(ConnectionAnalytics.SOURCE_EXTRA, "usb_attached")
        val controller = Robolectric.buildActivity(DiPlayActivity::class.java, intent).create()
        val activity = controller.get()
        // Source-only test builds have no authentication assets; exercise the startup decision.
        ReflectionHelpers.setField(activity, "setupError", null)
        controller.start().resume()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(AirPlayPersistence.loadWirelessEnabled(app))
        assertEquals(CarPlayHostActivity::class.java.name,
            shadowOf(activity).nextStartedActivity?.component?.className)
        controller.pause().stop().destroy()
        CarPlayBackgroundSession.clear()
    }
}
