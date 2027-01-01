package com.shilapi.xcertplay

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import com.shilapi.xcertplay.analytics.ConnectionAnalytics
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.pioneer.PioneerUsbLaunchPolicy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25])
class PioneerUsbAttachReceiverTest {
    private val app = RuntimeEnvironment.getApplication()
    private val alias = ComponentName(app.packageName, "com.shilapi.xcertplay.IphoneUsbAttachActivity")
    private val receiver = ComponentName(app, PioneerUsbAttachReceiver::class.java)

    private fun pioneer() {
        ShadowBuild.setModel("SABRESD_MX6DQ")
        ShadowBuild.setDevice("tamago")
    }

    @Test fun genericDevicesKeepNormalSystemSelection() {
        ShadowBuild.setModel("other")
        PioneerUsbLaunchPolicy.rootReady(app)
        assertFalse(PioneerUsbLaunchPolicy.enabled(app))
        assertNotEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, app.packageManager.getComponentEnabledSetting(alias))
        assertFalse(app.packageManager.getReceiverInfo(receiver, PackageManager.MATCH_DISABLED_COMPONENTS).enabled)
    }

    @Test fun rootReadyEnablesBroadcastAndRemovesOnlyAppleSelectionEntry() {
        pioneer()
        assertFalse(PioneerUsbLaunchPolicy.enabled(app))
        PioneerUsbLaunchPolicy.rootReady(app)
        assertTrue(PioneerUsbLaunchPolicy.enabled(app))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, app.packageManager.getComponentEnabledSetting(alias))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, app.packageManager.getComponentEnabledSetting(receiver))
        assertTrue(app.packageManager.getActivityInfo(ComponentName(app, CarPlayHostActivity::class.java), 0).enabled)
        PioneerUsbLaunchPolicy.rootReady(app)
        assertTrue(PioneerUsbLaunchPolicy.enabled(app))
    }

    @Test fun receiverStartsExistingHostWithoutUsbPermissionButRejectsStaleOrOtherDevices() {
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        pioneer()
        PioneerUsbLaunchPolicy.rootReady(app)
        var starts = 0
        var startedTransport: com.shilapi.xcertplay.orchestration.CarPlayTransport? = null
        ConnectionOrchestrator.runtimeStarter = { _, transport, _, _ -> starts += 1; startedTransport = transport; true }
        ConnectionOrchestrator.install(app)
        while (shadowOf(app).nextStartedActivity != null) { /* drop anything left by earlier tests */ }
        DiPlayPreferences.saveAutoConnect(app, true)
        val usb = app.getSystemService(UsbManager::class.java)
        val phone = device(0x05ac, "/dev/bus/usb/001/002")
        val broadcast = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, phone)
        val entry = PioneerUsbAttachReceiver()
        entry.onReceive(app, broadcast)
        assertEquals(0, starts)
        shadowOf(usb).addOrUpdateUsbDevice(phone, false)
        entry.onReceive(app, broadcast)
        assertEquals(1, starts)
        assertEquals(com.shilapi.xcertplay.orchestration.CarPlayTransport.WIRED, startedTransport)
        assertFalse(usb.hasPermission(phone))
        val other = device(0x1a86, "/dev/bus/usb/001/003")
        shadowOf(usb).addOrUpdateUsbDevice(other, true)
        entry.onReceive(app, Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, other))
        assertEquals(1, starts)
        shadowOf(usb).removeUsbDevice(phone)
        entry.onReceive(app, broadcast)
        assertEquals(1, starts)
    }

    @Test fun receiverSkipsLaunchWhenAutoConnectIsDisabled() {
        pioneer()
        PioneerUsbLaunchPolicy.rootReady(app)
        var starts = 0
        ConnectionOrchestrator.runtimeStarter = { _, _, _, _ -> starts += 1; true }
        ConnectionOrchestrator.install(app)
        while (shadowOf(app).nextStartedActivity != null) { /* drop anything left by earlier tests */ }
        DiPlayPreferences.saveAutoConnect(app, false)
        val usb = app.getSystemService(UsbManager::class.java)
        val phone = device(0x05ac, "/dev/bus/usb/001/002")
        shadowOf(usb).addOrUpdateUsbDevice(phone, false)
        val entry = PioneerUsbAttachReceiver()
        entry.onReceive(app, Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, phone))
        assertEquals(0, starts)
    }

    private fun device(vendor: Int, node: String): UsbDevice = ReflectionHelpers.newInstance(UsbDevice::class.java).apply {
        ReflectionHelpers.setField(this, "mName", node)
        ReflectionHelpers.setField(this, "mVendorId", vendor)
        ReflectionHelpers.setField(this, "mProductId", 0x12a8)
    }
}
