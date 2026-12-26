package com.shilapi.xcertplay.pioneer;

import android.os.IBinder;
import android.os.Parcel;

import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Method;

/**
 * Direct SmartPhoneDeviceService probe to enable iPod source.
 * Service: SmartPhoneDeviceService, descriptor: android.SmartPhoneDeviceService
 * Tries all codes 1-4 with patterns that might trigger iPod source activation.
 */
public final class SmartPhoneProbeTask {
    private static final String SERVICE = "SmartPhoneDeviceService";
    private static final String DESCRIPTOR = "android.SmartPhoneDeviceService";

    static JSONObject runTask(File directory, JSONObject request) throws Exception {
        JSONObject status = new JSONObject().put("code", "OK");
        StringBuilder log = new StringBuilder();

        try {
            IBinder svc = getService(SERVICE);
            if (svc == null) { status.put("error", "SERVICE_NOT_FOUND"); return status; }
            log("SPD service found: " + svc);

            // Try each code with patterns for enabling iPod
            for (int code = 1; code <= 4; code++) {
                // Try: usb_connect-like pattern (int index, int type, String path)
                for (int usbIdx = 0; usbIdx <= 1; usbIdx++) {
                    final int fUsbIdx = usbIdx;
                    for (int devType = 0; devType <= 3; devType++) {
                        final int fDevType = devType;
                        final int fCode = code;
                        JSONObject r = tryPattern(svc, fCode, "usb_connect(" + fUsbIdx + "," + fDevType + ")",
                            data -> {
                                ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                                ParcelReflect.writeInt32(data, fUsbIdx);
                                ParcelReflect.writeInt32(data, fDevType);
                                data.writeString("ipod-probe");
                            });
                        if (r.optInt("exc", -1) == 0 && r.optInt("replySize", 0) > 0) {
                            status.put("found_usb_connect", r.put("code", fCode).put("usbIdx", fUsbIdx).put("devType", fDevType));
                            log("FOUND usb_connect at code=" + fCode + " usbIdx=" + fUsbIdx + " devType=" + fDevType);
                        }
                    }
                }

                // Try: usb_connect4iPod (int usbIndex, int alsaCard, String hidPath, int autoOn)
                for (int usbIdx = 0; usbIdx <= 1; usbIdx++) {
                    final int fUsbIdx2 = usbIdx;
                    final int fCode2 = code;
                    JSONObject r = tryPattern(svc, fCode2, "usb_connect4iPod(" + fUsbIdx2 + ")",
                        data -> {
                            ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                            ParcelReflect.writeInt32(data, fUsbIdx2);
                            ParcelReflect.writeInt32(data, 0);  // alsaCard
                            data.writeString("ipod-probe");
                            ParcelReflect.writeInt32(data, 1);  // bAutoOn
                        });
                    if (r.optInt("exc", -1) == 0 && r.optInt("replySize", 0) > 0) {
                        status.put("found_usb_connect4iPod", r.put("code", fCode2).put("usbIdx", fUsbIdx2));
                        log("FOUND usb_connect4iPod at code=" + fCode2 + " usbIdx=" + fUsbIdx2);
                    }
                }

                // Try simpler: just two ints (enable? sourceId?)
                JSONObject r2 = tryPattern(svc, code, "two ints: 0,1",
                    data -> {
                        ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                        ParcelReflect.writeInt32(data, 0);
                        ParcelReflect.writeInt32(data, 1);
                    });
                if (r2.optInt("exc", -1) == 0 && r2.optInt("replySize", 0) > 0) {
                    status.put("found_twoInts", r2.put("code", code));
                    log("FOUND two-ints at code=" + code);
                }
            }
        } catch (Exception e) {
            status.put("error", e.toString());
        }
        status.put("log", log.toString());
        return status;
    }

    private static JSONObject tryPattern(IBinder svc, int code, String label, Writer w) throws Exception {
        JSONObject r = new JSONObject().put("pattern", label);
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            w.write(data);
            boolean ok = svc.transact(code, data, reply, 0);
            r.put("ok", ok).put("replySize", ParcelReflect.dataSize(reply));
            if (ParcelReflect.dataSize(reply) > 0) {
                ParcelReflect.setDataPosition(reply, 0);
                r.put("exc", ParcelReflect.readExceptionCode(reply));
                if (ParcelReflect.dataAvail(reply) >= 4)
                    r.put("val", ParcelReflect.readInt32(reply));
            }
        } catch (Exception e) {
            r.put("error", e.getMessage());
        } finally { data.recycle(); reply.recycle(); }
        return r;
    }

    private static IBinder getService(String name) {
        try {
            return (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, name);
        } catch (Exception e) { return null; }
    }

    private static void log(String m) { android.util.Log.i("SpdProbe", m); }
    interface Writer { void write(Parcel d) throws Exception; }
}
