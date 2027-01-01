package com.shilapi.xcertplay.bootstrap

import android.app.Application
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.DiPlayBootstrap
import com.shilapi.xcertplay.pioneer.PioneerRootSession

/**
 * Process entry point. Only connection prerequisites are warmed up here; everything that is not
 * needed to establish CarPlay stays out of the launch path.
 */
open class DiPlayApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ConnectionOrchestrator.install(this)
        // Warm the local MFI certificate and the single root channel in the background. Both calls
        // are idempotent and are still invoked by the connection itself as a fallback.
        Thread({
            runCatching { DiPlayBootstrap.ensure(this) }
            runCatching { PioneerRootSession.start(this) }
        }, "diplay-warmup").apply { isDaemon = true }.start()
    }
}
