package com.shilapi.xcertplay.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log

/**
 * Debug-only switch for the floating debug panel:
 *
 *   adb shell am broadcast -a com.shilapi.xcertplay.debug.OVERLAY \
 *     -p com.gtmc.app.fengyunyx.b819 --ez show true
 *
 * When the overlay permission is missing, the system settings page is opened instead.
 */
class DebugOverlayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val show = intent.getBooleanExtra(EXTRA_SHOW, true)
        if (!show) {
            context.stopService(Intent(context, DebugOverlayService::class.java))
            return
        }
        val canDraw = Settings.canDrawOverlays(context)
        if (!canDraw) {
            Log.i("DiPlay-Debug", "overlay permission missing; opening settings")
            val settings = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(settings) }
            return
        }
        runCatching { context.startService(Intent(context, DebugOverlayService::class.java)) }
            .onFailure { Log.w("DiPlay-Debug", "overlay start failed: ${it.javaClass.simpleName}") }
    }

    private companion object {
        const val ACTION = "com.shilapi.xcertplay.debug.OVERLAY"
        const val EXTRA_SHOW = "show"
    }
}
