package com.shilapi.xcertplay.bootstrap

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayBackgroundSession
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.DefaultConnectionMode
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.StartupPhonePicker
import com.shilapi.xcertplay.WiredPermissions
import com.shilapi.xcertplay.WirelessPermissions
import com.shilapi.xcertplay.analytics.ConnectionAnalytics
import com.shilapi.xcertplay.pioneer.CamryAdaptation
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.progress.ConnectionChannel
import com.shilapi.xcertplay.orchestration.progress.ConnectionDevice
import com.shilapi.xcertplay.orchestration.progress.ConnectionDeviceChoice
import com.shilapi.xcertplay.orchestration.progress.ConnectionFailure
import com.shilapi.xcertplay.orchestration.progress.ConnectionOutcome
import com.shilapi.xcertplay.orchestration.progress.ConnectionPhase
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgress
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgressSnapshot
import com.shilapi.xcertplay.orchestration.progress.ConnectionStep
import com.shilapi.xcertplay.orchestration.progress.ConnectionStepProgress
import com.shilapi.xcertplay.orchestration.progress.ConnectionStepState
import com.shilapi.xcertplay.orchestration.progress.ConnectionTransportOption
import com.shilapi.xcertplay.orchestration.progress.ConnectionUiState
import com.shilapi.xcertplay.orchestration.progress.DeviceIdentitySource
import com.shilapi.xcertplay.orchestration.progress.TransportUnavailable
import com.shilapi.xcertplay.orchestration.progress.withProgress
import com.shilapi.xcertplay.pioneer.PioneerLwipRuntime
import com.shilapi.xcertplay.pioneer.PioneerWiredBackend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

/**
 * Application-scoped connection coordinator for the startup page.
 *
 * The UI only reads [state] and calls the commands below; it never starts a connection itself.
 * Progress produced by the connection owner is folded into one immutable [ConnectionUiState], and
 * every emission carries the complete picture (all steps + timestamps), so a page opened halfway
 * through a connection shows exactly what already happened.
 */
object ConnectionOrchestrator {
    /**
     * What woke the process. Trigger sources (boot receiver, Bluetooth ACL receiver, USB attach,
     * launcher icon, USB-detach handoff) only wake the process and report the source here; all
     * auto-connect rules live in [onWake] instead of in each entry point.
     */
    enum class WakeSource(val analyticsSource: String) {
        LAUNCHER("app_auto"),
        BOOT("boot_auto"),
        BLUETOOTH_ACL("bluetooth_auto"),
        USB_ATTACH_IPHONE("usb_attach"),
        USB_DETACH_WIRELESS("usb_detach_auto"),
    }

    private var installed: Context? = null
    private val app: Context get() = installed ?: error("ConnectionOrchestrator is not installed")
    private val mainHandler = Handler(Looper.getMainLooper())
    private val deviceExecutor = Executors.newSingleThreadExecutor { job ->
        Thread(job, "diplay-orchestrator-devices").apply { isDaemon = true }
    }
    private val _state = MutableStateFlow(ConnectionUiState())
    val state: StateFlow<ConnectionUiState> = _state.asStateFlow()

    /** Test seam: production always launches the application-scoped connection owner. */
    @Volatile internal var runtimeStarter: (Context, CarPlayTransport, String, Pair<Int, Int>?) -> Boolean =
        { context, transport, source, displaySize ->
            CarPlayConnectionRuntime.start(context, transport, source, displaySize)
        }

    @Volatile private var progress: ConnectionProgress? = null
    /** Debug UI preview: while true, real progress cannot overwrite the fabricated state. */
    @Volatile private var previewing = false
    @Volatile private var deviceRefreshGeneration = 0
    private val processToken: String = java.util.UUID.randomUUID().toString()
    /** Wake/start source remembered while waiting for runtime permissions. */
    @Volatile private var pendingSource: String? = null

    internal fun isInstalled(): Boolean = installed != null

    @Synchronized fun install(context: Context) {
        installed = context.applicationContext
        // Application startup must stay off the Bluetooth bond/enumeration path. Refresh the
        // quick preference-only part now and resolve bonded phones on a background thread.
        refreshFast()
        refreshDevicesAsync()
    }

