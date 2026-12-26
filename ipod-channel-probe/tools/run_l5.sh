#!/bin/sh
# L5 一键验证脚本（车机 USB 连上后执行）
#   ./run_l5.sh [serial]
# 阶段:
#   0 健康检查（普通源 201 必须能切，否则 mediamanager 状态已损坏 -> 需重启车机）
#   1 203 合法化 + caution 门控 + 切源请求（l5_130）
#   2 sysd 侧向 MCU 上报 iPod 源状态（l5_133）
#   3 再次请求 203，观察是否出现 TPD2 D0.1F
set -e
S=${1:-220739d4f21e56b6}
LOGDIR=/sdcard/Android/data/com.gtmc.app.fengyunyx.b819/files/ipod-probe.log
CTRL=com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.ProbeControlReceiver
ACT=com.shilapi.xcertplay.ipodprobe.CONTROL

say(){ echo; echo "=== $*"; }
bctl(){ adb -s "$S" shell am broadcast -n "$CTRL" -a "$ACT" "$@" >/dev/null 2>&1 || true; }
probelog(){ adb -s "$S" shell "tail -4 $LOGDIR"; }
rootcat(){ bctl --es cmd shell --es shell "cat $1"; sleep 4; probelog; }
cfg(){ adb -s "$S" shell "printf '%s\n%s\n' '$1' '$2' > /data/local/tmp/pioneer_inject.cfg"; }
pushso(){ adb -s "$S" push "$1" /data/local/tmp/ >/dev/null; adb -s "$S" shell "chmod 644 /data/local/tmp/$(basename $1)"; }

say "wait device"
adb -s "$S" wait-for-device
adb -s "$S" shell "getprop ro.build.version.release; getprop sys.modelinfo"

say "phase0: 普通源健康检查 (201)"
adb -s "$S" logcat -c
bctl --es cmd source --ei id 201; sleep 4
probelog
adb -s "$S" shell "logcat -d | grep -E 'Send TP50|Receive TPD2' | tail -4" || true

say "phase1: l5_130 (203->VALID + cautionEnd + change2Source)"
pushso /tmp/libpioneer_l5_130.so
cfg /data/local/tmp/libpioneer_l5_130.so SMARTPHONEPlayer
adb -s "$S" shell "rm -f /data/local/tmp/smm_hijack_result.txt"
adb -s "$S" logcat -c
bctl --es cmd inject; sleep 7
rootcat /data/local/tmp/smm_hijack_result.txt
adb -s "$S" shell "logcat -d | grep -E 'Send TP50|Receive TPD2' | tail -6" || true
bctl --es cmd state; sleep 3; probelog

say "phase1.5: l5_134 (捕获 E7 源表 0x216)"
pushso /tmp/libpioneer_l5_134.so
cfg /data/local/tmp/libpioneer_l5_134.so mediamanager
adb -s "$S" shell "rm -f /data/local/tmp/smm_hijack_result.txt"
bctl --es cmd inject; sleep 6
bctl --es cmd source --ei id 201; sleep 4
rootcat /data/local/tmp/smm_hijack_result.txt

say "phase2: l5_133 (sysd -> MCU 源状态上报)"
pushso /tmp/libpioneer_l5_133.so
cfg /data/local/tmp/libpioneer_l5_133.so sysd
adb -s "$S" shell "rm -f /data/local/tmp/smm_hijack_result.txt"
adb -s "$S" logcat -c
bctl --es cmd inject; sleep 10
rootcat /data/local/tmp/smm_hijack_result.txt
adb -s "$S" shell "logcat -d | grep -E 'Send TPE9|Send TPEB|Send TP51' | tail -10" || true

say "phase2.5: l5_135 (sysd -> MCU TP51 源在位声明)"
pushso /tmp/libpioneer_l5_135.so
cfg /data/local/tmp/libpioneer_l5_135.so sysd
adb -s "$S" shell "rm -f /data/local/tmp/smm_hijack_result.txt"
adb -s "$S" logcat -c
bctl --es cmd inject; sleep 6
rootcat /data/local/tmp/smm_hijack_result.txt
adb -s "$S" shell "logcat -d | grep -E 'Send TP51' | tail -6" || true

say "phase3: 再次请求 203"
adb -s "$S" logcat -c
bctl --es cmd source --ei id 203; sleep 5
probelog
adb -s "$S" shell "logcat -d | grep -E 'Send TP50|Receive TPD2' | tail -6" || true

say "done"
