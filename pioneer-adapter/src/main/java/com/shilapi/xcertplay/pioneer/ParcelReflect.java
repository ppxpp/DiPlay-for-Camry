package com.shilapi.xcertplay.pioneer;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.lang.reflect.Method;

/**
 * Reflection-based access to hidden Parcel methods.
 * Handles API level differences: writeInt32/readInt32 vs writeInt/readInt.
 */
final class ParcelReflect {
    private ParcelReflect() {}

    private static Method find(String name, Class<?>... paramTypes) {
        try {
            Method m = Parcel.class.getDeclaredMethod(name, paramTypes);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException e) {
            for (Method m2 : Parcel.class.getDeclaredMethods()) {
                if (m2.getName().equals(name) && m2.getParameterTypes().length == paramTypes.length) {
                    m2.setAccessible(true);
                    return m2;
                }
            }
            throw new RuntimeException("Parcel." + name + " not available on SDK " + android.os.Build.VERSION.SDK_INT, e);
        }
    }

    /** Try multiple method names, return the first one found. */
    private static Method findAny(String[] names, Class<?>... paramTypes) {
        for (String name : names) {
            try { return find(name, paramTypes); }
            catch (RuntimeException ignored) {}
        }
        throw new RuntimeException("Parcel.[" + String.join(",", names) + "] not available");
    }

    static int readInt32(Parcel p) {
        try { return (Integer) findAny(new String[]{"readInt32", "readInt"}).invoke(p); }
        catch (Exception e) { throw wrap(e); }
    }

    static void writeInt32(Parcel p, int v) {
        try { findAny(new String[]{"writeInt32", "writeInt"}, int.class).invoke(p, v); }
        catch (Exception e) { throw wrap(e); }
    }

    static IBinder readStrongBinder(Parcel p) {
        try { return (IBinder) find("readStrongBinder").invoke(p); }
        catch (Exception e) { throw wrap(e); }
    }

    static void writeStrongBinder(Parcel p, IBinder v) {
        try { find("writeStrongBinder", IBinder.class).invoke(p, v); }
        catch (Exception e) { throw wrap(e); }
    }

    static void writeString8(Parcel p, String v) {
        try { findAny(new String[]{"writeString8"}, String.class).invoke(p, v); }
        catch (Exception e) { throw wrap(e); }
    }

    static void writeInterfaceToken(Parcel p, String v) {
        try { find("writeInterfaceToken", String.class).invoke(p, v); }
        catch (Exception e) { throw wrap(e); }
    }

    static int readExceptionCode(Parcel p) {
        try {
            Object result = find("readExceptionCode").invoke(p);
            if (result instanceof Integer) return (Integer) result;
            return 0;
        } catch (Exception e) { throw wrap(e); }
    }

    static void writeNoException(Parcel p) {
        try { find("writeNoException").invoke(p); }
        catch (Exception e) { throw wrap(e); }
    }

    static int dataAvail(Parcel p) {
        try { return (Integer) findAny(new String[]{"dataAvail", "dataAvailable"}).invoke(p); }
        catch (Exception e) { throw wrap(e); }
    }

    static int dataSize(Parcel p) {
        try { return (Integer) find("dataSize").invoke(p); }
        catch (Exception e) { throw wrap(e); }
    }

    static void setDataPosition(Parcel p, int pos) {
        try { find("setDataPosition", int.class).invoke(p, pos); }
        catch (Exception e) { throw wrap(e); }
    }

    private static RuntimeException wrap(Throwable t) {
        if (t instanceof RuntimeException) return (RuntimeException) t;
        if (t.getCause() instanceof RemoteException) return new RuntimeException(t.getCause());
        return new RuntimeException(t);
    }
}
