# 凯美瑞 iPod 203 通道技术方案与代码说明

> 更新：2026-12-26 · 分支 `feature/ipod-channel` · 适用车机：21 款凯美瑞 A 导航（`tamago_3T_uart` / Android 7.1.2 / 固件 1.000152）
>
> 说明：本文只描述**当前分支里真实存在的代码与实测结论**。临时验证记录（探针阶段的心智记录）
> 仍在 `agent_docs/temporary/`（不入库），本文是长期维护版本。

## 1. 目标与硬约束

**目标**：让 DiPlay 解码出的媒体音频不再只走 `Android AudioTrack → 401/WeCarFlow`，
而是走车机**原生 iPod 源（sourceId = 203）**出声，并同时满足：

- 车机方控（上一曲/下一曲/播放暂停）与 AV 页面按键能控制 CarPlay 播放；
- 歌名/歌手/专辑/时长/进度/封面能在车机（仪表、AV）上同步；
- 能监听音源被系统切走 / 切回来，并正确暂停/恢复音频；
- 切到 203 时**车机不能自动拉起 AV 页面（`MM_02_07_01`）**。

**硬约束**：

- **保留原 WeCarFlow（300）逻辑**：iPod 通道是开关控制的分支，不是替换。
  在「凯美瑞 A 导航设置」中新增开关 `通过 iPod 通道播放媒体`（默认**开启**）；
  关闭后行为必须与改动前完全一致（回到 300 + 原 AudioTrack）。
- 不修改系统源表、不替换 `com.tencent.wecarflow`。
- 注入只在 App 启动 / 媒体开始时触发（车机重启后不常驻），不依赖开机广播/watchdog。
- 诊断/探针职责分离：`ipod-channel-probe` 是独立测试 APK（与 DiPlay 同包名，安装会覆盖 DiPlay）。

## 2. 原生链路（固件分析结论）

车机侧涉及三个进程 / 两个库：

| 角色 | 进程 / 库 | 说明 |
| --- | --- | --- |
| 源管理与切源 | `mediamanager`（uid=system） | `Source`、`getSourceStatus/getCurSource/change2Source`（Java `MediaController`） |
| iPod 源宿主 | `SMARTPHONEPlayer`（`vendor_smartphone`） | `libipod.so`（`media_lib_ipod::*`、`IPODPlayerService`）+ `libiosmgr.so`（`iPodAudioManager`、`iPodAudioReadThread`、`AudioRecord` 调用） |
| AV UI | `jp.pioneer.ceam.av`（uid=system） | `MAPI.forwardTo("MM_02_07_01")` 触发 iPod 页面 |

**切源前置（必须全部满足）**：

1. `IpodDeviceManager::getInstance()` 中已 `add(1)` 出 index=1 的虚拟设备，`IpodLib::getIpodData(1)` 非空；
2. `IpodData::setIpodDBReady(true)`，且 `IpodData+0xc` 播放状态、`+0x160` 等标志就绪；
3. `IpodLib::sourceOnOff(index=1, true, screen=0)` 返回 1；
4. 给 MCU/sysd 发源状态：`SysdSender::sendSourceStatusByByte(1, 2, 0)`（TP49 `1 2`）→
   1.2 s 后 `SysdSender::sendDirectCommand(0, 0x1F)`（TP50 `00 1F`）；
5. `IpodDeviceManager::notifySourceEnable(1, 1)` + `Source::setMediaStatus(203, 3)`，
   使 `getSourceStatus(203) == 3 (VALID)`；
6. 只有 203 为 VALID 时 `change2Source(display=1, id=203)` 才返回 0；否则返回 -1。

**出声链路（关键发现：不需要真实采集卡）**：

```
IPODPlayerService::active()
  → iPodAudioManager::start(ch=1, 44100, ...)            (libiosmgr)
    → iPodAudioReadThread::read()  循环
        → AudioRecord::read(buf, 4800, blocking)          ← 我们替换掉的点
        → 写入 PcmBuf (this+0x28)
    → 另一条写线程读 PcmBuf → AudioTrack(stream=11, 44100Hz, 16bit, stereo, FRONT)
```

- `AudioRecord` 原本会打开 ALSA 采集卡（`setALSACardNum`），真机上无可用输入卡；
  我们 **把 `AudioRecord::read` 整个替换**为“从 FIFO 读 PCM”，并把 `start/stop/dtor` 变成空操作。
