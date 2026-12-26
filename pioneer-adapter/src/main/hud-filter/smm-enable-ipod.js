'use strict';

// One-shot Frida agent: inject into the process hosting SmartMediaManager,
// call setSourceEnable(ipod=0, true) and setAuthState(usb1=0, COMPLETE=1),
// then write the result and exit.
//
// Usage: frida-inject -p <pid> -s this-script.js
// Output: JSON written to /data/local/tmp/diplay-smm-result.json

const RESULT_PATH = '/data/local/tmp/diplay-smm-result.json';

function writeResult(obj) {
    try {
        const text = JSON.stringify(obj);
        const path = Memory.allocUtf8String(RESULT_PATH);
        const mode = 0x180; // O_WRONLY | O_CREAT | O_TRUNC
        const perm = 420;   // 0644
        const open = new NativeFunction(Module.getGlobalExportByName('open'), 'int', ['pointer', 'int', 'int']);
        const writeFn = new NativeFunction(Module.getGlobalExportByName('write'), 'int', ['int', 'pointer', 'int']);
        const close = new NativeFunction(Module.getGlobalExportByName('close'), 'int', ['int']);
        const buf = Memory.allocUtf8String(text);
        const fd = open(path, mode, perm);
        if (fd >= 0) {
            writeFn(fd, buf, text.length);
            close(fd);
        }
    } catch (e) {
        console.log('writeResult failed: ' + e);
    }
}

function findLibrary(name) {
    try {
        return Process.getModuleByName(name);
    } catch (e) {
        // Try without .so prefix
        const modules = Process.enumerateModules();
        for (const m of modules) {
            if (m.name.indexOf(name) >= 0) return m;
        }
    }
    return null;
}

try {
    console.log('SMM enable-iPod agent started, pid=' + Process.id);

    const result = {
        pid: Process.id,
        process: '',
        smmSelf: null,
        setSourceEnable: -999,
        setAuthState: -999,
        notifyFront: -999,
        error: null
    };

    // Identify the process
    try {
        const cmdline = Memory.alloc(4096);
        const readlink = new NativeFunction(Module.getGlobalExportByName('readlink'), 'int', ['pointer', 'pointer', 'int']);
        const path = Memory.allocUtf8String('/proc/self/exe');
        readlink(path, cmdline, 4096);
        result.process = cmdline.readCString() || 'unknown';
    } catch (e) { result.process = 'unknown'; }
    console.log('Target process: ' + result.process);

    // Find libSmartPhoneDeviceService.so
    const lib = findLibrary('libSmartPhoneDeviceService.so');
    if (!lib) {
        result.error = 'libSmartPhoneDeviceService.so not loaded in this process';
        writeResult(result);
        return;
    }
    console.log('Found ' + lib.name + ' at ' + lib.base);

    // Resolve SmartMediaManager::self()
    const selfSym = lib.getExportByName('_ZN7android17SmartMediaManager4selfEv');
    if (!selfSym) {
        result.error = 'SmartMediaManager::self not found';
        writeResult(result);
        return;
    }
    console.log('SmartMediaManager::self at ' + selfSym);

    const smmSelf = new NativeFunction(selfSym, 'pointer', []);
    const smm = smmSelf();
    result.smmSelf = smm ? smm.toString() : 'NULL';
    console.log('SmartMediaManager::self() = ' + result.smmSelf);

    if (!smm || smm.isNull()) {
        result.error = 'SmartMediaManager singleton is NULL';
        writeResult(result);
        return;
    }

    // Call setSourceEnable(ipod=0, enable=true)
    const enableSym = lib.getExportByName('_ZN7android17SmartMediaManager15setSourceEnableEib');
    if (enableSym) {
        const setSourceEnable = new NativeFunction(enableSym, 'int', ['pointer', 'int', 'int']);
        result.setSourceEnable = setSourceEnable(smm, 0, 1);
        console.log('setSourceEnable(0, 1) = ' + result.setSourceEnable);
    } else {
        result.setSourceEnable = -1;
        console.log('setSourceEnable symbol not found');
    }

    // Call setAuthState(device=0, state=COMPLETE=1)
    const authSym = lib.getExportByName('_ZN7android17SmartMediaManager12setAuthStateEii');
    if (authSym) {
        const setAuthState = new NativeFunction(authSym, 'int', ['pointer', 'int', 'int']);
        result.setAuthState = setAuthState(smm, 0, 1);
        console.log('setAuthState(0, 1) = ' + result.setAuthState);
    } else {
        result.setAuthState = -1;
    }

    // Call notifyFrontSourceStatus(source=0, status=3=VALID)
    const notifySym = lib.getExportByName('_ZN7android17SmartMediaManager23notifyFrontSourceStatusEii');
    if (notifySym) {
        const notifyFront = new NativeFunction(notifySym, 'int', ['pointer', 'int', 'int']);
        result.notifyFront = notifyFront(smm, 0, 3);
        console.log('notifyFrontSourceStatus(0, 3) = ' + result.notifyFront);
    } else {
        result.notifyFront = -1;
    }

    console.log('SMM enable-iPod complete');
    writeResult(result);

} catch (e) {
    console.log('SMM enable-iPod error: ' + e);
    writeResult({ pid: Process.id, error: e.toString() });
}
