package com.shilapi.xcertplay.debug

import android.Manifest
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import com.shilapi.xcertplay.orchestration.progress.ConnectionChannel
import com.shilapi.xcertplay.orchestration.progress.ConnectionDevice
import com.shilapi.xcertplay.orchestration.progress.ConnectionDeviceChoice
import com.shilapi.xcertplay.orchestration.progress.ConnectionFailure
import com.shilapi.xcertplay.orchestration.progress.ConnectionOutcome
import com.shilapi.xcertplay.orchestration.progress.ConnectionPhase
import com.shilapi.xcertplay.orchestration.progress.ConnectionProgress
import com.shilapi.xcertplay.orchestration.progress.ConnectionStep
import com.shilapi.xcertplay.orchestration.progress.ConnectionStepProgress
import com.shilapi.xcertplay.orchestration.progress.ConnectionStepState
import com.shilapi.xcertplay.orchestration.progress.ConnectionTask
import com.shilapi.xcertplay.orchestration.progress.ConnectionTaskSnapshot
import com.shilapi.xcertplay.orchestration.progress.ConnectionTaskState
import com.shilapi.xcertplay.orchestration.progress.ConnectionTransportOption
import com.shilapi.xcertplay.orchestration.progress.ConnectionUiState
import com.shilapi.xcertplay.orchestration.progress.DeviceIdentitySource

/**
 * Debug-only fabricated startup page states. Shared by the debug broadcast receiver and the
 * floating debug panel so the startup page can be inspected without a car / hotspot.
 */
object StartupUiMock {
    const val IDLE = "idle"
    const val CONNECTING_WIRELESS = "connecting_wireless"
    const val CONNECTING_WIRED = "connecting_wired"
    const val RUNNING_WIRELESS = "running_wireless"
    const val RUNNING_WIRED = "running_wired"
    const val FAILED = "failed"
    const val PERMISSIONS_NEEDED = "permissions_needed"
    const val PERMISSIONS_CARD = "permissions_card"

    /** Scenarios offered by the floating panel, in display order. */
    val scenarios: List<Pair<String, String>> = listOf(
        IDLE to "未连接",
        CONNECTING_WIRELESS to "无线中",
        CONNECTING_WIRED to "USB中",
        RUNNING_WIRELESS to "已连接",
        FAILED to "失败",
        PERMISSIONS_CARD to "权限卡",
        PERMISSIONS_NEEDED to "授权",
    )

    /** Per-step duration used by the scripted full-connection playback. */
    const val PLAYBACK_STEP_MS = 650L

    data class PlaybackFrame(val scenario: String, val step: Int, val holdMs: Long)

    /** A scripted, timed full connection: idle -> permissions -> every connecting step -> connected. */
    fun playbackFrames(transport: CarPlayTransport): List<PlaybackFrame> {
        val wired = transport == CarPlayTransport.WIRED
        val connecting = if (wired) CONNECTING_WIRED else CONNECTING_WIRELESS
        val running = if (wired) RUNNING_WIRED else RUNNING_WIRELESS
        val frames = mutableListOf<PlaybackFrame>()
        frames += PlaybackFrame(IDLE, 0, 500L)
        frames += PlaybackFrame(PERMISSIONS_CARD, 0, 900L)
        repeat(stepCount(connecting)) { index ->
            frames += PlaybackFrame(connecting, index, PLAYBACK_STEP_MS)
        }
        frames += PlaybackFrame(running, 0, 1600L)
        return frames
    }

    fun defaultStep(scenario: String): Int = when (scenario) {
        CONNECTING_WIRELESS -> 4
        CONNECTING_WIRED -> 1
        else -> 0
    }

    /** Total steps for a scenario, or 0 when the scenario has no step chain. */
    fun stepCount(scenario: String): Int = when (scenario) {
        CONNECTING_WIRELESS -> ConnectionProgress.stepsFor(true, ConnectionChannel.PIONEER_WIRELESS).size
        CONNECTING_WIRED -> ConnectionProgress.stepsFor(false, ConnectionChannel.FRAMEWORK).size
        else -> 0
    }