    /** Test hook: forget the installed application and drop any state kept from an earlier test. */
    @Synchronized fun uninstallForTest() {
        installed = null
        progress = null
        previewing = false
        deviceRefreshGeneration += 1
        runtimeStarter = { context, transport, source, displaySize ->
            CarPlayConnectionRuntime.start(context, transport, source, displaySize)
        }
        _state.value = ConnectionUiState()
    }

    // ---------------------------------------------------------------- commands

    /**
     * Decide whether a wake event should start a connection, applying the same rules the old
     * entry points used. Returns true when this wake started a background connection attempt;
     * false means the caller should show the startup page (already connecting or not auto-starting).
     */
    fun onWake(source: WakeSource, detail: String? = null): Boolean {
        if (installed == null) return false
        if (CarPlayBackgroundSession.hasProjection() || CarPlayBackgroundSession.hasSession()) return false
        // A wake while the background owner is already connecting must not start a second attempt.
        // Returning false lets the wake caller show the startup page over the live attempt.
        if (_state.value.phase == ConnectionPhase.CONNECTING) return false
        return when (source) {
            WakeSource.LAUNCHER ->
                DiPlayPreferences.autoConnect(app) && start(WakeSource.LAUNCHER.analyticsSource)
            WakeSource.BOOT ->
                AirPlayPersistence.loadAutoStartOnBoot(app) && DiPlayPreferences.autoConnect(app) &&
                    start(WakeSource.BOOT.analyticsSource)
            WakeSource.BLUETOOTH_ACL -> {
                if (!bluetoothWakeAllowed(detail)) return false
                val started = start(WakeSource.BLUETOOTH_ACL.analyticsSource)
                if (started) markBluetoothWake()
                started
            }
            WakeSource.USB_ATTACH_IPHONE -> {
                // Plugging the cable selects the wired transport the same way the old host did.
                AirPlayPersistence.saveWirelessEnabled(app, false)
                if (!DiPlayPreferences.autoConnect(app)) {
                    refresh()
                    false
                } else {
                    start(WakeSource.USB_ATTACH_IPHONE.analyticsSource, CarPlayTransport.WIRED)
                }
            }
            WakeSource.USB_DETACH_WIRELESS -> {
                AirPlayPersistence.saveWirelessEnabled(app, true)
                start(WakeSource.USB_DETACH_WIRELESS.analyticsSource, CarPlayTransport.WIRELESS)
            }
        }
    }

    /** Start a new connection attempt through [transport] (or the persisted one). */
    fun start(
        source: String = "startup_page",
        transport: CarPlayTransport = currentTransport(),
        displaySize: Pair<Int, Int>? = null,
    ): Boolean {
        if (installed == null) return false
        previewing = false
        val context = app
        val channel = channelFor(transport)
        val missing = missingPermissions(transport)
        val transports = transportOptions(transport)
        if (missing.isNotEmpty()) {
            // Nothing is launched until the driver grants what this transport needs; the startup
            // page shows the permission card from this state.
            pendingSource = source
            val device = deviceFromPreferences()
            _state.update { previous ->
                previous.copy(
                    phase = ConnectionPhase.PERMISSIONS_NEEDED,
                    transport = transport,
                    channel = channel,
                    missingPermissions = missing,
                    attemptStartedAtMs = null,
                    device = previous.device ?: device,
                    transports = transports,
                )
            }
            refreshDevicesAsync()
            return false
        }
        pendingSource = null
        val now = ConnectionProgress.monotonicMillis()
        val steps = ConnectionProgress.stepsFor(transport == CarPlayTransport.WIRELESS, channel)
        // Only preference reads happen on the connection-start path. Bonded-phone enumeration is
        // deliberately moved off it so a slow Bluetooth stack cannot delay the connection owner.
        val device = deviceFromPreferences()
        _state.update { previous ->
            ConnectionUiState(
                phase = ConnectionPhase.CONNECTING,
                transport = transport,
                channel = channel,
                steps = steps.mapIndexed { index, step ->
                    ConnectionStepProgress(
                        step = step,
                        state = if (index == 0) ConnectionStepState.RUNNING else ConnectionStepState.PENDING,
                        enteredAtMs = if (index == 0) now else null,
                    )
                },
                current = steps.firstOrNull(),
                outcome = ConnectionOutcome.CONNECTING,
                attempt = previous.attempt + 1,
                attemptStartedAtMs = now,
                firstAttemptStartedAtMs = previous.firstAttemptStartedAtMs ?: now,
                device = device,
                devices = previous.devices,
                transports = transports,
            )
        }
        val started = launchConnection(context, transport, source, displaySize)
        refreshDevicesAsync()
        return started
    }

