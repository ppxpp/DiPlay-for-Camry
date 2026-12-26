package com.shilapi.xcertplay.pioneer;

import android.os.IBinder;
import android.os.Parcel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;

/**
 * Root-level SourceManagerService probe.
 *
 * Directly transacts with {@code mediamanager.sourcemanagerservice}
 * (descriptor: jp.pioneer.ceam.mediamanager.ISourceManagerService) to:
 * 1. Discover transaction codes
 * 2. Attempt setMediaStatus(203, VALID=3)
 * 3. Attempt changeSourceOn(1, 203)
 */
public final class SourceManagerProbeTask {
    private static final String SERVICE_NAME = "mediamanager.sourcemanagerservice";
    private static final String DESCRIPTOR = "jp.pioneer.ceam.mediamanager.ISourceManagerService";

    static final int SOURCE_IPOD = 203;
    static final int MEDIASTATUS_VALID = 3;
    static final int DISPLAY_FRONT = 1;

    private SourceManagerProbeTask() {}

    static JSONObject runTask(File directory, JSONObject request) throws Exception {
        JSONObject status = new JSONObject().put("code", "OK");
        StringBuilder log = new StringBuilder();

        try {
            log("SourceManager probe starting, uid=" + android.os.Process.myUid());

            IBinder svc = getSystemService(SERVICE_NAME);
            if (svc == null) {
                status.put("code", "ERROR").put("error", "SERVICE_NOT_FOUND");
                log("ERROR: SourceManagerService not found");
                return status;
            }
            log("Found SourceManagerService: " + svc);
            status.put("serviceAvailable", true);

            // Probing: iterate transaction codes
            JSONArray probeResults = new JSONArray();
            for (int code = 1; code <= 15; code++) {
                JSONObject entry = probeCode(svc, code, log);
                probeResults.put(entry);
            }
            status.put("probeResults", probeResults);

            // Destructive: try setMediaStatus(203, VALID)
            if (request.optBoolean("destructive", false)) {
                JSONObject destructive = trySetMediaStatus(svc, log);
                status.put("destructive", destructive);
            }

            log("SourceManager probe complete");
        } catch (Exception e) {
            status.put("code", "ERROR");
            status.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            log("EXCEPTION: " + e);
        }

        status.put("log", log.toString());
        return status;
    }

    private static JSONObject probeCode(IBinder svc, int code, StringBuilder log) throws Exception {
        JSONObject entry = new JSONObject().put("code", code);
        JSONArray patterns = new JSONArray();

        // Pattern 0: token only
        patterns.put(tryCall(svc, code, "tokenOnly",
            data -> ParcelReflect.writeInterfaceToken(data, DESCRIPTOR),
            reply -> readReply(reply)));

        // Pattern 1: int32
        patterns.put(tryCall(svc, code, "int32:203",
            data -> {
                ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                ParcelReflect.writeInt32(data, SOURCE_IPOD);
            },
            reply -> readReply(reply)));

        // Pattern 2: int32 + int32 (displayId, sourceId)
        patterns.put(tryCall(svc, code, "int32:1,int32:203",
            data -> {
                ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                ParcelReflect.writeInt32(data, DISPLAY_FRONT);
                ParcelReflect.writeInt32(data, SOURCE_IPOD);
            },
            reply -> readReply(reply)));

        // Pattern 3: int32 + int32 + int32 (sourceId, status, ?)
        patterns.put(tryCall(svc, code, "int32:203,int32:3,int32:0",
            data -> {
                ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                ParcelReflect.writeInt32(data, SOURCE_IPOD);
                ParcelReflect.writeInt32(data, MEDIASTATUS_VALID);
                ParcelReflect.writeInt32(data, 0);
            },
            reply -> readReply(reply)));

        entry.put("patterns", patterns);
        return entry;
    }

    private static JSONObject trySetMediaStatus(IBinder svc, StringBuilder log) throws Exception {
        JSONObject result = new JSONObject();

        // Try each code with setMediaStatus-like pattern: (sourceId, status)
        for (int code = 1; code <= 15; code++) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                ParcelReflect.writeInt32(data, SOURCE_IPOD);   // sourceId = 203
                ParcelReflect.writeInt32(data, MEDIASTATUS_VALID); // status = VALID
                svc.transact(code, data, reply, 0);
                ParcelReflect.setDataPosition(reply, 0);
                int exc = ParcelReflect.readExceptionCode(reply);
                log("setMediaStatus code=" + code + " exc=" + exc);
                if (exc == 0) {
                    result.put("setMediaStatusFound", code);
                    result.put("exc", exc);
                    break;
                }
            } catch (Exception e) {
                log("setMediaStatus code=" + code + " error: " + e.getMessage());
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        // Try changeSourceOn: (displayId, sourceId)
        for (int code = 1; code <= 15; code++) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                ParcelReflect.writeInt32(data, DISPLAY_FRONT); // displayId = 1
                ParcelReflect.writeInt32(data, SOURCE_IPOD);   // sourceId = 203
                svc.transact(code, data, reply, 0);
                ParcelReflect.setDataPosition(reply, 0);
                int exc = ParcelReflect.readExceptionCode(reply);
                log("changeSourceOn code=" + code + " exc=" + exc);
                if (exc == 0) {
                    result.put("changeSourceOnFound", code);
                    result.put("exc", exc);
                    break;
                }
            } catch (Exception e) {
                log("changeSourceOn code=" + code + " error: " + e.getMessage());
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        return result;
    }

    private static JSONObject tryCall(IBinder svc, int code, String label,
                                      Writer w, Reader r) throws Exception {
        JSONObject entry = new JSONObject().put("pattern", label);
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            w.write(data);
            boolean ok = svc.transact(code, data, reply, 0);
            entry.put("ok", ok);
            entry.put("replySize", ParcelReflect.dataSize(reply));
            if (ParcelReflect.dataSize(reply) > 0) {
                JSONObject rd = r.read(reply);
                for (java.util.Iterator<String> it = rd.keys(); it.hasNext(); ) {
                    String k = it.next();
                    entry.put(k, rd.get(k));
                }
            }
        } catch (Exception e) {
            entry.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            data.recycle();
            reply.recycle();
        }
        return entry;
    }

    private static JSONObject readReply(Parcel reply) throws Exception {
        ParcelReflect.setDataPosition(reply, 0);
        JSONObject r = new JSONObject();
        r.put("exc", ParcelReflect.readExceptionCode(reply));
        if (ParcelReflect.dataAvail(reply) >= 4)
            r.put("val", ParcelReflect.readInt32(reply));
        if (ParcelReflect.dataAvail(reply) > 0)
            r.put("avail", ParcelReflect.dataAvail(reply));
        return r;
    }

    private static IBinder getSystemService(String name) {
        try {
            Method m = Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class);
            return (IBinder) m.invoke(null, name);
        } catch (Exception e) { return null; }
    }

    private static void log(String msg) {
        android.util.Log.i("SrcMgrProbe", msg);
    }

    interface Writer { void write(Parcel data) throws Exception; }
    interface Reader { JSONObject read(Parcel reply) throws Exception; }
}
