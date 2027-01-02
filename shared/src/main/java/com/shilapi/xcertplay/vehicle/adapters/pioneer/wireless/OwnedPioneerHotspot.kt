package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import com.shilapi.xcertplay.network.WirelessHotspotBackend
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import com.shilapi.xcertplay.network.WirelessHotspotManager
import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.UUID

/**
 * One Pioneer vehicle AP lease: the root helper starts hostapd on `bcm1` and DiPlay's own DHCP
 * server; the iPhone joins that AP directly and keeps using its cellular data because the DHCP
 * server advertises no gateway or DNS server.
 *
 * The AP is kept across CarPlay sessions by [PioneerHotspotRetention]; a new connection either
 * resumes the retained lease (light check + firewall refresh) or brings the AP up from scratch.
 */
internal class OwnedPioneerHotspot(private val context: Context, @Volatile private var isCancelled: () -> Boolean,
    private var log: (String) -> Unit) : WirelessHotspotManager {
    private val app = context.applicationContext
    private val token = UUID.randomUUID().toString().replace("-", "")
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val dhcpSocket = File(app.filesDir, "run/hotspot/dhcp.sock")

    @Volatile private var onTiming: (String, Long, String) -> Unit = { _, _, _ -> }
    fun bindTiming(observer: (String, Long, String) -> Unit) { onTiming = observer }
    private var onPreparation: (String) -> Unit = {}
    fun bindPreparation(observer: (String) -> Unit) { onPreparation = observer }

    private var startupDeadline = Long.MAX_VALUE
    private val commands = RootCommand(app, token,
        { closed || isCancelled() || SystemClock.elapsedRealtime() >= startupDeadline },
        { log(it) },
        { id, millis, result -> onTiming(id, millis, result) })
    private val operation = Any()
    @Volatile private var closed = false
    private var info: WirelessHotspotInfo? = null
    private var credentials: PioneerHotspotConfiguration.Credentials? = null
    private var dhcp: PioneerDhcpLink? = null
    private var prepared = false

    fun bindLog(logger: (String) -> Unit) { log = logger }
    fun bindCancellation(cancelled: () -> Boolean) { isCancelled = cancelled }
    fun retainable() = !closed && info != null
    fun markRetainedKeep(@Suppress("UNUSED_PARAMETER") keep: Boolean = true) = Unit

    private fun checkCurrent() =
        check(!closed && !isCancelled() && SystemClock.elapsedRealtime() < startupDeadline) { "Vehicle hotspot cancelled" }

    private fun credential(): PioneerHotspotConfiguration.Credentials =
        credentials ?: PioneerHotspotConfiguration.credentials(app).also { credentials = it }

    /** Early, radio-free preparation: write hostapd.conf, copy it for the wifi user, add firewall rules. */
    fun prewarm() {
        synchronized(operation) {
            if (closed || isCancelled()) return@synchronized
            runCatching {
                PioneerHotspotConfiguration.writeHostapdConfig(app, credential())
                commands.run(HotspotProbeAction.PREPARE)
                prepared = true
            }.onFailure {
                prepared = false
                log("Vehicle hotspot prewarm unavailable: ${it.message}")
            }
        }
    }

    override fun start(timeoutMillis: Long): WirelessHotspotInfo = synchronized(operation) {
        check(!closed && !isCancelled()) { "Vehicle hotspot cancelled" }
        startupDeadline = SystemClock.elapsedRealtime() + timeoutMillis.coerceIn(1, 180_000)
        var keepAp = false
        try {
            checkCurrent()
            val creds = credential()
            PioneerHotspotConfiguration.writeHostapdConfig(app, creds)
            ensureWifiEnabled()
            // Reuse the early PREPARE result when present. The root helper only cleans a stale
            // session when its boot-scoped marker exists, instead of paying STOP on every boot.
            if (!prepared) {
                segment("prepare") { commands.run(HotspotProbeAction.PREPARE) }
                prepared = true
            }
            openDhcpLink()
            segment("start") { commands.run(HotspotProbeAction.START) }
            check(dhcp?.awaitReady(3_000) == true) { "Vehicle hotspot DHCP server did not start" }
            awaitInterface()
            check(dhcp?.connected == true) { "Vehicle hotspot DHCP server exited during startup" }
            val ready = snapshot(creds)
            info = ready
            keepAp = true
            log("Vehicle AP ready ssid=${ready.ssid} channel=${ready.channel} frequencyMHz=${ready.frequencyMHz} interface=${ready.interfaceName} address=${ready.hostAddress}")
            ready
        } finally {
            startupDeadline = Long.MAX_VALUE
            if (!keepAp) {
                closeDhcpLink()
                runCatching { commands.run(HotspotProbeAction.STOP, cleanup = true) }
                info = null
                prepared = false
            }
        }
    }

    /** Reuses a retained AP: light interface check, refresh firewall/routes, rebuild the info. */
    fun resume(timeoutMillis: Long): WirelessHotspotInfo = synchronized(operation) {
        check(!closed && !isCancelled()) { "Vehicle hotspot cancelled" }
        startupDeadline = SystemClock.elapsedRealtime() + timeoutMillis.coerceIn(1, 180_000)
        try {
            validateReadyInternal(full = false)
            commands.run(HotspotProbeAction.FIREWALL)
            val ready = snapshot(credential()).also { info = it }
            log("Vehicle AP reused; firewall refreshed")
            ready
        } finally {
            startupDeadline = Long.MAX_VALUE
        }
    }

    override fun validateReady() = validateReadyInternal(full = true)
    override fun validateReadyLight() = validateReadyInternal(full = false)

    private fun validateReadyInternal(full: Boolean) {
        checkCurrent()
        val expected = checkNotNull(info) { "Vehicle AP not prepared" }
        check(dhcp?.connected == true) { "Vehicle AP DHCP link is gone" }
        val iface = NetworkInterface.getByName(HotspotProbeHelper.IFACE) ?: error("Vehicle AP interface disappeared")
        check(iface.isUp) { "Vehicle AP interface is down" }
        check(Collections.list(iface.inetAddresses).any {
            it is Inet4Address && it.hostAddress == HotspotProbeHelper.ADDRESS
        }) { "Vehicle AP address is missing" }
        if (expected.bssid != null) {
            val mac = iface.hardwareAddress?.joinToString(":") { "%02X".format(it.toInt() and 255) }
            check(mac == expected.bssid) { "Vehicle AP interface identity changed" }
        }
        if (full) commands.run(HotspotProbeAction.STATUS)
    }

    override fun connectionDiagnosticSnapshot(): String =
        "vehicle_ap=${if (info != null) "hostapd" else "pending"} interface=${HotspotProbeHelper.IFACE} " +
            "address=${HotspotProbeHelper.ADDRESS} dhcp=${if (dhcp?.connected == true) "connected" else "none"}"

    fun closeRetained() = closeWithMode()
    fun closeAndRestoreSta() = closeWithMode()
    override fun close() = closeWithMode()

    private fun closeWithMode() {
        closed = true
        synchronized(operation) {
            closeDhcpLink()
            // A prewarm-only handle only prepared firewall/ndc state and did not create the AP;
            // the next start may reuse it. Anything that created/resumed an AP is stopped here.
            if (info != null) runCatching { commands.run(HotspotProbeAction.STOP, cleanup = true) }
            info = null
            prepared = false
        }
    }

    // ---------------------------------------------------------------- internals

    private fun ensureWifiEnabled() {
        var state = wifi.wifiState
        if (state == WifiManager.WIFI_STATE_ENABLED) return
        onPreparation("vehicle_wifi_enabling")
        val deadline = minOf(startupDeadline, SystemClock.elapsedRealtime() + 15_000)
        var requested = false
        while (true) {
            checkCurrent()
            state = wifi.wifiState
            val wlan0 = NetworkInterface.getByName("wlan0") != null
            // The system reports ENABLED about a second after wlan0 appears. Start as soon as
            // the interface exists, as long as Wi-Fi is not actively being torn down.
            if (state != WifiManager.WIFI_STATE_DISABLING && wlan0 &&
                (state == WifiManager.WIFI_STATE_ENABLED || state == WifiManager.WIFI_STATE_ENABLING || requested)) {
                log("Vehicle wlan0 ready; wifiState=$state")
                onPreparation("")
                return
            }
            if (!requested && (state == WifiManager.WIFI_STATE_DISABLED || state == WifiManager.WIFI_STATE_UNKNOWN)) {
                log("Vehicle Wi-Fi is $state; requesting enable")
                requested = wifi.setWifiEnabled(true)
                // UNKNOWN is normal while WifiService is still starting after a cold boot; retry
                // until the deadline instead of failing the whole connection on the first attempt.
                if (!requested && state == WifiManager.WIFI_STATE_DISABLED) {
                    error("Vehicle Wi-Fi enable was rejected")
                }
            }
            check(SystemClock.elapsedRealtime() < deadline) { "Vehicle Wi-Fi did not come up state=$state" }
            Thread.sleep(100)
        }
    }

    private fun awaitInterface() {
        val deadline = minOf(startupDeadline, SystemClock.elapsedRealtime() + 5_000)
        while (true) {
            checkCurrent()
            val iface = NetworkInterface.getByName(HotspotProbeHelper.IFACE)
            if (iface != null && iface.isUp && Collections.list(iface.inetAddresses).any {
                    it is Inet4Address && it.hostAddress == HotspotProbeHelper.ADDRESS
                }) return
            check(SystemClock.elapsedRealtime() < deadline) { "Vehicle AP interface is not ready" }
            Thread.sleep(50)
        }
    }

    private fun snapshot(creds: PioneerHotspotConfiguration.Credentials): WirelessHotspotInfo {
        val iface = checkNotNull(NetworkInterface.getByName(HotspotProbeHelper.IFACE)) { "Vehicle AP interface unavailable" }
        val mac = checkNotNull(iface.hardwareAddress) { "Vehicle AP interface has no hardware address" }
        val bssid = mac.joinToString(":") { "%02X".format(it.toInt() and 255) }
        val address = Collections.list(iface.inetAddresses).filterIsInstance<Inet4Address>()
            .firstOrNull { it.hostAddress == HotspotProbeHelper.ADDRESS }
            ?: error("Vehicle AP IPv4 address unavailable")
        return WirelessHotspotInfo(
            ssid = creds.ssid,
            passphrase = creds.passphrase,
            security = Iap2WirelessSecurity.WPA_WPA2,
            channel = PioneerHotspotConfiguration.CHANNEL,
            frequencyMHz = PioneerHotspotConfiguration.FREQUENCY_MHZ,
            bssid = bssid,
            interfaceName = iface.name,
            hostAddress = address,
            bandLabel = "5 GHz",
            backend = WirelessHotspotBackend.PIONEER_VEHICLE,
            hostAddresses = listOf(address),
            accessPointBssid = mac,
        )
    }

    private fun openDhcpLink() {
        closeDhcpLink()
        val link = PioneerDhcpLink(dhcpSocket) { ip, mac, host ->
            log("Vehicle hotspot DHCP lease ip=$ip mac=$mac host=$host")
        }
        dhcp = link
        runCatching { link.open() }.onFailure {
            dhcp = null
            runCatching { link.close() }
            throw it
        }
    }

    private fun closeDhcpLink() {
        val link = dhcp ?: return
        dhcp = null
        runCatching { link.close() }
    }

    private inline fun <T> segment(name: String, block: () -> T): T {
        val startedAt = SystemClock.elapsedRealtime()
        try {
            val result = block()
            log("WIRELESS_SEGMENT name=hotspot_$name durMs=${SystemClock.elapsedRealtime() - startedAt} result=ready")
            return result
        } catch (failure: Throwable) {
            log("WIRELESS_SEGMENT name=hotspot_$name durMs=${SystemClock.elapsedRealtime() - startedAt} result=failed")
            throw failure
        }
    }
}
