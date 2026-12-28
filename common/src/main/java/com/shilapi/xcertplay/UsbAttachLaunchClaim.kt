package com.shilapi.xcertplay

import java.util.concurrent.atomic.AtomicLong

/**
 * One USB_DEVICE_ATTACHED broadcast reaches more than one entry point: [BootReceiver] and, on a verified
 * Pioneer unit, [PioneerUsbAttachReceiver]. Only the first one may launch and start a connection; the
 * other one skips inside [WINDOW_MILLIS], so an attachment is never answered with two connects.
 */
internal object UsbAttachLaunchClaim {
    private const val WINDOW_MILLIS = 5_000L
    private val lastClaimAtMs = AtomicLong(0L)

    /** True for the one trigger that should launch; false when another path handled this attach just now. */
    fun claim(nowMs: Long): Boolean {
        while (true) {
            val previous = lastClaimAtMs.get()
            if (previous != 0L && nowMs >= previous && nowMs - previous < WINDOW_MILLIS) return false
            if (lastClaimAtMs.compareAndSet(previous, nowMs)) return true
        }
    }

    internal fun resetForTest() { lastClaimAtMs.set(0L) }
}
