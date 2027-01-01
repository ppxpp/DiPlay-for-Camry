package com.shilapi.xcertplay.bootstrap

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.AirPlayIconSizing
import com.shilapi.xcertplay.AndroidTvInputMode
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarBrandBadge
import com.shilapi.xcertplay.CarPlayBackgroundSession
import com.shilapi.xcertplay.CarPlayBlackCornerOverlay
import com.shilapi.xcertplay.CarPlayDock
import com.shilapi.xcertplay.CarPlayMediaKeys
import com.shilapi.xcertplay.CarPlayRotation
import com.shilapi.xcertplay.CarPlaySessionDisplay
import com.shilapi.xcertplay.CarPlayViewAreas
import com.shilapi.xcertplay.DiPlayBluetooth
import com.shilapi.xcertplay.DiPlayBootstrap
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.DiPlaySessionService
import com.shilapi.xcertplay.DisplayTransitionSettings
import com.shilapi.xcertplay.HevcSupport
import com.shilapi.xcertplay.SidePanelSettings
import com.shilapi.xcertplay.SplitScreenSettings
import com.shilapi.xcertplay.analytics.ConnectionAnalytics
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDeviceInfo
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.airplay.AirPlayIcon
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlaySafeArea
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.CarPlayDisplayScale
import com.shilapi.xcertplay.airplay.CarPlayMediaEngine
import com.shilapi.xcertplay.airplay.CarPlayUiScale
import com.shilapi.xcertplay.airplay.forTransport
import com.shilapi.xcertplay.connection.ConnectionProgressHistory
import com.shilapi.xcertplay.location.AndroidCarPlayLocationProvider
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.media.MediaAudioBuffer
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.CarPlayRuntimeConfig
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.progress.ConnectionOutcome
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgress
import com.shilapi.xcertplay.pioneer.CamryAdaptation
import com.shilapi.xcertplay.pioneer.PioneerWiredBackend
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.VehicleSpeedLocationProvider
import java.util.concurrent.Executors

/**
 * Application-scoped connection owner. It builds and starts the controller before any Activity
 * exists; [com.shilapi.xcertplay.StartupActivity] only displays progress and
 * [com.shilapi.xcertplay.CarPlayHostActivity] later attaches a Surface to the same controller.
 *
 * All interaction with the controller is serialized on one background owner thread. The UI and
 * Activity lifecycle can disappear at any point without touching the live connection.
 */
internal object CarPlayConnectionRuntime {
    private const val DEFAULT_WIDTH = 1280
    private const val DEFAULT_HEIGHT = 720
    private const val MAIN_SCREEN_TYPE = 110
    private const val INITIAL_RETRY_MS = 1_000L
    private const val MAX_RETRY_MS = 15_000L

