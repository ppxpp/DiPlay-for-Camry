package com.shilapi.xcertplay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.shilapi.xcertplay.analytics.ConnectionAnalytics
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PhoneBluetoothReceiverTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val selected = "12:34:56:78:9A:BC"
    private var starts = 0
    private var lastSource: String? = null

    @Before fun reset() {
        // ConnectionOrchestrator.start() gates on the runtime permissions this transport needs.
        shadowOf(app).grantPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.BLUETOOTH_CONNECT,
            android.Manifest.permission.NEARBY_WIFI_DEVICES,
        )
        DiPlayPreferences.saveConnectOnPhoneBluetooth(app, false)
        app.getSharedPreferences("diplay_phone_wake", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("diplay_phone_wake_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        starts = 0
        lastSource = null
        ConnectionOrchestrator.runtimeStarter = { _, _, source, _ ->
            starts += 1
            lastSource = source
            true
        }
        ConnectionOrchestrator.install(app)
        while (shadowOf(app).nextStartedActivity != null) { /* drop anything left by earlier tests */ }
        // Saved in lowercase on purpose: the receiver must match the (always uppercase) device
        // address case-insensitively; Robolectric refuses to build a lowercase remote device.
        DiPlayPreferences.savePhone(app, selected.lowercase(), "iPhone")
    }

    @After fun tearDown() {
        ConnectionOrchestrator.uninstallForTest()
    }

    private fun event(address: String): Intent {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address)
        return Intent(BluetoothDevice.ACTION_ACL_CONNECTED)
            .putExtra(BluetoothDevice.EXTRA_DEVICE, device)
    }

    @Test fun onlySelectedPhoneWithOptInStartsTheConnectionOnce() {
        val receiver = PhoneBluetoothReceiver()
        receiver.onReceive(app, event(selected))
        assertEquals("opt-in is off: nothing must start", 0, starts)
        DiPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        receiver.onReceive(app, event("AA:BB:CC:DD:EE:FF"))
        assertEquals("another phone must not wake the selected one", 0, starts)
        receiver.onReceive(app, event(selected))
        receiver.onReceive(app, event(selected))
        assertEquals(1, starts)
        assertEquals("bluetooth_auto", lastSource)
        assertEquals("a second ACL event in the same burst must be deduplicated", 1, starts)
        assertTrue(PhoneWakeDiagnostics.report(app).contains("result=matched"))
    }

    @Test fun savedElapsedTimeFromAnotherBootDoesNotSuppressTheFirstConnection() {
        DiPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        // This is indistinguishable from a recent launch if the receiver only compares clocks.
        app.getSharedPreferences("diplay_phone_wake", Context.MODE_PRIVATE).edit()
            .putLong("last_launch_elapsed", SystemClock.elapsedRealtime())
            .putString("launch_process", "previous-process")
            .commit()
        val receiver = PhoneBluetoothReceiver()
        receiver.onReceive(app, event(selected))
        receiver.onReceive(app, event(selected))
        assertEquals(1, starts)
    }
}
