package com.shilapi.xcertplay

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator

/**
 * Bluetooth wake-up path. It only reports "the phone's Bluetooth joined the car" to the
 * orchestrator; whether that starts a connection (enabled, selected iPhone, permission, dedupe)
 * is decided there.
 */
class PhoneBluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val device = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        } ?: return
        val address = runCatching { device.address }.getOrNull() ?: return
        // Any phone that joins the car's Bluetooth this boot counts as present for the boot picker,
        // even when the wake-up path is disabled or it is not the selected iPhone.
        runCatching { DiPlayPreferences.recordAclSeenThisBoot(context, address) }
        val started = ConnectionOrchestrator.onWake(ConnectionOrchestrator.WakeSource.BLUETOOTH_ACL, address)
        if (started) PhoneWakeDiagnostics.record(context, "matched")
    }

    companion object {
        const val EXTRA_AUTO_CONNECT = "com.shihab.diplay.AUTO_CONNECT_SELECTED_PHONE"

        /** USB-detach wired->wireless handoff: land on home and reconnect wireless automatically. */
        const val EXTRA_USB_DETACH_WIRELESS = "com.shihab.diplay.USB_DETACH_WIRELESS_AUTO_CONNECT"

        /** DiPlayActivity is exported. Only this process knows the token, so only its own launch can connect. */
        internal val launchToken: String = java.util.UUID.randomUUID().toString()
    }
}

/** Only a timestamp and fixed outcome; the Bluetooth address and broadcast extras stay out of reports. */
internal object PhoneWakeDiagnostics {
    private const val PREFS = "diplay_phone_wake_diagnostics"

    fun record(context: Context, result: String, error: Throwable? = null) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("at", System.currentTimeMillis())
            .putString("result", result)
            .putString("failureClass", error?.javaClass?.simpleName ?: "none")
            .apply()
    }

    fun report(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong("at", 0)
        return if (at == 0L) "Phone Bluetooth wake: no matching event recorded"
        else "Phone Bluetooth wake: matchedAtEpochMs=$at result=${prefs.getString("result", "unknown")} " +
            "failureClass=${prefs.getString("failureClass", "none")}; " +
            "startActivity-returned does not prove the car displayed DiPlay."
    }
}
