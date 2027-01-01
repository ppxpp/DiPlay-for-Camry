package com.shilapi.xcertplay.vehicle

import android.content.Context
import android.util.Log
import com.shilapi.xcertplay.PioneerWheelKeys
import com.shilapi.xcertplay.airplay.CarPlayMediaButton
import com.shilapi.xcertplay.media.CarPlayNowPlaying
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.vehicle.api.MediaCommand
import com.shilapi.xcertplay.vehicle.api.NowPlayingSnapshot
import com.shilapi.xcertplay.vehicle.runtime.VehicleMediaRuntime

/** The application's only vehicle-extension assembly point. */
internal object DiPlayVehicleIntegration {
    /** One owner for both protection and source recovery; replacement retires both together. */
    private class Binding(
        val controller: CarPlayController,
        val runtime: VehicleMediaRuntime?,
        private val recovery: com.shilapi.xcertplay.PioneerMediaSourceRecovery?,
    ) : java.io.Closeable {
        override fun close() {
            controller.vehicleSessionListener = null
            PioneerWheelKeys.unbind(controller)
            runtime?.close()
            recovery?.close()
        }
    }
    private var binding: Binding? = null

    @Synchronized
    fun attach(context: Context, next: CarPlayController) {
        if (binding?.controller === next) return
        binding?.close()
        binding = null
        val app = context.applicationContext
        val recovery = com.shilapi.xcertplay.PioneerMediaSourceRecovery.create(context, next)
        val pioneer = com.shilapi.xcertplay.pioneer.PioneerUsbPolicy.matchesDevice()
        val report: (String) -> Unit = { message ->
            Log.e("DiPlay-Vehicle", message)
            com.shilapi.xcertplay.pioneer.PioneerDebugRuntime.log(context, message)
        }
        if (pioneer) PioneerWheelKeys.bind(
            next,
            keyEnabled = { keyCode -> com.shilapi.xcertplay.pioneer.PioneerSteeringWheelSettings.enabled(app, keyCode) },
        ) { message ->
            com.shilapi.xcertplay.pioneer.PioneerDebugRuntime.log(context, message)
        }
        val extension = try {
            VehicleMediaRuntime.create(context, { command ->
                val callActive = com.shilapi.xcertplay.CarPlayBackgroundSession.snapshot()
                    ?.takeIf { it.controller === next }?.sink?.hasTelephonyAudio() == true
                if (command == MediaCommand.PLAY && callActive && com.shilapi.xcertplay.pioneer.PioneerAudioExperiments.current().blockCompanionPlay) {
                    com.shilapi.xcertplay.pioneer.PioneerDebugRuntime.log(context,
                        "Audio playback: companion PLAY ignored during telephony")
                    true
                } else next.sendMediaButton(when (command) {
                    MediaCommand.PLAY -> CarPlayMediaButton.PLAY
                    MediaCommand.PAUSE -> CarPlayMediaButton.PAUSE
                    MediaCommand.NEXT -> CarPlayMediaButton.NEXT
                    MediaCommand.PREVIOUS -> CarPlayMediaButton.PREVIOUS
                }, "vehicle_companion")
            }, report, onWheelKey = { token, event ->
                PioneerWheelKeys.onKeyManagerEvent(token, event)
            }, wheelActionCount = { PioneerWheelKeys.actionCount })
        } catch (error: Throwable) {
            if (pioneer) PioneerWheelKeys.unbind(next)
            recovery?.close()
            throw error
        }
        binding = Binding(next, extension, recovery)
        next.vehicleSessionListener = if (extension != null || pioneer) {
            { token, active ->
                extension?.sessionChanged(token, active)
                if (pioneer) PioneerWheelKeys.sessionChanged(next, token, active)
                if (active) extension?.nowPlaying(snapshot(next.nowPlayingSnapshot()))
            }
        } else null
        next.activeSessionIdentity()?.let { next.vehicleSessionListener?.invoke(it, true) }
    }

    @Synchronized
    fun detach(expected: CarPlayController) {
        val current = binding?.takeIf { it.controller === expected } ?: return
        binding = null
        current.close()
    }

    @Synchronized
    fun nowPlaying(expected: CarPlayController, update: CarPlayNowPlaying) {
        binding?.takeIf { it.controller === expected }?.runtime?.nowPlaying(snapshot(update))
    }

    private fun snapshot(update: CarPlayNowPlaying) = NowPlayingSnapshot(
        title = update.title.orEmpty(), artist = update.artist.orEmpty(), album = update.album.orEmpty(),
        durationMillis = update.durationMillis?.coerceAtLeast(0) ?: 0,
        elapsedMillis = update.elapsedMillis?.coerceAtLeast(0) ?: 0, playing = update.playing,
        positionKnown = update.elapsedMillis != null,
    )
}