- PcmBuf 的占用（`occOf`：`(b+0x1c)*20+b+0x10 - ((b+0x20)*20+b+0x14)`）用于反压：
  占用 ≥ 14（`HIGH`）时在读回调里最多 `usleep(2ms)×200`，防止缓冲堆积导致“音乐变快”。

## 3. 总体架构

```
┌───────────────────────────── App 进程 (com.gtmc.app.fengyunyx.b819) ─────────────────────────────┐
│  AndroidMediaSink (CarPlay 解码 PCM)                                                          │
│      └─ routesMediaPcm()? → writePcmToIpod() → PioneerIpodChannelRuntime.writePcm()            │
│             ├─ 重采样 任意率/声道 → 44100Hz stereo（线性插值）                                 │
│             ├─ 4800B 分块 → 队列(8 块) → 写线程 → FIFO /data/local/tmp/diplay-ipod/pcm.fifo     │
│             └─ 原 AudioTrack 保留但 pause/flush（ipodTrackPaused），注入消失/关设置时恢复      │
│  CarPlayMediaKeys                                                                              │
│      ├─ attach/detach ←→ PioneerIpodChannelRuntime.attach/detach（注入保活、源监听）           │
│      ├─ publishIpodMetadata() → nowplaying.json + cover.565 (RGB565 ≤400px)                    │
│      └─ 监听 events.log → 转成 CarPlay 媒体键（NEXT/PREVIOUS/PAUSE/PLAY，700ms 去重）          │
│  PioneerAudioRouteAdapter.selectMediaSource() → 运行时一次性切 203（或回退 300）              │
│  PioneerMediaSourceGate / PioneerMediaSourceRecovery / PioneerSourceRecoveryPolicy → 203/300   │
│  DiPlayActivity「凯美瑞 A 导航设置」开关 → PioneerIpodChannelSettings (prefs: pioneer-ipod-channel)│
│  PioneerRootSession → root helper "IPOD_CHANNEL" → IpodChannelTask                             │
└────────────────────────────────────────────────────────────────────────────────────────────────┘
                 │ ptrace + Frida 注入 (pioneer-hud-injector.xz = frida-inject 17.9.1)
                 ▼
┌──────────────── SMARTPHONEPlayer (vendor_smartphone) ────────────────┐   ┌────── jp.pioneer.ceam.av ──────┐
│ ipod_rebuild.js      : IpodDeviceManager add(1)/auth/sourceOnOff + TP49/TP50 │   │ ipod_av_guard.js : 拦截        │
│ ipod_valid203b.js    : notifySourceEnable(1,1) + Source::setMediaStatus(203,3)│   │ MAPI.forwardTo(MM_02_07_01)    │
│ ipod_combo.js        : 替换 AudioRecord::read(FIFO) + IpodData 元数据/封面 +   │   │ (frida-java-bridge 打包)        │
│                        play/pause/trackUpDown/active 钩子 → events.log       │   └────────────────────────────────┘
└───────────────────────────────────────────────────────────────────────┘
```

## 4. 关键流程

### 4.1 注入（root helper）

`PioneerRootSession.request(context, "IPOD_CHANNEL", payload)` → `PioneerRootSessionHelper`
（`tools` 执行 lane）→ `IpodChannelTask.runTask()`。

`IpodChannelTask` 支持的操作（`op`）：

| op | 行为 |
| --- | --- |
| `start`（默认） | 部署脚本/注入器 → 注入 `ipod_rebuild` → `ipod_valid203b` → `ipod_combo`（SMP）→ `ipod_av_guard`（AV）；写 `state.json` |
| `valid` | 只重跑 `ipod_valid203b.js`（203 重新置 VALID） |
| `guard` | AV 进程重启后重新注入 `ipod_av_guard.js` |
| `status` | 返回 `smpPid / avPid / injector / fifo / comboReady / avGuardReady / state` |
| `prepare` | 只部署脚本与 FIFO，不注入 |

工作目录：`/data/local/tmp/diplay-ipod/`

| 文件 | 作用 |
| --- | --- |
| `ipod_rebuild.js` `ipod_valid203b.js` `ipod_combo.js` `ipod_av_guard.js` | 从 APK `assets/ipod/` 解出的注入脚本 |
| `injector` | 从 APK `assets/pioneer-hud-injector.xz` 解出的 frida-inject（17.9.1，android-arm） |
| `pcm.fifo` (0666) | App 写 PCM，`ipod_combo` 读 PCM |
| `nowplaying.json` `cover.565` | App 写元数据/封面，`ipod_combo` 轮询读取 |
| `combo.log` `events.log` `av_guard.log` | 注入脚本日志（events → App 媒体键） |
| `rebuild.ready` `valid.ready` `combo.ready` `av_guard.ready` | 各脚本成功标记（注入器按 marker 判定） |
| `state.json` | `boot` + `smpPid` + `avPid` + `comboReady` + `avGuardReady` |

