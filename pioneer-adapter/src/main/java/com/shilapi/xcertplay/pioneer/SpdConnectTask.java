package com.shilapi.xcertplay.pioneer;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Method;

/**
 * SmartPhoneDeviceService binder call with correct parameter types.
 * usb_connect4iPod expects: (int usbIndex, int alsaCardNo, String8 hidPath, bool autoOn)
 */
public final class SpdConnectTask {
    private static final String SERVICE = "SmartPhoneDeviceService";
    private static final String DESCRIPTOR = "android.SmartPhoneDeviceService";

    static JSONObject runTask(File directory, JSONObject request) throws Exception {
        JSONObject status = new JSONObject().put("code", "OK");
        StringBuilder log = new StringBuilder();

        IBinder svc = getService(SERVICE);
        if (svc == null) {
            status.put("code", "ERROR").put("error", "SERVICE_NOT_FOUND");
            return status;
        }
        log.append("SPD binder=").append(svc.toString()).append(" ");

        // Code 2 = usb_connect4iPod(int usbIndex, int alsaCard, String8 hidPath, bool autoOn)
        // Code 1 = usb_connect(int usbIndex, int deviceType, String8 hidPath)
        // Try code 2 first (the one we want), then code 1
        
        for (int code : new int[]{2, 1, 3, 4}) {
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                ParcelReflect.writeInterfaceToken(data, DESCRIPTOR);
                ParcelReflect.writeInt32(data, 0);   // usbIndex = USB1
                ParcelReflect.writeInt32(data, 0);   // alsaCardNo or deviceType
                ParcelReflect.writeString8(data, "diplay"); // hidPath as String8
                ParcelReflect.writeInt32(data, 1);   // bAutoOn = true (only for code 2)
                boolean ok = svc.transact(code, data, reply, 0);
                status.put("code" + code + "_ok", ok);
                status.put("code" + code + "_replySize", ParcelReflect.dataSize(reply));
                log.append("code").append(code).append(":ok=").append(ok)
                   .append(",reply=").append(ParcelReflect.dataSize(reply)).append(" ");
                
                if (ok && ParcelReflect.dataSize(reply) > 0) {
                    try {
                        ParcelReflect.setDataPosition(reply, 0);
                        int exc = ParcelReflect.readExceptionCode(reply);
                        status.put("code" + code + "_exc", exc);
                        log.append("exc=").append(exc).append(" ");
                    } catch (Exception ex) {
                        log.append("readExcErr=").append(ex.getClass().getSimpleName()).append(" ");
                    }
                    // Success: transact returned ok and we got a reply
                    status.put("successCode", code);
                }
            } catch (Exception e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                String msg = cause.getClass().getSimpleName();
                if (cause.getMessage() != null) msg += ":" + cause.getMessage();
                status.put("code" + code + "_error", msg);
                log.append("code").append(code).append(":ERR=").append(msg).append(" ");
            } finally {
                data.recycle(); reply.recycle();
            }
        }

        status.put("log", log.toString());
        return status;
    }

    private static IBinder getService(String name) {
        try {
            return (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, name);
        } catch (Exception e) { return null; }
    }
}
