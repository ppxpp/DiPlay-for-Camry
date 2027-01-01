package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.os.SystemClock
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicReference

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
    private const val POLL_MILLIS = 100L
    private const val PROFILE_STABLE_MILLIS = 1_000L
    private const val PROFILE_STABLE_BOTH_MILLIS = 500L
    private const val PREFER_BOTH_MILLIS = 1_500L
    private const val PROOF_REUSE_MILLIS = 30 * 60 * 1000L
    private const val PROOF_REUSE_STABLE_MILLIS = 300L
    private const val PROOF_REACCEPT_WINDOW_MILLIS = 3_000L

    enum class ProfileKind { HFP_ONLY, A2DP_ONLY, BOTH }

    data class ReadyDevice(val device: PairedDevice, val profiles: Int, val kind: ProfileKind)

    internal fun phoneProfiles(profiles: Int): Int = profiles and 0x03

    /**
     * A recent successful readiness observation for one phone. Reconnecting the same
     * phone shortly afterwards can reuse it instead of waiting out the full stability
     * window again; the profile mask is still re-checked on every poll.
     */
    private data class Proof(
        val address: String,
        val profiles: Int,
        val atMillis: Long,
        val lastAcceptedAtMillis: Long = atMillis,
    )

    private val proof = AtomicReference<Proof?>(null)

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
    ): PairedDevice = awaitStable(adapter, address, cancelled, log, timeoutMillis).device

    /**
     * Accept HFP-only, A2DP-only or both, but only after the connected profile
     * mask has been stable for a short window. Prefer the normal HFP+A2DP state
     * for up to [PREFER_BOTH_MILLIS], then accept a stable single profile.
     */
    fun awaitStable(
        adapter: PioneerAdapter,
        address: String,
        cancelled: () -> Boolean,
        log: (String) -> Unit,
        timeoutMillis: Long = SETTLE_TIMEOUT_MILLIS,
    ): ReadyDevice {
        val startedAt = SystemClock.elapsedRealtime()
        val deadline = startedAt + timeoutMillis
        val binder = PioneerBinder(log)
        var announced = false
        var firstQualifiedAt = 0L
        var stableMask = -1
        var stableSince = 0L
        while (true) {
            if (cancelled() || Thread.currentThread().isInterrupted)
                throw InterruptedIOException("Vehicle Bluetooth readiness cancelled")
            val now = SystemClock.elapsedRealtime()
            val device = runCatching { adapter.paired() }.getOrNull()
                ?.firstOrNull { PioneerBlueforceNative.sameAddress(it.address, address) }
            val connected = PioneerBluetoothSnapshot().connectedAddress(address) != null
            val profiles = if (device == null) 0 else
                runCatching { binder.output(80, device.handle) }.getOrNull() ?: 0
            val vendorConnected = device != null &&
                runCatching { adapter.isConnected(device) }.getOrDefault(false)
            val connecting = runCatching { adapter.query("isConnecting") }.getOrNull() == true
            val qualified = connected && vendorConnected && !connecting && profiles and 0x03 != 0
            if (!qualified) {
                firstQualifiedAt = 0L
                stableMask = -1
                stableSince = 0L
            } else {
                val phoneMask = phoneProfiles(profiles)
                val cached = proof.get()
                if (cached != null &&
                    cached.address.equals(address, ignoreCase = true) &&
                    (cached.profiles and 0x03) == phoneMask &&
                    now - cached.atMillis in 0L until PROOF_REUSE_MILLIS
                ) {
                    if (phoneMask != stableMask) {
                        stableMask = phoneMask
                        stableSince = now
                    }
                    val sinceAccepted = now - cached.lastAcceptedAtMillis
                    val recentAccept = sinceAccepted in 0L until PROOF_REACCEPT_WINDOW_MILLIS
                    if (!recentAccept || now - stableSince >= PROOF_REUSE_STABLE_MILLIS) {
                        proof.set(cached.copy(lastAcceptedAtMillis = now))
                        val kind = profileKind(profiles)
                        log("WIRELESS_SEGMENT name=bt_readiness durMs=${now - startedAt} result=proof-reused " +
                            "profiles=$profiles proofAgeMs=${now - cached.atMillis}")
                        return ReadyDevice(device!!, profiles, kind)
                    }
                }
                if (firstQualifiedAt == 0L) firstQualifiedAt = now
                if (phoneMask != stableMask) {
                    log("Vehicle Bluetooth profile observed=$profiles; waiting for stability")
                    stableMask = phoneMask
                    stableSince = now
                }
                val both = phoneMask == BOTH_PROFILES
                val stableMs = if (both) PROFILE_STABLE_BOTH_MILLIS else PROFILE_STABLE_MILLIS
                if (now - stableSince >= stableMs) {
                    // When the phone is not configured for HFP there is nothing more to
                    // wait for; otherwise prefer the normal HFP+A2DP state for a while.
                    val configuredLacksHfp = !both && runCatching {
                        binder.output(81, checkNotNull(device).handle)
                    }.getOrNull()?.let { it and 0x01 == 0 } == true
                    if (both || configuredLacksHfp || now - firstQualifiedAt >= PREFER_BOTH_MILLIS) {
                        val kind = profileKind(profiles)
                        proof.set(Proof(address, profiles, now))
                        log("Vehicle Bluetooth profile ready=${kind.name} profiles=$profiles stableMs=${now - stableSince}")
                        log("WIRELESS_SEGMENT name=bt_readiness durMs=${now - startedAt} result=proven profiles=$profiles")
                        return ReadyDevice(device!!, profiles, kind)
                    }
                }
            }
            if (now >= deadline) throw failure()
            if (!announced) {
                announced = true
                log("Vehicle Bluetooth connected; waiting for profile stability (max ${timeoutMillis}ms)")
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private const val BOTH_PROFILES = 3

    private fun profileKind(profiles: Int): ProfileKind = when (profiles and 0x03) {
        1 -> ProfileKind.HFP_ONLY
        2 -> ProfileKind.A2DP_ONLY
        else -> ProfileKind.BOTH
    }

    /** Retained for callers/tests that already hold a raw vendor state. */
    fun requireConnected(state: Int, connected: Int) {
        if(state!=connected)throw failure()
    }

    private fun failure()=WirelessStartupException(WirelessStartupFailure.BLUETOOTH_NOT_CONNECTED,
        "蓝牙未连接，请连接后重试")
}
