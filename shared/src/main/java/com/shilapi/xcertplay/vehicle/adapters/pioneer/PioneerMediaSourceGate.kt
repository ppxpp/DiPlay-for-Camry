package com.shilapi.xcertplay.vehicle.adapters.pioneer

import com.shilapi.xcertplay.pioneer.PioneerIpodChannelRuntime

/** Serialize source changes with mic acquisition: selecting the media source can restore the assistant's mic. */
internal object PioneerMediaSourceGate {
    private val lock = Any()

    /** The media source this build should select when no caller supplies an explicit target. */
    fun desiredSource(): Int =
        if (PioneerIpodChannelRuntime.enabledForMedia()) PioneerIpodChannelRuntime.SOURCE_IPOD
        else LegacyWeCarFlowSource

    fun <T> withSelectedSource(
        controller: Any,
        report: (String) -> Unit,
        target: Int = desiredSource(),
        beforeSelection: (() -> Unit)? = null,
        action: () -> T,
    ): T = synchronized(lock) {
        beforeSelection?.invoke()
        val type = controller.javaClass
        fun source() = type.getMethod("getCurSource", Int::class.javaPrimitiveType).invoke(controller, 1) as Int
        val current = source()
        runCatching { report("Audio: Pioneer source check current=$current target=$target requiresSwitch=${current != target}") }
        val preservePhone = current == 302 &&
            com.shilapi.xcertplay.pioneer.PioneerAudioExperiments.current().callSourcePolicy == "PRESERVE_PHONE"
        if (preservePhone) runCatching { report("Audio: preserving Pioneer phone source=302 during microphone/focus operation") }
        if (target == PioneerIpodChannelRuntime.SOURCE_IPOD && !PioneerIpodChannelRuntime.injectionReady()) {
            // Never leave the legacy bus for an iPod source whose hooks are not confirmed ready.
            runCatching { report("Audio: iPod injection not ready; preserving Pioneer source=$current") }
        } else if (current != target && !preservePhone) {
            val result = type.getMethod("change2Source", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(controller, 1, target)
            runCatching { report("Audio: Pioneer media source previous=$current requested=$target result=$result") }
            // CEAM source callbacks reset RecordToken asynchronously. Finish this transition
            // before asking for the microphone, matching the measured recording-test gate.
            Thread.sleep(com.shilapi.xcertplay.pioneer.PioneerAudioExperiments.current().sourceDelayMs.toLong())
            val actual = source()
            runCatching { report("Audio: Pioneer source verified previous=$current requested=$target actual=$actual elapsedMs=${android.os.SystemClock.elapsedRealtime()}") }
            check(actual == target) { "Pioneer media source transition did not complete" }
        }
        action()
    }

    const val LegacyWeCarFlowSource = 300
}
