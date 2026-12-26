package com.shilapi.xcertplay.pioneer;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * Root-level SmartMediaManager probe.
 *
 * Runs inside PioneerRootSessionHelper (uid=0) and directly transacts with
 * {@code android.SmartPhoneDeviceService} to discover the SmartMediaManager
 * binder interface and test registerClient / setSourceEnable.
 */
public final class SmmProbeTask {
    // Actual service names found on the car (from `service list`):
    // 1   SmartPhoneDeviceService: [android.SmartPhoneDeviceService]
    // 111 SmartMediaMgr: [android.SmartMediaManager]
    // 108 IPODPlayer: [android.IIPODPlayerService]
    private static final String SPD_SERVICE = "SmartPhoneDeviceService";
    private static final String SMM_SERVICE = "SmartMediaMgr";
    private static final String IPOD_SERVICE = "IPODPlayer";
    private static final String SPD_DESCRIPTOR = "android.SmartPhoneDeviceService";
    private static final String SMM_DESCRIPTOR = "android.SmartMediaManager";
    private static final String IPOD_DESCRIPTOR = "android.IIPODPlayerService";

    private SmmProbeTask() {}

    static JSONObject runTask(File directory, JSONObject request) throws Exception {
        JSONObject status = new JSONObject().put("code", "OK").put("state", "RUNNING");
        StringBuilder log = new StringBuilder();

        try {
            if (directory != null) {
                String token = request.getString("token");
                int uid = request.getInt("uid");
                android.system.StructStat dirStat = android.system.Os.lstat(directory.getPath());
                PioneerVpnPermissionHelper.requireFile(dirStat, true, uid);
                if (!token.equals(directory.getName()))
                    throw new java.io.IOException("SMM_PROBE_TOKEN_MISMATCH");
            }

            log("SMM probe starting, uid=" + android.os.Process.myUid());

            // Step 1: Check all three relevant services
            IBinder spd = getSystemService(SPD_SERVICE);
            IBinder smm = getSystemService(SMM_SERVICE);
            IBinder ipod = getSystemService(IPOD_SERVICE);

            status.put("spdAvailable", spd != null);
            status.put("smmAvailable", smm != null);
            status.put("ipodAvailable", ipod != null);

            log("Services: SPD=" + spd + " SMM=" + smm + " IPOD=" + ipod);

            if (spd == null && smm == null) {
                status.put("code", "ERROR").put("error", "NO_SMARTMEDIA_SERVICE");
                log("ERROR: No SmartMediaManager or SmartPhoneDeviceService found");
                return finalize(status, directory, log);
            }

            // Step 2: Probe SmartMediaManager directly (it's a top-level service)
            if (smm != null) {
                JSONArray probeResult = probeSmm(smm, log, request.optBoolean("destructive", false));
                status.put("smmProbe", probeResult);
            }

            // Step 3: Also probe SmartPhoneDeviceService if available
            if (spd != null) {
                JSONArray spdResult = probeSpd(spd, log);
                status.put("spdProbe", spdResult);
            }

            // Step 4: Probe IPODPlayer if available
            if (ipod != null && request.optBoolean("destructive", false)) {
                JSONObject ipodResult = probeIpod(ipod, log);
                status.put("ipodProbe", ipodResult);
            }

            // Step 4: Try destructive actions if requested
            if (smm != null && request.optBoolean("destructive", false)) {
                JSONObject destructive = tryDestructive(smm, log);
                status.put("destructive", destructive);
            }

        } catch (Exception e) {
            status.put("code", "ERROR");
            status.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            log("EXCEPTION: " + e);
            android.util.Log.e("SmmProbe", "Probe failed", e);
        }

        return finalize(status, directory, log);
    }

    /** Probe SmartPhoneDeviceService transaction codes. */
    private static JSONArray probeSpd(IBinder spd, StringBuilder log) throws Exception {
        JSONArray results = new JSONArray();
        for (int code = 1; code <= 4; code++) {
            JSONObject r = tryTransact(spd, code, "SPD_code_" + code,
                data -> { ParcelReflect.writeInterfaceToken(data, SPD_DESCRIPTOR); return null; },
                reply -> {
                    ParcelReflect.setDataPosition(reply, 0);
                    JSONObject rr = new JSONObject();
                    rr.put("exc", ParcelReflect.readExceptionCode(reply));
                    rr.put("avail", ParcelReflect.dataAvail(reply));
                    if (ParcelReflect.dataAvail(reply) > 0) {
                        try { rr.put("binder", ParcelReflect.readStrongBinder(reply) != null); } catch (Exception ignored) {}
                    }
                    return rr;
                });
            results.put(r);
        }
        log("SPD probe complete");
        return results;
    }

