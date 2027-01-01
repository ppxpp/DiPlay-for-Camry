package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.pioneer.CamryApplicationDefaults
import com.shilapi.xcertplay.telecom.PhoneAudioRoute

/**
 * Boot is only a trigger: it wakes the process (Application.onCreate) and delegates the
 * auto-connect decision to ConnectionOrchestrator.onWake. It never waits for a boot-completion
 * property or a surface settle timer before starting the connection flow.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                PioneerCardStartupService.start(context)
                return
            }
            ACTION_LOCKED_BOOT_COMPLETED -> {
                onBoot(context, locked = true)
                return
            }
            Intent.ACTION_BOOT_COMPLETED -> {
                onBoot(context, locked = false)
                return
            }
            else -> return
        }
    }

    private fun onBoot(context: Context, locked: Boolean) {
        val launchEnabled = runCatching { AirPlayPersistence.loadAutoStartOnBoot(context) }.getOrDefault(false)
        if (!locked) {
            PioneerCardStartupService.start(context)
            StartupDiagnosticSnapshot.received(context, launchEnabled)
            PhoneAudioRoute.attach(context)
            CamryApplicationDefaults.applyOnce(context)
        }
        Log.i(TAG, "BOOT_RECEIVED locked=$locked launchEnabled=$launchEnabled")
        if (!launchEnabled) return
        if (bootLaunchDispatched) {
            if (!locked) StartupDiagnosticSnapshot.launchResult(context)
            return
        }
        if (CarPlayBackgroundSession.hasProjection()) {
            Log.i(TAG, "UI_ROUTE skip boot launch while projection exists")
            return
        }
        WheelKeyServiceReset.bootLaunch()
        try {
            val started = ConnectionOrchestrator.onWake(ConnectionOrchestrator.WakeSource.BOOT)
            if (!started) {
                context.startActivity(Intent(context, StartupActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                })
            }
            bootLaunchDispatched = true
            StartupDiagnosticSnapshot.launchResult(context)
        } catch (error: RuntimeException) {
            StartupDiagnosticSnapshot.launchResult(context, error)
            Log.w(TAG, "Boot auto-start could not launch DiPlay", error)
        }
    }

    internal companion object {
        private const val ACTION_LOCKED_BOOT_COMPLETED = "android.intent.action.LOCKED_BOOT_COMPLETED"
        private const val TAG = "xcertplay-boot"
        // BootReceiver and the launcher/Activity entry points run on the main thread.
        private var bootLaunchDispatched = false

        fun gateApplies(context: Context): Boolean = com.shilapi.xcertplay.pioneer.CamryAdaptation.enabled(context) &&
            DiPlayPreferences.autoConnect(context) && DiPlayPreferences.autoConnectWireless(context)

        /** Test hook: clears process-lifetime launch state between unit tests. */
        internal fun resetForTest() {
            bootLaunchDispatched = false
        }
    }
}
