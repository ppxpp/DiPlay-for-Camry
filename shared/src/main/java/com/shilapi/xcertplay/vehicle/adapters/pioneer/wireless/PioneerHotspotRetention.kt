package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.app.Application
import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * Keeps one owned vehicle AP alive across connections. The hotspot is intentionally not closed at
 * the end of a connection or a retry: the next connection only checks whether the AP and its
 * interface are still usable, and restarts it only when the system turned it off.
 */
object PioneerHotspotRetention {
    const val RETENTION_NEVER = -1

    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "pioneer-hotspot-retention").apply { isDaemon = true }
    }

    @Volatile private var app: Application? = null
    @Volatile private var retentionSuppressed = false
    @Volatile private var switchPrewarmThread: Thread? = null

    private val slot = HotspotRetentionSlot<OwnedPioneerHotspot>(
        SystemClock::elapsedRealtime,
        { _, _ -> },
        { it.closeRetained() },
    )

    internal fun initialize(context: Context) {
        app = context.applicationContext as? Application
    }

    fun suppressRetentionForWired() { retentionSuppressed = true }
    fun allowRetention() { retentionSuppressed = false }

    /**
     * Wired CarPlay just ended: prepare the vehicle AP in the background so a following wireless
     * switch skips the full bring-up. Closing the temporary handle keeps the AP in the idle slot.
     */
    @Synchronized fun prewarmForSwitch(context: Context) {
        initialize(context)
        if (slot.hasIdle()) return
        val running = switchPrewarmThread
        if (running != null && running.isAlive) return
        allowRetention()
        val appContext = context.applicationContext
        val thread = Thread({
            val hotspot = PioneerVehicleHotspot(appContext, { retentionSuppressed }) {
                android.util.Log.i("PioneerHotspot", it)
            }
            try {
                hotspot.start(90_000L)
                hotspot.close()
                android.util.Log.i("PioneerHotspot", "Switch AP prewarm ready")
            } catch (failure: Throwable) {
                runCatching { hotspot.close() }
                android.util.Log.i(
                    "PioneerHotspot",
                    "Switch AP prewarm unavailable: ${failure.javaClass.simpleName}:${failure.message}",
                )
            } finally {
                synchronized(this) { if (switchPrewarmThread === Thread.currentThread()) switchPrewarmThread = null }
            }
        }, "pioneer-hotspot-switch-prewarm").apply { isDaemon = true }
        switchPrewarmThread = thread
        thread.start()
    }

    fun awaitSwitchPrewarm(timeoutMillis: Long, cancelled: () -> Boolean = { false }) {
        val thread = switchPrewarmThread ?: return
        if (thread === Thread.currentThread() || !thread.isAlive) return
        val until = SystemClock.elapsedRealtime() + timeoutMillis.coerceIn(1L, 120_000L)
        while (thread.isAlive && !cancelled()) {
            val remaining = until - SystemClock.elapsedRealtime()
            if (remaining <= 0) return
            try { thread.join(minOf(100L, remaining)) }
            catch (_: InterruptedException) { Thread.currentThread().interrupt(); return }
        }
    }

    @Synchronized internal fun take(): OwnedPioneerHotspot? = try {
        slot.take()?.also { it.markRetainedKeep(true) }
    } catch (failure: Exception) {
        android.util.Log.e("PioneerHotspot", "Retained AP handle unavailable", failure)
        null
    }

    @Synchronized internal fun retain(context: Context, hotspot: OwnedPioneerHotspot) {
        initialize(context)
        hotspot.markRetainedKeep(true)
        slot.retain(hotspot, RETENTION_NEVER, keep = true)
        android.util.Log.i("PioneerHotspot", "Vehicle AP retained across connections idle=${slot.hasIdle()}")
    }

    /** Automatic retries use the same permanent retention as a normal disconnect. */
    @Synchronized internal fun retainForRetry(context: Context, hotspot: OwnedPioneerHotspot) {
        retain(context, hotspot)
    }

    /** Compatibility accessors for legacy settings; the vehicle AP is always kept. */
    @Suppress("UNUSED_PARAMETER")
    fun retention(context: Context): Int = RETENTION_NEVER
    @Suppress("UNUSED_PARAMETER")
    fun keepMode(context: Context): Boolean = true
    @Suppress("UNUSED_PARAMETER")
    fun seconds(context: Context): Int = RETENTION_NEVER

    /** Legacy settings entry point: retention is no longer configurable. */
    @Suppress("UNUSED_PARAMETER")
    fun setRetention(context: Context, value: Int) = Unit

    /** Explicit cleanup when the app leaves the Pioneer vehicle-hotspot mode. */
    fun clearAsync() {
        val clear = slot.clearAction()
        worker.execute {
            runCatching { clear() }.onFailure {
                android.util.Log.e("PioneerHotspot", "AP cleanup failed", it)
            }
        }
    }
}