    fun state(
        scenario: String,
        step: Int = -1,
        attemptStartedAtMs: Long? = null,
    ): ConnectionUiState {
        val now = ConnectionProgress.monotonicMillis()
        return when (scenario) {
            CONNECTING_WIRELESS -> connectingWireless(now, if (step < 0) 4 else step, attemptStartedAtMs)
            CONNECTING_WIRED -> connectingWired(now, if (step < 0) 1 else step, attemptStartedAtMs)
            "running", RUNNING_WIRELESS -> running(now, true, attemptStartedAtMs)
            RUNNING_WIRED -> running(now, false, attemptStartedAtMs)
            FAILED -> failedWireless(now)
            "permissions", PERMISSIONS_NEEDED -> permissionsNeeded()
            PERMISSIONS_CARD -> permissionsNeeded().copy(missingPermissions = emptyList())
            else -> idle()
        }
    }

    private fun base(transport: CarPlayTransport, channel: ConnectionChannel): ConnectionUiState =
        ConnectionUiState(
            transport = transport,
            channel = channel,
            device = ConnectionDevice(
                displayName = "张三的 iPhone",
                address = "5C:96:66:12:34:56",
                model = "iPhone 15 Pro",
                source = DeviceIdentitySource.AIRPLAY,
            ),
            devices = listOf(
                ConnectionDeviceChoice("5C:96:66:12:34:56", "张三的 iPhone", lastUsed = true, selected = true),
                ConnectionDeviceChoice("A4:5E:60:AB:CD:EF", "李四的 iPhone"),
            ),
            transports = listOf(
                ConnectionTransportOption(CarPlayTransport.WIRELESS, available = true),
                ConnectionTransportOption(CarPlayTransport.WIRED, available = true),
            ),
        )

    private fun idle(): ConnectionUiState =
        base(CarPlayTransport.WIRELESS, ConnectionChannel.PIONEER_WIRELESS).copy(phase = ConnectionPhase.IDLE)

    private fun connectingWireless(
        now: Long,
        runningIndex: Int,
        attemptStartedAtMs: Long?,
    ): ConnectionUiState {
        val steps = ConnectionProgress.stepsFor(true, ConnectionChannel.PIONEER_WIRELESS)
        val index = runningIndex.coerceIn(0, steps.lastIndex)
        val started = attemptStartedAtMs ?: (now - 6_300)
        return base(CarPlayTransport.WIRELESS, ConnectionChannel.PIONEER_WIRELESS).copy(
            phase = ConnectionPhase.CONNECTING,
            outcome = ConnectionOutcome.CONNECTING,
            steps = stepProgress(steps, index, started),
            current = steps[index],
            tasks = listOf(
                ConnectionTaskSnapshot(
                    task = ConnectionTask.WIRELESS_NETWORK,
                    state = ConnectionTaskState.RUNNING,
                    elapsedMillis = 1_500,
                    detail = if (index >= 5) "vehicle_wifi_wait" else "",
                ),
            ),
            attempt = 1,
            attemptStartedAtMs = started,
            firstAttemptStartedAtMs = started,
            expectedMillis = steps.size * PLAYBACK_STEP_MS,
            remainingMillis = ((steps.size - index) * PLAYBACK_STEP_MS).coerceAtLeast(0L),
        )
    }

    private fun connectingWired(
        now: Long,
        runningIndex: Int,
        attemptStartedAtMs: Long?,
    ): ConnectionUiState {
        val steps = ConnectionProgress.stepsFor(false, ConnectionChannel.FRAMEWORK)
        val index = runningIndex.coerceIn(0, steps.lastIndex)
        val started = attemptStartedAtMs ?: (now - 1_300)
        return base(CarPlayTransport.WIRED, ConnectionChannel.FRAMEWORK).copy(
            phase = ConnectionPhase.CONNECTING,
            outcome = ConnectionOutcome.CONNECTING,
            steps = stepProgress(steps, index, started),
            current = steps[index],
            waitingForUser = index == 1,
            attempt = 1,
            attemptStartedAtMs = started,
            firstAttemptStartedAtMs = started,
            expectedMillis = steps.size * PLAYBACK_STEP_MS,
            remainingMillis = ((steps.size - index) * PLAYBACK_STEP_MS).coerceAtLeast(0L),
        )
    }

