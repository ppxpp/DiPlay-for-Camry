package com.shilapi.xcertplay.ipodprobe;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import org.json.JSONObject;

/**
 * 无线 ADB 控制。
 *
 * 端口选择依据（固件 /system/bin/iptables_rules.sh）：
 *   TCP INPUT 白名单 = 9911 / 9912 / 5656 / 8721（另有 ESTABLISHED,RELATED）
 *   UDP INPUT 白名单 = 9911 / 9912 / 5656
 * 5555 不在白名单内，因此固定使用 9911。
 */
public final class WifiAdbController {
    public static final int PORT = 9911;
    private static final String HEX_PORT = String.format("%04X", PORT); // 9911 -> 26B7

    private WifiAdbController() {
    }

    /** 当前 wlan0 的 IPv4；未连接返回空串。 */
    public static String wifiIp(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return "";
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return "";
            int ip = info.getIpAddress();
            if (ip == 0) return "";
            return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "."
                    + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String probeCommand() {
        return "P=$(getprop service.adb.tcp.port); L=0; "
                + "grep -q ':" + HEX_PORT + "' /proc/net/tcp && L=1; "
                + "grep -q ':" + HEX_PORT + "' /proc/net/tcp6 && L=1; "
                + "echo WIFIADB_PROP=$P WIFIADB_LISTEN=$L";
    }

    private static String root(Context ctx, String command, long timeoutMs) {
        try {
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(ctx);
            JSONObject payload = new JSONObject()
                    .put("action", "SHELL")
                    .put("command", command)
                    .put("arg", "");
            JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE
                    .request(ctx, "PROBE", payload, timeoutMs, () -> true);
            return result == null ? "" : result.toString();
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    public static boolean isListening(String raw) {
        return raw != null && raw.contains("WIFIADB_LISTEN=1");
    }

    public static String status(Context ctx) {
        return root(ctx, probeCommand(), 15_000);
    }

    public static String enable(Context ctx) {
        return root(ctx,
                "setprop persist.adb.tcp.port " + PORT
                        + "; setprop service.adb.tcp.port " + PORT
                        + "; stop adbd; start adbd; sleep 2; " + probeCommand(),
                30_000);
    }

    public static String disable(Context ctx) {
        return root(ctx,
                "setprop persist.adb.tcp.port -1"
                        + "; setprop service.adb.tcp.port -1"
                        + "; stop adbd; start adbd; sleep 2; " + probeCommand(),
                30_000);
    }
}
