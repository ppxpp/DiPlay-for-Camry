package com.shilapi.xcertplay

import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.pioneer.PioneerBeepClient
import com.shilapi.xcertplay.vehicle.adapters.pioneer.PioneerSteeringKeyRouter
import com.shilapi.xcertplay.vehicle.api.VehicleWheelAction
import java.util.concurrent.atomic.AtomicLong

/**
 * Single routing table for the Pioneer steering-wheel keys. Both the key_manager callback
 * ([onKeyManagerEvent]) and WheelKeyService's accessibility key filter ([onAccessibilityEvent])
 * enter here, so one physical press is handled once and the current session is checked once.
 */
internal object PioneerWheelKeys {
    private val lock = Any()
    private var controller: CarPlayController? = null
    private var report: (String) -> Unit = {}
    private var session: Any? = null
    private var dispatchSession: Any? = null
    private var keyEnabled: (Int) -> Boolean = { true }
    private val actions = AtomicLong()
    private val router = PioneerSteeringKeyRouter { action -> execute(action) }

    /** Test seam for the beep side effect. */
    internal var beep: (Int) -> Unit = { PioneerBeepClient.play(it) }

    fun bind(next: CarPlayController, keyEnabled: (Int) -> Boolean = { true },
             report: (String) -> Unit = {}) = synchronized(lock) {
        this.keyEnabled = keyEnabled
        this.report = report
        if (controller === next) return
        controller = next
        actions.set(0)
        session = null
        router.setEnabled(false)
    }

    fun unbind(expected: CarPlayController) = synchronized(lock) {
        if (controller !== expected) return
        controller = null
        report = {}
        session = null
        actions.set(0)
        router.setEnabled(false)
    }

    fun sessionChanged(expected: CarPlayController, token: Any?, active: Boolean) = synchronized(lock) {
        if (controller !== expected) return
        val next = if (active) token else null
        if (session === next) return
        session = next
        router.setEnabled(next != null)
    }

    /** A key from the Pioneer key_manager callback; [token] is the session that registered the callback. */
    fun onKeyManagerEvent(token: Any, event: KeyEvent): Boolean = synchronized(lock) {
        val current = controller ?: return false
        if (session !== token || current.activeSessionIdentity() !== token) return false
        dispatch(event, current, token)
    }

    /** A key from WheelKeyService's accessibility key filter. */
    fun onAccessibilityEvent(event: KeyEvent): Boolean = synchronized(lock) {
        val current = controller ?: return false
        val token = session ?: return false
        if (current.activeSessionIdentity() !== token) return false
        dispatch(event, current, token)
    }

    fun isSupportedKey(keyCode: Int): Boolean = PioneerSteeringKeyRouter.isDirectKey(keyCode)

    val actionCount: Long get() = actions.get()

    private fun dispatch(event: KeyEvent, current: CarPlayController, token: Any): Boolean {
        dispatchSession = token
        return try {
            router.onKey(event,
                { session === token && current.activeSessionIdentity() === token },
                keyEnabled)
        } finally {
            dispatchSession = null
        }
    }

    private fun execute(action: VehicleWheelAction): Boolean {
        val current = controller ?: return false
        val token = dispatchSession ?: return false
        if (session !== token || current.activeSessionIdentity() !== token) return false
        beep(beepSlot(action))
        val accepted = when (action) {
            is VehicleWheelAction.Media ->
                current.sendMediaButton(action.index, "vehicle_key_manager", token)
            VehicleWheelAction.Siri -> current.requestSiri(token)
            VehicleWheelAction.AnswerCall -> current.answerCall(token)
            VehicleWheelAction.EndCall -> current.endCall(token)
        }
        if (accepted) actions.incrementAndGet()
        report("Vehicle: wheel action=$action accepted=$accepted")
        return accepted
    }

    private fun beepSlot(action: VehicleWheelAction): Int = when (action) {
        VehicleWheelAction.EndCall -> 5
        is VehicleWheelAction.Media -> if (action.index == CarPlayMediaButton.PREVIOUS) 5 else 4
        else -> 4
    }

    /** Test-only reset of the process-wide state. */
    internal fun reset() = synchronized(lock) {
        controller = null
        keyEnabled = { true }
        report = {}
        session = null
        router.setEnabled(false)
        actions.set(0)
        beep = { PioneerBeepClient.play(it) }
    }
}
