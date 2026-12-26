#!/bin/bash
# 在 connectmanager 内触发原生 iPod 接入链路。
#   ./deploy_cm_fake_ipod.sh [serial] [payload: 230|232|234]
# 235 = 伪造 Apple uevent + sysfs 属性重定向（默认）
# 234 = 直接投递原生 CM_DeviceRequest（不依赖 netlink）
# 232 = 仅伪造 Apple uevent
# 230 = 只观察 uevent 解析，不改写
set -u
S=${1:-220739d4f21e56b6}
P=${2:-235}
D=$(cd "$(dirname "$0")" && pwd)
SO=$D/libpioneer_cm_$P.so
LOG=/data/local/tmp/l1_$P.log

[ -f "$SO" ] || { echo "missing $SO"; exit 1; }
adb -s "$S" get-state >/dev/null 2>&1 || { echo "device $S not ready"; exit 1; }

echo "== target process =="
adb -s "$S" shell 'ps -A | grep connectmanager' || true

echo "== fakeusb sysfs =="
"$D/prepare_fakeusb.sh" "$S" | tail -5

echo "== push $P =="
adb -s "$S" push "$SO" /data/local/tmp/ | tail -1
adb -s "$S" shell chmod 644 /data/local/tmp/libpioneer_cm_$P.so

echo "== cfg =="
adb -s "$S" shell "printf '/data/local/tmp/libpioneer_cm_$P.so\nconnectmanager\n' > /data/local/tmp/pioneer_inject.cfg"
adb -s "$S" shell 'cat /data/local/tmp/pioneer_inject.cfg'

echo "== reset log =="
adb -s "$S" shell "rm -f $LOG; touch $LOG; chmod 666 $LOG"
adb -s "$S" shell 'logcat -c'

echo "== inject =="
adb -s "$S" shell am broadcast -n com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.ProbeControlReceiver \
  -a com.shilapi.xcertplay.ipodprobe.CONTROL --es cmd inject

echo "== wait 22s =="
sleep 22

echo "===== $P log ====="
adb -s "$S" shell "cat $LOG" 2>&1 | tail -80

echo "===== connectmanager logcat ====="
adb -s "$S" logcat -d -s connectmanager:* 2>&1 | tail -80

echo "===== NPuCom (BitData / TPD2) ====="
adb -s "$S" logcat -d -s NPuCom:* 2>&1 | tail -30

echo "===== process alive? ====="
adb -s "$S" shell 'ps -A | grep connectmanager' || true
