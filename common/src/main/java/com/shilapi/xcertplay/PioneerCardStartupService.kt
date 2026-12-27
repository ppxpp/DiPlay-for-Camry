package com.shilapi.xcertplay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.pioneer.PioneerUsbPolicy

class PioneerCardStartupService : Service() {
    private var monitor: HomeScreenMonitor? = null
    private var lastDesktopRefreshAt = 0L
    private var desktopVisible = false
    private var desktopEntryObserved = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!supported(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return try {
            NavigationWidgetUpdater.attach(applicationContext)
            if (!HomeScreenMonitor.hasAccess(this, useGrantedPermissionOnDefault = true)) {
                Log.w("DiPlay-PioneerCard", "Desktop detection requires usage access")
                return START_STICKY
            }
            if (monitor == null) {
                monitor = HomeScreenMonitor(this, setOf("jp.pioneer.ceam.home"), useGrantedPermissionOnDefault = true) { visible ->
                    if (visible) {
                        val returnedToDesktop = desktopEntryObserved && !desktopVisible
                        desktopVisible = true
                        if (!returnedToDesktop) return@HomeScreenMonitor
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastDesktopRefreshAt >= DESKTOP_REFRESH_DEBOUNCE_MILLIS) {
                            lastDesktopRefreshAt = now
                            NavigationWidgetUpdater.refreshPioneerCard(desktopVisible = true)
                        }
                    } else {
                        desktopVisible = false
                    }
                    desktopEntryObserved = true
                }.also { it.start() }
            }
            START_STICKY
        } catch (error: Exception) {
            Log.e("DiPlay-PioneerCard", "Background card owner failed", error)
            stopSelf(startId)
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        monitor?.stop()
        monitor = null
        super.onDestroy()
    }

    internal companion object {
        private const val DESKTOP_REFRESH_DEBOUNCE_MILLIS = 1_500L

        private fun supported(context: Context): Boolean = Build.VERSION.SDK_INT <= 25 &&
            PioneerUsbPolicy.matchesDevice()

        fun start(context: Context) {
            if (!supported(context)) return
            runCatching { context.startService(Intent(context, PioneerCardStartupService::class.java)) }
                .onFailure { Log.e("DiPlay-PioneerCard", "Background startup failed", it) }
        }
    }
}