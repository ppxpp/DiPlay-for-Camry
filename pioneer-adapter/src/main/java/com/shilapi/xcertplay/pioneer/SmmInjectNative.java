package com.shilapi.xcertplay.pioneer;

/**
 * JNI wrapper for the SmartMediaManager native injection.
 * Calls pioneer_inject.so functions directly from root process.
 */
public final class SmmInjectNative {
    private static volatile boolean loaded;

    private SmmInjectNative() {}

    /** Load the injection library. Call from root process only. */
    public static synchronized boolean load() {
        if (loaded) return true;
        try {
            System.load("/data/local/tmp/libpioneer_inject.so");
            loaded = true;
            return true;
        } catch (Throwable t) {
            android.util.Log.e("SmmInject", "Failed to load pioneer_inject", t);
            return false;
        }
    }

    /**
     * Try to enable the iPod source via SmartMediaManager.
     * First attempts direct dlopen/dlsym call.
     * If that fails, attempts ptrace injection into the target process.
     * @return 0 on success, negative on failure
     */
    public static native int nativeInjectIpod();
}
