import Java from 'frida-java-bridge';
import installCardLogo from './card-logo.js';

function text(path) {
    const file = new File(path, 'r');
    try { return file.readText(8192); } finally { file.close(); }
}

function identity(pid, start, name) {
    const stat = text('/proc/' + pid + '/stat');
    const fields = stat.slice(stat.lastIndexOf(') ') + 2).split(' ');
    const file = new File('/proc/' + pid + '/cmdline', 'rb');
    try {
        const bytes = new Uint8Array(file.readBytes(4096));
        const end = bytes.indexOf(0);
        return fields[0] !== 'Z' && fields[19] === start &&
            String.fromCharCode(...bytes.subarray(0, end < 0 ? bytes.length : end)) === name;
    } finally { file.close(); }
}

rpc.exports.init = function (_stage, config) {
    const logWrite = new NativeFunction(Module.getGlobalExportByName('__android_log_write'),
        'int', ['int', 'pointer', 'pointer']);
    const logTag = Memory.allocUtf8String('DiPlay-CardLogo');
    let monitor;
    let timeout;
    let finished = false;
    const report = state => {
        if (state.state === 'CARD_LOGO_COMMITTED' || state.state === 'CARD_LOGO_STOPPED' ||
            state.state === 'CARD_LOGO_ERROR') {
            finished = true;
            if (monitor !== undefined) clearInterval(monitor);
            if (timeout !== undefined) clearTimeout(timeout);
        }
        const message = JSON.stringify(state);
        console.log(message);
        logWrite(4, logTag, Memory.allocUtf8String(message));
    };
    report({ state: 'CARD_LOGO_INITIALIZING' });
    try {
    if (Process.pointerSize !== 4 || Process.id !== config.targetPid ||
        config.targetName !== 'jp.pioneer.ceam.home' ||
        text('/proc/sys/kernel/random/boot_id').trim() !== config.boot ||
        !identity(Process.id, config.targetStart, config.targetName) ||
        !identity(config.appPid, config.appStart, config.package) ||
        !identity(config.helperPid, config.helperStart, config.helperName)) {
        throw new Error('CARD_LOGO_IDENTITY');
    }
    Java.performNow(function () {
        try {
        const app = Java.use('android.app.ActivityThread').currentApplication();
        report({ state: 'CARD_LOGO_APPLICATION', available: app !== null });
        if (app === null) throw new Error('CARD_LOGO_APPLICATION_MISSING');
        const context = app.createPackageContext(config.package, 0);
        const resources = context.getResources();
        const resource = resources.getIdentifier('pioneer_card_carplay', 'drawable', config.package);
        if (resource === 0) throw new Error('CARD_LOGO_RESOURCE_MISSING');
        const icon = resources.getDrawable.overload('int', 'android.content.res.Resources$Theme')
            .call(resources, resource, null);
        const bitmap = Java.use('android.graphics.Bitmap').createBitmap.overload(
            'int', 'int', 'android.graphics.Bitmap$Config').call(
            Java.use('android.graphics.Bitmap'), 154, 154,
            Java.use('android.graphics.Bitmap$Config').ARGB_8888.value);
        const canvas = Java.use('android.graphics.Canvas').$new(bitmap);
        canvas.drawColor(0);
        icon.setBounds(11, 11, 143, 143);
        icon.draw(canvas);
        const stop = installCardLogo(Java, bitmap,
            report, setTimeout, clearTimeout, config.persistent === true);
        if (finished) return;
        monitor = setInterval(function () {
            try {
                if (identity(config.appPid, config.appStart, config.package) &&
                    identity(config.helperPid, config.helperStart, config.helperName)) return;
            } catch (_) { }
            clearInterval(monitor);
            Java.performNow(stop);
        }, 1000);
        timeout = setTimeout(function () {
            clearInterval(monitor);
            Java.performNow(stop);
        }, 20000);
        } catch (error) {
            report({ state: 'CARD_LOGO_ERROR', error: String(error).slice(0, 512) });
        }
    });
    } catch (error) {
        report({ state: 'CARD_LOGO_ERROR', error: String(error).slice(0, 512) });
        throw error;
    }
};
