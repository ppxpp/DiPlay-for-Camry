package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.IntentCompat
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.pioneer.PioneerDebugRuntime
import com.shilapi.xcertplay.pioneer.PioneerUsbLaunchPolicy

/**
 * Android 7 verified Pioneer only. The receiver validates the attached device and reports the
 * wake to the orchestrator; whether that starts a wired connection is decided there.
 */
class PioneerUsbAttachReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UsbManager.ACTION_USB_DEVICE_ATTACHED || !PioneerUsbLaunchPolicy.enabled(context)) return
        val attached = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
        if (attached.vendorId != 0x05ac) return
        val live = context.getSystemService(UsbManager::class.java)?.deviceList?.get(attached.deviceName) ?: return
        if (live.deviceId != attached.deviceId || live.vendorId != attached.vendorId || live.productId != attached.productId) return
        val started = ConnectionOrchestrator.onWake(ConnectionOrchestrator.WakeSource.USB_ATTACH_IPHONE)
        PioneerDebugRuntime.log(
            context,
            if (started) "USB_LAUNCH_POLICY attached broadcast opened host" else "USB_LAUNCH_POLICY wake ignored",
        )
    }
}
