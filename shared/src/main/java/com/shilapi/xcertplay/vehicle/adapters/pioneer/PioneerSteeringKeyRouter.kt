package com.shilapi.xcertplay.vehicle.adapters.pioneer

import android.view.KeyEvent
import com.shilapi.xcertplay.vehicle.api.MediaCommand

/** One command per physical press; UP and repeat deliveries preserve the original consume result. */
internal class PioneerSteeringKeyRouter(private val send: (MediaCommand) -> Boolean) {
    private data class Press(val downTime: Long, val deviceId: Int, val accepted: Boolean)
    private val presses = mutableMapOf<Int, Press>()
    private var enabled = false

    @Synchronized fun setEnabled(value: Boolean) { enabled = value; presses.clear() }

    @Synchronized fun onKey(event: KeyEvent, isCurrent: () -> Boolean = { true }): Boolean {
        val command = when (event.keyCode) {
            554 -> MediaCommand.NEXT
            555 -> MediaCommand.PREVIOUS
            else -> return false
        }
        if (!enabled || !isCurrent()) return false
        val previous = presses[event.keyCode]
        val same = previous != null && previous.downTime == event.downTime && previous.deviceId == event.deviceId
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> when {
                same -> previous!!.accepted
                event.repeatCount != 0 -> false
                else -> {
                    val accepted = !event.isCanceled && runCatching { send(command) }.getOrDefault(false)
                    presses[event.keyCode] = Press(event.downTime, event.deviceId, accepted)
                    accepted
                }
            }
            KeyEvent.ACTION_UP -> if (same) {
                presses.remove(event.keyCode)
                previous!!.accepted
            } else false
            else -> false
        }
    }
}
