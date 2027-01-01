package com.shilapi.xcertplay

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.shilapi.xcertplay.bootstrap.ConnectionOrchestrator
import com.shilapi.xcertplay.pioneer.PioneerDebugRuntime

/**
 * Trampoline for `USB_DEVICE_ATTACHED` (the iPhone attach filter lives on the
 * [IphoneUsbAttachActivity] alias so root Pioneer builds can swap in their receiver).
 *
 * The trigger only wakes the process: the orchestrator owns the auto-connect decision, the
 * transport switch to USB and the permission gate. When it starts a connection the orchestrator
 * opens the CarPlay screen; otherwise the startup page shows the current state.
 */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val started = ConnectionOrchestrator.onWake(ConnectionOrchestrator.WakeSource.USB_ATTACH_IPHONE)
        PioneerDebugRuntime.log(
            this,
            if (started) "USB_ATTACH_TRAMPOLINE started by orchestrator" else "USB_ATTACH_TRAMPOLINE wake ignored",
        )
        if (!started) {
            startActivity(
                Intent(this, StartupActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