注入细节：

- 注入前校验：`boot_id` + `smpPid`（`pidof SMARTPHONEPlayer`）+ `combo.ready` 命中则复用，不重复注入；
- 先尝试 `frida-inject -e`（eternalize，立即退出，脚本常驻目标进程），marker 3 s 未出现则回退为
  detached `frida-inject` 进程（常驻直到目标退出/重启）；
- 每个脚本有独立超时（rebuild 30s / valid 20s / combo 20s / av_guard 20s）；
- AV 进程重启（pid 变化）会由运行时轮询发现并重新注入 `guard`；SMP 重启则整体 `start`。

**Frida 17 兼容**（本次踩坑，重要）：

- frida-inject 17.9.1 已移除 `Module.findExportByName` / `Module.load` 的旧用法，
  且**不再内置 Java bridge**（`typeof Java === 'undefined'`），`Module.load('/system/lib/libipod.so')`
  会触发 linker `__libc_fatal` 把 SMARTPHONEPlayer 打死。
- 三个 native 脚本统一改为：
  `Process.getModuleByName(name).findExportByName(sym)`（失败时枚举 `Process.enumerateModules()`），
  **绝不调用 `Module.load`**（这些库随 libipod 的 `DT_NEEDED` 已加载）。
- `ipod_av_guard.js` 用 `frida-compile` 把 `frida-java-bridge@7.1.0` 打成一个 bundle（~762 KB）：
  源码在 `pioneer-adapter/src/main/hud-filter/ipod-av-guard.src.js`，
  产物是 `pioneer-adapter/src/main/assets/ipod/ipod_av_guard.js`。

### 4.2 切 203 与源监听

入口：`PioneerAudioRouteAdapter.selectMediaSource()`

```kotlin
if (PioneerIpodChannelRuntime.enabledForMedia())
    PioneerIpodChannelRuntime.requestMediaSourceSelection(controller, report)
else
    PioneerMediaSourceGate.withSelectedSource(controller, report, target = 300) { }   // 原逻辑
```

`requestMediaSourceSelection` 的规则（**一次性、不抢源**）：

1. 必须 `injectionReady`（combo + av_guard 都就绪），否则调用 `ensureStarted()` 并等待；
2. `getSourceStatus(203)` 必须 == 3，否则触发 `op=valid` 并等待（`requestValid` 2.5 s 节流）；
3. `change2Source(1, 203)`，最多 5 次（`MAX_SELECT_ATTEMPTS`，`AUTO_SELECT_TIMEOUT_MS=12s`）；
4. 成功一次后 `autoSelectArmed = false`：**用户之后手动切走，DiPlay 只监听、不抢回**；
5. 每次 `onMediaAudioStarted`（新媒体流）会重新 arm 一次。

源监听（250 ms poll）：

- `getCurSource(1) == 203` → `sourceActive = true`、允许 FIFO 输出；
- 离开 203 → `sourceActive = false`、`pcm.stopOutput()`、`weSelectedSource = false`、清 `autoSelectArmed`；
- `detach()`（CarPlay 会话结束）时，如果当前是我们切到的 203，则尝试 `change2Source(1, 300)` 恢复。

设置切换（`onSettingChanged`）：

- 开：`autoSelectArmed = attached`，调用 `ensureStarted()`；
- 关：`injectionReady=false`、`pcm.stopOutput()`，若当前是 203 则切回 300；
- 之后 `routesMediaPcm()` 为 false，`AndroidMediaSink.writePcm` 自动走回原 AudioTrack 分支
  （`ipodTrackPaused` 复位、重新 prebuffer）。

`PioneerMediaSourceGate` / `PioneerSourceRecoveryPolicy` / `PioneerMediaSourceRecovery` 也都改成
读 `PioneerIpodChannelRuntime.enabledForMedia()` 决定目标源（203 或 300）；
若目标是 203 但注入未就绪，`withSelectedSource` 不切源、保持当前源。

### 4.3 出声（PCM 桥）

