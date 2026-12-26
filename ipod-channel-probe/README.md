# iPod Channel Probe

车机实车测试用 APK，用来验证 DiPlay 是否可以按固件里 CarPlay/iPod 服务的实际逻辑出声。

## 结论对应的目标通道

根据 `system.ext4` 的静态分析：

- CarPlay/iPod 源：`SOURCE_ID_IPOD = 203`
- 音频总线：`stream 11 (FRONT)` 或 `12 (REAR)`
- 音频令牌：`mediamanager.source.name.ipod`
- 原生实现：`/system/bin/SMARTPHONEPlayer` + `libiosmgr.so` + `libipod.so`

本 App 不会修改任何系统源表，也不会覆盖 `com.tencent.wecarflow`。它的 `applicationId` 与 DiPlay 主程序一致（`com.gtmc.app.fengyunyx.b819`），因此安装它会替换车机上同包的 DiPlay；测试完成后需要重新安装 DiPlay。它只做读取、尝试切换，以及用不同 stream/token 组合播放内置的 20 秒 PCM 测试音乐。

## 构建

```sh
cd /Users/zhouhao/work/project/carplay/DiPlay
./gradlew :ipod-channel-probe:assembleDebug
```

APK：

```text
ipod-channel-probe/build/outputs/apk/debug/ipod-channel-probe-debug.apk
```

## 安装与日志

`applicationId` 与 DiPlay 一致（`com.gtmc.app.fengyunyx.b819`），Java 命名空间仍是 `com.shilapi.xcertplay.ipodprobe`，所以启动组件要用完整类名：

```sh
adb install -r ipod-channel-probe/build/outputs/apk/debug/ipod-channel-probe-debug.apk
adb shell am start -n com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.IpodProbeActivity
adb logcat -s IpodChannelProbe IpodChannelProbeNative
```

App 也会把完整日志写到：

```text
/sdcard/Android/data/com.gtmc.app.fengyunyx.b819/files/ipod-probe.log
```

拉取：

```sh
adb pull /sdcard/Android/data/com.gtmc.app.fengyunyx.b819/files/ipod-probe.log
```

## adb 控制（测试执行者用）

如果你用 adb 推进测试，启动时加 `--ez auto false`，App 不会自动跑，只等指令；用户仍然只在弹窗里点听感。

```sh
COMP=com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.IpodProbeActivity
CTRL=com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.ProbeControlReceiver
ACTION=com.shilapi.xcertplay.ipodprobe.CONTROL

# 启动但不自动跑
adb shell am start -n "$COMP" --ez auto false

# 读取状态（会写入日志）
adb shell am broadcast -n "$CTRL" -a "$ACTION" --es cmd state

# 单测 A/B/C；A=401+wecarflow，B=11+ipod，C=切 203 后 11+ipod
adb shell am broadcast -n "$CTRL" -a "$ACTION" --es cmd test --es id A
adb shell am broadcast -n "$CTRL" -a "$ACTION" --es cmd test --es id B
adb shell am broadcast -n "$CTRL" -a "$ACTION" --es cmd test --es id C

# 自定义音轨：id 任意，stream/token/seconds 可选
adb shell am broadcast -n "$CTRL" -a "$ACTION" --es cmd test --es id X \
  --ei stream 11 --es token mediamanager.source.name.ipod --ei seconds 8

# 停止并恢复原音源
adb shell am broadcast -n "$CTRL" -a "$ACTION" --es cmd stop

# 显示汇总弹窗
adb shell am broadcast -n "$CTRL" -a "$ACTION" --es cmd summary
```

日志里会按顺序出现 `CMD ...`、`MEASURE ...`、`RESULT ...`。执行者看到 `RESULT` 后再发下一步指令；用户只需要在弹窗上点“有声音/没有声音/重播”等按钮，不需要打字。

## 自动测试流程（可选）

App 启动后 8 秒自动开始，也可以点“立即开始自动测试”。开始前请先确认车机音量不为 0。流程：

1. 自动收集厂商 API 和 native 符号（只读），然后切到 300，并尝试暂停车机本机 WeCarFlow 播放器，避免本机音乐叠加。
2. **A：媒体基线** — 播放 6 秒 `401 + com.tencent.wecarflow.media`。
   - 如果系统记录播放头没有增长/写入停滞，自动跳过确认。
   - 否则弹出确认框。
3. **B：iPod 令牌** — 播放 6 秒 `stream 11 + mediamanager.source.name.ipod`。
   - 同样，只有系统记录有数据消费时才弹确认。
4. **C：203 源** — 尝试 `change2Source(1, 203)`；成功则播放 6 秒 `stream 11 + mediamanager.source.name.ipod`。
   - 203 切不过去时自动跳过 C，不打扰你。
5. 恢复开始前的原音源（失败则回 300），弹出结果汇总。
6. 每次确认框的按钮：
   - 有声音，正常
   - 有声音，但异常（卡顿/杂音/叠加）
   - 只有一边有声音
   - 没有声音
   - 重播（重新播放当前组，再弹一次）
   - 停止测试（中止并恢复原音源）
7. 屏幕顶部始终有“停止测试并恢复原音源”大按钮；任何确认框也都有“停止测试”。
8. 手动工具/日志默认隐藏，需要时点“手动工具 / 日志”展开。

驾驶时只需要：启动 App → 必要时点一次“立即开始” → 听到声音后点对应的一个按钮。没有声音的组不会弹窗。

## 判读要点

- **能出声**：听和弦进行；同时看日志里 `MEASURE` 的 `deltaFrames` 是否增长、`writeReason` 是否为 `duration`。
- **不能出声**：看 `track=false`、`reason=stall`、`setTokenName` 返回值、`actualStream`。
- **源切换**：`SOURCE auto ... result=0 after=203` 才算切换成功；`after` 仍是 300 或返回 `-1` 都算失败。
- **203 状态**：`getSourceStatus(203)` 为 `3`（VALID）才有机会切换；`2`（INVALID）表示原生 iPod 源没有激活。
- **token 影响**：对比 A（401+wecarflow）和 B（11+ipod）。A 有声、B 无声，说明令牌/源归属是关键；A 无声，先怀疑音量、音源或基线本身。
- **401 映射**：`actualStream` 可能不是 401；日志会记录实际值。
- **最终结果**：日志里的 `RESULT` 行带 `choice=`，`AUTO SUMMARY` 是 A/B/C 的最终汇总。

## 内置测试音乐

`src/main/assets/test_music.wav`：

- 20 秒
- 48 kHz
- 立体声
- 16-bit PCM
- C → Am → F → G 和弦进行 + 低音 + 琶音

需要换成真实音乐时，直接替换这个 WAV（保持 48 kHz / 立体声 / 16-bit PCM），或在代码里改成读取 `Music` 目录的 WAV。

## 注意

- 这是测试 App，不是生产功能；不要把它当 DiPlay 主程序发布。
- 它与 DiPlay 主程序同包名（`com.gtmc.app.fengyunyx.b819`），安装会替换车机上的 DiPlay；测试后请重新安装 DiPlay。
- 探针 `versionCode=6000`，与当前 DiPlay 一致；同版本可用 `adb install -r` 覆盖。如果车机上 DiPlay 的版本更高，用 `adb install -r -d` 或调高探针的 `versionCode`。
- 不要在车机上安装使用 `com.tencent.wecarflow` 包名的变体，会覆盖原厂爱趣听。
- 实车测试请在停车、拉手刹、确保安全的情况下进行。