package com.shilapi.xcertplay.bootstrap

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.shilapi.xcertplay.debug.StartupUiMock

/**
 * Debug-only startup page preview so the UI can be verified on a phone without a car:
 *
 *   adb shell am broadcast -a com.shilapi.xcertplay.debug.STARTUP_UI_MOCK \
 *     -p com.gtmc.app.fengyunyx.b819 --es scenario connecting_wireless --ei step 4
 *
 * Scenarios: idle, connecting_wireless, connecting_wired, running_wireless, failed,
 * permissions_needed, permissions_card. The preview lasts until the next real orchestrator command.
 */
class StartupUiMockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val scenario = intent.getStringExtra(EXTRA_SCENARIO)?.takeIf { it.isNotBlank() } ?: StartupUiMock.IDLE
        val step = intent.getIntExtra(EXTRA_STEP, -1)
        if (!ConnectionOrchestrator.isInstalled()) ConnectionOrchestrator.install(context.applicationContext)
        ConnectionOrchestrator.debugPreview(StartupUiMock.state(scenario, step))
    }

    private companion object {
        const val ACTION = "com.shilapi.xcertplay.debug.STARTUP_UI_MOCK"
        const val EXTRA_SCENARIO = "scenario"
        const val EXTRA_STEP = "step"
    }
}