1. `AndroidMediaSink.onAudioStarted()`：`format.audioType == "media"` 时调用
   `PioneerIpodChannelRuntime.onMediaAudioStarted(appContext)`（arm + ensureStarted）。
2. `writePcm()` 开头：

   ```kotlin
   if (format.audioType == "media" && PioneerIpodChannelRuntime.routesMediaPcm()) {
       writePcmToIpod(data, offset, length); return
   }
   ```
3. `writePcmToIpod`：首次进入时 pause+flush 原 `AudioTrack`（`ipodTrackPaused=true`，
   只保留它作为焦点/路由记账对象），然后调用 `runtime.writePcm(data, off, len, sampleRate, channels)`。
4. `IpodPcmOutput`：
   - 任意 `(sampleRate, channels)` → 44.1 kHz 立体声（线性插值，单声道复制双声道）；
   - 攒够 `PCM_CHUNK_BYTES = 4800`（= 1200 帧 = 27.2 ms）入队；队列上限 8 块（超限丢最旧）；
   - 写线程以 `O_WRONLY | O_NONBLOCK` 打开 FIFO（无 reader 时不阻塞），
     单块写入 deadline 250 ms，失败则关闭 fd 重开；队列空或 `allowOutput=false` 时清空队列。
   - `allowOutput` = `enabledForMedia && injectionReady && (sourceActive || autoSelectArmed)`。
5. `ipod_combo.js` 中 `Interceptor.replace(AudioRecord::read)`：
   - 读 FIFO（`O_RDONLY | O_NONBLOCK`），读不满时补零并计数 `empty`；
   - `st.paused || !src.on` 时输出静音；
   - 反压：`PcmBuf` 占用 ≥ 14 时等待（最多 400 ms）；
   - 每 1000 次打一行 `read#N got=... empty=... occ=...` 到 `combo.log`。

### 4.4 元数据 / 封面

- App 侧：`CarPlayMediaKeys` 在 nowPlaying / artwork 变化时调用
  `PioneerIpodChannelRuntime.publishNowPlaying(title, artist, album, durationMs, elapsedMs, playing, artwork)`。
  - 签名去重（标题/歌手/专辑/时长/秒级进度/播放态）；
  - 封面转 `RGB_565`，最长边 ≤ 400 px，写 `cover.565`，`coverRev` 自增；
  - 写 `nowplaying.json`（含 `coverRev/coverW/coverH/atMs`）。
- 注入侧：`ipod_combo.js` 每 500 ms 读 `nowplaying.json`，变化时：

  | IpodData 偏移 | 字段 |
  | --- | --- |
  | `+0x1c` / `+0x20` / `+0x24` | album / title / artist（`android::String8::setTo`） |
  | `+0x2c` / `+0x30` | 总曲目数（固定 2）/ 当前索引（0） |
  | `+0x44` | 时长（秒） |
  | `+0x40` | 当前位置（秒，每秒更新） |
  | `+0xc` | 播放状态（1=播放，2=暂停） |
  | artwork 对象 `+0xa2`/`+0xa4`/`+0xb0`/`+0xb8` | 宽 / 高 / 字节数 / 指针 |

  通知：`IpodLibBase::notify(id, 1, val)`：
  `0x20` 歌曲信息、`0x1f` 时长、`9` 位置、`8` 封面、`1` 播放状态。
  封面内存 `artBuf` 是一次 `Memory.alloc(600000)`，后续复用。

### 4.5 媒体控制（方控 / AV 按键）

- 注入侧钩子（`ipod_combo.js`）：
  - `IPODPlayerService::IPODPlayer::trackUpDown(dev, dir)` → `events.log` 写 `TRACK NEXT|PREV`
  - `playPause(dev)` / `pause(dev)` / `play(dev)` → 写 `PAUSED 1|0`，并同步 `IpodData+0xc` 与 notify
  - `IPODPlayerService::active/deActive`、`iPodAudioManager::stopAudioChanel/start` → `srcOn/srcOff`、`SRC ON/OFF`
- App 侧：`IpodEventTailer` 150 ms 轮询 `events.log`（从文件末尾开始），
  `CarPlayMediaKeys.onIpodChannelEvent()` 映射为 `CarPlayMediaButton.NEXT/PREVIOUS/PAUSE/PLAY`，
  在主线程 `expected.sendMediaButton(index, "ipod_channel")`。
- 去重：`send()` 里如果 700 ms 内 `ipod_channel` 已发过同一个 key，其它来源（例如 Android
  MediaSession）的同一按键会被抑制，避免一次按键切两首。