    /** Probe IPODPlayer service. */
    private static JSONObject probeIpod(IBinder ipod, StringBuilder log) throws Exception {
        JSONObject r = new JSONObject();
        // Try basic transaction to check if the service responds
        for (int code = 1; code <= 5; code++) {
            JSONObject entry = tryTransact(ipod, code, "IPOD_code_" + code,
                data -> { ParcelReflect.writeInterfaceToken(data, IPOD_DESCRIPTOR); return null; },
                reply -> {
                    ParcelReflect.setDataPosition(reply, 0);
                    JSONObject rr = new JSONObject();
                    rr.put("exc", ParcelReflect.readExceptionCode(reply));
                    rr.put("avail", ParcelReflect.dataAvail(reply));
                    return rr;
                });
            r.put("code_" + code, entry);
        }
        log("IPOD probe complete");
        return r;
    }

    /** Probe all 9 SMM transaction codes with multiple parameter patterns. */
    private static JSONArray probeSmm(IBinder smm, StringBuilder log, boolean destructive) throws Exception {
        JSONArray results = new JSONArray();

        for (int code = 1; code <= 9; code++) {
            JSONObject entry = new JSONObject().put("code", code);
            JSONArray patterns = new JSONArray();

            // Pattern 0: token only
            patterns.put(tryTransact(smm, code, "tokenOnly", data -> {
                ParcelReflect.writeInterfaceToken(data, SMM_DESCRIPTOR);
                return null;  // no extra writes
            }, reply -> {
                ParcelReflect.setDataPosition(reply, 0);
                JSONObject r = new JSONObject();
                r.put("exc", ParcelReflect.readExceptionCode(reply));
                if (ParcelReflect.dataAvail(reply) > 0) r.put("avail", ParcelReflect.dataAvail(reply));
                return r;
            }));

            // Pattern 1: int32 (getter: getAuthState, getProtocolVersion, etc.)
            patterns.put(tryTransact(smm, code, "int32:0", data -> {
                ParcelReflect.writeInterfaceToken(data, SMM_DESCRIPTOR);
                ParcelReflect.writeInt32(data, 0);
                return null;
            }, reply -> {
                ParcelReflect.setDataPosition(reply, 0);
                JSONObject r = new JSONObject();
                r.put("exc", ParcelReflect.readExceptionCode(reply));
                if (ParcelReflect.dataAvail(reply) >= 4) r.put("val", ParcelReflect.readInt32(reply));
                return r;
            }));

            // Pattern 2: int32 + int32 (setter: setAuthState, setPlayStatus)
            patterns.put(tryTransact(smm, code, "int32:0,int32:1", data -> {
                ParcelReflect.writeInterfaceToken(data, SMM_DESCRIPTOR);
                ParcelReflect.writeInt32(data, 0);
                ParcelReflect.writeInt32(data, 1);
                return null;
            }, reply -> {
                ParcelReflect.setDataPosition(reply, 0);
                JSONObject r = new JSONObject();
                r.put("exc", ParcelReflect.readExceptionCode(reply));
                return r;
            }));

            // Pattern 3: strongBinder (registerClient)
            patterns.put(tryTransact(smm, code, "strongBinder", data -> {
                ParcelReflect.writeInterfaceToken(data, SMM_DESCRIPTOR);
                ParcelReflect.writeStrongBinder(data, new SmmClientStub());
                return null;
            }, reply -> {
                ParcelReflect.setDataPosition(reply, 0);
                JSONObject r = new JSONObject();
                r.put("exc", ParcelReflect.readExceptionCode(reply));
                if (ParcelReflect.dataAvail(reply) >= 4) r.put("val", ParcelReflect.readInt32(reply));
                return r;
            }));

            entry.put("patterns", patterns);
            results.put(entry);
        }

        log("SMM probe complete: " + results.length() + " codes");
        return results;
    }

