package com.shilapi.xcertplay

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.pioneer.PioneerDebugRuntime

/** Resolves the destination before Android exposes a previously rendered Home screen. */
class DiPlayLauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.shilapi.xcertplay.hud.ToyotaMeterSong.init(this)
        com.shilapi.xcertplay.hud.MeterPatch.init(this)
        val resumeProjection = Disclaimer.launchGatePassed(this) &&
            DiPlayActivity.isDefaultEntry(intent) && CarPlayBackgroundSession.canResumeFromLaunch(this)
        if (resumeProjection) {
            dispatch(CarPlayHostActivity::class.java, noAnimation = true)
            return
        }
        // The launcher only wakes the process: auto-connect rules live in the orchestrator.
        if (ConnectionOrchestrator.onWake(ConnectionOrchestrator.WakeSource.LAUNCHER)) {
            PioneerDebugRuntime.log(this, "UI_ROUTE launcher auto-connect started by orchestrator")
            finish()
            overridePendingTransition(0, 0)
            return
        }
        dispatch(StartupActivity::class.java, noAnimation = false)
    }

    private fun dispatch(target: Class<*>, noAnimation: Boolean) {
        PioneerDebugRuntime.log(this, "UI_ROUTE launcher dispatch=${target.simpleName} session=${CarPlayBackgroundSession.hasSession()} host=${CarPlayBackgroundSession.hasHost()}")
        val next = Intent(intent).setClass(this, target)
        // Do not carry the launcher's RESET_TASK/CLEAR_TOP semantics into the destination.
        next.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
            (if (noAnimation) Intent.FLAG_ACTIVITY_NO_ANIMATION else 0)
        try {
            OwnScreenStart.start(this, next)
        } finally {
            finish()
            overridePendingTransition(0, 0)
        }
    }
}
