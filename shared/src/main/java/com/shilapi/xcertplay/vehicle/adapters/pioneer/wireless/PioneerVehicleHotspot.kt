package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import com.shilapi.xcertplay.network.WirelessHotspotManager
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.pioneer.PioneerRootIpc

/** Per-connection handle: closing an old handle cannot close a reused hotspot. */
class PioneerVehicleHotspot(context: Context, private var isCancelled: () -> Boolean,
    private val log: (String) -> Unit) : WirelessHotspotManager {
    companion object {
        fun configuredSsid(context: Context): String? {
            return PioneerHotspotConfiguration.configuredSsid(context)
        }
    }
    private val app=context.applicationContext.also { PioneerHotspotRetention.initialize(it) }
    private var delegate=PioneerHotspotRetention.take()?.also {
        it.bindLog(log);it.bindCancellation { isCancelled() }
    }
    private var reused=delegate!=null
    @Volatile private var onTiming: (String, Long, String) -> Unit = { _, _, _ -> }
    @Synchronized fun bindTiming(observer: (String, Long, String) -> Unit) {
        onTiming = observer
        delegate?.bindTiming(observer)
    }
    private var onPreparation: (String) -> Unit = {}
    @Synchronized fun bindPreparation(observer: (String) -> Unit) {
        onPreparation=observer;delegate?.bindPreparation(observer)
    }
    private var closed=false
    private var started=false
    var startMode: String = "unknown"
        private set
    @Synchronized fun bindCancellation(cancelled: () -> Boolean) {
        isCancelled=cancelled
        delegate?.bindCancellation(cancelled)
    }
    @Synchronized fun prewarm() {
        if(!closed && !isCancelled() && !reused) { claimRetained();if(!reused) current().prewarm() }
    }
    private fun claimRetained() {
        if(reused || started) return
        val retained=PioneerHotspotRetention.take() ?: return
        // A previous controller can finish teardown after this handle was prewarmed.
        // Retire only our unexecuted prewarm, then adopt the newly idle AP lease.
        try { delegate?.close() } catch(failure: Exception) {
            try { retained.close() } catch(cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
        retained.bindLog(log);retained.bindCancellation { isCancelled() }
        retained.bindTiming(onTiming);retained.bindPreparation(onPreparation)
        delegate=retained;reused=true
    }
    private fun current(): OwnedPioneerHotspot = delegate ?: OwnedPioneerHotspot(app,{ isCancelled() },log).also { it.bindTiming(onTiming);it.bindPreparation(onPreparation);delegate=it }
    @Synchronized override fun start(timeoutMillis: Long): WirelessHotspotInfo {
        check(!closed && !isCancelled()) { "Vehicle hotspot cancelled" }
        check(!started) { "Vehicle hotspot already started" }
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        fun remainingBudget(): Long {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) throw WirelessStartupException(WirelessStartupFailure.HOTSPOT_NOT_READY,
                "Vehicle hotspot preparation timed out", timeoutMillis)
            return remaining
        }
        PioneerHotspotRetention.awaitSwitchPrewarm(remainingBudget()) { isCancelled() }
        check(!isCancelled()) { "Vehicle hotspot cancelled" }
        claimRetained()
        check(!isCancelled()) { "Vehicle hotspot cancelled" }
        started=true
        if(reused) {
            reused=false
            try {
                return current().resume(remainingBudget()).also { startMode = "retained"; log("Vehicle AP reused; skipped hotspot creation") }
            } catch(failure: Exception) {
                // Cancellation is not evidence that the retained AP is broken. Leave the
                // handle with the caller's close path so it returns to the retention slot.
                if (isCancelled()) throw failure
                log("Vehicle AP reuse unavailable: ${failure.javaClass.simpleName}")
                current().close();delegate=null
                if (failure is PioneerRootIpc.CompletionUnknown) throw failure
            }
        }
        return current().start(remainingBudget()).also { startMode = if (current().retainable()) "created" else "existing" }
    }
    @Synchronized override fun validateReady() { check(!closed);current().validateReady() }
    @Synchronized override fun validateReadyLight() { check(!closed);current().validateReadyLight() }
    @Synchronized override fun connectionDiagnosticSnapshot() = delegate?.connectionDiagnosticSnapshot() ?: "vehicle_ap=pending"
    @Synchronized override fun close() {
        closeInternal(retainForAutomaticRetry = false)
    }
    @Synchronized fun closeForAutomaticRetry() {
        closeInternal(retainForAutomaticRetry = true)
    }
    private fun closeInternal(retainForAutomaticRetry: Boolean) {
        if(closed) return
        closed=true
        val owned=delegate ?: return
        delegate=null
        owned.bindCancellation { false }
        owned.bindTiming { _, _, _ -> }
        owned.bindPreparation {}
        if (owned.retainable() && PioneerVehicleWireless.supported()) {
            owned.bindLog { android.util.Log.i("PioneerHotspot",it) }
            if (retainForAutomaticRetry) PioneerHotspotRetention.retainForRetry(app,owned)
            else PioneerHotspotRetention.retain(app,owned)
        } else {
            // The AP was not created by this lease (borrowed from the system); never stop it.
            owned.close()
        }
    }
}
