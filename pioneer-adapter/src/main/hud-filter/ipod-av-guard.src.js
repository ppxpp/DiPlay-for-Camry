// av_guard — AV 进程（jp.pioneer.ceam.av）内阻止自动拉起 iPod 页面（MM_02_07_01）。
//
// Frida 17 起官方 frida-inject 不再内置 Java bridge，因此本脚本通过 frida-compile 打包
// frida-java-bridge 后生成 assets/ipod/ipod_av_guard.js：
//
//   npm install frida-java-bridge frida-compile
//   frida-compile ipod-av-guard.src.js -o ../../../assets/ipod/ipod_av_guard.js
//
// 运行期仍由 root helper 把 assets/ipod/ipod_av_guard.js 释放到
// /data/local/tmp/diplay-ipod/ 并用 pioneer-hud-injector.xz（frida-inject 17.9.1）注入。
import Java from 'frida-java-bridge';

const WORK = '/data/local/tmp/diplay-ipod';
function log(t) { try { const f = new File(WORK + '/av_guard.log', 'a'); f.write('' + t + '\n'); f.flush(); f.close(); } catch (e) {} }
function mark(n) { try { const f = new File(WORK + '/' + n, 'w'); f.write('ready'); f.flush(); f.close(); } catch (e) {} }
function stackBrief(n) {
  try {
    const T = Java.use('java.lang.Throwable');
    const L = Java.use('android.util.Log');
    return L.getStackTraceString(T.$new()).split('\n').slice(0, n || 8).join(' | ');
  } catch (e) { return 'stack n/a'; }
}

try {
  log('=== av_guard ' + new Date() + ' java=' + Java.available);
  if (!Java.available) throw new Error('java bridge unavailable');
  Java.perform(function () {
    let hooked = false;
    try {
      const MAPI = Java.use('jp.pioneer.ceam.uibase.publicinc.api.MAPI');
      const ovs = MAPI.forwardTo.overloads;
      let blocked = 0, seen = 0;
      ovs.forEach(function (ov) {
        ov.implementation = function () {
          const sid = arguments.length ? String(arguments[0]) : '';
          if (sid === 'MM_02_07_01') {
            blocked++;
            if (blocked <= 3) log('BLOCKED forwardTo(' + sid + ') n=' + blocked + ' stack: ' + stackBrief(8));
            else if (blocked % 50 === 0) log('BLOCKED total=' + blocked);
            try {
              const rt = ov.returnType;
              if (rt === 'void') return;
              if (rt === 'boolean') return true;
              if (rt === 'int') return 0;
              return null;
            } catch (e) { return; }
          }
          if (seen < 40) { seen++; log('forwardTo(' + sid + ') args=' + arguments.length); }
          return ov.apply(this, arguments);
        };
      });
      hooked = true;
      log('MAPI.forwardTo hooked n=' + ovs.length);
    } catch (e1) { log('MAPI ERR ' + e1); }
    try {
      const MSC = Java.use('jp.pioneer.ceam.MeterService.MeterServiceController');
      const movs = MSC.setAudioiPodInfo.overloads;
      let cnt = 0;
      movs.forEach(function (ov) {
        ov.implementation = function (arg) {
          cnt++;
          if (cnt === 1) {
            try {
              const cls = arg.getClass();
              const flds = cls.getDeclaredFields();
              const out = [];
              for (let i = 0; i < flds.length; i++) {
                try { flds[i].setAccessible(true); out.push(flds[i].getName() + '=' + flds[i].get(arg)); } catch (e2) {}
              }
              log('setAudioiPodInfo#1: ' + out.join(', '));
            } catch (e3) { log('dump ERR ' + e3); }
          } else if (cnt % 200 === 0) log('setAudioiPodInfo#' + cnt);
          return ov.apply(this, arguments);
        };
      });
      log('setAudioiPodInfo hooked n=' + movs.length);
    } catch (e4) { log('MSC ERR ' + e4); }
    if (hooked) mark('av_guard.ready');
  });
} catch (e) { log('ERR ' + e); }
