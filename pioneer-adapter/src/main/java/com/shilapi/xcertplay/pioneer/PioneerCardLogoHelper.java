package com.shilapi.xcertplay.pioneer;

import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.zip.ZipFile;
import org.json.JSONObject;

final class PioneerCardLogoHelper {
    private static final boolean RUNTIME_COMPATIBILITY_VERIFIED = false;
    private static final String HOME = "jp.pioneer.ceam.home";
    private static final String ARCHIVE_SHA = "7569bd8f9016eba5ba30a082a5db85ef4aa93ef10dbc4d464a26582731d0b7db";
    private static final String INJECTOR_SHA = "7caeb6014c15bc5df22cbb64ee8b639ba824a9a05a6cd90962d8877c7c303e8e";

    static JSONObject preview(JSONObject owner, File files) throws Exception {
        return run(owner, files, false, null);
    }

    static Thread start(JSONObject owner, File files, java.util.concurrent.atomic.AtomicBoolean closed) {
        if (!RUNTIME_COMPATIBILITY_VERIFIED) {
            android.util.Log.w("DiPlay-CardLogo", "CARD_LOGO_BLOCKED_NATIVE_CRASH_COMPATIBILITY");
            return null;
        }
        if (!BuildConfig.DEBUG_DIAGNOSTICS) return null;
        Thread worker = new Thread(() -> {
            String attempted = "";
            while (!closed.get()) {
                try {
                    PioneerHudFilterHelper.requireOwner(owner);
                    File[] processes = new File("/proc").listFiles();
                    if (processes != null) for (File entry : processes) {
                        if (closed.get()) return;
                        try {
                            int candidate = Integer.parseInt(entry.getName());
                            if (Os.stat(entry.getPath()).st_uid != 1000 || !HOME.equals(command(candidate))) continue;
                            String identity = candidate + ":" + PioneerHudFilterHelper.start(candidate);
                            if (!identity.equals(attempted)) {
                                attempted = identity;
                                try { run(owner, files, true, closed); }
                                catch (Exception failure) { android.util.Log.e("DiPlay-CardLogo", "Automatic logo failed", failure); }
                            }
                            break;
                        } catch (Exception ignored) { }
                    }
                    Thread.sleep(2000);
                } catch (Exception failure) {
                    android.util.Log.w("DiPlay-CardLogo", "Logo owner unavailable", failure);
                    return;
                }
            }
        }, "root-card-logo-owner");
        worker.setDaemon(true);
        worker.start();
        return worker;
    }

