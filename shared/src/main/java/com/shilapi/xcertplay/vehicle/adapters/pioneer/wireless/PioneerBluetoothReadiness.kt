package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.os.SystemClock
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import java.io.InterruptedIOException

/**
 * Single readiness definition for the vehicle Bluetooth link.
 *
 * The Binder snapshot decides when the phone is connected (the OEM connects one phone
 * profile first, usually HFP, and another later). The vendor SDK must also report the
 * device as STATE_CONNECTED before its handle is used for RFCOMM/profile writes.
 * Both views are required, and a transient disagreement is waited out instead of
 * failing the connection with "Bluetooth not connected".
 */
internal object PioneerBluetoothReadiness {
    private const val SETTLE_TIMEOUT_MILLIS = 20_000L
    private const val POLL_MILLIS = 250L

    /** True only when the Binder snapshot and the vendor SDK agree. */
    fun isReady(adapter: PioneerAdapter, device: PairedDevice): Boolean =
        PioneerBluetoothSnapshot().connectedAddress(device.address) != null &&
            runCatching { adapter.isConnected(device) }.getOrDefault(false)

    /**
     * Waits for the selected phone to become ready. The paired device is re-resolved on
     * every poll because the OEM can recreate its SDK handle during the handshake.
     */
    fun await(
        adapter: PioneerAdapter,
        address: String,
        cancelled: () -> Boolean,
        log: (String) -> Unit,
        timeoutMillis: Long = SETTLE_TIMEOUT_MILLIS,
    ): PairedDevice {
        val deadline=SystemClock.elapsedRealtime()+timeoutMillis
        var announced=false
        while(true) {
            if(cancelled() || Thread.currentThread().isInterrupted)
                throw InterruptedIOException("Vehicle Bluetooth readiness cancelled")
            if(PioneerBluetoothSnapshot().connectedAddress(address)!=null) {
                val device=runCatching { adapter.paired() }.getOrNull()
                    ?.firstOrNull { PioneerBlueforceNative.sameAddress(it.address,address) }
                if(device!=null && runCatching { adapter.isConnected(device) }.getOrDefault(false))return device
            }
            if(SystemClock.elapsedRealtime()>=deadline)throw failure()
            if(!announced) {
                announced=true
                log("Vehicle Bluetooth connected; waiting for OEM profile state to settle (max ${timeoutMillis}ms)")
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    /** Retained for callers/tests that already hold a raw vendor state. */
    fun requireConnected(state: Int, connected: Int) {
        if(state!=connected)throw failure()
    }

    private fun failure()=WirelessStartupException(WirelessStartupFailure.BLUETOOTH_NOT_CONNECTED,
        "蓝牙未连接，请连接后重试")
}
