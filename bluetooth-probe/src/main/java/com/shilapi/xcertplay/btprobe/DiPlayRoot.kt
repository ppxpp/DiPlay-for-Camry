package com.shilapi.xcertplay.btprobe

import android.content.Context
import com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless.HotspotProbeAction
import com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless.PioneerVehicleHotspot
import com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless.RootCommand as SharedRootCommand

/**
 * Diagnostic bridge to the production Pioneer hotspot. Starting goes through
 * [PioneerVehicleHotspot] so the app-side DHCP socket exists; the fire-and-forget actions
 * (firewall/status/stop) still exercise the shared root helper directly.
 */
object DiPlayRoot {
    private val rescueScope = ThreadLocal<Boolean>()

    internal fun <T> withRescue(block: () -> T): T {
        val previous = rescueScope.get()
        rescueScope.set(true)
        return try { block() } finally {
            if (previous == null) rescueScope.remove() else rescueScope.set(previous)
        }
    }

    // The root service validates the fixed [0-9a-f]{32} lease format.
    private const val TOKEN = "b7b2e0c9a1d24f3e8b6c5d4a9f0e1d2c"

    private fun run(
        context: Context,
        action: HotspotProbeAction,
        log: (String) -> Unit,
        cancelled: () -> Boolean = { false },
    ): String {
        check(action == HotspotProbeAction.STATUS || action == HotspotProbeAction.STOP ||
            ProbeHotspotControl.enabled(context)) { "用户已关闭热点，禁止自动开启或配置" }
        return SharedRootCommand(context.applicationContext, TOKEN, cancelled, log).run(action)
    }

    /** The hotspot and DHCP server need a live app-side socket, so use the real manager. */
    private fun startManaged(
        context: Context,
        log: (String) -> Unit,
        cancelled: () -> Boolean,
    ): String {
        check(ProbeHotspotControl.enabled(context)) { "用户已关闭热点，禁止自动开启或配置" }
        val hotspot = PioneerVehicleHotspot(context.applicationContext, cancelled, log)
        return try {
            val info = hotspot.start(90_000)
            ("RESULT: OK\nVehicle AP ready ssid=${info.ssid} interface=${info.interfaceName} " +
                "address=${info.hostAddress?.hostAddress} frequencyMHz=${info.frequencyMHz}\n").also(log)
        } finally {
            runCatching { hotspot.close() }
        }
    }

    fun start(context: Context, log: (String) -> Unit, cancelled: () -> Boolean = { false }) =
        startManaged(context, log, cancelled)

    /** Compatibility alias: the new helper always starts the 5GHz hostapd AP directly. */
    fun startApOnly(context: Context, log: (String) -> Unit, cancelled: () -> Boolean = { false }) =
        startManaged(context, log, cancelled)

    /** Compatibility alias for the removed 2.4GHz/system-first-select experiments. */
    fun earlyAp(
        context: Context,
        @Suppress("UNUSED_PARAMETER") directFive: Boolean,
        log: (String) -> Unit,
        cancelled: () -> Boolean = { false },
    ): String = startManaged(context, log, cancelled)

    fun observeFirstFiveGhz(context: Context, log: (String) -> Unit, cancelled: () -> Boolean = { false }) =
        status(context, log, cancelled)

    fun fiveGhz(context: Context, log: (String) -> Unit, cancelled: () -> Boolean = { false }) =
        startManaged(context, log, cancelled)

    fun firewall(context: Context, log: (String) -> Unit, cancelled: () -> Boolean = { false }) =
        run(context, HotspotProbeAction.FIREWALL, log, cancelled)

    fun stop(context: Context, log: (String) -> Unit, cancelled: () -> Boolean = { false }) =
        run(context, HotspotProbeAction.STOP, log, cancelled)

    fun status(context: Context, log: (String) -> Unit, cancelled: () -> Boolean = { false }) =
        run(context, HotspotProbeAction.STATUS, log, cancelled)
}
