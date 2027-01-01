package com.shilapi.xcertplay

import android.os.SystemClock

/**
 * Records the driver's last explicit Disconnect (from either the home screen or the in-session
 * settings) so the USB-detach auto-switch can honour "just pressed Disconnect, don't switch".
 * Process-wide and based on elapsedRealtime: it is intentionally not persisted across reboots.
 */
internal object ManualDisconnectGate {
    @Volatile private var atElapsed = -1L

    fun mark() {
        atElapsed = SystemClock.elapsedRealtime()
    }

    fun within(millis: Long): Boolean =
        atElapsed >= 0 && SystemClock.elapsedRealtime() - atElapsed < millis
}
