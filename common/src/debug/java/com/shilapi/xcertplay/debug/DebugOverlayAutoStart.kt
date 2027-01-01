package com.shilapi.xcertplay.debug

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log

/** Debug builds show the floating debug button as soon as the overlay permission is granted. */
internal object DebugOverlayAutoStart {
    fun ensure(context: Context) {
        if (!Settings.canDrawOverlays(context)) return
        runCatching {
            context.startService(Intent(context, DebugOverlayService::class.java))
        }.onFailure {
            Log.w("DiPlay-Debug", "overlay auto-start failed: ${it.javaClass.simpleName}")
        }
    }
}