- 备注：`input keyevent 87` 不会触发 `trackUpDown`（需真实方控按键或 AV 页面操作）。

### 4.6 AV 页面拦截

- `ipod_av_guard.js` 在 AV 进程 hook `jp.pioneer.ceam.uibase.publicinc.api.MAPI.forwardTo` 的
  所有 overload：`arguments[0] === "MM_02_07_01"` 时直接返回（不再转发），最多记录 3 次调用栈；
- 同时 hook `jp.pioneer.ceam.MeterService.MeterServiceController.setAudioiPodInfo`（只打日志）；
- 只有 `av_guardReady == true` 时运行时才把 `injectionReady` 置真（允许切 203）。

### 4.7 设置开关

| 位置 | 说明 |
| --- | --- |
| `PioneerIpodChannelSettings` | prefs `pioneer-ipod-channel` / `use_ipod_channel`，默认 **true**；`cached()` 给无 Context 的共享代码用 |
| `DiPlayActivity` | 「凯美瑞 A 导航设置」卡片中、`车辆播放控制` 之后的 toggle；写入后调用 `PioneerIpodChannelRuntime.onSettingChanged()` |
| 字符串 | `settings_camry_ipod_channel` / `_description`（en + zh-rCN） |

## 5. 代码地图

### Pioneer Adapter（`pioneer-adapter/`）

| 文件 | 职责 |
| --- | --- |
| `java/.../pioneer/PioneerIpodChannelSettings.kt` | 设置持久化（默认开）与无 Context 的缓存 |
| `java/.../pioneer/PioneerIpodChannelRuntime.kt` | **核心运行时**：注入保活、一次性切 203、250 ms 源监听、PCM 队列/重采样/FIFO 写、元数据与封面、事件 tailer、`snapshot()` |
| `java/.../pioneer/IpodChannelTask.java` | root 任务：部署资产、注入 4 个脚本、marker/state 管理、`start/valid/guard/status/prepare` |
| `java/.../pioneer/PioneerDebugService.kt` | 新增 debug 命令 `ipod-channel`（start/status/valid/guard/snapshot）、`audio-source` 的 `IPOD` 模式（203）与 `status203`、`bt-callback` / `bt-ports` |
| `java/.../pioneer/PioneerDebugConnections.kt` | 把 `ipod-channel` 归入 bulk lane（120 s deadline，避免 10 s 超时） |
| `java/.../pioneer/PioneerRootSessionHelper.java` | 新增 `IPOD_CHANNEL`（及 iPod 探针期的 `SMM_PROBE`/`SRC_PROBE`/`SPD_PROBE`/`SMM_INJECT`/`SMM_FRIDA`/`SPD_CONNECT`）操作注册 |
| `java/.../pioneer/{SmmProbeTask,SmartPhoneProbeTask,SourceManagerProbeTask,SmmFridaTask,SmmInjectNative,SpdConnectTask,ParcelReflect}.java` | 探针阶段与 SMARTPHONEPlayer / SourceManager / SPD 进程交互的辅助任务（部分仅用于诊断） |
| `assets/ipod/ipod_rebuild.js` | 重建 203 的设备对象/认证/`sourceOnOff` + `TP49 1 2` / `TP50 00 1F` |
| `assets/ipod/ipod_valid203b.js` | `notifySourceEnable(1,1)` + `Source::setMediaStatus(203,3)`（切源前必须 VALID） |
| `assets/ipod/ipod_combo.js` | `AudioRecord::read` 替换（FIFO PCM）+ 元数据/封面 + 播放/暂停/上下曲/active 钩子 |
| `assets/ipod/ipod_av_guard.js` | 打包后的 AV 进程 Java hook（拦截 `MM_02_07_01`） |
| `src/main/hud-filter/ipod-av-guard.src.js` | `ipod_av_guard.js` 的源码（`frida-compile` + `frida-java-bridge`） |
| `src/main/hud-filter/smm-enable-ipod.js` | 探针期脚本（SMM 侧启用 iPod 源），保留作参考 |
| `src/main/cpp/pioneer_inject.c` 等 | 早期 ptrace/直接 dlopen 注入的实验代码（`pioneer_inject` 库）；当前主路径已改 Frida |

### Shared（`shared/`）

