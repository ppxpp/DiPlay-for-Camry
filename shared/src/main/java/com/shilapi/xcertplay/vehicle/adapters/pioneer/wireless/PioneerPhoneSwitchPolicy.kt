package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

/**
 * Profile-mask policy for switching the vehicle Bluetooth link to another paired phone.
 *
 * The vendor `connectProfile` IPC takes a bit mask: HFP (1), A2DP (2) and the Apple serial
 * bit (0x80). A switch must keep the previous phone's HFP/A2DP state reachable for rollback
 * and must never request the Apple serial bit unless the target supports it.
 */
internal object PioneerPhoneSwitchPolicy {
    const val HFP = 0x01
    const val A2DP = 0x02
    const val APPLE_SERIAL = 0x80

    enum class BootSyncAction {
        ALREADY_CONNECTED,
        SYNC_SELECTED,
        WAIT_FOR_PAIRED_LIST,
        SELECTED_NOT_PAIRED,
    }

    fun requestedMask(targetConfigured: Int, previousConfigured: Int?, supportedMask: Int): Int {
        var mask = targetConfigured and 0x7F
        if (previousConfigured == null || previousConfigured and HFP == 0) {
            mask = targetConfigured and 0x7E
        }
        if (mask and 0x03 == 0) {
            val previousIsHfpOnly = previousConfigured != null &&
                previousConfigured and A2DP == 0 && previousConfigured and HFP != 0
            mask = mask or if (previousIsHfpOnly) HFP else A2DP
        }
        if (supportedMask and APPLE_SERIAL != 0) mask = mask or APPLE_SERIAL
        if (supportedMask != 0) mask = mask and supportedMask
        return if (mask and 0x03 == 0) 0 else mask
    }

    fun clearsPrevious(requested: Int, previousConfigured: Int): Boolean =
        requested and previousConfigured != 0

    fun rollbackMask(previousConfigured: Int): Int = previousConfigured and 0xFF

    fun bootSyncAction(
        selectedPaired: Boolean,
        selectedConnected: Boolean,
        pairedCount: Int,
        waitedMillis: Long,
        graceMillis: Long = 30_000L,
    ): BootSyncAction = when {
        selectedConnected -> BootSyncAction.ALREADY_CONNECTED
        selectedPaired -> BootSyncAction.SYNC_SELECTED
        waitedMillis < graceMillis -> BootSyncAction.WAIT_FOR_PAIRED_LIST
        else -> BootSyncAction.SELECTED_NOT_PAIRED
    }
}
