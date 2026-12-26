#!/bin/bash
# iPod 通道实测前基线检查（车机重启后必跑）
# 用法: ./preflight.sh [serial]
# 只读检查为主；加 --restore 会补齐可自动恢复的步骤。
set -u
S=${1:-220739d4f21e56b6}
RESTORE=0
[ "${2:-}" = "--restore" ] && RESTORE=1

say(){ printf '%s\n' "$*"; }
ok(){  printf '  [OK]   %s\n' "$*"; }
bad(){ printf '  [MISS] %s\n' "$*"; }
warn(){ printf '  [WARN] %s\n' "$*"; }

adb -s "$S" get-state >/dev/null 2>&1 || { say "设备 $S 未连接"; exit 2; }

say "== 1. 设备 =="
MODEL=$(adb -s "$S" shell getprop ro.product.model 2>/dev/null | tr -d '\r')
REL=$(adb -s "$S" shell getprop ro.build.version.release 2>/dev/null | tr -d '\r')
UP=$(adb -s "$S" shell cat /proc/uptime 2>/dev/null | awk '{print int($1)}')
say "  model=$MODEL android=$REL uptime=${UP}s"
if [ "${UP:-0}" -lt 900 ]; then warn "uptime < 15min：很可能刚重启，注入全部失效，必须补齐"; else ok "运行较久"; fi

say "== 2. 关键进程 =="
for p in connectmanager sysd mediamanager SMARTPHONEPlayer; do
  PID=$(adb -s "$S" shell "pidof $p" 2>/dev/null | tr -d '\r')
  if [ -n "$PID" ]; then ok "$p=$PID"; else bad "$p 不存在"; fi
done
CM=$(adb -s "$S" shell pidof connectmanager 2>/dev/null | tr -d '\r')
SMP=$(adb -s "$S" shell pidof SMARTPHONEPlayer 2>/dev/null | tr -d '\r')

say "== 3. 注入残留（重启后应为空） =="
if [ -n "$CM" ]; then
  N=$(adb -s "$S" shell "grep -c pioneer /proc/$CM/maps 2>/dev/null" | tr -d '\r')
  if [ "${N:-0}" -gt 0 ]; then ok "connectmanager($CM) 已有 $N 段 pioneer 映射"; else bad "connectmanager($CM) 无 hook（需注入 245）"; fi
fi
if [ -n "$SMP" ]; then
  M=$(adb -s "$S" shell "grep -c pioneer /proc/$SMP/maps 2>/dev/null" | tr -d '\r')
  if [ "${M:-0}" -gt 0 ]; then warn "SMP($SMP) 有 $M 段 pioneer 映射（可能是旧的，建议重启 SMP 清干净）"; else ok "SMP($SMP) 干净"; fi
fi

say "== 4. 注入器与 payload =="
for f in libpioneer_inject.so libpioneer_cm_245.so libpioneer_cm_234.so; do
  if adb -s "$S" shell "test -f /data/local/tmp/$f" 2>/dev/null; then ok "$f"; else bad "$f 缺失（需 push）"; fi
done
say "  cfg: $(adb -s "$S" shell 'cat /data/local/tmp/pioneer_inject.cfg 2>/dev/null | tr "\n" " "' 2>/dev/null)"

say "== 5. 探针 App / root helper =="
APP=$(adb -s "$S" shell "ps | grep fengyunyx | grep -v grep | awk '{print \$2}'" 2>/dev/null | tr -d '\r' | head -1)
if [ -n "$APP" ]; then ok "App pid=$APP"; else bad "App 未运行（需 am start --ez auto false）"; fi
HL=$(adb -s "$S" shell "ps | grep PioneerRootSessionHelper | grep -v grep | awk '{print \$2}'" 2>/dev/null | tr -d '\r' | head -1)
if [ -n "$HL" ]; then ok "root helper pid=$HL"; else warn "root helper 未启动（首次 inject 会自动拉起）"; fi

say "== 6. USB 拓扑（决定伪造端口） =="
adb -s "$S" shell 'for d in 2-1.1 2-1.2 2-1.3 2-1.4; do
  B=/sys/bus/usb/devices/$d
  if [ -d $B ]; then echo "  $d $(cat $B/idVendor 2>/dev/null):$(cat $B/idProduct 2>/dev/null) $(cat $B/product 2>/dev/null)"; else echo "  $d (空)"; fi
done' 2>/dev/null

say "== 7. fakeusb 资源 =="
if adb -s "$S" shell "test -f /data/local/tmp/fakeusb/idVendor" 2>/dev/null; then ok "fakeusb/ 就绪"; else bad "fakeusb/ 缺失（跑 prepare_fakeusb.sh）"; fi

if [ "$RESTORE" = "1" ]; then
  say "== 恢复 =="
  D=$(cd "$(dirname "$0")" && pwd)
  "$D/prepare_fakeusb.sh" "$S" >/dev/null 2>&1 && ok "fakeusb 已准备"
  for f in libpioneer_inject.so libpioneer_cm_245.so libpioneer_cm_234.so; do
    [ -f "$D/$f" ] && adb -s "$S" push "$D/$f" /data/local/tmp/ >/dev/null 2>&1 && adb -s "$S" shell chmod 644 /data/local/tmp/$f
  done
  ok "payload 已同步"
  adb -s "$S" shell am start -n com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.IpodProbeActivity --ez auto false >/dev/null 2>&1
  sleep 3
  ok "App 已启动（不自动测试）"
fi

say "== 结论 =="
say "  [MISS] 项即为本次连接需要补的步骤；顺序："
say "  1) push injector/payload  2) prepare_fakeusb  3) 启动 App"
say "  4) 注入 245 到 connectmanager（伪造 iPod 接入，产生 BitDataChanged）"
say "  5) 注入 248-class payload 到 SMP（补 createDevice，待 libipod 偏移修正）"
