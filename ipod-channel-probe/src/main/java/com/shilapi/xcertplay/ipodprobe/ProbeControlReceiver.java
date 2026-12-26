package com.shilapi.xcertplay.ipodprobe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * adb-driven control for the car probe.
 *
 * Example:
 *   adb shell am broadcast -n com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.ProbeControlReceiver \
 *       -a com.shilapi.xcertplay.ipodprobe.CONTROL --es cmd test --es id A
 */
public final class ProbeControlReceiver extends BroadcastReceiver {
    public static final String ACTION_CONTROL = "com.shilapi.xcertplay.ipodprobe.CONTROL";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        IpodProbeActivity activity = IpodProbeActivity.getInstance();
        if (activity != null) {
            activity.handleCommand(intent);
            return;
        }
        Intent launch = new Intent(context, IpodProbeActivity.class);
        launch.putExtras(intent);
        launch.putExtra("auto", false);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        context.startActivity(launch);
    }
}