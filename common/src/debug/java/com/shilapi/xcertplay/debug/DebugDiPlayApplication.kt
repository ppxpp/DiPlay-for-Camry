package com.shilapi.xcertplay.debug

import com.shilapi.xcertplay.bootstrap.DiPlayApplication

/** Debug-only process entry that shows the floating debug button by default. */
class DebugDiPlayApplication : DiPlayApplication() {
    override fun onCreate() {
        super.onCreate()
        DebugOverlayAutoStart.ensure(this)
    }
}
