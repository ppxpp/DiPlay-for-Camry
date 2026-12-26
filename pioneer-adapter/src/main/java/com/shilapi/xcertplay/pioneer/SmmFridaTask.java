package com.shilapi.xcertplay.pioneer;


import android.system.Os;
import android.system.OsConstants;

import org.json.JSONObject;

import java.io.*;
import java.util.zip.ZipFile;

/**
 * One-shot Frida-based SmartMediaManager activator.
 *
 * Uses the same frida-inject binary as the HUD filter to inject a JS agent
 * into the process hosting SmartMediaManager. The agent calls:
 *   SmartMediaManager::self()
 *   ->setSourceEnable(0, true)
 *   ->setAuthState(0, COMPLETE)
 *   ->notifyFrontSourceStatus(0, VALID)
 *
 * Results are written to /data/local/tmp/diplay-smm-result.json.
 */
public final class SmmFridaTask {
    private static final String INJECTOR_PATH = "/data/local/tmp/diplay-hud-filter/injector";
    private static final String SCRIPT_PATH = "/data/local/tmp/diplay-smm-agent.js";
    private static final String RESULT_PATH = "/data/local/tmp/diplay-smm-result.json";

    private SmmFridaTask() {}

    static JSONObject runTask(File directory, JSONObject request) throws Exception {
        JSONObject status = new JSONObject().put("code", "OK");
        StringBuilder log = new StringBuilder();

        try {
            if (android.os.Process.myUid() != 0) throw new IOException("SMM_FRIDA_NOT_ROOT");

            // Step 1: Ensure the Frida injector is available
            File injector = new File(INJECTOR_PATH);
            if (!injector.canExecute()) {
                // Extract from APK
                deployInjector(request, log);
            }
            if (!injector.canExecute()) {
                status.put("code", "ERROR").put("error", "INJECTOR_NOT_FOUND");
                log("ERROR: Frida injector not available");
                return finalize(status, log);
            }
            log("Injector: " + injector.getAbsolutePath() + " size=" + injector.length());

            // Step 2: Write the JS agent script
            deployScript(request, log);
            log("Script written to " + SCRIPT_PATH);

            // Step 3: Find the target process
            int pid = request.optInt("targetPid", -1);
            if (pid <= 0) {
                pid = findSmartMediaManagerPid(log);
            }
            if (pid <= 0) {
                status.put("code", "ERROR").put("error", "TARGET_NOT_FOUND");
                log("ERROR: Cannot find process hosting SmartMediaManager");
                return finalize(status, log);
            }
            status.put("targetPid", pid);
            log("Target PID: " + pid);

            // Step 4: Run Frida injection
            String cmd = injector.getAbsolutePath() + " -p " + pid + " -s " + SCRIPT_PATH;
            log("Running: " + cmd);
            java.lang.ProcessBuilder pb = new java.lang.ProcessBuilder(injector.getAbsolutePath(), "-p", String.valueOf(pid), "-s", SCRIPT_PATH);
            pb.redirectErrorStream(true);
            java.lang.Process child = pb.start();
            child.getOutputStream().close();

            // Read output with timeout
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream in = child.getInputStream()) {
                    byte[] buf = new byte[1024]; int n;
                    while ((n = in.read(buf)) >= 0) output.write(buf, 0, n);
                } catch (IOException ignored) {}
            }, "smm-frida-output");
            reader.setDaemon(true); reader.start();

            // Wait up to 15 seconds
            long deadline = System.currentTimeMillis() + 15000;
            boolean exited = false;
            while (System.currentTimeMillis() < deadline) {
                try { status.put("exitCode", child.exitValue()); exited = true; break; }
                catch (IllegalThreadStateException e) { Thread.sleep(100); }
            }
            if (!exited) {
                child.destroy();
                status.put("killed", true);
            }
            reader.join(1000);
            String fridaOut = output.toString("UTF-8");
            status.put("fridaOutput", fridaOut.substring(0, Math.min(fridaOut.length(), 2048)));
            log("Frida output (" + fridaOut.length() + " bytes)");

            // Step 5: Read the result JSON
            File resultFile = new File(RESULT_PATH);
            if (resultFile.canRead()) {
                String resultJson = PioneerVpnPermissionHelper.readFile(resultFile, 8192);
                status.put("smmResult", new JSONObject(resultJson));
                log("Result: " + resultJson);
            } else {
                status.put("smmResult", new JSONObject().put("error", "NO_RESULT_FILE"));
                log("Result file not found");
            }

            log("SMM Frida task complete");
        } catch (Exception e) {
            status.put("code", "ERROR");
            status.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            log("EXCEPTION: " + e);
        }

        return finalize(status, log);
    }

    /** Extract Frida injector from APK (same binary as HUD filter uses). */
    private static void deployInjector(JSONObject request, StringBuilder log) throws Exception {
        File injector = new File(INJECTOR_PATH);
        File parent = injector.getParentFile();
        if (!parent.exists()) { parent.mkdirs(); Os.chmod(parent.getPath(), 0755); }

        // Try to copy from the HUD filter area first
        String apk = request.optString("apk", "");
        File hudArea = new File("/data/local/tmp/diplay-hud-filter");
        for (File area : hudArea.listFiles()) {
            File candidate = new File(area, "injector");
            if (candidate.canExecute()) {
                java.lang.ProcessBuilder pb = new java.lang.ProcessBuilder("cp", candidate.getAbsolutePath(), INJECTOR_PATH);
                Process cp = pb.start(); cp.waitFor();
                if (injector.canExecute()) { log("Copied injector from " + candidate); return; }
            }
        }

        // Fallback: extract from APK
        if (!apk.isEmpty()) {
            try (ZipFile zip = new ZipFile(apk)) {
                java.util.zip.ZipEntry entry = zip.getEntry("assets/pioneer-hud-injector.xz");
                if (entry != null) {
                    // Already decompressed by HUD filter; just need to find it
                    log("Injector not found; HUD filter must be started first");
                }
            }
        }
    }

    /** Write the JS agent script. */
    private static void deployScript(JSONObject request, StringBuilder log) throws Exception {
        // Read the script from APK assets or from embedded string
        String script = readScriptFromApk(request);
        if (script == null) {
            log("WARNING: Could not read script from APK, using embedded fallback");
            script = getEmbeddedScript();
        }
        try (FileOutputStream out = new FileOutputStream(SCRIPT_PATH)) {
            out.write(script.getBytes("UTF-8"));
        }
        Os.chmod(SCRIPT_PATH, 0644);
    }

    /** Read smm-enable-ipod.js from APK assets. */
    private static String readScriptFromApk(JSONObject request) {
        try {
            String apk = request.optString("apk", "");
            if (apk.isEmpty()) return null;
            try (ZipFile zip = new ZipFile(apk)) {
                // The script is built as part of hud-filter assets but under a different name
                // We embed it directly for reliability
                return null; // Use embedded fallback for now
            }
        } catch (Exception e) { return null; }
    }

    /** Embedded JS agent script. */
    private static String getEmbeddedScript() {
        return "'use strict';\n" +
            "const R='/data/local/tmp/diplay-smm-result.json';\n" +
            "function W(o){try{var t=JSON.stringify(o),p=Memory.allocUtf8String(R);\n" +
            "var open=new NativeFunction(Module.getGlobalExportByName('open'),'int',['pointer','int','int']);\n" +
            "var wr=new NativeFunction(Module.getGlobalExportByName('write'),'int',['int','pointer','int']);\n" +
            "var cl=new NativeFunction(Module.getGlobalExportByName('close'),'int',['int']);\n" +
            "var b=Memory.allocUtf8String(t),fd=open(p,0x601,420);\n" +
            "if(fd>=0){wr(fd,b,t.length);cl(fd);}}catch(e){console.log('W:'+e);}}\n" +
            "try{\n" +
            "var r={pid:Process.id,process:'',self:null,enable:-999,auth:-999,notify:-999,error:null};\n" +
            "try{var cmd=Memory.alloc(256);var rl=new NativeFunction(Module.getGlobalExportByName('readlink'),'int',['pointer','pointer','int']);\n" +
            "rl(Memory.allocUtf8String('/proc/self/exe'),cmd,256);r.process=cmd.readCString()||'?';}catch(e){}\n" +
            "var lib=null;try{lib=Process.getModuleByName('libSmartPhoneDeviceService.so');}catch(e){}\n" +
            "if(!lib){r.error='LIB_NOT_FOUND';W(r);}\n" +
            "else{\n" +
            "var self=lib.getExportByName('_ZN7android17SmartMediaManager4selfEv');\n" +
            "if(!self){r.error='SELF_NOT_FOUND';W(r);}\n" +
            "else{var F=new NativeFunction(self,'pointer',[]);var smm=F();\n" +
            "r.self=smm?smm.toString():'NULL';\n" +
            "if(!smm||smm.isNull()){r.error='SELF_NULL';W(r);}\n" +
            "else{\n" +
            "var en=lib.getExportByName('_ZN7android17SmartMediaManager15setSourceEnableEib');\n" +
            "if(en){r.enable=new NativeFunction(en,'int',['pointer','int','int'])(smm,0,1);}\n" +
            "var au=lib.getExportByName('_ZN7android17SmartMediaManager12setAuthStateEii');\n" +
            "if(au){r.auth=new NativeFunction(au,'int',['pointer','int','int'])(smm,0,1);}\n" +
            "var nf=lib.getExportByName('_ZN7android17SmartMediaManager23notifyFrontSourceStatusEii');\n" +
            "if(nf){r.notify=new NativeFunction(nf,'int',['pointer','int','int'])(smm,0,3);}\n" +
            "W(r);}}}\n" +
            "}catch(e){W({pid:Process.id,error:e.toString()});}\n";
    }

    /** Find PID of process hosting SmartMediaManager. */
    private static int findSmartMediaManagerPid(StringBuilder log) throws Exception {
        // Use pidof or check /proc for processes with SmartMediaManager libraries
        // Try: the mediaserver usually hosts binder services

        // Method 1: Check which process has libSmartPhoneDeviceService.so loaded
        File procDir = new File("/proc");
        for (File entry : procDir.listFiles()) {
            if (!entry.getName().matches("\\d+")) continue;
            File maps = new File(entry, "maps");
            if (!maps.canRead()) continue;
            try (BufferedReader r = new BufferedReader(new FileReader(maps))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains("libSmartPhoneDeviceService.so")) {
                        int pid = Integer.parseInt(entry.getName());
                        log("Found target via /proc/maps: pid=" + pid);
                        return pid;
                    }
                }
            } catch (Exception ignored) {}
        }

        // Method 2: Try pidof on known names
        String[] candidates = {"mediaserver", "system_server"};
        for (String name : candidates) {
            try {
                Process p = new ProcessBuilder("pidof", name).redirectErrorStream(true).start();
                p.getOutputStream().close();
                String out = new String(p.getInputStream().readAllBytes(), "UTF-8").trim();
                p.waitFor();
                if (!out.isEmpty()) {
                    int pid = Integer.parseInt(out.split("\\s+")[0]);
                    log("Found via pidof " + name + ": pid=" + pid);
                    return pid;
                }
            } catch (Exception ignored) {}
        }

        return -1;
    }

    private static void log(String msg) { android.util.Log.i("SmmFrida", msg); }

    private static JSONObject finalize(JSONObject status, StringBuilder log) throws Exception {
        status.put("log", log.toString());
        return status;
    }
}
