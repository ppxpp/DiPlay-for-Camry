package com.shilapi.xcertplay.pioneer;

import android.system.Os;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.tukaani.xz.XZInputStream;

/**
 * Root task: bring up the iPod 203 channel injection (port of ipod-channel-probe logic).
 *
 * ops:
 *   start  — deploy scripts + injector, then rebuild -> valid203b -> combo(SMP), av_guard(AV)
 *   valid  — re-arm source 203's VALID state
 *   guard  — re-inject the AV-process page guard after an AV restart
 *   status — report pids, markers and state
 *
 * Work dir: /data/local/tmp/diplay-ipod
 */
public final class IpodChannelTask {
    private static final String WORK = "/data/local/tmp/diplay-ipod";
    private static final String FIFO = WORK + "/pcm.fifo";
    private static final String COMBO_LOG = WORK + "/combo.log";
    private static final String EVENTS_LOG = WORK + "/events.log";
    private static final String NOWPLAYING = WORK + "/nowplaying.json";
    private static final String COVER = WORK + "/cover.565";
    private static final String STATE = WORK + "/state.json";
    private static final String READY_REBUILD = WORK + "/rebuild.ready";
    private static final String READY_VALID = WORK + "/valid.ready";
    private static final String READY_COMBO = WORK + "/combo.ready";
    private static final String READY_AV = WORK + "/av_guard.ready";

    private IpodChannelTask() {}

    static JSONObject runTask(File directory, JSONObject request) throws Exception {
        JSONObject status = new JSONObject().put("code", "OK");
        StringBuilder logs = new StringBuilder();
        try {
            if (android.os.Process.myUid() != 0) throw new java.io.IOException("IPOD_CHANNEL_NOT_ROOT");
            String op = request.optString("op", "start");
            File work = new File(WORK);
            mkdir(work);
            if (op.equals("status")) return status(work, logs);
            if (op.equals("prepare")) {
                prepare(work, request, logs);
                return status(work, logs).put("log", logs.toString());
            }
            if (op.equals("valid")) {
                File injector = prepare(work, request, logs);
                int smp = pidOf("SMARTPHONEPlayer", "libipod.so");
                if (smp <= 0) throw new java.io.IOException("SMP_NOT_FOUND");
                injectScript(injector, smp, "ipod_valid203b.js", READY_VALID, 25000, true,
                    new File(work, "valid203b.out"), logs);
                JSONObject out = status(work, logs);
                out.put("log", logs.toString());
                return out;
            }
            if (op.equals("guard")) {
                File injector = prepare(work, request, logs);
                JSONObject state = ensureAvGuard(work, injector, readState(), request, logs);
                writeState(state);
                JSONObject out = status(work, logs);
                out.put("log", logs.toString());
                return out;
            }

            // start (also accepts force=true to intentionally reload the scripts)
            File injector = prepare(work, request, logs);
            int smp = pidOf("SMARTPHONEPlayer", "libipod.so");
            if (smp <= 0) throw new java.io.IOException("SMP_NOT_FOUND");
            status.put("smpPid", smp);
            boolean force = request.optBoolean("force", false);
            JSONObject state = readState();
            String boot = bootId();
            boolean sameBoot = boot.equals(state.optString("boot"));
            boolean comboReady = new File(READY_COMBO).isFile();
            boolean reused = !force && sameBoot && state.optInt("smpPid", -1) == smp && comboReady;
            if (reused) {
                log(logs, "reuse existing SMP injection pid=" + smp);
            } else {
                delete(READY_REBUILD); delete(READY_VALID); delete(READY_COMBO);
                resetMetadata();
                // Each hook is loaded by Frida's eternalize mode; if that is unavailable for a
                // long-lived agent, injectScript falls back to a detached frida-inject process.
                injectScript(injector, smp, "ipod_rebuild.js", READY_REBUILD, 30000, true,
                    new File(work, "rebuild.out"), logs);
                Thread.sleep(1200);
                injectScript(injector, smp, "ipod_valid203b.js", READY_VALID, 20000, true,
                    new File(work, "valid203b.out"), logs);
                Thread.sleep(800);
                injectScript(injector, smp, "ipod_combo.js", READY_COMBO, 20000, true,
                    new File(work, "combo.out"), logs);
                state = new JSONObject()
                    .put("boot", boot)
                    .put("smpPid", smp)
                    .put("comboReady", true)
                    .put("updatedAt", System.currentTimeMillis());
                writeState(state);
            }

            int av = pidOfApp("jp.pioneer.ceam.av");
            if (av > 0) {
                state = ensureAvGuard(work, injector, state, request, logs);
                writeState(state);
                status.put("avPid", av);
            } else {
                log(logs, "WARN: AV pid not found, av_guard skipped");
                status.put("avPid", -1);
            }
            JSONObject out = status(work, logs);
            out.put("log", logs.toString());
            return out;
        } catch (Throwable t) {
            status.put("code", "ERROR").put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            status.put("log", logs.toString());
            return status;
        }
    }