    /** Called by the startup page after the system permission dialog returns. */
    fun onPermissionsResult() {
        if (installed == null) return
        previewing = false
        val state = _state.value
        if (state.phase != ConnectionPhase.PERMISSIONS_NEEDED) return
        val missing = missingPermissions(state.transport)
        if (missing.isEmpty()) {
            val source = pendingSource ?: "startup_page"
            pendingSource = null
            start(source, state.transport)
        } else {
            _state.update { it.copy(missingPermissions = missing) }
        }
    }

    /** AirPlay SETUP carries the iPhone's authoritative name / id / model; fold it into the state. */
    fun onDeviceInfo(name: String?, deviceId: String?, wifiMac: String?, model: String?) {
        if (installed == null || previewing) return
        val displayName = name?.takeIf { it.isNotBlank() }
        val address = deviceId?.takeIf { it.isNotBlank() }
        val deviceModel = model?.takeIf { it.isNotBlank() }
        if (displayName == null && address == null && deviceModel == null) return
        _state.update { current ->
            current.copy(
                device = ConnectionDevice(
                    displayName = displayName ?: current.device?.displayName,
                    address = address ?: current.device?.address,
                    model = deviceModel ?: current.device?.model,
                    source = DeviceIdentitySource.AIRPLAY,
                ),
            )
        }
    }

