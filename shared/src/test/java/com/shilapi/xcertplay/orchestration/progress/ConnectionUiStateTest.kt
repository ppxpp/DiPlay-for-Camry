package com.shilapi.xcertplay.orchestration.progress

import com.shilapi.xcertplay.orchestration.CarPlayTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionUiStateTest {
    @Test fun stepTimestampsSurviveTransitions() {
        var now = 1_000L
        val model = ConnectionProgress("wireless", true, clock = { now }, channel = ConnectionChannel.WIRELESS)
        now = 1_500
        model.step(ConnectionStep.NETWORK)
        now = 2_000
        model.step(ConnectionStep.DEVICE)
        val snapshot = model.snapshot()
        assertEquals(StepTiming(1_000, 1_500), snapshot.stepTimings[ConnectionStep.PREPARATION])
        assertEquals(StepTiming(1_500, 2_000), snapshot.stepTimings[ConnectionStep.NETWORK])
        assertEquals(StepTiming(2_000, null), snapshot.stepTimings[ConnectionStep.DEVICE])
        assertEquals(1_000L, snapshot.attemptStartedAtMs)
    }

    @Test fun lateSubscriberSeesCompletedStepsWithTheirTimestamps() {
        var now = 100L
        val model = ConnectionProgress("wireless", true, clock = { now }, channel = ConnectionChannel.WIRELESS)
        now = 300
        model.step(ConnectionStep.NETWORK)
        now = 600
        model.step(ConnectionStep.DEVICE)
        // The startup page opens only now; it registers as a second observer and immediately
        // receives a full snapshot carrying everything that happened before it existed.
        var late: ConnectionProgressSnapshot? = null
        model.observeTelemetry { late = it }
        val snapshot = late!!
        assertEquals(setOf(ConnectionStep.PREPARATION, ConnectionStep.NETWORK, ConnectionStep.DEVICE), snapshot.visited)
        assertEquals(StepTiming(100, 300), snapshot.stepTimings[ConnectionStep.PREPARATION])
        val steps = snapshot.toStepProgress()
        assertEquals(ConnectionStepState.COMPLETE, steps.first { it.step == ConnectionStep.PREPARATION }.state)
        assertEquals(ConnectionStepState.COMPLETE, steps.first { it.step == ConnectionStep.NETWORK }.state)
        assertEquals(ConnectionStepState.RUNNING, steps.first { it.step == ConnectionStep.DEVICE }.state)
        assertEquals(ConnectionStepState.PENDING, steps.first { it.step == ConnectionStep.VIDEO }.state)
        assertEquals(600L, steps.first { it.step == ConnectionStep.NETWORK }.finishedAtMs)
    }

    @Test fun allObserversAreNotified() {
        var now = 10L
        val model = ConnectionProgress("wireless", true, clock = { now }, channel = ConnectionChannel.WIRELESS)
        var first = 0
        var second = 0
        model.observeTelemetry { first++ }
        model.observeTelemetry { second++ }
        now = 40
        model.step(ConnectionStep.NETWORK)
        assert(first >= 2)
        assert(second >= 2)
    }

    @Test fun failedAttemptMarksTheCurrentStepAndFreezesIt() {
        var now = 10L
        val model = ConnectionProgress("wireless", true, clock = { now }, channel = ConnectionChannel.WIRELESS)
        now = 50
        model.step(ConnectionStep.NETWORK)
        now = 80
        model.stop(ConnectionOutcome.FAILED)
        val state = ConnectionUiState(transport = CarPlayTransport.WIRELESS).withProgress(model.snapshot())
        assertEquals(ConnectionPhase.FAILED, state.phase)
        val failed = state.steps.first { it.step == ConnectionStep.NETWORK }
        assertEquals(ConnectionStepState.FAILED, failed.state)
        assertNotNull(failed.finishedAtMs)
        assertEquals(50L, failed.enteredAtMs)
    }

    @Test fun connectedAttemptMapsToRunning() {
        var now = 10L
        val model = ConnectionProgress("wireless", true, clock = { now }, channel = ConnectionChannel.WIRELESS)
        for (step in listOf(ConnectionStep.NETWORK, ConnectionStep.DEVICE, ConnectionStep.CONTROL,
            ConnectionStep.SESSION, ConnectionStep.VIDEO)) {
            now += 10
            model.step(step)
        }
        now = 100
        model.firstFrame()
        val state = ConnectionUiState(transport = CarPlayTransport.WIRELESS).withProgress(model.snapshot())
        assertEquals(ConnectionPhase.RUNNING, state.phase)
        assertEquals(ConnectionStepState.COMPLETE, state.steps.first { it.step == ConnectionStep.VIDEO }.state)
        assertEquals(state.steps.size, state.completedSteps)
        assertNull(state.failure)
    }
}