    private static JSONObject status(File work, StringBuilder logs) throws Exception {
        int smp = pidOf("SMARTPHONEPlayer", "libipod.so");
        int av = pidOfApp("jp.pioneer.ceam.av");
        JSONObject state = readState();
        String boot = bootId();
        boolean sameBoot = boot.equals(state.optString("boot"));
        boolean comboReady = new File(READY_COMBO).isFile() && sameBoot && state.optInt("smpPid", -1) == smp;
        boolean avReady = new File(READY_AV).isFile() && sameBoot && state.optInt("avPid", -1) == av;
        JSONObject out = new JSONObject()
            .put("smpPid", smp)
            .put("avPid", av)
            .put("injector", new File(work, "injector").canExecute())
            .put("fifo", new File(FIFO).exists())
            .put("comboReady", comboReady)
            .put("avGuardReady", av <= 0 || avReady)
            .put("state", state)
            .put("log", logs.toString());
        return out;
    }

    private static JSONObject ensureAvGuard(File work, File injector, JSONObject state, JSONObject request, StringBuilder logs) throws Exception {
        int av = pidOfApp("jp.pioneer.ceam.av");
        if (av <= 0) {
            log(logs, "WARN: AV pid not found, av_guard skipped");
            return state.put("avPid", -1).put("avGuardReady", false).put("updatedAt", System.currentTimeMillis());
        }
        boolean sameBoot = bootId().equals(state.optString("boot"));
        boolean force = request.optBoolean("force", false);
        boolean reused = !force && sameBoot && state.optInt("avPid", -1) == av && new File(READY_AV).isFile();
        if (reused) {
            log(logs, "reuse existing AV guard pid=" + av);
        } else {
            delete(READY_AV);
            injectScript(injector, av, "ipod_av_guard.js", READY_AV, 20000, true,
                new File(work, "av_guard.out"), logs);
        }
        return state.put("boot", bootId()).put("avPid", av).put("avGuardReady", true)
            .put("updatedAt", System.currentTimeMillis());
    }

    private static void mkdir(File dir) {
        if (!dir.exists()) dir.mkdirs();
        runCatching(() -> Os.chmod(dir.getPath(), 0777));
    }

    private static File prepare(File work, JSONObject request, StringBuilder logs) throws Exception {
        String apk = request.optString("apk", "");
        if (apk.isEmpty()) throw new java.io.IOException("IPOD_APK_PATH_MISSING");

        File injector = findInjector(work);
        if (injector == null) injector = extractInjector(work, apk, logs);

        extractAsset(apk, "assets/ipod/ipod_rebuild.js", new File(work, "ipod_rebuild.js"), logs);
        extractAsset(apk, "assets/ipod/ipod_valid203b.js", new File(work, "ipod_valid203b.js"), logs);
        extractAsset(apk, "assets/ipod/ipod_combo.js", new File(work, "ipod_combo.js"), logs);
        extractAsset(apk, "assets/ipod/ipod_av_guard.js", new File(work, "ipod_av_guard.js"), logs);

        // Logs & fifo must be writable by the app and readable by the root/injected side.
        touch(COMBO_LOG); touch(EVENTS_LOG); touch(NOWPLAYING); touch(COVER);
        File fifo = new File(FIFO);
        if (!fifo.exists()) {
            try { Os.mkfifo(FIFO, 0666); } catch (Throwable t) { log(logs, "mkfifo: " + t); }
        }
        runCatching(() -> Os.chmod(FIFO, 0666));
        runCatching(() -> Os.chmod(work.getPath(), 0777));
        return injector;
    }