    private static JSONObject run(JSONObject owner, File files, boolean persistent,
            java.util.concurrent.atomic.AtomicBoolean closed) throws Exception {
        if (!RUNTIME_COMPATIBILITY_VERIFIED)
            throw new java.io.IOException("CARD_LOGO_BLOCKED_NATIVE_CRASH_COMPATIBILITY");
        if (Process.myUid() != 0 || !BuildConfig.DEBUG_DIAGNOSTICS)
            throw new SecurityException("CARD_LOGO_DEBUG_ROOT_REQUIRED");
        android.content.Context context = PioneerVpnPermissionHelper.systemContext();
        android.content.pm.ApplicationInfo app = (android.content.pm.ApplicationInfo) context.getPackageManager()
            .getClass().getMethod("getApplicationInfoAsUser", String.class, int.class, int.class)
            .invoke(context.getPackageManager(), owner.getString("package"), 0, owner.getInt("uid") / 100000);
        PioneerVpnPermissionHelper.requirePackage(owner.getInt("uid"), app.uid, owner.getString("apk"),
            app.sourceDir, System.getenv("CLASSPATH"), files, new File(app.dataDir, "files"));
        if ((app.flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0)
            throw new SecurityException("CARD_LOGO_DEBUG_APP_REQUIRED");
        PioneerHudFilterHelper.requireOwner(owner);
        CamryAdaptation.INSTANCE.useRequestMode(owner);
        if (!PioneerUsbPolicy.INSTANCE.matchesDevice()) throw new java.io.IOException("CARD_LOGO_DEVICE");
        File root = new File("/data/local/tmp/diplay-card-logo");
        directory(root);
        File area = new File(root, String.valueOf(owner.getInt("uid")));
        directory(area);
        PioneerHudFilterHelper.RuntimeOwnership runtime = new PioneerHudFilterHelper.RuntimeOwnership();
        try {
            runtime.lockStream = PioneerRootFiles.output(new File(area, "lock").getPath(),
                OsConstants.O_CREAT | OsConstants.O_WRONLY | OsConstants.O_NOFOLLOW, 0600);
            runtime.lock = runtime.lockStream.getChannel().tryLock();
            if (runtime.lock == null) throw new java.io.IOException("CARD_LOGO_BUSY");
            File archive = new File(area, "injector.xz");
            File injector = new File(area, "injector");
            File host = new File(area, "runtime-host");
            File script = new File(area, "logo.js");
            try (ZipFile apk = new ZipFile(owner.getString("apk"))) {
                extract(apk, "pioneer-hud-injector.xz", archive, 8 * 1024 * 1024, 0600);
                if (!sha(archive).equals(ARCHIVE_SHA)) throw new java.io.IOException("CARD_LOGO_ARCHIVE_HASH");
                try (InputStream input = new org.tukaani.xz.XZInputStream(new java.io.FileInputStream(archive))) {
                    write(input, injector, 32 * 1024 * 1024, 0700);
                }
                extract(apk, "pioneer-hud-runtime-host", host, 131072, 0700);
                extract(apk, "pioneer-card-logo.js", script, 2 * 1024 * 1024, 0644);
            }
            if (!sha(injector).equals(INJECTOR_SHA)) throw new java.io.IOException("CARD_LOGO_INJECTOR_HASH");
            if (closed != null && closed.get()) throw new java.io.IOException("CARD_LOGO_OWNER_CLOSED");
            int target = 0;
            File[] processes = new File("/proc").listFiles();
            if (processes != null) for (File entry : processes) {
                try {
                    int candidate = Integer.parseInt(entry.getName());
                    if (Os.stat(entry.getPath()).st_uid == 1000 && HOME.equals(command(candidate))) {
                        target = candidate;
                        break;
                    }
                } catch (Exception ignored) { }
            }
            if (target <= 1) throw new java.io.IOException("CARD_LOGO_HOME_NOT_RUNNING");
            String targetStart = PioneerHudFilterHelper.start(target);
            JSONObject config = new JSONObject(owner.toString()).put("targetPid", target)
                .put("persistent", persistent)
                .put("targetStart", targetStart).put("targetName", HOME)
                .put("helperPid", Process.myPid()).put("helperStart", PioneerHudFilterHelper.start(Process.myPid()))
                .put("helperName", command(Process.myPid()));
            PioneerRootSessionHelper.checkTask();
            PioneerHudFilterHelper.requireOwner(owner);
            File output = new File(area, "preview.log");
            try (FileOutputStream stream = PioneerRootFiles.output(output.getPath(),
                    OsConstants.O_CREAT | OsConstants.O_TRUNC | OsConstants.O_WRONLY | OsConstants.O_NOFOLLOW, 0600)) {
                Os.fchmod(stream.getFD(), 0600);
            }
            java.lang.Process process = new ProcessBuilder(host.getPath(), String.valueOf(Process.myPid()),
                injector.getPath(), "-p", String.valueOf(target), "-s", script.getPath(),
                "-P", config.toString(), "-R", "qjs").redirectErrorStream(true).start();
            runtime.attach(process, output);
            long began = SystemClock.elapsedRealtime();
            long until = began + (persistent ? 15000 : 23000);
            boolean applied = false;
            while (SystemClock.elapsedRealtime() < until) {
                if (closed != null && closed.get()) break;
                PioneerRootSessionHelper.checkTask();
                PioneerHudFilterHelper.requireOwner(owner);
                if (output.length() > 16384) throw new java.io.IOException("CARD_LOGO_LOG_LIMIT");
                if (persistent) {
                    String progress = PioneerHudFilterHelper.read(output, 16384);
                    boolean wasApplied = applied;
                    applied = progress.contains("\"state\":\"CARD_LOGO_APPLIED\"");
                    if (progress.contains("\"state\":\"CARD_LOGO_ERROR\"") ||
                            (!applied && SystemClock.elapsedRealtime() >= until))
                        throw new java.io.IOException("CARD_LOGO_APPLY_UNCONFIRMED: " + progress);
                    if (applied && !wasApplied) android.util.Log.i("DiPlay-CardLogo", "CARD_LOGO_APPLIED target=" + target);
                    if (applied && progress.contains("\"state\":\"CARD_LOGO_COMMITTED\"")) break;
                }
                if (!targetStart.equals(PioneerHudFilterHelper.start(target)) || !HOME.equals(command(target)))
                    throw new java.io.IOException("CARD_LOGO_TARGET_CHANGED");
                try {
                    int exit = runtime.child.exitValue();
                    throw new java.io.IOException("CARD_LOGO_RUNTIME_EXIT_" + exit);
                } catch (IllegalThreadStateException running) { }
                Thread.sleep(250);
            }
            String runtimeLog = PioneerHudFilterHelper.read(output, 16384);
            if (!runtimeLog.contains("\"state\":\"CARD_LOGO_APPLIED\""))
                throw new java.io.IOException("CARD_LOGO_APPLY_UNCONFIRMED: " + runtimeLog);
            if (persistent && !runtimeLog.contains("\"state\":\"CARD_LOGO_COMMITTED\""))
                throw new java.io.IOException("CARD_LOGO_COMMIT_UNCONFIRMED: " + runtimeLog);
            return new JSONObject().put("state", persistent ? "CARD_LOGO_COMMITTED" : "PREVIEW_WINDOW_ENDED").put("targetPid", target)
                .put("elapsedMs", SystemClock.elapsedRealtime() - began)
                .put("runtimeLog", runtimeLog)
                .put("agentMapped", PioneerHudFilterHelper.read(new File("/proc/" + target + "/maps"),
                    1024 * 1024).contains("frida-agent"))
                .put("visualVerified", false);
        } finally {
            if (!runtime.closeConfirmed()) throw new PioneerRootIpc.CompletionUnknown("CARD_LOGO_CLEANUP_UNCONFIRMED");
            android.util.Log.i("DiPlay-CardLogo", "CARD_LOGO_RUNTIME_CLOSED");
        }
    }

    private static String command(int pid) throws Exception {
        return PioneerHudFilterHelper.read(new File("/proc/" + pid + "/cmdline"), 4096).split("\u0000", 2)[0];
    }

    private static void directory(File path) throws Exception {
        if (!path.exists() && !path.mkdir()) throw new java.io.IOException("CARD_LOGO_DIRECTORY");
        android.system.StructStat stat = Os.lstat(path.getPath());
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != 0)
            throw new java.io.IOException("CARD_LOGO_DIRECTORY_OWNER");
        Os.chmod(path.getPath(), 0755);
    }

    private static void extract(ZipFile apk, String name, File output, int limit, int mode) throws Exception {
        java.util.zip.ZipEntry entry = apk.getEntry("assets/" + name);
        if (entry == null) throw new java.io.IOException("CARD_LOGO_ASSET_MISSING_" + name);
        try (InputStream input = apk.getInputStream(entry)) { write(input, output, limit, mode); }
    }

    private static void write(InputStream input, File output, int limit, int mode) throws Exception {
        try (FileOutputStream stream = PioneerRootFiles.output(output.getPath(),
                OsConstants.O_CREAT | OsConstants.O_TRUNC | OsConstants.O_WRONLY | OsConstants.O_NOFOLLOW, mode)) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > limit) throw new java.io.IOException("CARD_LOGO_ASSET_LIMIT");
                stream.write(buffer, 0, count);
            }
            Os.fchown(stream.getFD(), 0, 0);
            Os.fchmod(stream.getFD(), mode);
            stream.getFD().sync();
        }
    }

    private static String sha(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