    private fun running(now: Long, wireless: Boolean, attemptStartedAtMs: Long?): ConnectionUiState {
        val channel = if (wireless) ConnectionChannel.PIONEER_WIRELESS else ConnectionChannel.FRAMEWORK
        val transport = if (wireless) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED
        val steps = ConnectionProgress.stepsFor(wireless, channel)
        val started = attemptStartedAtMs ?: (now - 12_000)
        return base(transport, channel).copy(
            phase = ConnectionPhase.RUNNING,
            outcome = ConnectionOutcome.COMPLETE,
            steps = steps.mapIndexed { index, step ->
                ConnectionStepProgress(
                    step = step,
                    state = ConnectionStepState.COMPLETE,
                    enteredAtMs = started + index * PLAYBACK_STEP_MS,
                    finishedAtMs = started + (index + 1) * PLAYBACK_STEP_MS,
                )
            },
            current = steps.last(),
            attempt = 1,
            attemptStartedAtMs = started,
            firstAttemptStartedAtMs = started,
        )
    }

    private fun failedWireless(now: Long): ConnectionUiState {
        val steps = ConnectionProgress.stepsFor(true, ConnectionChannel.PIONEER_WIRELESS)
        val failedIndex = 5
        return base(CarPlayTransport.WIRELESS, ConnectionChannel.PIONEER_WIRELESS).copy(
            phase = ConnectionPhase.FAILED,
            outcome = ConnectionOutcome.FAILED,
            steps = steps.mapIndexed { index, step ->
                when {
                    index < failedIndex -> ConnectionStepProgress(
                        step = step,
                        state = ConnectionStepState.COMPLETE,
                        enteredAtMs = now - 18_000 + index * 1_300L,
                        finishedAtMs = now - 17_000 + index * 1_300L,
                    )
                    index == failedIndex -> ConnectionStepProgress(
                        step = step,
                        state = ConnectionStepState.FAILED,
                        enteredAtMs = now - 18_000 + failedIndex * 1_300L,
                        finishedAtMs = now - 3_000,
                    )
                    else -> ConnectionStepProgress(step, ConnectionStepState.PENDING)
                }
            },
            current = steps[failedIndex],
            failure = ConnectionFailure("wireless-join_timeout", "wireless-join", "stage_deadline", 20_000),
            attempt = 1,
            attemptStartedAtMs = now - 18_000,
            firstAttemptStartedAtMs = now - 18_000,
        )
    }

    private fun permissionsNeeded(): ConnectionUiState =
        base(CarPlayTransport.WIRELESS, ConnectionChannel.PIONEER_WIRELESS).copy(
            phase = ConnectionPhase.PERMISSIONS_NEEDED,
            missingPermissions = listOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
        )

    private fun stepProgress(steps: List<ConnectionStep>, runningIndex: Int, startedAtMs: Long): List<ConnectionStepProgress> =
        steps.mapIndexed { index, step ->
            when {
                index < runningIndex -> ConnectionStepProgress(
                    step = step,
                    state = ConnectionStepState.COMPLETE,
                    enteredAtMs = startedAtMs + index * PLAYBACK_STEP_MS,
                    finishedAtMs = startedAtMs + (index + 1) * PLAYBACK_STEP_MS,
                )
                index == runningIndex -> ConnectionStepProgress(
                    step = step,
                    state = ConnectionStepState.RUNNING,
                    enteredAtMs = startedAtMs + runningIndex * PLAYBACK_STEP_MS,
                )
                else -> ConnectionStepProgress(step, ConnectionStepState.PENDING)
            }
        }
}