    private static File findInjector(File work) {
        File own = new File(work, "injector");
        if (own.canExecute()) return own;
        File hud = new File("/data/local/tmp/diplay-hud-filter");
        File[] areas = hud.listFiles();
        if (areas != null) {
            for (File area : areas) {
                File candidate = new File(area, "injector");
                if (candidate.canExecute()) return candidate;
            }
        }
        return null;
    }

    private static File extractInjector(File work, String apk, StringBuilder logs) throws Exception {
        File out = new File(work, "injector");
        File xz = new File(work, "injector.xz");
        try (ZipFile z = new ZipFile(apk)) {
            ZipEntry e = z.getEntry("assets/pioneer-hud-injector.xz");
            if (e == null) throw new java.io.IOException("INJECTOR_ASSET_MISSING");
            try (InputStream in = z.getInputStream(e); FileOutputStream o = new FileOutputStream(xz)) {
                byte[] b = new byte[65536]; int n;
                while ((n = in.read(b)) > 0) o.write(b, 0, n);
            }
        }
        try (XZInputStream in = new XZInputStream(new java.io.FileInputStream(xz));
             FileOutputStream o = new FileOutputStream(out)) {
            byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) > 0) o.write(b, 0, n);
        }
        Os.chmod(out.getPath(), 0755);
        log(logs, "injector extracted " + out.length() + " bytes");
        return out;
    }

    private static void extractAsset(String apk, String name, File dest, StringBuilder logs) throws Exception {
        try (ZipFile z = new ZipFile(apk)) {
            ZipEntry e = z.getEntry(name);
            if (e == null) throw new java.io.IOException("ASSET_MISSING " + name);
            try (InputStream in = z.getInputStream(e); FileOutputStream o = new FileOutputStream(dest)) {
                byte[] b = new byte[16384]; int n;
                while ((n = in.read(b)) > 0) o.write(b, 0, n);
            }
        }
        Os.chmod(dest.getPath(), 0644);
    }

    private static void injectScript(File injector, int pid, String scriptName, String markerName, long timeoutMs,
                                     boolean allowPersistentFallback, File outFile, StringBuilder logs) throws Exception {
        File work = new File(WORK);
        File script = new File(work, scriptName);
        File marker = new File(markerName);
        delete(marker);
        boolean eternal = runInjector(injector, pid, script, true, timeoutMs, logs);
        if (eternal && waitFor(marker, 3000)) {
            log(logs, scriptName + " ready marker=" + marker.getName() + " eternal=true");
            return;
        }
        if (!allowPersistentFallback) {
            throw new java.io.IOException("MARKER_MISSING " + scriptName);
        }
        // Fallback for builds where --eternalize cannot keep this agent alive. The detached
        // frida-inject process remains attached until the target exits or the device reboots.
        delete(marker);
        startDetached(injector, pid, script, outFile, logs);
        if (!waitFor(marker, 6000)) {
            throw new java.io.IOException("MARKER_MISSING " + scriptName + " after persistent fallback");
        }
        log(logs, scriptName + " ready via persistent frida-inject");
    }

    private static boolean runInjector(File injector, int pid, File script, boolean eternalize, long timeoutMs,
                                       StringBuilder logs) throws Exception {
        log(logs, "inject " + script.getName() + " -> pid " + pid + (eternalize ? " (eternalize)" : ""));
        List<String> args = new ArrayList<>(Arrays.asList(
            injector.getAbsolutePath(), "-p", String.valueOf(pid), "-s", script.getAbsolutePath(), "-R", "qjs"));
        if (eternalize) args.add("-e");
        ProcessBuilder pb = new ProcessBuilder(args);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        p.getOutputStream().close();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[2048]; int n;
                while ((n = in.read(b)) >= 0) buf.write(b, 0, n);
            } catch (Exception ignored) {}
        });
        reader.setDaemon(true);
        reader.start();
        boolean done = false;
        long until = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < until) {
            try {
                p.exitValue();
                done = true;
                break;
            } catch (IllegalThreadStateException e) {
                Thread.sleep(100);
            }
        }
        if (!done) {
            p.destroy();
            log(logs, "inject timeout " + script.getName());
        }
        reader.join(1000);
        int exit = -1;
        if (done) {
            try { exit = p.exitValue(); } catch (Throwable ignored) {}
        }
        String out = buf.toString("UTF-8").replace('\n', ' ').replace('\r', ' ');
        log(logs, script.getName() + " exit=" + exit + " timeout=" + (!done) +
            " out=" + out.substring(0, Math.min(out.length(), 400)));
        return done && exit == 0;
    }

    private static void startDetached(File injector, int pid, File script, File outFile, StringBuilder logs) throws Exception {
        log(logs, "start persistent " + script.getName() + " -> pid " + pid);
        ProcessBuilder pb = new ProcessBuilder(injector.getAbsolutePath(), "-p", String.valueOf(pid),
            "-s", script.getAbsolutePath(), "-R", "qjs");
        pb.redirectErrorStream(true);
        pb.redirectOutput(outFile);
        pb.start();
    }

    private static boolean waitFor(File file, long timeoutMs) {
        long until = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < until) {
            if (file.isFile() && file.length() > 0) return true;
            try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return file.isFile() && file.length() > 0;
    }

    private static JSONObject readState() {
        try {
            String text = PioneerVpnPermissionHelper.readFile(new File(STATE), 8192);
            if (text == null || text.trim().isEmpty()) return new JSONObject();
            return new JSONObject(text);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static void writeState(JSONObject state) {
        try {
            File file = new File(STATE);
            File tmp = new File(WORK, "state.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(state.toString().getBytes("UTF-8"));
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(state.toString().getBytes("UTF-8"));
                }
                tmp.delete();
            }
            runCatching(() -> Os.chmod(file.getPath(), 0666));
        } catch (Throwable ignored) {}
    }

    private static String bootId() {
        try { return PioneerVpnPermissionHelper.readFile(new File("/proc/sys/kernel/random/boot_id"), 128).trim(); }
        catch (Throwable ignored) { return ""; }
    }

    private static void delete(File file) {
        try { if (file.exists()) file.delete(); } catch (Throwable ignored) {}
    }

    private static void delete(String path) {
        delete(new File(path));
    }

    private static void resetMetadata() {
        try {
            File tmp = new File(WORK, "nowplaying.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write("{}".getBytes("UTF-8"));
            }
            File dest = new File(NOWPLAYING);
            if (!tmp.renameTo(dest)) {
                try (FileOutputStream out = new FileOutputStream(dest)) {
                    out.write("{}".getBytes("UTF-8"));
                }
                tmp.delete();
            }
            Os.chmod(NOWPLAYING, 0666);
            delete(COVER);
            delete(WORK + "/cover.tmp");
        } catch (Throwable ignored) {}
    }

    private static void touch(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) f.createNewFile();
            Os.chmod(path, 0666);
        } catch (Throwable ignored) {}
    }

    private static int pidOf(String processName, String libHint) {
        int pid = pidOfApp(processName);
        if (pid > 0) return pid;
        File proc = new File("/proc");
        File[] all = proc.listFiles();
        if (all == null) return -1;
        for (File e : all) {
            if (!e.getName().matches("\\d+")) continue;
            try {
                String cmd = PioneerVpnPermissionHelper.readFile(new File(e, "cmdline"), 256).trim();
                if (cmd.contains(processName)) return Integer.parseInt(e.getName());
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private static int pidOfApp(String name) {
        try {
            Process p = new ProcessBuilder("pidof", name).redirectErrorStream(true).start();
            p.getOutputStream().close();
            String out = new String(readAll(p.getInputStream())).trim();
            p.waitFor();
            if (!out.isEmpty()) return Integer.parseInt(out.split("\\s+")[0]);
        } catch (Throwable ignored) {}
        return -1;
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[1024]; int n;
        while ((n = in.read(buf)) >= 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void log(StringBuilder sb, String s) { sb.append(s).append('\n'); }

    private interface ThrowingRunnable { void run() throws Exception; }
    private static void runCatching(ThrowingRunnable r) { try { r.run(); } catch (Throwable ignored) {} }
}
