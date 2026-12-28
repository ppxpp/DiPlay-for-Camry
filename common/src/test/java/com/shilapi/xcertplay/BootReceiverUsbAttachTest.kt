package com.shilapi.xcertplay

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.shilapi.xcertplay.analytics.ConnectionAnalytics
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemProperties
import org.robolectric.util.ReflectionHelpers

/** USB_DEVICE_ATTACHED also launches DiPlay and connects (wired) after boot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class BootReceiverUsbAttachTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private class Captured {
        var launch: Intent? = null
    }

    private fun capturingContext(): Pair<Context, Captured> {
        val captured = Captured()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { captured.launch = intent }
        }
        return context to captured
    }

    private fun bootCompleted() {
        ShadowSystemProperties.override("sys.boot_completed", "1")
        ShadowSystemProperties.override("init.svc.bootanim", "stopped")
    }

    private fun device(vendor: Int, node: String = "/dev/bus/usb/001/002"): UsbDevice =
        ReflectionHelpers.newInstance(UsbDevice::class.java).apply {
            ReflectionHelpers.setField(this, "mName", node)
            ReflectionHelpers.setField(this, "mVendorId", vendor)
            ReflectionHelpers.setField(this, "mProductId", 0x12a8)
        }

    private fun attachIntent(device: UsbDevice, live: Boolean = true): Intent {
        val usb = app.getSystemService(UsbManager::class.java)
        if (live) shadowOf(usb).addOrUpdateUsbDevice(device, false)
        return Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, device)
    }

    @Before fun setUp() {
        BootReceiver.resetForTest()
        UsbAttachLaunchClaim.resetForTest()
        bootCompleted()
        DiPlayPreferences.saveAutoConnect(app, true)
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        CarPlayBackgroundSession.clear()
    }

    @After fun tearDown() {
        CarPlayBackgroundSession.clear()
    }

    @Test fun appleUsbAttachAfterBootLaunchesDiPlayAndMarksTheTrigger() {
        val (context, captured) = capturingContext()
        val phone = device(0x05ac)
        BootReceiver().onReceive(context, attachIntent(phone))
        val launch = captured.launch
        assertEquals(DiPlayActivity::class.java.name, launch!!.component!!.className)
        assertEquals("usb_attached", launch.getStringExtra(ConnectionAnalytics.SOURCE_EXTRA))
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
    }

    @Test fun nonAppleUsbDeviceDoesNotLaunch() {
        val (context, captured) = capturingContext()
        BootReceiver().onReceive(context, attachIntent(device(0x12d1)))
        assertNull(captured.launch)
    }

    @Test fun usbAttachIsIgnoredWhileAutoConnectIsOff() {
        DiPlayPreferences.saveAutoConnect(app, false)
        val (context, captured) = capturingContext()
        BootReceiver().onReceive(context, attachIntent(device(0x05ac)))
        assertNull(captured.launch)
    }

    @Test fun aSecondTriggerRightAfterTheFirstDoesNotLaunchAgain() {
        val (context, captured) = capturingContext()
        BootReceiver().onReceive(context, attachIntent(device(0x05ac)))
        assertTrue(captured.launch != null)
        captured.launch = null
        BootReceiver().onReceive(context, attachIntent(device(0x05ac)))
        assertNull(captured.launch)
    }

    @Test fun usbAttachHandledByAnotherPathDoesNotLaunchAgain() {
        assertTrue(UsbAttachLaunchClaim.claim(android.os.SystemClock.elapsedRealtime()))
        val (context, captured) = capturingContext()
        BootReceiver().onReceive(context, attachIntent(device(0x05ac)))
        assertNull(captured.launch)
    }

    @Test fun usbAttachDoesNotLaunchWhileAProjectionExists() {
        // hasSession() is true while a stop is in progress.
        ReflectionHelpers.setField(CarPlayBackgroundSession, "stopping", true)
        try {
            val (context, captured) = capturingContext()
            BootReceiver().onReceive(context, attachIntent(device(0x05ac)))
            assertNull(captured.launch)
        } finally {
            ReflectionHelpers.setField(CarPlayBackgroundSession, "stopping", false)
        }
    }
}