| 文件 | 改动 |
| --- | --- |
| `media/AndroidMediaSink.kt` | `onAudioStarted` 通知运行时；`writePcm` 在 203 模式下走 `writePcmToIpod`（FIFO）；原 AudioTrack 保留并 pause；`ipodTrackPaused` 复位逻辑 |
| `vehicle/adapters/pioneer/PioneerAudioRouteAdapter.kt` | `selectMediaSource()` 按设置走 203（runtime）或原 300 |
| `vehicle/adapters/pioneer/PioneerMediaSourceGate.kt` | 目标源动态化（`desiredSource()`）；203 未就绪时不切源；`LegacyWeCarFlowSource = 300` 常量 |
| `vehicle/adapters/pioneer/wireless/PioneerVehicleWireless.kt` | preflight 允许“系统自连、index0、Apple UUID、地址=所选 iPhone”的可回收串口候选（**待定，见 §7.3**） |

### Common（`common/`）

| 文件 | 改动 |
| --- | --- |
| `CarPlayMediaKeys.kt` | attach/detach → runtime；`publishIpodMetadata()`；`onIpodChannelEvent()` → `sendMediaButton`；700 ms 去重 |
| `DiPlayActivity.kt` | 「凯美瑞 A 导航设置」中的 iPod 通道 toggle |
| `PioneerSourceRecoveryPolicy.kt` / `PioneerMediaSourceRecovery.kt` | 媒体源可注入（默认 300，iPod 启用时 203） |
| `res/values*/strings_camry_display.xml` | `settings_camry_ipod_channel` 及描述 |

### 探针模块（`ipod-channel-probe/`，独立 APK）

- 与 DiPlay 同 `applicationId`（`com.gtmc.app.fengyunyx.b819`），**安装会覆盖 DiPlay**；
- `IpodProbeActivity`：自动/手动 A/B/C 测试（A=401+WeCarFlow、B=iPod token、C=切 203）、
  听感确认弹窗与汇总、`ProbeControlReceiver` 的 adb 广播控制；
- `NativeProbe` + `src/main/cpp/ipod_probe_jni.c`：原生查询/切源/iPod token 播放；
- `WifiAdbController`：车机侧开启局域网 ADB（9xxx 端口）；
- `tools/`：探针阶段的 payload 实验（`hijack_*.c` 等）、`FINDINGS-2026-12-21.md`、`PREFLIGHT.md`。
  编译产物 `*.so`、`hostwatch` 与测试音源 `test_audio/` 不入库（见 `ipod-channel-probe/.gitignore`）。

## 6. 运行期文件、日志与调试命令

### 6.1 设备文件

| 路径 | 读写方 | 说明 |
| --- | --- | --- |
| `/data/local/tmp/diplay-ipod/pcm.fifo` | App 写 / combo 读 | 44.1k 立体声 16bit PCM（4800B/块） |
| `/data/local/tmp/diplay-ipod/nowplaying.json` | App 写 / combo 读 | 当前曲目信息 |
| `/data/local/tmp/diplay-ipod/cover.565` | App 写 / combo 读 | RGB565 封面 |
| `/data/local/tmp/diplay-ipod/events.log` | combo 写 / App 读 | `TRACK NEXT/PREV`、`PAUSED 1/0`、`SRC ON/OFF` |
| `/data/local/tmp/diplay-ipod/combo.log` | combo 写 | `read#...`、`meta ...`、`artwork ...`、`AM.start ...` |
| `/data/local/tmp/diplay-ipod/av_guard.log` | av_guard 写（AV 进程 uid=system，**600 → shell 读不到**） | `BLOCKED forwardTo(MM_02_07_01)` 等 |
| `/data/local/tmp/diplay-ipod/{rebuild,valid,combo,av_guard}.ready` | 注入脚本写 | 就绪 marker |
| `/data/local/tmp/diplay-ipod/state.json` | IpodChannelTask 写 | boot / smpPid / avPid / comboReady / avGuardReady |
| `/data/local/tmp/rebuild.log`、`/data/local/tmp/valid203b.log` | 注入脚本写 | 重建/VALID 过程日志 |

### 6.2 调试命令（debug 构建，TCP 8721）

```sh
adb forward tcp:18721 tcp:8721
# 用任意 TCP 客户端发一行 JSON：
{"cmd":"ipod-channel","op":"status"}      # 注入状态（smpPid/avPid/comboReady/avGuardReady）
{"cmd":"ipod-channel","op":"start"}       # 手动触发注入（等价 App 启动时）
{"cmd":"ipod-channel","op":"valid"}       # 重新把 203 置 VALID
{"cmd":"ipod-channel","op":"guard"}       # 重新注入 AV guard
{"cmd":"ipod-channel","op":"snapshot"}    # PioneerIpodChannelRuntime 快照
{"cmd":"audio-source","mode":"STATUS"}    # 返回 source / status203 等
{"cmd":"audio-source","mode":"IPOD"}      # change2Source(1,203)
{"cmd":"bt-callback","mode":"--audit"}    # root 执行 blueforce-callback-repair --audit
{"cmd":"file","name":"logs/diplay.log"}   # 拉 diplay.log
```