    private fun missingPermissions(transport: CarPlayTransport): List<String> {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (transport == CarPlayTransport.WIRELESS) {
                addAll(WirelessPermissions.required(AirPlayPersistence.loadWirelessHotspotMode(app), Build.VERSION.SDK_INT))
            } else {
                addAll(WiredPermissions.required(Build.VERSION.SDK_INT))
            }
        }
        return required.distinct().filter { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    fun retry(): Boolean = start("retry")

    /**
     * Restart a live attempt from the background owner (auto-retry or configuration change).
     * [displaySize] is the rendering window's current size when a Host asks for the restart, so
     * the rebuilt connection uses the window the car will actually show (split screen, rotation,
     * system bars) instead of a stale full-screen size.
     */
    fun reconnect(
        source: String = "reconnect",
        transport: CarPlayTransport = currentTransport(),
        displaySize: Pair<Int, Int>? = null,
    ) {
        if (installed == null) return
        progress?.stop(ConnectionOutcome.CANCELLED)
        stopSessionIfAny()
        start(source, transport, displaySize)
    }

    /** Cancel an attempt that is still connecting (low risk, no confirmation). */
    fun cancel() {
        previewing = false
        val active = progress
        runCatching { active?.stop(ConnectionOutcome.CANCELLED) }
        CarPlayConnectionRuntime.cancel()
        stopSessionIfAny()
        _state.update { it.copy(phase = ConnectionPhase.IDLE, outcome = ConnectionOutcome.CANCELLED, waitingForUser = false) }
    }

    /** Disconnect an established connection. The caller confirms with the driver first. */
    fun disconnect() {
        previewing = false
        com.shilapi.xcertplay.ManualDisconnectGate.mark()
        CarPlayConnectionRuntime.cancel()
        stopSessionIfAny()
        _state.update { it.copy(phase = ConnectionPhase.IDLE, outcome = ConnectionOutcome.CANCELLED, waitingForUser = false) }
    }

    /** Switch transport; persists the choice and reconnects when a connection is active. */
    fun selectTransport(transport: CarPlayTransport) {
        if (installed == null || transport == _state.value.transport) return
        previewing = false
        if (transportOptions(transport).firstOrNull { it.transport == transport }?.available == false) return
        val active = _state.value.phase == ConnectionPhase.CONNECTING || _state.value.phase == ConnectionPhase.RUNNING
        DiPlayPreferences.saveDefaultConnectionMode(
            app,
            if (transport == CarPlayTransport.WIRELESS) DefaultConnectionMode.WIRELESS else DefaultConnectionMode.USB,
        )
        AirPlayPersistence.saveWirelessEnabled(app, transport == CarPlayTransport.WIRELESS)
        refresh()
        if (active) restart("transport_switch")
    }

    /** Pick which paired iPhone to connect; reconnects when a connection is active. */
    fun selectDevice(address: String) {
        if (installed == null) return
        previewing = false
        val choice = _state.value.devices.firstOrNull { it.address.equals(address, ignoreCase = true) } ?: return
        DiPlayPreferences.savePhone(app, choice.address, choice.name)
        _state.update { current ->
            current.copy(
                device = ConnectionDevice(choice.name, choice.address, source = DeviceIdentitySource.BLUETOOTH),
                devices = current.devices.map { it.copy(selected = it.address.equals(choice.address, ignoreCase = true)) },
            )
        }
        val active = _state.value.phase == ConnectionPhase.CONNECTING || _state.value.phase == ConnectionPhase.RUNNING
        if (active) restart("device_switch")
    }

    /** Re-read persisted transport / device state; safe to call when the page resumes. */
    fun refresh() {
        if (installed == null) return
        refreshFast()
        refreshDevicesAsync()
    }

    /** Preference-only refresh, safe to call from Application.onCreate and the connection path. */
    private fun refreshFast() {
        if (installed == null || previewing) return
        val transport = currentTransport()
        val channel = channelFor(transport)
        _state.update { current ->
            val stillIdle = current.phase == ConnectionPhase.IDLE
            current.copy(
                transport = transport,
                channel = if (stillIdle) channel else current.channel,
                steps = if (stillIdle) emptyList() else current.steps,
                transports = transportOptions(transport),
                device = current.device ?: deviceFromPreferences(),
            )
        }
    }

    private fun refreshDevicesAsync() {
        if (previewing) return
        val context = installed ?: return
        val generation = ++deviceRefreshGeneration
        val last = DiPlayPreferences.lastConnectedPhoneAddress(context)
        val current = DiPlayPreferences.phoneAddress(context)
        deviceExecutor.execute {
            val choices = runCatching { deviceChoices(context, last, current) }.getOrDefault(emptyList())
            if (generation != deviceRefreshGeneration) return@execute
            mainHandler.post {
                if (generation != deviceRefreshGeneration || installed == null) return@post
                _state.update { state -> state.copy(devices = choices) }
            }
        }
    }

    /**
     * Debug / UI preview only: stop the real owner and publish a fabricated state so the startup
     * page can be inspected without a car. The next real command (connect / cancel / switch ...)
     * clears the preview and returns to the live orchestrator.
     */
    internal fun debugPreview(preview: ConnectionUiState) {
        if (installed == null) return
        previewing = true
        progress = null
        runCatching { CarPlayConnectionRuntime.cancel() }
        runCatching { stopSessionIfAny() }
        _state.value = preview
    }

    /** Debug UI preview: drop the fabricated state and hand the page back to the real owner. */
    internal fun debugClearPreview() {
        if (!previewing) return
        previewing = false
        progress = null
        _state.value = ConnectionUiState()
        refresh()
    }

    /** Called by the background owner once the CarPlay session is live. */
    fun onConnectionReady() {
        if (installed == null || previewing) return
        _state.update { current ->
            if (current.phase == ConnectionPhase.FAILED || current.phase == ConnectionPhase.IDLE) current
            else current.copy(phase = ConnectionPhase.RUNNING, outcome = ConnectionOutcome.COMPLETE, waitingForUser = false)
        }
        openHostWhenReady()
    }

    /** A background owner could not even construct its runtime. */
    fun onConnectionFailed(reason: String) {
        if (installed == null || previewing) return
        _state.update { current ->
            if (current.phase == ConnectionPhase.RUNNING) current
            else current.copy(
                phase = ConnectionPhase.FAILED,
                outcome = ConnectionOutcome.FAILED,
                waitingForUser = false,
                failure = ConnectionFailure(reason, "connection"),
            )
        }
    }

    /**
     * Enters the live CarPlay page from the startup page ("进入 CarPlay").
     * Returns false when there is no session (or only a fabricated preview state) to enter.
     * The Host is only a rendering surface: it re-attaches to the application-owned session.
     */
    fun enterHost(): Boolean {
        val context = installed ?: return false
        if (previewing) return false
        if (!CarPlayBackgroundSession.hasSession() && !CarPlayBackgroundSession.hasHost()) return false
        mainHandler.post {
            if (!CarPlayBackgroundSession.hasSession() && !CarPlayBackgroundSession.hasHost()) return@post
            // The Host is singleTask: an existing instance is reordered to the front and adopts
            // the session again; a destroyed one is recreated and adopts the same session.
            runCatching {
                context.startActivity(Intent(context, CarPlayHostActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                })
            }
        }
        return true
    }

    private fun openHostWhenReady() {
        val context = installed ?: return
        if (CarPlayBackgroundSession.hasHost()) return
        mainHandler.post {
            if (!CarPlayBackgroundSession.hasHost()) {
                runCatching {
                    context.startActivity(Intent(context, CarPlayHostActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    })
                }
            }
        }
    }

    /**
     * Called by the connection owner as soon as a new attempt exists. Telemetry updates then flow
     * into [state]; registering also delivers the current snapshot, so a late bind is complete.
     */
    fun bindProgress(newProgress: ConnectionProgress) {
        if (previewing || progress === newProgress) return
        progress = newProgress
        newProgress.observeTelemetry { snapshot -> onProgressSnapshot(newProgress, snapshot) }
    }

    private fun onProgressSnapshot(source: ConnectionProgress, snapshot: ConnectionProgressSnapshot) {
        if (previewing || progress !== source) return
        val transport = if (source.wireless) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED
        val current = _state.value
        // Snapshots arrive on connection threads: resolve the slow lookups only when they are missing.
        val device = current.device ?: deviceFromPreferences()
        val transports = transportOptions(transport)
        _state.update { state ->
            val folded = state.withProgress(snapshot)
            val phase = if (state.phase == ConnectionPhase.RUNNING && folded.phase == ConnectionPhase.CONNECTING)
                ConnectionPhase.RUNNING else folded.phase
            folded.copy(
                phase = phase,
                transport = transport,
                channel = source.channel,
                firstAttemptStartedAtMs = state.firstAttemptStartedAtMs ?: snapshot.attemptStartedAtMs,
                device = state.device ?: device,
                transports = transports,
            )
        }
        if (snapshot.outcome == ConnectionOutcome.CANCELLED) progress = null
    }

    // ---------------------------------------------------------------- helpers

    private fun restart(source: String) {
        stopSessionIfAny()
        mainHandler.post { start(source) }
    }

    private fun stopSessionIfAny() {
        progress?.stop(ConnectionOutcome.CANCELLED)
        if (CarPlayBackgroundSession.hasSession() || CarPlayBackgroundSession.hasHost()) {
            runCatching { CarPlayBackgroundSession.stop() }
        } else {
            CarPlayConnectionRuntime.stop()
        }
    }

    private fun launchConnection(
        context: Context,
        transport: CarPlayTransport,
        source: String,
        displaySize: Pair<Int, Int>?,
    ): Boolean {
        val wireless = transport == CarPlayTransport.WIRELESS
        AirPlayPersistence.saveWirelessEnabled(context, wireless)
        ConnectionAnalytics.accept(context, wireless, source)
        // Connection ownership starts in the Application, never in an Activity. Host only opens
        // when the session is ready to render.
        return runCatching { runtimeStarter(context, transport, source, displaySize) }.getOrDefault(false)
    }

    /** Rules the old PhoneBluetoothReceiver applied before waking, moved next to the other rules. */
    private fun bluetoothWakeAllowed(address: String?): Boolean {
        if (!DiPlayPreferences.connectOnPhoneBluetooth(app)) return false
        val selected = DiPlayPreferences.phoneAddress(app)
        val pioneer = CamryAdaptation.enabled(app)
        if (selected == null && !pioneer) return false
        if (Build.VERSION.SDK_INT >= 31 &&
            app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return false
        if (!pioneer && (address == null || !address.equals(selected, ignoreCase = true))) return false
        // The car can send several ACL events during one wake-up; suppress repeats for 15 s per boot.
        val prefs = app.getSharedPreferences("diplay_phone_wake", Context.MODE_PRIVATE)
        val now = SystemClock.elapsedRealtime()
        val previous = prefs.getLong("last_launch_elapsed", 0)
        if (prefs.getString("launch_process", null) == processToken &&
            prefs.contains("last_launch_elapsed") && now >= previous && now - previous < BLUETOOTH_WAKE_DEDUPE_MS) return false
        return true
    }

    private fun markBluetoothWake() {
        app.getSharedPreferences("diplay_phone_wake", Context.MODE_PRIVATE).edit()
            .putLong("last_launch_elapsed", SystemClock.elapsedRealtime())
            .putString("launch_process", processToken)
            .apply()
    }

    private fun currentTransport(): CarPlayTransport =
        // The settings' default connection mode resolves "last used" here, so choosing USB or
        // wireless in Settings applies on the next launch too.
        if (DiPlayPreferences.autoConnectWireless(app)) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED

    private fun channelFor(transport: CarPlayTransport): ConnectionChannel = when {
        transport == CarPlayTransport.WIRELESS &&
            AirPlayPersistence.loadWirelessHotspotMode(app) == WirelessHotspotMode.PIONEER_VEHICLE -> ConnectionChannel.PIONEER_WIRELESS
        transport == CarPlayTransport.WIRELESS -> ConnectionChannel.WIRELESS
        PioneerWiredBackend.mode(app) == PioneerWiredBackend.Mode.VPN -> ConnectionChannel.VPN
        PioneerLwipRuntime.enabled(app) -> ConnectionChannel.LWIP
        else -> ConnectionChannel.FRAMEWORK
    }

    private fun transportOptions(selected: CarPlayTransport): List<ConnectionTransportOption> =
        listOf(wirelessOption(), ConnectionTransportOption(CarPlayTransport.WIRED))
            .sortedBy { if (it.transport == selected) 0 else 1 }

    private fun wirelessOption(): ConnectionTransportOption {
        val unavailable = when (AirPlayPersistence.loadWirelessHotspotMode(app)) {
            WirelessHotspotMode.MANUAL ->
                AirPlayPersistence.loadManualHotspotSsid(app).isBlank() ||
                    AirPlayPersistence.loadManualHotspotPassphrase(app).isBlank()
            WirelessHotspotMode.EXISTING_WIFI -> AirPlayPersistence.loadExistingWifiSsid(app).isBlank()
            else -> false
        }
        return ConnectionTransportOption(
            transport = CarPlayTransport.WIRELESS,
            available = !unavailable,
            reason = if (unavailable) TransportUnavailable.WIRELESS_NOT_CONFIGURED else null,
        )
    }

    private fun deviceFromPreferences(): ConnectionDevice? {
        val address = DiPlayPreferences.lastConnectedPhoneAddress(app) ?: return null
        val name = DiPlayPreferences.lastConnectedPhoneName(app)
        return ConnectionDevice(displayName = name, address = address, source = DeviceIdentitySource.BLUETOOTH)
    }

    /** Bonded iPhones offered by the "switch device" sheet. Empty without BLUETOOTH_CONNECT. */
    private fun deviceChoices(context: Context, last: String?, current: String?): List<ConnectionDeviceChoice> {
        if (Build.VERSION.SDK_INT >= 31 &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        val bonded = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
        return bonded.mapNotNull { device ->
            val address = runCatching { device.address }.getOrNull() ?: return@mapNotNull null
            val name = runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val candidate = StartupPhonePicker.Candidate(
                address = address,
                name = name,
                uuids = runCatching { device.uuids?.map { it.toString() } }.getOrNull(),
                isPhone = runCatching {
                    device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PHONE
                }.getOrNull(),
                connected = false,
            )
            if (!StartupPhonePicker.isIphone(candidate, last)) return@mapNotNull null
            ConnectionDeviceChoice(
                address = address,
                name = name,
                bonded = true,
                onCarBluetooth = candidate.connected,
                lastUsed = address.equals(last, ignoreCase = true),
                selected = address.equals(current, ignoreCase = true),
            )
        }.sortedByDescending { it.selected || it.lastUsed }
    }

    private const val BLUETOOTH_WAKE_DEDUPE_MS = 15_000L
}
