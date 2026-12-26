package com.shilapi.xcertplay.ipodprobe;

import android.content.Context;

import org.json.JSONObject;

/**
 * SmartMediaManager probe via DiPlay's root IPC.
 *
 * Replaces the old dlopen/dlsym approach that could never work from an app process.
 * Uses PioneerRootSession to dispatch a root-level SMM_PROBE operation that directly
 * transacts with {@code android.SmartPhoneDeviceService} via binder.
 */
public final class NativeProbe {
    static {
        try {
            System.loadLibrary("ipod_probe");
        } catch (Throwable ignored) {
            // JNI lib may not load on non-ARM or if native build failed; graceful degradation
        }
    }

    private NativeProbe() {
    }

    /**
     * Read-only: resolve symbols from libmediamanager.so via dlopen in app process.
     * Still works as a diagnostic (no root needed for dlopen RTLD_NOLOAD).
     */
    public static native String resolveSymbols();

    /**
     * Root-level SmartMediaManager probe.
     *
     * @param context     application context
     * @param destructive if true, attempt setSourceEnable and registerClient
     * @return JSON result from SmmProbeTask
     */
    public static String smmProbe(Context context, boolean destructive) {
        try {
            // Ensure root service is ready
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(context);

            JSONObject payload = new JSONObject()
                    .put("destructive", destructive);

            JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.request(
                    context,
                    "SMM_PROBE",
                    payload,
                    30_000,
                    () -> true
            );

            return result.toString(2);
        } catch (Throwable t) {
            JSONObject error = new JSONObject();
            try {
                error.put("code", "ERROR");
                error.put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
                if (t.getCause() != null) {
                    error.put("cause", t.getCause().toString());
                }
            } catch (Exception ignored) {
            }
            return error.toString();
        }
    }

    /** Root-level SourceManagerService probe. */
    public static String srcProbe(Context context, boolean destructive) {
        try {
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(context);
            JSONObject payload = new JSONObject().put("destructive", destructive);
            JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.request(
                    context, "SRC_PROBE", payload, 30_000, () -> true);
            return result.toString(2);
        } catch (Throwable t) {
            JSONObject error = new JSONObject();
            try {
                error.put("code", "ERROR");
                error.put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            } catch (Exception ignored) {}
            return error.toString();
        }
    }

    /** Root-level SPD usb_connect4iPod call. */
    public static String spdConnect(Context context) {
        try {
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(context);
            JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.request(
                    context, "SPD_CONNECT", new JSONObject(), 30_000, () -> true);
            return result.toString(2);
        } catch (Throwable t) {
            try { return new JSONObject().put("error", t.getMessage()).toString(); }
            catch (Exception e) { return "{}"; }
        }
    }

    /** Root-level Frida injection: inject JS agent into SmartMediaManager process. */
    public static String fridaInject(Context context) {
        try {
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(context);
            JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.request(
                    context, "SMM_FRIDA", new JSONObject(), 30_000, () -> true);
            return result.toString(2);
        } catch (Throwable t) {
            try { return new JSONObject().put("error", t.getMessage()).toString(); }
            catch (Exception e) { return "{}"; }
        }
    }

    /** Root-level native injection: directly call SmartMediaManager::setSourceEnable. */
    public static String nativeInject(Context context) {
        try {
            com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.start(context);
            JSONObject result = com.shilapi.xcertplay.pioneer.PioneerRootSession.INSTANCE.request(
                    context, "SMM_INJECT", new JSONObject(), 30_000, () -> true);
            return result.toString(2);
        } catch (Throwable t) {
            try { return new JSONObject().put("error", t.getMessage()).toString(); }
            catch (Exception e) { return "{}"; }
        }
    }

    // ---- Deprecated stubs: redirect to smmProbe ----

    /** @deprecated Use smmProbe(context, true) instead */
    @Deprecated
    public static String nativeCreateSource() {
        return "请用 SMM探针(写) 按钮代替。nativeCreateSource 已废弃。\n"
                + "新方式: 通过 PioneerRootSession 在 root 进程调用 SmartMediaManager。";
    }

    /** @deprecated Use smmProbe(context, true) instead */
    @Deprecated
    public static String nativeSetSourceStatus(int sourceId, int status) {
        return "请用 SMM探针(写) 按钮代替。nativeSetSourceStatus 已废弃。";
    }

    /** @deprecated Use smmProbe(context, true) instead */
    @Deprecated
    public static String nativeChangeSourceOn(int displayId, int sourceId) {
        return "请用 切203+SMM 按钮代替。nativeChangeSourceOn 已废弃。";
    }
}