（`ipod-channel` 走 bulk lane，最长 120s；`file` 单次最多 512KB。）

## 7. 当前进展（2026-12-26）

### 7.1 已在真机验证（固件 1.000152，SMARTPHONEPlayer pid 9192 / AV pid 1143）

| 项目 | 结果 | 证据 |
| --- | --- | --- |
| Frida 17 注入 | ✅ | 四个 marker 全生成；`rebuild.log`：`sourceOnOff(1,true,0)=1`、`sent TP49 1 2`、`sent TP50 00 1F` |
| 203 → VALID | ✅ | `valid203b.log`：`setMediaStatus id=203 st=3`；`audio-source` 返回 `status203:3` |
| 切 203 | ✅ | `getCurSource(1)=203`，runtime 快照 `source=203 sourceActive=true` |
| AV guard 注入 | ✅ | `av_guard.ready` 生成（Java bridge 在 AV 进程可用） |
| 音频输出对象 | ✅ | `dumpsys media.audio_flinger`：client 9192 的 AudioTrack **active=yes**，44100Hz、pcm16、立体声、FRONT；Stream 11 音量 1 dB |
| FIFO PCM 消费 | ✅ | 20 s 喂入 `weiyi_full.pcm`：`read#9000→#10000` 之间 458 次读满 4800B（≈2.2MB≈12.5s 音频），`#13000→#14000` 再 496 次 |
| 元数据/封面 | ✅ | `combo.log`：`meta title="唯一" artist="G.E.M. 邓紫棋" dur=269 playing=true`、`artwork rev=2 n=294912 384x384` |
| 切 203 后前台 | ✅（初步） | 切 203 后前台仍是 `CarPlayHostActivity`，未见 AV 页抢占（但 20:53:01 SysviewApp 有 `onTransViewEnd MM_02_07_01` 日志，需继续确认） |

### 7.2 尚未验证 / 待完成

1. **真 CarPlay 会话下的听感**（用《唯一》/《天空没有极限》完整歌曲）——目前只验证了 FIFO 数据被消费、AudioTrack active，还没有“用户确认听到”。
2. 方控上一曲/下一曲/暂停恢复、AV 页内按键 → `events.log` → CarPlay 媒体键。
3. 源被动切走 / 切回（`sourceActive` 变化、PCM 暂停/恢复）。
4. 关闭 iPod 设置后回 300 的完整回归（原 AudioTrack 是否无缝恢复）。
5. `av_guard.log` 可读性（当前 AV 进程建的文件 600，需在 `IpodChannelTask.prepare()` 预建 0666），
   以及 `DiagnosticRedactor` 会丢弃含 `\n` 的多行日志（audit 文本进不了 diplay.log）。
6. 车机重启后整套注入是否自动重建（当前依赖 runtime 的 `ensureStarted()` 与 root helper 重新启动）。
7. 音源切 203 时是否还会把 `MM_02_07_01` 转成真实 View 切换（需要进一步确认 guard 的拦截生效范围）。

### 7.3 未解决的卡点：无线 CarPlay 连接（`unconfirmed owner`）

**现象**（attempt 1 → 15 循环失败）：

```
WIRELESS_MODULE module=BLUETOOTH state=failed
  IllegalStateException: Vehicle serial port is already in use by an unconfirmed owner
  @ PioneerVehicleWireless.preflight(PioneerVehicleWireless.kt:63)
```

**当时车机与 iPhone 的蓝牙（HFP/A2DP）是正常的**，卡在车机蓝牙的 **Apple iAP2 串口**。

**证据**：

- root audit：`port0=1,0,1,24:2A:EA:24:4F:40,00000000DECAFADEDECADEAFDECACAFE,0`
  → index0、connected=1、lowerStatus=0、地址=所选 iPhone（`diplay.xml` 的 `phone_address`）、UUID=Apple 候选；
- `shared_prefs/pioneer-wireless-serial-lease.xml` 只剩 `boot`（没有 `phone`）→
  `ownsPreviousPort()==false`；