    private val executor = Executors.newSingleThreadExecutor { job ->
        Thread(job, "diplay-connection-owner").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile private var active = false
    @Volatile private var generation = 0
    @Volatile private var controller: CarPlayController? = null
    @Volatile private var sink: AndroidMediaSink? = null
    @Volatile private var media: CarPlayMediaEngine? = null
    @Volatile private var progress: ConnectionProgress? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var lastTransport = CarPlayTransport.WIRED
    @Volatile private var lastSource = "app_auto"
    /** Window size a Host asked for (split screen, rotation); null keeps the last known size. */
    @Volatile private var requestedDisplaySize: Pair<Int, Int>? = null
    @Volatile private var lastDisplaySize: Pair<Int, Int>? = null
    private var retryAttempt = 0
    private var retryRunnable: Runnable? = null

    /** Stable owner token: Activity replacement never changes who owns the live connection. */
    internal val ownerToken: Any get() = this

    fun start(
        context: Context,
        transport: CarPlayTransport,
        source: String,
        displaySize: Pair<Int, Int>? = null,
    ): Boolean {
        val app = context.applicationContext
        appContext = app
        lastTransport = transport
        lastSource = source
        if (displaySize != null && displaySize.first >= 2 && displaySize.second >= 2) {
            requestedDisplaySize = displaySize
        }
        cancelScheduledRetry()
        val run = synchronized(lock) {
            if (active) return true
            active = true
            ++generation
        }
        executor.execute {
            if (!isCurrent(run)) return@execute
            try {
                buildAndStart(app, transport, source, run)
            } catch (failure: Throwable) {
                if (isCurrent(run)) {
                    progress?.stop(ConnectionOutcome.FAILED)
                    failRuntime(run)
                    ConnectionOrchestrator.onConnectionFailed(
                        failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName,
                    )
                }
                android.util.Log.e("DiPlayRuntime", "Background connection failed", failure)
            }
        }
        return true
    }

    fun cancel() = shutdown(ConnectionOutcome.CANCELLED)

    fun stop(completion: () -> Unit = {}) = stopInternal(ConnectionOutcome.CANCELLED, completion)

    /**
     * Called by the Host's status reporter while a rendering Activity is attached. The Host only
     * renders status; retry policy and connection ownership stay here.
     */
    fun onControllerStatus(status: CarPlayStatus) {
        reportStatus(status)
    }

    /** Restore the background observer when the rendering Activity goes away. */
    fun onHostDetached(detached: CarPlayController) {
        executor.execute {
            if (controller !== detached || detached.isClosed()) return@execute
            runCatching { detached.attachUi(backgroundListener(), ::reportStatus) }
        }
    }

    /** Runs one restart through the owner queue after the old controller has fully closed. */
    fun restart(context: Context, transport: CarPlayTransport, source: String) {
        stopInternal(ConnectionOutcome.CANCELLED) {
            start(context, transport, source, requestedDisplaySize)
        }
    }

    private fun isCurrent(expected: Int): Boolean = synchronized(lock) { active && generation == expected }

    private fun failRuntime(expected: Int) {
        synchronized(lock) {
            if (generation == expected) active = false
        }
        progress = null
        controller = null
        sink = null
        media = null
        CarPlayBackgroundSession.clear()
        appContext?.let { app ->
            runCatching { app.stopService(Intent(app, DiPlaySessionService::class.java)) }
        }
    }

    private fun buildAndStart(app: Context, transport: CarPlayTransport, source: String, run: Int) {
        DiPlayBootstrap.ensure(app)
        if (!isCurrent(run)) return
        val identity = AirPlayPersistence.loadIdentity(app)
        val config = createRuntimeConfig(app, transport, identity)
        val attemptProgress = ConnectionProgressHistory(app).create(config, null)
        if (!isCurrent(run)) {
            attemptProgress.stop(ConnectionOutcome.CANCELLED)
            return
        }
        progress = attemptProgress
        ConnectionOrchestrator.bindProgress(attemptProgress)
        ConnectionAnalytics.attach(app, config, attemptProgress, source)

        val size = resolvedDisplaySize(app)
        lastDisplaySize = size[0] to size[1]
        val airPlaySetup = createAirPlayConfig(app, identity, size)
        val airPlayConfig = airPlaySetup.config
        val hevcSoftware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            AirPlayPersistence.loadHevcSoftwareDecoderEnabled(app)
        val wireless = config.transport == CarPlayTransport.WIRELESS
        val renderer = AndroidMediaSink(
            surface = null,
            videoWidth = airPlayConfig.main.widthPixels,
            videoHeight = airPlayConfig.main.heightPixels,
            preferSoftwareHevcDecoder = hevcSoftware,
            advancedAudioChannelMapping = AirPlayPersistence.loadAdvancedAudioChannelMapping(app),
            audioFocusEnabled = AirPlayPersistence.loadAudioFocusEnabled(app),
            audioFocusAutoYield = AirPlayPersistence.loadAudioFocusAutoYield(app),
            mediaChannel = AirPlayPersistence.loadMediaAudioChannel(app),
            navigationChannel = AirPlayPersistence.loadNavigationAudioChannel(app),
            navigationAttenuationDb = AirPlayPersistence.loadNavigationAudioAttenuationDb(app),
            callAttenuationDb = AirPlayPersistence.loadCallAudioAttenuationDb(app),
            context = app,
            navigationStreamType = AirPlayPersistence.loadNavigationStreamType(app),
            mediaBufferMillis = AirPlayPersistence.loadMediaBufferMillis(app, wireless),
            callBufferMillis = MediaAudioBuffer.callMillis(wireless),
            onMediaAudioChanged = CarPlayMediaKeys::onMediaAudioChanged,
            callEchoCancellation = AirPlayPersistence.loadCallEchoCancellation(app),
            callVoiceFilter = AirPlayPersistence.loadCallVoiceFilter(app),
            callSpeakerphone = { AirPlayPersistence.loadCallSpeakerphone(app) },
            callMediaOutput = { AirPlayPersistence.loadCallMediaOutput(app) },
            mainVideoFrameRate = AirPlayPersistence.loadFps(app),
            vendorLowLatencyDecoder = AirPlayPersistence.loadLowLatencyDecoder(app),
            mtkDecoderTuningEnabled = AirPlayPersistence.loadMtkDecoderTuning(app),
            navigationPromptAudioFocus = AirPlayPersistence.loadNavigationPromptAudioFocus(app),
            videoLifecycleGuardEnabled = AirPlayPersistence.loadVideoLifecycleGuard(app),
            onScreenFirstFrame = { type, _ ->
                if (type == MAIN_SCREEN_TYPE) attemptProgress.firstFrame()
            },
        )
        if (!isCurrent(run)) {
            renderer.close()
            attemptProgress.stop(ConnectionOutcome.CANCELLED)
            return
        }
        sink = renderer
        val mediaEngine = CarPlayMediaEngine(
            sink = renderer,
            microphoneEnabled = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
        media = mediaEngine
        val pairings = AirPlayPersistence.loadPairings(app) { id, key ->
            AirPlayPersistence.savePairing(app, id, key)
        }
        val locationProvider = createLocationProvider(app, config)
        val next = CarPlayController(
            context = app,
            config = config,
            airPlayConfig = airPlayConfig.forTransport(wireless),
            identity = identity,
            pairings = pairings,
            listener = backgroundListener(),
            media = mediaEngine,
            reportStatus = ::reportStatus,
            connectionProgress = attemptProgress,
            loadPairRecord = { key -> AirPlayPersistence.loadLockdownRecord(app, key) },
            loadNewestPairRecord = { AirPlayPersistence.loadNewestLockdownRecord(app) },
            savePairRecord = { record -> AirPlayPersistence.saveLockdownRecord(app, record) },
            clearPairRecord = { key -> AirPlayPersistence.clearLockdownRecord(app, key) },
            locationProvider = locationProvider,
            vehicleStatusProvider = if (com.shilapi.xcertplay.hud.BydOutputSettings.batteryToIphoneActive(app)) {
                com.shilapi.xcertplay.hud.BydNavigationOutputs.batteryStatus(app)
            } else null,
        )
        if (!isCurrent(run)) {
            runCatching { next.close() }
            runCatching { renderer.close() }
            attemptProgress.stop(ConnectionOutcome.CANCELLED)
            return
        }
        controller = next
        CarPlayMediaKeys.attach(app, next)
        val display = CarPlaySessionDisplay(
            width = airPlayConfig.main.widthPixels,
            height = airPlayConfig.main.heightPixels,
            rotation = displayRotation(app),
            hideTopBar = AirPlayPersistence.loadHideTopBar(app),
            hideBottomBar = AirPlayPersistence.loadHideBottomBar(app),
            windowWidth = size[0],
            windowHeight = size[1],
            viewAreas = airPlaySetup.viewAreas,
        )
        CarPlayBackgroundSession.store(
            next,
            renderer,
            size[0],
            size[1],
            ownerToken,
            display,
        ) { completion -> stopInternal(ConnectionOutcome.CANCELLED, completion) }
        // Keep the connection alive when another car app is in front. A restricted launch window
        // must never prevent the connection itself from starting.
        runCatching {
            ContextCompat.startForegroundService(app, Intent(app, DiPlaySessionService::class.java))
        }.onFailure {
            android.util.Log.w("DiPlayRuntime", "Session foreground service could not start", it)
        }
        next.start()
    }

    private fun backgroundListener() = object : AirPlaySessionListener {
        override fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {
            ConnectionOrchestrator.onDeviceInfo(info.name, info.deviceId, info.wifiMac, info.model)
        }

        override val wantsTrace: Boolean get() = false
        override fun onDebugLog(message: String) = Unit
    }

    private fun reportStatus(status: CarPlayStatus) {
        val current = controller
        if (!active || current == null || current.isClosed()) return
        when (status) {
            CarPlayStatus.RunningWireless, CarPlayStatus.RunningControl -> {
                retryAttempt = 0
                ConnectionOrchestrator.onConnectionReady()
            }
            is CarPlayStatus.Failed -> {
                progress?.stop(ConnectionOutcome.FAILED)
                ConnectionOrchestrator.onConnectionFailed(status.knownCause?.name ?: "connection_failed")
                if (!status.wifiResetRequired) scheduleRetry()
            }
            CarPlayStatus.ControlEnded -> {
                progress?.stop(ConnectionOutcome.FAILED)
                ConnectionOrchestrator.onConnectionFailed("control_ended")
                scheduleRetry()
            }
            else -> Unit
        }
    }

    private fun scheduleRetry() {
        if (retryRunnable != null || !active) return
        val delay = (INITIAL_RETRY_MS shl retryAttempt.coerceAtMost(4)).coerceAtMost(MAX_RETRY_MS)
        retryAttempt += 1
        val retry = Runnable {
            retryRunnable = null
            if (!active) return@Runnable
            ConnectionOrchestrator.reconnect("runtime_retry", lastTransport)
        }
        retryRunnable = retry
        mainHandler.postDelayed(retry, delay)
    }

    private fun cancelScheduledRetry() {
        retryRunnable?.let(mainHandler::removeCallbacks)
        retryRunnable = null
    }

    private fun createRuntimeConfig(
        app: Context,
        transport: CarPlayTransport,
        identity: AirPlayIdentity,
    ): CarPlayRuntimeConfig {
        val locationEnabled = AirPlayPersistence.loadLocationReportingEnabled(app) && hasFineLocation(app)
        val wireless = transport == CarPlayTransport.WIRELESS
        val deviceId = DiPlayBootstrap.deviceId(identity)
        val wiredBackend = if (wireless) null else runCatching { PioneerWiredBackend.mode(app) }.getOrNull()
        return CarPlayRuntimeConfig(
            identification = Iap2IdentificationConfig(
                name = "DiPlay",
                modelIdentifier = AirPlayPersistence.loadModel(app).ifBlank { AirPlayPersistence.DEFAULT_MODEL },
                manufacturer = AirPlayPersistence.loadManufacturer(app).ifBlank { AirPlayPersistence.DEFAULT_MANUFACTURER },
                serialNumber = "DIPLAY-" + deviceId.replace(":", ""),
                firmwareVersion = "0.1.0",
                hardwareVersion = "1.0",
                carPlayUsbInterfaceNumber = 3,
                locationInformationEnabled = locationEnabled,
                vehicleStatusEnabled = com.shilapi.xcertplay.hud.BydOutputSettings.batteryToIphoneActive(app),
                chargingConnectors = com.shilapi.xcertplay.hud.BydOutputSettings.chargingConnectors(app),
                vehicleSpeedEnabled = locationEnabled && if (CamryAdaptation.enabled(app)) {
                    AirPlayPersistence.loadPioneerVehicleSpeedEnabled(app) &&
                        com.shilapi.xcertplay.location.PioneerVehicleSpeedSource.supported()
                } else com.shilapi.xcertplay.hud.BydOutputSettings.wheelSpeedToIphoneActive(app),
            ),
            label = "DiPlay",
            hostName = "diplay-" + deviceId.replace(":", "").lowercase(),
            hostMac = deviceId.split(":").map { it.toInt(16).toByte() }.toByteArray(),
            wirelessBluetoothDeviceAddress = DiPlayPreferences.phoneAddress(app),
            transport = transport,
            optimizedLwipEnabled = !wireless &&
                PioneerWiredBackend.usesVehicleAdaptation(app) &&
                wiredBackend == PioneerWiredBackend.Mode.LWIP_OPTIMIZED,
            wiredBackend = wiredBackend,
            wirelessHotspotMode = AirPlayPersistence.loadWirelessHotspotMode(app),
            wifiP2pPreferredChannel = AirPlayPersistence.loadWifiP2pPreferredChannel(app),
            offerAllWirelessAddresses = AirPlayPersistence.loadWirelessOfferAllAddresses(app),
            manualHotspotSsid = AirPlayPersistence.loadManualHotspotSsid(app),
            manualHotspotPassphrase = AirPlayPersistence.loadManualHotspotPassphrase(app),
            manualHotspotBand = AirPlayPersistence.loadManualHotspotBand(app),
            manualHotspotChannel = AirPlayPersistence.loadManualHotspotChannel(app),
            manualHotspotSecurity = AirPlayPersistence.loadManualHotspotSecurity(app),
            manualHotspotInterface = AirPlayPersistence.loadManualHotspotInterface(app),
            existingWifiSsid = AirPlayPersistence.loadExistingWifiSsid(app),
            existingWifiPassphrase = AirPlayPersistence.loadExistingWifiPassphrase(app),
            existingWifiInterface = AirPlayPersistence.loadExistingWifiInterface(app).trim().takeIf { it.isNotEmpty() },
            locationReportingEnabled = locationEnabled,
            availableCurrentMilliAmps = AirPlayPersistence.loadUsbChargingCurrent(app).milliAmps,
        )
    }

    private data class AirPlaySetup(val config: AirPlayConfig, val viewAreas: CarPlayViewAreas?)
    private data class CanvasSupport(val supported: Boolean, val reason: String)

    private fun createAirPlayConfig(app: Context, identity: AirPlayIdentity, size: IntArray): AirPlaySetup {
        val width = even(size[0]).coerceAtLeast(2)
        val height = even(size[1]).coerceAtLeast(2)
        val (maxWidth, maxHeight) = AirPlayPersistence.loadMaximumDetectedDisplay(app)
        val physical = AirPlayDisplaySettings.resolvePhysicalSizeMm(
            currentWidthPixels = width,
            currentHeightPixels = height,
            maximumWidthPixels = maxOf(maxWidth, width),
            maximumHeightPixels = maxOf(maxHeight, height),
            referenceMillimeters = AirPlayPersistence.loadWidthPhysicalMm(app),
            basis = AirPlayPersistence.loadPhysicalSizeBasis(app),
        )
        val fps = AirPlayPersistence.loadFps(app)
        val hevcSoftware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            AirPlayPersistence.loadHevcSoftwareDecoderEnabled(app)
        val hevc = HevcSupport.usable(
            AirPlayPersistence.loadHevcEnabled(app),
            hevcSoftware,
            HevcSupport.decoders(),
        )
        val baseDisplay = AirPlayDisplayConfig(
            widthPixels = width,
            heightPixels = height,
            widthPhysicalMm = physical.widthMm,
            heightPhysicalMm = physical.heightMm,
            fps = fps,
            primaryInputDevice = if (AndroidTvInputMode.shouldUseKnobAsPrimaryInput(app)) 3 else 1,
        )
        // Enlarged canvases are only requested when the first decoder for the stream can actually
        // play them at this size and frame rate; a slower head unit falls back instead of failing.
        var displayScalePercent = AirPlayPersistence.loadDisplayScalePercent(app)
        var uiScalePercent = AirPlayPersistence.loadUiScalePercent(app)
        val requestedResolution = CarPlayDisplayScale.applyPercent(baseDisplay, displayScalePercent)
        var scaledDisplay = CarPlayUiScale.apply(requestedResolution, uiScalePercent)
        var support = when {
            uiScalePercent < CarPlayUiScale.DEFAULT && scaledDisplay === requestedResolution ->
                CanvasSupport(false, "canvas_4k_limit")
            uiScalePercent < CarPlayUiScale.DEFAULT || scaledDisplay.widthPixels > baseDisplay.widthPixels ||
                scaledDisplay.heightPixels > baseDisplay.heightPixels ->
                largerCanvasSupport(scaledDisplay, hevc, hevcSoftware)
            else -> CanvasSupport(true, "not_enlarging")
        }
        if (!support.supported && uiScalePercent < CarPlayUiScale.DEFAULT) {
            uiScalePercent = CarPlayUiScale.DEFAULT
            AirPlayPersistence.saveUiScalePercent(app, uiScalePercent)
            scaledDisplay = requestedResolution
            support = if (displayScalePercent > 100) {
                largerCanvasSupport(scaledDisplay, hevc, hevcSoftware)
            } else {
                CanvasSupport(true, "ui_scale_fallback")
            }
        }
        if (!support.supported && displayScalePercent > 100) {
            displayScalePercent = 100
            AirPlayPersistence.saveDisplayScalePercent(app, displayScalePercent)
            AirPlayPersistence.saveDisplayScaleTenths(app, CarPlayDisplayScale.DEFAULT_TENTHS)
            scaledDisplay = CarPlayUiScale.apply(baseDisplay, uiScalePercent)
        }
        val blackCornerRadiusDp = AirPlayPersistence.loadBlackCornerRadiusDp(app)
        val nativeMasks = blackCornerRadiusDp == CarPlayBlackCornerOverlay.IPHONE_MASK
        val disableSafeArea = AirPlayPersistence.loadMainDisplayDisableSafeArea(app) || nativeMasks
        val savedSafeArea = AirPlayPersistence.loadSafeAreaRect(app, width, height)
        val display = scaledDisplay.copy(
            safeArea = if (disableSafeArea) null else AirPlaySafeArea.toInsets(
                mapping = savedSafeArea,
                activityWidthPixels = width,
                activityHeightPixels = height,
                displayWidthPixels = scaledDisplay.widthPixels,
                displayHeightPixels = scaledDisplay.heightPixels,
            ),
            safeAreaDrawOutside = if (nativeMasks) false else AirPlayPersistence.loadSafeAreaDrawOutside(app),
            mainDisplayCornerMasks = if (disableSafeArea) true else null,
            mainDisplayDisableSafeArea = disableSafeArea,
            useIphoneCornerMask = nativeMasks,
        )
        val rightHandDrive = AirPlayPersistence.loadRightHandDrive(app)
        val (viewAreas, canvas) = buildViewAreas(app, display, width, height, hevc, hevcSoftware, rightHandDrive)
        val declared = if (viewAreas == null) canvas else canvas.copy(
            viewAreas = viewAreas.areas,
            initialViewArea = viewAreas.current,
        )
        val deviceId = DiPlayBootstrap.deviceId(identity)
        val config = AirPlayConfig(
            deviceName = "DiPlay",
            deviceId = deviceId,
            btMac = DiPlayBluetooth.localAddress(app) ?: deviceId,
            sourceVersion = "950.7.1",
            main = declared,
            rightHandDrive = rightHandDrive,
            hevc = hevc,
            microphone = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
            microphoneOpus = com.shilapi.xcertplay.media.OpusEncoderSupport.isAvailable(),
            manufacturer = AirPlayPersistence.loadManufacturer(app).ifBlank { AirPlayPersistence.DEFAULT_MANUFACTURER },
            model = AirPlayPersistence.loadModel(app).ifBlank { AirPlayPersistence.DEFAULT_MODEL },
            oemLabel = AirPlayPersistence.loadOemLabel(app),
            icons = listOfNotNull(loadAirPlayIcon(app)),
            videoInCar = com.shilapi.xcertplay.hud.BydOutputSettings.videoWhileParkedActive(app),
            mainBufferedAudio = AirPlayPersistence.loadMainBufferedAudio(app),
            speechWithout8And16Khz = AirPlayPersistence.loadSpeechWithout8And16Khz(app),
            callAtCallRate = AirPlayPersistence.loadCallAtCallRate(app),
            declareAutomaticAppearance = AirPlayPersistence.loadDeclareAutomaticAppearance(app),
            disableAudioOutput = AirPlayPersistence.loadCarBluetoothAudio(app),
            mediaSeekKeys = AirPlayPersistence.loadWheelLongPressSeek(app),
            limitControlConnections = AirPlayPersistence.loadLimitControlConnections(app),
        )
        return AirPlaySetup(config, viewAreas)
    }

    /**
     * The view areas a head unit switches between: docking, a remembered split window, split
     * history and a turning screen's square canvas. None of this needs an Activity; the window
     * size the Host reported is the only input from the UI side.
     */
    private fun buildViewAreas(
        app: Context,
        display: AirPlayDisplayConfig,
        width: Int,
        height: Int,
        hevc: Boolean,
        hevcSoftware: Boolean,
        rightHandDrive: Boolean,
    ): Pair<CarPlayViewAreas?, AirPlayDisplayConfig> {
        val dock = CarPlayDock.load(app)
        val screen = screenMetrics(app)
        val screenLong = maxOf(screen.first, screen.second)
        val screenShort = minOf(screen.first, screen.second)
        val (landscapeWindow, portraitWindow) = CarPlayRotation.turnedWindows(width, height, screen.first, screen.second)
        val statusBar = systemDimension(app, "status_bar_height")
        val navigationBar = systemDimension(app, "navigation_bar_height")
        val divider = (systemDimension(app, "docked_stack_divider_thickness") -
            2 * systemDimension(app, "docked_stack_divider_insets")).coerceAtLeast(0)
        val splitEnabled = SplitScreenSettings.enabled(app)
        val splitWindow: (Boolean) -> Pair<Float, Float>? = { portrait ->
            if (splitEnabled) {
                val window = if (portrait) portraitWindow else landscapeWindow
                val expected = SplitScreenSettings.expectedWindow(portrait, screenLong, screenShort,
                    statusBar, navigationBar, divider)
                SplitScreenSettings.ofWindow(
                    SplitScreenSettings.window(app, portrait, expected),
                    if (portrait) screenShort else screenLong,
                    if (portrait) screenLong else screenShort,
                    window.first,
                    window.second,
                )
            } else null
        }
        val displayTransitions = DisplayTransitionSettings.enabled(app)
        val splitHistory: (Boolean) -> List<Pair<Float, Float>> = { portrait ->
            if (!displayTransitions || !splitEnabled) emptyList() else {
                val window = if (portrait) portraitWindow else landscapeWindow
                SplitScreenSettings.history(app, portrait).map {
                    SplitScreenSettings.ofWindow(
                        it,
                        if (portrait) screenShort else screenLong,
                        if (portrait) screenLong else screenShort,
                        window.first,
                        window.second,
                    )
                }
            }
        }
        val longPixels = maxOf(display.widthPixels, display.heightPixels)
        val square = if (CarPlayRotation.enabled(app)) {
            CarPlayRotation.squareSide(longPixels, CarPlayRotation.picture(app), hevc, hevcSoftware)
        } else null
        if (square == null) {
            val viewAreas = CarPlayViewAreas.build(
                canvasWidth = display.widthPixels,
                canvasHeight = display.heightPixels,
                screens = listOf(CarPlayViewAreas.Screen(display.widthPixels, display.heightPixels,
                    portrait = display.heightPixels > display.widthPixels)),
                dock = dock,
                splitWindow = splitWindow,
                startPortrait = display.heightPixels > display.widthPixels,
                sidePanel = SidePanelSettings.enabled(app),
                rightHandDrive = rightHandDrive,
                splitWindowHistory = splitHistory,
            )
            return viewAreas to display
        }
        // The square is drawn across the screen's long side whatever its pixel count, so it reports
        // that side's real length: CarPlay then sizes its UI for the real screen, and a smaller
        // square only lowers the resolution, not the scale. It has no room for a custom safe area.
        val squareMm = if (display.widthPixels >= display.heightPixels) {
            display.widthPhysicalMm
        } else display.heightPhysicalMm
        val canvas = display.copy(
            widthPixels = square,
            heightPixels = square,
            widthPhysicalMm = squareMm,
            heightPhysicalMm = squareMm,
            viewArea = null,
            safeArea = null,
        )
        val (landscape, portrait) = CarPlayRotation.turningAreas(square, width, height, screen.first, screen.second)
        val viewAreas = CarPlayViewAreas.build(
            canvasWidth = square,
            canvasHeight = square,
            screens = listOf(
                CarPlayViewAreas.Screen(landscape.first, landscape.second, portrait = false),
                CarPlayViewAreas.Screen(portrait.first, portrait.second, portrait = true),
            ),
            dock = dock,
            splitWindow = splitWindow,
            startPortrait = height > width,
            sidePanel = SidePanelSettings.enabled(app),
            rightHandDrive = rightHandDrive,
            splitWindowHistory = splitHistory,
        )
        return viewAreas to canvas
    }

    private fun largerCanvasSupport(
        display: AirPlayDisplayConfig,
        hevc: Boolean,
        hevcSoftware: Boolean,
    ): CanvasSupport = if (maxOf(display.widthPixels, display.heightPixels) > 3840 ||
        minOf(display.widthPixels, display.heightPixels) > 2160) {
        CanvasSupport(false, "canvas_4k_limit")
    } else decoderCanvasSupport(display, hevc, hevcSoftware)

    private fun decoderCanvasSupport(
        display: AirPlayDisplayConfig,
        hevc: Boolean,
        hevcSoftware: Boolean,
    ): CanvasSupport = try {
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        // Match MediaCodec.createDecoderByType's first suitable decoder; do not silently force
        // an enlarged stream through a software decoder on a slower head unit.
        val decoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
            !it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, ignoreCase = true) }
        }
        if (decoder == null) {
            CanvasSupport(false, "no_decoder")
        } else {
            val hardware = if (Build.VERSION.SDK_INT >= 29) decoder.isHardwareAccelerated
            else !decoder.name.startsWith("OMX.google.") && !decoder.name.startsWith("c2.android.")
            val video = decoder.getCapabilitiesForType(mime).videoCapabilities
            val sizeSupported = video?.isSizeSupported(display.widthPixels, display.heightPixels) == true
            val rateSupported = sizeSupported && video?.areSizeAndRateSupported(
                display.widthPixels, display.heightPixels, display.fps.toDouble()) == true
            val reason = when {
                !hardware -> "software_decoder"
                hevc && hevcSoftware -> "software_hevc_selected"
                video == null -> "no_video_capabilities"
                !sizeSupported -> "canvas_dimensions_unsupported"
                !rateSupported -> "frame_rate_unsupported"
                else -> "supported"
            }
            CanvasSupport(reason == "supported", reason)
        }
    } catch (error: Exception) {
        CanvasSupport(false, "capability_query_${error.javaClass.simpleName}")
    }

    private fun displayRotation(app: Context): Int = runCatching {
        app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
    }.getOrDefault(0)

    private fun loadAirPlayIcon(app: Context): AirPlayIcon? {
        val custom = runCatching {
            AirPlayPersistence.loadCustomAirPlayIconFile(app)?.readBytes()
        }.getOrNull()
        val bytes = custom ?: runCatching {
            val badge = CarBrandBadge.fromKey(AirPlayPersistence.loadCarBrand(app))
            app.resources.openRawResource(badge.iconRawRes).use { it.readBytes() }
        }.getOrNull() ?: return null
        val (size, encoded) = AirPlayIconSizing.fit(bytes) ?: return null
        return AirPlayIcon(size, size, encoded)
    }

    private fun createLocationProvider(app: Context, config: CarPlayRuntimeConfig): Iap2LocationProvider? {
        if (!config.locationReportingEnabled) return null
        return if (config.identification.vehicleSpeedEnabled && CamryAdaptation.enabled(app)) {
            VehicleSpeedLocationProvider(
                AndroidCarPlayLocationProvider(app),
                com.shilapi.xcertplay.location.PioneerVehicleSpeedSource(),
                log = { },
            )
        } else if (config.identification.vehicleSpeedEnabled) {
            VehicleSpeedLocationProvider(
                AndroidCarPlayLocationProvider(app),
                com.shilapi.xcertplay.hud.BydNavigationOutputs.wheelSpeed(app),
                log = { },
            )
        } else AndroidCarPlayLocationProvider(app)
    }

    /**
     * The connection is established before any Activity exists, so use the last known full-screen
     * size first and fall back to the default display's real metrics. The Host can later resize the
     * canvas at runtime without owning connection creation.
     */
    private fun resolvedDisplaySize(app: Context): IntArray {
        requestedDisplaySize?.let { (width, height) ->
            if (width >= 2 && height >= 2) return intArrayOf(width, height)
        }
        lastDisplaySize?.let { (width, height) ->
            if (width >= 2 && height >= 2) return intArrayOf(width, height)
        }
        val (savedWidth, savedHeight) = AirPlayPersistence.loadMaximumDetectedDisplay(app)
        if (savedWidth >= 2 && savedHeight >= 2) return intArrayOf(savedWidth, savedHeight)
        val real = screenMetrics(app)
        if (real.first >= 2 && real.second >= 2) return intArrayOf(real.first, real.second)
        val metrics = app.resources.displayMetrics
        if (metrics.widthPixels >= 2 && metrics.heightPixels >= 2) {
            return intArrayOf(metrics.widthPixels, metrics.heightPixels)
        }
        return intArrayOf(DEFAULT_WIDTH, DEFAULT_HEIGHT)
    }

    /** Real pixel size of the default display without an Activity or a visual context. */
    private fun screenMetrics(app: Context): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) runCatching { display.getRealMetrics(metrics) }
        if (metrics.widthPixels < 2 || metrics.heightPixels < 2) {
            @Suppress("DEPRECATION")
            app.getSystemService(WindowManager::class.java)?.defaultDisplay?.getRealMetrics(metrics)
        }
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun systemDimension(app: Context, name: String): Int {
        val id = app.resources.getIdentifier(name, "dimen", "android")
        return if (id != 0) runCatching { app.resources.getDimensionPixelSize(id) }.getOrDefault(0) else 0
    }

    private fun even(value: Int): Int = value and 1.inv()

    private fun hasFineLocation(app: Context): Boolean =
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun stopInternal(outcome: ConnectionOutcome, completion: () -> Unit = {}) {
        cancelScheduledRetry()
        val old: Triple<CarPlayController?, AndroidMediaSink?, ConnectionProgress?>? = synchronized(lock) {
            if (!active && controller == null && sink == null) {
                completion()
                return
            }
            active = false
            ++generation
            val value = Triple(controller, sink, progress)
            controller = null
            sink = null
            media = null
            progress = null
            value
        }
        val oldController = old?.first
        val oldSink = old?.second
        val oldProgress = old?.third
        executor.execute {
            runCatching { oldProgress?.stop(outcome) }
            runCatching { CarPlayMediaKeys.detach(oldController) }
            runCatching { oldController?.close() }
            runCatching { oldSink?.close() }
            runCatching { CarPlayBackgroundSession.clear(oldController) }
            val app = appContext
            if (app != null) runCatching { app.stopService(Intent(app, DiPlaySessionService::class.java)) }
            completion()
        }
    }

    private fun shutdown(outcome: ConnectionOutcome) {
        stopInternal(outcome)
    }
}
