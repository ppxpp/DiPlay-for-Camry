package com.shilapi.xcertplay.vehicle.adapters.pioneer

import android.view.KeyEvent
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.vehicle.api.VehicleWheelAction

/**
 * Pioneer steering-wheel keys mapped to CarPlay actions. One command per physical press; a press
 * delivered by both the key_manager callback and the accessibility key filter is executed once.
 * Recognized keys are consumed for every action; only the first ACTION_DOWN (or the phone key's
 * ACTION_UP) executes a command.
 */
class PioneerSteeringKeyRouter(private val send: (VehicleWheelAction) -> Boolean) {
    private data class Press(val downTime: Long, val deviceId: Int)
    private data class PhonePress(val downTime: Long, val deviceId: Int, var released: Boolean = false)

    private val presses = mutableMapOf<Int, Press>()
    private var phonePress: PhonePress? = null
    private val dispatched = LinkedHashMap<Long, Unit>()
    private var enabled = false

    @Synchronized fun setEnabled(value: Boolean) {
        enabled = value
        presses.clear()
        phonePress = null
        dispatched.clear()
    }

    @Synchronized fun onKey(event: KeyEvent, isCurrent: () -> Boolean = { true },
                            keyEnabled: (Int) -> Boolean = { true }): Boolean {
        if (!enabled || !isCurrent()) return false
        if (!keyEnabled(event.keyCode)) return false
        if (event.keyCode == PHONE_KEY) return onPhoneKey(event)
        val action = actionForKey(event.keyCode) ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val previous = presses[event.keyCode]
                val same = previous != null && previous.downTime == event.downTime && previous.deviceId == event.deviceId
                if (!same) presses[event.keyCode] = Press(event.downTime, event.deviceId)
                if (same || event.repeatCount != 0 || event.isCanceled) {
                    true
                } else {
                    if (claim(event.downTime)) runCatching { send(action) }
                    true
                }
            }
            KeyEvent.ACTION_UP -> {
                presses.remove(event.keyCode)
                true
            }
            else -> true
        }
    }

    private fun onPhoneKey(event: KeyEvent): Boolean {
        val previous = phonePress
        val same = previous != null && previous.downTime == event.downTime && previous.deviceId == event.deviceId
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (!same) phonePress = PhonePress(event.downTime, event.deviceId)
                true
            }
            KeyEvent.ACTION_UP -> {
                if (same) {
                    val press = previous!!
                    if (!press.released) {
                        press.released = true
                        firePhone(event)
                    }
                } else {
                    // A release whose DOWN was missed (e.g. registration finished mid-press) still acts.
                    phonePress = PhonePress(event.downTime, event.deviceId, released = true)
                    firePhone(event)
                }
                true
            }
            else -> true
        }
    }

    private fun firePhone(event: KeyEvent) {
        if (!claim(event.downTime)) return
        val held = (event.eventTime - event.downTime).coerceAtLeast(0L)
        val action = if (held >= PHONE_HOLD_MILLIS) VehicleWheelAction.EndCall else VehicleWheelAction.AnswerCall
        runCatching { send(action) }
    }

    /** Claim a physical press so two entries delivering it (possibly with different key codes) do not both act. */
    private fun claim(downTime: Long): Boolean {
        // Vendor-synthesized events may carry no usable downTime; deduping on it would swallow every press.
        if (downTime <= 0L) return true
        if (dispatched.containsKey(downTime)) return false
        dispatched[downTime] = Unit
        if (dispatched.size > DEDUPE_LIMIT) dispatched.remove(dispatched.keys.first())
        return true
    }

    companion object {
        private const val PHONE_KEY = 561
        private const val PHONE_HOLD_MILLIS = 500L
        private const val DEDUPE_LIMIT = 64

        /** Whether [keyCode] is one of the Pioneer steering-wheel keys this router handles. */
        fun isDirectKey(keyCode: Int): Boolean = keyCode == PHONE_KEY || actionForKey(keyCode) != null

        private fun actionForKey(keyCode: Int): VehicleWheelAction? = when (keyCode) {
            87, 554 -> VehicleWheelAction.Media(CarPlayMediaButton.NEXT)
            88, 555 -> VehicleWheelAction.Media(CarPlayMediaButton.PREVIOUS)
            85, 79, 567 -> VehicleWheelAction.Media(CarPlayMediaButton.PLAY_PAUSE)
            126 -> VehicleWheelAction.Media(CarPlayMediaButton.PLAY)
            127 -> VehicleWheelAction.Media(CarPlayMediaButton.PAUSE)
            231, 570 -> VehicleWheelAction.Siri
            else -> null
        }
    }
}