- 20:37 成功连接的日志：`为所选 iPhone 启用 Apple 串口：原配置=3 请求配置=131`，handoff 时
  `Binder 回复 code=135 values=[0]` 并 `remove("phone")`；
- 20:48:51 会话进行中执行 `adb install -r` 硬杀进程（日志在 video stats 处中断）；
- 之后端口被系统/手机侧重新连上；`binder.stopCandidate()`（Binder code 135）返回 `[-109]`
  （该接口只对“本次成功受理、此前空闲的候选连接”有效）。

**已尝试**：

- 放宽 `PioneerVehicleWireless.preflight`（允许上述 Apple 候选进入 `prepareBaseline`）→ 通过 gate，
  但随后在 `check(binder.stopCandidate() == listOf(0))` 处失败：`目标残留串口断开未受理`（-109）→
  `Pioneer serial release unconfirmed`；
- 用 `adb shell reboot` 重启车机以复位串口状态（重启后 7 分钟内 adb 未恢复，后续需重新连接）。

**待定方向**：

1. 在 handoff 完成后恢复手机 setting profile 的 `0x80` 位（恢复 e5d8ac315 被关掉的 profile 回滚），
   避免系统/手机自动重连 Apple SPP；
2. 或找到不清 `0x80` 也能断开“系统自连 Apple 串口”的路径（如通过 133/135 组合、临时关闭/重开蓝牙）；
3. 测试纪律：会话进行中不要直接 `adb install -r`（先停会话或加安装前清理钩子）。

## 8. 复现与验证步骤（简版）

```sh
# 1) 构建 & 安装（debug）
./gradlew :mobile:assembleDebug --offline
adb install -r mobile/build/outputs/apk/debug/mobile-debug.apk

# 2) 打开 DiPlay（会进入 CarPlayHostActivity），确认设置中 iPod 通道开关为「开」

# 3) 验证注入（adb forward 后发调试命令）
adb forward tcp:18721 tcp:8721
python3 - <<'PY'
import socket
s=socket.create_connection(('127.0.0.1',18721), timeout=60)
s.sendall(b'{"cmd":"ipod-channel","op":"status"}\n')
print(s.recv(65536).decode())
PY

# 4) 设备侧日志
adb shell 'tail -20 /data/local/tmp/diplay-ipod/combo.log'
adb shell 'tail -20 /data/local/tmp/diplay-ipod/events.log'   # 可能有权限问题，见 §7.2
adb shell 'tail -5  /data/local/tmp/rebuild.log'

# 5) 探针 APK（会覆盖 DiPlay，测完要重装 DiPlay）
./gradlew :ipod-channel-probe:assembleDebug
adb install -r ipod-channel-probe/build/outputs/apk/debug/ipod-channel-probe-debug.apk
adb shell am start -n com.gtmc.app.fengyunyx.b819/com.shilapi.xcertplay.ipodprobe.IpodProbeActivity --ez auto false
```

## 9. 风险与注意事项

- **注入依赖 root helper（PioneerRootSession）**，App 每次冷启动/新 CarPlay 会话需重做（由
  `PioneerIpodChannelRuntime.ensureStarted()` 触发），不会开机常驻。
- **Frida 17 无 Java bridge**：`ipod_av_guard.js` 必须用 `frida-compile` 打包 `frida-java-bridge`；
  改源码后需重新打包（`ipod-av-guard.src.js` 文件头有命令）。
- **切勿在 CarPlay 会话进行中 `adb install -r`**（硬杀进程会把蓝牙串口/注入状态留在半路）；
  重装前先断开会话或用 `ipod-channel` 等调试命令确认状态。
- `ipod_combo.js` 的 4800B 读块与 PcmBuf 占用（HIGH=14）节流是音质/速度正常的关键；
  重采样（任意采样率 → 44.1k）已在 App 侧完成，FIFO 端固定 44.1k 立体声 16bit。
- `av_guard` 必须先于 203 切换就绪（`injectionReady` 要求 `avGuardReady`），否则会拉起 AV 页面。
- 诊断 redactor 会丢弃含换行/敏感词的日志（`DiagnosticRedactor.neverExported`），
  多行 audit 输出不会进 `diplay.log`。
- 机器判定的前提：`PioneerUsbPolicy.matchesDevice()`（`tamago_3T_uart`）与 `CamryAdaptation.enabled()`；
  非凯美瑞设备上所有 iPod 通道逻辑均不生效。