    /** Try destructive operations: setSourceEnable + setAuthState. */
    private static JSONObject tryDestructive(IBinder smm, StringBuilder log) throws Exception {
        JSONObject result = new JSONObject();

        // Try each code 1-9 as setSourceEnable(int sourceId, bool enable)
        for (int code = 1; code <= 9; code++) {
            String label = "setSourceEnable(ipod=0, true) via code " + code;
            JSONObject r = tryTransact(smm, code, label, data -> {
                ParcelReflect.writeInterfaceToken(data, SMM_DESCRIPTOR);
                ParcelReflect.writeInt32(data, 0);  // sourceId = IPOD
                ParcelReflect.writeInt32(data, 1);  // enable = true
                return null;
            }, reply -> {
                ParcelReflect.setDataPosition(reply, 0);
                JSONObject rr = new JSONObject();
                int exc = ParcelReflect.readExceptionCode(reply);
                rr.put("exc", exc);
                if (exc == 0) rr.put("success", true);
                return rr;
            });
            if (r.optBoolean("success")) {
                result.put("setSourceEnable", r.put("code", code));
                break;
            }
        }

        // Try setAuthState(DEVICE_USB_1=0, AUTH_COMPLETE=1)
        for (int code = 1; code <= 9; code++) {
            String label = "setAuthState(usb1=0, complete=1) via code " + code;
            JSONObject r = tryTransact(smm, code, label, data -> {
                ParcelReflect.writeInterfaceToken(data, SMM_DESCRIPTOR);
                ParcelReflect.writeInt32(data, 0);  // deviceIndex
                ParcelReflect.writeInt32(data, 1);  // authState
                return null;
            }, reply -> {
                ParcelReflect.setDataPosition(reply, 0);
                JSONObject rr = new JSONObject();
                int exc = ParcelReflect.readExceptionCode(reply);
                rr.put("exc", exc);
                if (exc == 0) rr.put("success", true);
                return rr;
            });
            if (r.optBoolean("success")) {
                result.put("setAuthState", r.put("code", code));
                break;
            }
        }

        log("Destructive probe: " + result);
        return result;
    }

    // ---- helpers ----

    interface ParcelWriter { Void write(Parcel data) throws Exception; }
    interface ParcelReader { JSONObject read(Parcel reply) throws Exception; }

    private static JSONObject tryTransact(IBinder binder, int code, String label,
                                          ParcelWriter writer, ParcelReader reader) {
        JSONObject r = new JSONObject();
        try { r.put("pattern", label); } catch (org.json.JSONException ignored) {}
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            writer.write(data);
            boolean ok = binder.transact(code, data, reply, 0);
            r.put("ok", ok);
            r.put("replySize", ParcelReflect.dataSize(reply));
            if (ParcelReflect.dataSize(reply) > 0) {
                JSONObject replyData = reader.read(reply);
                r = merge(r, replyData);
            }
        } catch (Exception e) {
            try { r.put("error", e.getClass().getSimpleName() + ": " + e.getMessage()); } catch (org.json.JSONException ignored) {}
        } finally {
            data.recycle();
            reply.recycle();
        }
        return r;
    }

    private static JSONObject merge(JSONObject a, JSONObject b) throws Exception {
        java.util.Iterator<String> keys = b.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            a.put(key, b.get(key));
        }
        return a;
    }

    private static IBinder getSystemService(String name) {
        try {
            Method m = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            return (IBinder) m.invoke(null, name);
        } catch (Exception e) {
            return null;
        }
    }

    private static void log(String msg) {
        android.util.Log.i("SmmProbe", msg);
    }

    private static JSONObject finalize(JSONObject status, File directory, StringBuilder log) throws Exception {
        status.put("log", log.toString());
        status.put("completedAtMs", android.os.SystemClock.elapsedRealtime());
        if (directory != null) {
            File resultFile = new File(directory, "result.json");
            try (FileOutputStream out = PioneerRootFiles.output(resultFile.getPath(),
                    android.system.OsConstants.O_CREAT | android.system.OsConstants.O_TRUNC |
                    android.system.OsConstants.O_WRONLY | android.system.OsConstants.O_NOFOLLOW, 0600)) {
                out.write(status.toString().getBytes("UTF-8"));
                out.getFD().sync();
            }
        }
        return status;
    }

    /** Minimal ISmartMediaManagerClient stub. */
    static class SmmClientStub extends android.os.Binder {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            try {
                ParcelReflect.writeNoException(reply);
            } catch (Exception ignored) {}
            return true;
        }
    }
}
