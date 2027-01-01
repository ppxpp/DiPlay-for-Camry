package com.shilapi.xcertplay.pioneer

import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.util.concurrent.Executors

/** Sends original Pioneer hard-key beep requests through VoicePlaybackService. */
object PioneerBeepClient {
    private const val TAG = "PioneerBeep"
    private const val SERVICE_NAME = "VoicePlaybackService"
    private const val INTERFACE = "voiceplaybackservice"
    private const val TRANSACT_PLAY = 27

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, TAG).apply { isDaemon = true }
    }

    /** Schedules the beep for [slot]. Unsupported slots are ignored. */
    fun play(slot: Int) {
        try {
            val type = typeFor(slot) ?: return
            executor.execute {
                try {
                    send(type, findService())
                } catch (error: Throwable) {
                    Log.w(TAG, "VoicePlaybackService beep failed for slot $slot", error)
                }
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Could not schedule VoicePlaybackService beep for slot $slot", error)
        }
    }

    internal fun typeFor(slot: Int): Int? = when (slot) {
        4 -> 2
        5 -> 1
        else -> null
    }

    /** Sends one beep type synchronously; exposed for protocol-level tests. */
    internal fun send(type: Int, service: IBinder?): Boolean {
        if (service == null) {
            Log.w(TAG, "VoicePlaybackService is unavailable")
            return false
        }
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            request.writeInterfaceToken(INTERFACE)
            request.writeInt(type)
            val accepted = service.transact(TRANSACT_PLAY, request, reply, 0)
            if (!accepted) Log.w(TAG, "VoicePlaybackService rejected beep type $type")
            accepted
        } catch (error: Throwable) {
            Log.w(TAG, "VoicePlaybackService beep type $type failed", error)
            false
        } finally {
            reply.recycle()
            request.recycle()
        }
    }

    /** Maps and sends synchronously; unsupported slots never touch the service. */
    internal fun sendForSlot(slot: Int, service: IBinder?): Boolean {
        val type = typeFor(slot) ?: return false
        return send(type, service)
    }

    private fun findService(): IBinder? =
        Class.forName("android.os.ServiceManager")
            .getMethod("checkService", String::class.java)
            .invoke(null, SERVICE_NAME) as? IBinder
}
