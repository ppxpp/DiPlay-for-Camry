package com.shilapi.xcertplay.orchestration.progress

import com.shilapi.xcertplay.orchestration.CarPlayTransport

/**
 * Coarse lifecycle of the startup page's connection. `CONNECTING` carries the detailed step/task
 * snapshot; the other phases only carry what the page needs to show (transport, device, failure).
 */
enum class ConnectionPhase { IDLE, PREPARING, PERMISSIONS_NEEDED, CONNECTING, RUNNING, FAILED }

/** Where the iPhone identity came from; unknown fields stay null until a source provides them. */
enum class DeviceIdentitySource { UNKNOWN, BLUETOOTH, USB, AIRPLAY }

data class ConnectionDevice(
    val displayName: String? = null,
    val address: String? = null,
    val model: String? = null,
    val source: DeviceIdentitySource = DeviceIdentitySource.UNKNOWN,
)

/** One iPhone the driver can pick on the startup page's device switcher. */
data class ConnectionDeviceChoice(
    val address: String,
    val name: String,
    val bonded: Boolean = true,
    val onCarBluetooth: Boolean = false,
    val lastUsed: Boolean = false,
    val selected: Boolean = false,
)

enum class TransportUnavailable { WIRELESS_NOT_CONFIGURED, USB_IPHONE_NOT_CONFIGURED }

data class ConnectionTransportOption(
    val transport: CarPlayTransport,
    val available: Boolean = true,
    val reason: TransportUnavailable? = null,
)

enum class ConnectionStepState { PENDING, RUNNING, COMPLETE, FAILED, CANCELLED, SKIPPED }

/** One step of the current channel, with the timestamps a late subscriber needs to redraw it. */
data class ConnectionStepProgress(
    val step: ConnectionStep,
    val state: ConnectionStepState,
    val enteredAtMs: Long? = null,
    val finishedAtMs: Long? = null,
)

/**
 * Full, immutable picture for the startup page. Every emission carries all completed steps and
 * their timestamps, so a page opened mid-connection sees exactly what happened before it existed.
 * Durations are derived by the UI from the timestamps; nothing here is a point-in-time duration.
 */
data class ConnectionUiState(
    val phase: ConnectionPhase = ConnectionPhase.IDLE,
    val transport: CarPlayTransport = CarPlayTransport.WIRELESS,
    val channel: ConnectionChannel = ConnectionChannel.FRAMEWORK,
    val steps: List<ConnectionStepProgress> = emptyList(),
    val tasks: List<ConnectionTaskSnapshot> = emptyList(),
    val current: ConnectionStep? = null,
    val outcome: ConnectionOutcome? = null,
    val waitingForUser: Boolean = false,
    val attempt: Int = 0,
    /** Monotonic (same clock as `ConnectionProgress`) time the current attempt started. */
    val attemptStartedAtMs: Long? = null,
    val firstAttemptStartedAtMs: Long? = null,
    val failure: ConnectionFailure? = null,
    val device: ConnectionDevice? = null,
    val devices: List<ConnectionDeviceChoice> = emptyList(),
    val transports: List<ConnectionTransportOption> = emptyList(),
    /** Runtime permissions that must be granted before this transport can start. */
    val missingPermissions: List<String> = emptyList(),
    val expectedMillis: Long? = null,
    val remainingMillis: Long? = null,
    val facts: Map<String, String> = emptyMap(),
) {
    val stepCount: Int get() = steps.size
    val completedSteps: Int get() = steps.count { it.state == ConnectionStepState.COMPLETE }
}

/** Derives per-step state + timestamps from the existing progress snapshot. */
fun ConnectionProgressSnapshot.toStepProgress(): List<ConnectionStepProgress> =
    steps.map { step ->
        val timing = stepTimings[step]
        val state = when {
            step == current -> when (outcome) {
                ConnectionOutcome.CONNECTING, ConnectionOutcome.RETRYING -> ConnectionStepState.RUNNING
                ConnectionOutcome.COMPLETE -> ConnectionStepState.COMPLETE
                ConnectionOutcome.FAILED -> ConnectionStepState.FAILED
                ConnectionOutcome.CANCELLED -> ConnectionStepState.CANCELLED
            }
            timing?.finishedAtMs != null || step in visited -> ConnectionStepState.COMPLETE
            else -> ConnectionStepState.PENDING
        }
        ConnectionStepProgress(step, state, timing?.enteredAtMs, timing?.finishedAtMs)
    }

/** Folds a progress snapshot into the startup state, keeping everything not owned by the snapshot. */
fun ConnectionUiState.withProgress(snapshot: ConnectionProgressSnapshot): ConnectionUiState {
    val phase = when (snapshot.outcome) {
        ConnectionOutcome.CONNECTING, ConnectionOutcome.RETRYING -> ConnectionPhase.CONNECTING
        ConnectionOutcome.COMPLETE -> ConnectionPhase.RUNNING
        ConnectionOutcome.FAILED -> ConnectionPhase.FAILED
        ConnectionOutcome.CANCELLED -> ConnectionPhase.IDLE
    }
    return copy(
        phase = phase,
        steps = snapshot.toStepProgress(),
        tasks = snapshot.tasks,
        current = snapshot.current,
        outcome = snapshot.outcome,
        waitingForUser = snapshot.waitingForUser,
        attempt = snapshot.attempt,
        attemptStartedAtMs = snapshot.attemptStartedAtMs,
        failure = snapshot.failure ?: if (snapshot.outcome == ConnectionOutcome.FAILED) failure else null,
        expectedMillis = snapshot.expectedMillis,
        remainingMillis = snapshot.remainingMillis,
        facts = snapshot.facts,
    )
}
