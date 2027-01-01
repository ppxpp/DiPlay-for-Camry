package com.shilapi.xcertplay.bootstrap

import android.Manifest
import android.content.Intent
import android.os.Looper
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayBackgroundSession
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.CarPlaySessionDisplay
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.progress.ConnectionPhase
import com.shilapi.xcertplay.orchestration.progress.DeviceIdentitySource
import com.shilapi.xcertplay.orchestration.progress.TransportUnavailable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ConnectionOrchestratorTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var startedTransport: CarPlayTransport? = null
    private var startedSource: String? = null

    @Before fun setUp() {
        app.getSharedPreferences("diplay", 0).edit().clear().commit()
        app.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
        app.getSharedPreferences("pioneer-hotspot-credentials", 0).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.EXISTING_WIFI)
        AirPlayPersistence.saveExistingWifiCredentials(app, "CarWiFi", "password")
        AirPlayPersistence.saveWirelessEnabled(app, true)
        DiPlayPreferences.saveAutoConnect(app, true)
        startedTransport = null
        startedSource = null
        ConnectionOrchestrator.runtimeStarter = { _, transport, source, _ ->
            startedTransport = transport
            startedSource = source
            true
        }
        ConnectionOrchestrator.install(app)
        shadowOf(Looper.getMainLooper()).idle()
        while (shadowOf(app).nextStartedActivity != null) { /* drop anything left by earlier tests */ }
    }

    @After fun tearDown() {
        ConnectionOrchestrator.uninstallForTest()
    }

    @Test fun missingRuntimePermissionBlocksTheStartUntilItIsGranted() {
        val started = ConnectionOrchestrator.start("startup_page")
        assertFalse(started)
        val state = ConnectionOrchestrator.state.value
        assertEquals(ConnectionPhase.PERMISSIONS_NEEDED, state.phase)
        assertTrue(Manifest.permission.RECORD_AUDIO in state.missingPermissions)
        assertNull("nothing opens before the permission is granted", shadowOf(app).nextStartedActivity)

        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ConnectionOrchestrator.onPermissionsResult()
        assertEquals(ConnectionPhase.CONNECTING, ConnectionOrchestrator.state.value.phase)
        assertTrue(ConnectionOrchestrator.state.value.missingPermissions.isEmpty())
        assertEquals(CarPlayTransport.WIRELESS, startedTransport)
        assertEquals("startup_page", startedSource)
        assertNull("the connection owner starts before any Activity", shadowOf(app).nextStartedActivity)

        ConnectionOrchestrator.onConnectionReady()
        shadowOf(Looper.getMainLooper()).idle()
        val launch = shadowOf(app).nextStartedActivity
        assertNotNull(launch)
        assertEquals(CarPlayHostActivity::class.java.name, launch.component?.className)
        assertEquals(ConnectionPhase.RUNNING, ConnectionOrchestrator.state.value.phase)
    }

    @Test fun enterCarplayOnlyOpensTheHostWhenABackgroundSessionExists() {
        assertFalse("no session yet", ConnectionOrchestrator.enterHost())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(app).nextStartedActivity)

        val controller = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(
            controller,
            mock(AndroidMediaSink::class.java),
            800,
            480,
            Any(),
            CarPlaySessionDisplay(800, 480, 0, false, false, 800, 480),
        ) { it() }

        assertTrue(ConnectionOrchestrator.enterHost())
        shadowOf(Looper.getMainLooper()).idle()
        val launch = shadowOf(app).nextStartedActivity
        assertNotNull("enter CarPlay opens the Host that renders the live session", launch)
        assertEquals(CarPlayHostActivity::class.java.name, launch.component?.className)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
        assertTrue(launch.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue("entering CarPlay never restarts the connection", startedTransport == null)
    }

    @Test fun unavailableWirelessConfigurationIsReportedInStateAndCannotBeSelected() {
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
        AirPlayPersistence.saveManualHotspotSsid(app, "")
        AirPlayPersistence.saveManualHotspotPassphrase(app, "")
        AirPlayPersistence.saveWirelessEnabled(app, false)
        ConnectionOrchestrator.refresh()
        val wireless = ConnectionOrchestrator.state.value.transports
            .first { it.transport == CarPlayTransport.WIRELESS }
        assertFalse(wireless.available)
        assertEquals(TransportUnavailable.WIRELESS_NOT_CONFIGURED, wireless.reason)

        ConnectionOrchestrator.selectTransport(CarPlayTransport.WIRELESS)
        assertEquals(CarPlayTransport.WIRED, ConnectionOrchestrator.state.value.transport)
    }

    @Test fun airPlayDeviceInfoNamesTheConnectedPhoneOnTheStartupPage() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ConnectionOrchestrator.start("startup_page")
        ConnectionOrchestrator.onDeviceInfo("张三的 iPhone", "AA:BB:CC:DD:EE:FF", "11:22:33:44:55:66", "iPhone15,2")
        val device = ConnectionOrchestrator.state.value.device
        assertNotNull(device)
        assertEquals("张三的 iPhone", device!!.displayName)
        assertEquals("AA:BB:CC:DD:EE:FF", device.address)
        assertEquals("iPhone15,2", device.model)
        assertEquals(DeviceIdentitySource.AIRPLAY, device.source)
    }
}
