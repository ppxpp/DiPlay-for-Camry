# 下次上车实测验证清单

- 分支：`alpha/0.7.0`（0.7.0 预发布分支，后续测试都在此分支）
- 基线：`origin/alpha/0.7.0`（`3027f6a50`，`build(release): 版本号升级到 0.7.0`）
- 已包含：PR #76（`07b8a11b3`）、PR #77（`243b9b5bf`）、alpha/beta 预发布渠道（`b52cad09f`）、0.7.0 版本号，以及 6 个修复提交：
  - `cd9a3c170` 启动门禁、断线重连与会话恢复（`reconnectAfterLoss`、重连退避/上限、`adopt` 限次、开机连接模式）
  - `13f1a9ba1` 有线启动：NCM 链路 18s 仍未打开时重发启动请求
  - `73fcf32aa` 音频：恢复无线短缓冲档位、USB 默认 100ms、仪表媒体瞬时失败指数退避重试
  - `000237913` HUD：首个导航输出被拒按 120ms×25 重试，filter ready 立即刷新
  - `f380c7279` 播放：Freescale no-reorder 回退只作用于当前会话
  - `556fad919` AirPlay：NTP 接收失败后退避 250ms，不再空转
- 日期：2026-12-28
- 范围：连接速度优化、设备切换、USB 拔出切无线、方向盘 `key_manager` 直连（切歌/电话/Siri/播放暂停/提示音）、仪表歌曲显示 + 0152 补丁 + 音源图标、HUD 导航、桌面卡片状态/导航目的地/距离精度、AP 断开与 CarPlay 断开走 reconnectAfterLoss 重连、蓝牙重连修复、音频缓冲档位、启动门禁对齐。

> 本轮已修复并合入：H1 拔线自动重连、H2 并行 bootstrap latch 释放、M1 会话闸门复位、M2 手动断开保护、M3 开机标识 boot_id、M7/L1 死代码清理、L2 取消回滚、L4 开机探测原子标志、L5 写盘 apply、L7 BT 早失败短路；方向盘 onWheelKey 必填 / downTime<=0 不去重 / 注册二次校验 / 计数按会话 / stale 日志；HUD 无 type 帧字段合并；桌面卡片与导航距离显示；AP/蓝牙断开走 reconnectAfterLoss 重连及 CarPlay 启动后蓝牙重连修复。
>
> 本次（`556fad919` 起）新增修复：断线重连统一走 `reconnectAfterLoss`（session/AP/transport 丢失不再直接回桌面）、通用重连退避上限 12 次、后台会话 adopt 上限 60 次×500ms；开机自动连接遵循已保存的默认连接模式、开机 Intent/root 预热对齐、首次无线会话后不再自动开启开机自启；有线 18s 未开链路重发启动请求；无线音乐缓冲档位 100/150/200/300/500/1000、USB 默认 100ms；仪表媒体瞬时失败指数退避重试；HUD 首次输出重试；Freescale no-reorder 回退按会话；NTP 接收退避。
>
> 仍需实车/参考确认或决策的项已在下文标注 ⚠️。root card-logo 注入当前由 `PioneerCardLogoHelper` 的 `RUNTIME_COMPATIBILITY_VERIFIED=false` 主动禁用，本轮以桌面卡片广播 UI 为验收对象，不以 root logo 注入为通过条件。

## 本次测试约束（2026-12-28）

- **自动测试不测手动连接**：需要人手动点「连接」/「断开」、选择或切换手机、切换连接模式（无线/有线）、手动拨打电话/Siri、手动物理插拔 USB、手动按键或改设置等场景一律跳过，在清单中标记 `跳过（自动测试不测）`，不计为失败；可通过 ADB、页面控件或自动脚本触发且无需人工干预的项目仍执行。
- **自动测试不测需要车机重启的场景**：重启车机、重新开机、重启 DiPlay/应用/进程、包替换/重装后恢复等一律跳过（D1–D4、D6–D9、I9 等）；自动测试只在当前会话内进行，A1 仅记录当前会话首次自动连接，不额外重启应用或车机。
- **需要测试人观察反馈时使用页面弹窗**：
  - 由车机页面弹出询问，不在终端临时口头询问；
  - 按钮必须容易点击：单按钮高度不少于 `56dp`，整行按钮或宽度不少于 `160dp`，按钮间距充足，不使用小复选框或精细控件；
  - 每个问题提供足够场景备选：至少包含 `正常/符合预期`、`异常/不符合预期`、`未观察到`、`不确定/跳过`，并按场景补充典型异常选项（如 `显示错误`、`无显示/黑屏`、`卡顿/延迟`、`闪退/崩溃`、`仅部分显示` 等）；
  - 不要求输入文字，不弹出输入法；选择结果写入测试记录并尽量附对应日志片段。

## 实测准备

### 已准备的测试 APK

- APK：`mobile/build/outputs/apk/debug/mobile-debug.apk`
- 包名：`com.gtmc.app.fengyunyx.b819`
- 版本：`versionCode=7009000`，`versionName=DiPlay凯美瑞A导航适配版_0.7.0`
- APK SHA-256：`b188b770bde2e138bbb807cae365a67e9febd46513ee3d25cf3124fb86ee929f`（本地 debug 构建自 `3027f6a50`）
  - 本地 debug 构建 `updateChannel=beta`；CI 每日预发布（`.github/workflows/prerelease-daily.yml`）出的 alpha 包为 `DiPlay凯美瑞A导航适配版_0.7.0-alpha.NN`、`updateChannel=alpha`（版本号序列由 CI 递增）
- 签名证书：`CN=CarPlay Local, OU=Dev, O=Local, L=Local, ST=Local, C=CN`
- 签名证书 SHA-256：`bd533a880399f5bf12cd72dcca6714bb634f92ada3dc6ba00492ced71020d7c6`
- APK 已内置：`assets/offline-mfi/identity.pk8`、`assets/offline-mfi/certificate.p7b`、HUD injector/host 与 `pioneer-card-logo.js`。

### 连接车机与安装

```sh
cd <仓库工作区>/DiPlay-070
adb devices -l                         # 确认车机 serial；有多个设备时后续命令都加 -s <serial>
adb install -r mobile/build/outputs/apk/debug/mobile-debug.apk
adb shell dumpsys package com.gtmc.app.fengyunyx.b819 | rg 'versionName|versionCode'
```

- 测试包使用工作区 `.signing` 签名（`CN=CarPlay Local...`）。仓库根 `diplay-signing.cer` 是另一张证书（`CN=DiPlay Local`，SHA-256 `68:06:F8:A4:22:E8:E9:2C:AC:A5:E9:AD:74:BC:2C:CB:50:69:C8:9F:3B:40:DE:BA:A2:11:48:8C:6E:7C:99:AD`）；若车机现有安装不是本测试包的同一签名，`install -r` 会失败，必须先确认签名，或卸载旧包后重装（会丢失应用数据和配对记录）。
- 先确认 `adb devices -l` 中选中的是车机 serial，不要误装到当前连接的其他手机/测试设备。
- 安装后确认包名、版本号和签名符合上面的记录。

### 日志与记录

- 开启 DiPlay 诊断日志（如果当前构建提供该开关）。
- 车机上电/连接前先清空日志：

```sh
adb logcat -c
adb logcat -v threadtime \
  DiPlay-Vehicle:V DiPlay-MeterSong:V DiPlay-Pioneer-Navi:V \
  PioneerBeep:V DiPlayBootPhone:V DiPlayPhoneWake:V \
  DiPlay-PioneerCard:V DiPlay-CardLogo:V DiPlayAutoConnect:V \
  DiPlay-HudFilter:V meterpatch:V *:S
```

- `python3 pioneer-adapter/tools/diplay_debug.py --adb status` 查看 `steeringWheel`（policy/state/commands/error）。
- 全程停车状态逐项操作；记录每项 **通过 / 失败 / 现象**。临时记录放在 `agent_docs/temporary/`，不要写进 README 或提交到仓库。
- 建议同时录屏或拍摄仪表/桌面卡片；失败项保留日志时间点和关键日志片段。

## A. 连接速度 / 并行 bootstrap

> 自动测试：A1 记录当前会话首次自动连接；A2（制造 AP 启动失败）、A3（中途取消连接）需手动干预，标 `跳过（自动测试不测）`。

| # | 操作 | 预期 |
|---|---|---|
| A1 | 冷启动首次进 CarPlay（仅记录当前会话，不额外重启应用） | 一次成功出画面，无需退回重进；记录连接到出画面耗时 |
| A2 | 制造 AP 启动失败（先占用热点/关 Wi-Fi 再连） | BT 线程不卡 ~150s，快速报错并可重试（H2/L7） |
| A3 | 连接中途取消/退出 | 无残留线程长占用，下次连接正常 |

## B. USB 拔出 → 无线重连（H1 重点）

> 自动测试跳过：B1–B5 需要有线连接 / 人工插拔 USB，标 `跳过（自动测试不测）`，待后续人工场景补测。

| # | 操作 | 预期 |
|---|---|---|
| B1 | 有线投屏中直接拔 USB | ~0.8s 后落首页并**自动**无线重连出 CarPlay（不用手点）；log 见 `page=home` 后跟随 `usb_detach_auto` |
| B2 | 拔线后 0.8s 内重新插回 | 保持有线，不切无线 |
| B3 | 仅充电（未投屏）的 iPhone 拔线 | 不触发切无线（M1） |
| B4 | 会话已结束很久后拔线 | 不触发切无线（M1） |
| B5 | 有线连接时 iPhone 超过 18s 仍未打开 NCM 链路 | 18s 后自动重发一次启动请求（不用等 60s watchdog，也无需手点重试）；日志见重发记录 |

## C. 手动断开保护（M2）

> 自动测试跳过：C1–C3 需手动断开（页面/设置）并拔线，标 `跳过（自动测试不测）`。

| # | 操作 | 预期 |
|---|---|---|
| C1 | 首页点“断开”后 60s 内拔线 | 不自动切无线 |
| C2 | 设置里“断开”后 60s 内拔线 | 不自动切无线 |
| C3 | 断开 60s 后再拔线 | 按自动连接设置正常处理 |

## D. 开机选手机 / 设备切换

> 自动测试跳过：D1–D9 需要开机/重启车机或手动切换手机/连接模式，标 `跳过（自动测试不测）`。

| # | 操作 | 预期 |
|---|---|---|
| D1 | 只带手机 A 上车开机 | 自动连 A |
| D2 | 只带手机 B 上车开机 | 自动连 B |
| D3 ⚠️ | 两部手机同时在车内开机 | 观察是否弹选择框/是否误连另一部（M4 settling 单向问题） |
| D4 ⚠️ | 车内有已配对的安卓手机/耳机 | 开机选机不把它们当 iPhone（M5 过滤） |
| D5 | 设置主动切换到另一部 iPhone | 切换成功；中途取消无异常回滚 IPC 干扰下次连接（L2） |
| D6 | 重启车机后再开机 | “本次在场”集合重新计算，不把上次开机的手机误判在场（M3） |
| D7 | 开机自动连接模式 | 遵循「默认连接模式」保存值（无线/有线），`boot_auto` 不再强制无线 |
| D8 | 开机启动 Intent / AP 预热 | 启动 Intent 为 `MAIN/LAUNCHER`；Pioneer 用 `REORDER_TO_FRONT`；`SURFACE_SETTLE_MILLIS` 300ms；AP 预热前先起 `PioneerRootSession`（日志 `CAMRY_WIRELESS phase=BOOT_GATE_OPENED`） |
| D9 | 首次无线会话之后 | 不再自动把「开机自启」置为开启（`auto_start_after_first_wireless_session` 不再写入） |

## E. 方向盘按键（key_manager 直连）

> 自动测试跳过：E1–E11、E13 需实体按键/电话/Siri；E12 可仅通过日志/ADB 检查状态。

| # | 操作 | 预期 |
|---|---|---|
| E1 | 下一曲/上一曲短按 | 各切一首 |
| E2 | 快速连按两次 | 切两首 |
| E3 | 长按 / 松开 | 不连发、不重复 |
| E4 | 播放/暂停键 | 切换播放状态一次 |
| E5 | 媒体动作 1/2（若原车有） | 分别显式播放 / 暂停 |
| E6 ⚠️ | 电话键：来电短按 / 长按 | 接听 / 拒接；**确认方向与预期一致**（参考提示可能相反） |
| E7 | 通话中按电话键 | 挂断 |
| E8 | 无通话时按电话键 | 行为符合预期 |
| E9 | Siri 键短按 / 长按 / 松开 | 短按唤起 Siri；长按/松开不重复 |
| E10 | 提示音 | 短按档/长按档正确；`VoicePlaybackService` 缺失时按键仍有效（`PioneerBeep` warning） |
| E11 | 断开 CarPlay 后按上述键 | 交还原车，不误触发；重连后旧按键不作用于新会话 |
| E12 | 观察 `steeringWheel.state` | `registered`；若 `failed` 应 250ms 自动重试恢复（无需重连） |
| E13 | 开启方向盘缩放/摇杆/自定义 Siri/播放键 | 这些功能优先，不被直连路由抢占 |
| E14 | 逐个关闭「方向盘按键」中的开关后按对应键 | 仅该键交还原车；其余按键不受影响；重新开启后立即恢复 |

## F. 仪表歌曲 / 0152 补丁 / 音源图标

> F4 为人工按键决策项，自动测试跳过；F1–F3 如无法自动触发播放或设置切换，则标 `跳过（自动测试不测）`。

| # | 操作 | 预期 |
|---|---|---|
| F1 | 播放音乐 | CarPlay 歌曲信息开 + 一直显示关：按 0.6.x CEAM 文本写入，变化时发送且不自动清除；CarPlay 歌曲信息开 + 一直显示开：走 ToyotaMeterSong 常显策略（不自动清除，每 2.5s 定时刷新）；CarPlay 歌曲信息关：两路均停止，一直显示也跟随关闭 |
| F2 | 0152 补丁开/关 | 行为符合预期；失败重试/放弃逻辑正常（`DiPlay-MeterSong`/`meterpatch`） |
| F3 | 音源图标选择 none/iqt/ipod/music | 切换后图标正确 |
| F4 ⚠️ | 方控按键触发歌曲显示/切换常显 | **决策项**：`togglePersist` 目前未接线；原 5 秒窗口及 `keyShow/showNow` 已删除 |
| F5 | 仪表歌曲发送瞬时失败后恢复 | 0.6.x 模式：CEAM sink 按 1s→2s→4s…≤60s 退避重试（`Vehicle: CEAM song text accepted=…` / `CEAM instrument unavailable …`）；ToyotaMeterSong 常显模式：失败后 250ms 快重试最多 5 次（`DiPlay-MeterSong`）。恢复后继续显示 |
| F6 | `MeterServer` / CEAM 永久不可用 | 不影响其它功能；CEAM 缺类/方法时立即停用并只记录一次；MeterServer 缺失只警告一次，服务恢复后仍可继续显示 |

## G. HUD 导航

| # | 操作 | 预期 |
|---|---|---|
| G1 ⚠️ | 引导模式 TBT / ARROWGUIDE 切换 | 仪表显示正确；**确认 ARROWGUIDE 常量存在、不报错** |
| G2 | 距离档位含 2000/2800 | 设置生效 |
| G3 ⚠️ | 转弯/复杂路口/直行 | 提前量与图标正确；**核对方向 int 码与原车图标一致**（左/右/掉头/环岛出口编号/左舵右舵） |
| G4 | 角度/路口信息（0x5202 TLV 9/11） | 环岛出口、匝道方向显示正确 |
| G5 | 导航结束/退出 | 仪表正确清屏，不残留 |
| G6 | 首个导航输出被拒 / HUD 未就绪 | 120ms 间隔重试最多 25 次（≈3s）；`HUD_STATUS` ready 反馈后立即重刷（`DiPlay-Pioneer-Navi` / `DiPlay-HudFilter` 日志可见） |

## H. 稳定性 / 回归

> 自动测试跳过：H1 如需人工来电/切歌、H4 参考 APK 对照；H2/H3 视环境自动执行。

| # | 操作 | 预期 |
|---|---|---|
| H1 | 长时间播放 + 导航 + 来电交替 | 无崩溃/ANR，音频路由正确 |
| H2 | 反复断连/重连、退后台/回前台 | 方控/仪表/HUD 状态正确恢复 |
| H3 | 非先锋车型（如 BYD）回归 | 本次先锋改动不影响其原有方控/仪表逻辑 |
| H4 ⚠️ | 对照参考 APK：M6（apModeReady/OEM policy 落盘）、M8（轮询提速） | 重启后 AP 频段/模式保持；连接耗时/失败率不劣化 |
| H5 | 视频解码异常后重连 | 仅当前会话关闭 Freescale no-reorder 对比，下一个会话重新尝试；不出现跨会话残留 override |
| H6 | NTP 接收错误（网络抖动） | 失败后 250ms 退避再继续接收，不再空转（无 CPU 飙升 / 高频日志刷屏） |

## I. 桌面卡片 / 断线重连 / 蓝牙重连（PR #77 重点）

> 自动测试：I6–I8 如必须手动触发或干预，标 `跳过（自动测试不测）`；可由日志、ADB 或自动广播触发时继续执行。
> 自动测试跳过：I7 手动切换手机蓝牙/手动点“连接手机”（手动连接）；I9 中“开机/包替换后”步骤（重启/重装类，仅检查当前运行状态与 Usage Access 行为）。

| # | 操作 | 预期 |
|---|---|---|
| I1 | CarPlay 连接成功后回到车机桌面 | Pioneer 桌面卡片显示 `CarPlay 已连接`；表情/祝福语正常，不遮挡或误触桌面 |
| I2 | 断开 CarPlay 后回到桌面 | 卡片显示 `CarPlay 未连接`；不要显示上一会话残留的目的地或导航状态 |
| I3 | 在 CarPlay 导航中返回桌面 | 卡片显示 `距目的地 ...`；退出导航或没有路线时显示 `目的地：暂无导航` / `剩余距离待更新`；导航变化后卡片能刷新 |
| I4 | 卡面距离精度 | <1km 显示米并四舍五入到 10m（995~999m 显示 `1000 m`）；≥1km 保留一位小数（`1.0 km`、`9.9 km`、`12.3 km`、`10.0 km`），10km 以上不再取整 |
| I5 | 断开 CarPlay（Pioneer USB/音频会话结束或 transport error） | 自动走 `reconnectAfterLoss` 重建连接；只有用户主动断开/退出才回桌面；旧 CarPlay 状态和任务不残留 |
| I6 | 无线 Pioneer AP 断开（`AP_STA_CONNECT_CHANGED`，或站数归零） | 两次 `AP_STATION_COUNT=0` 确认后走 `reconnectAfterLoss`；Android 13+ 接收器正常收到广播且不崩溃；日志可核对 `AP has no associated stations` |
| I7 | CarPlay 已启动后再连接手机蓝牙 / 切换手机蓝牙 | 不应误跳转到 CarPlayHostActivity 或导致 CarPlay 无法连接；必要时手动点“连接手机”应使用当前车机蓝牙连接的 iPhone，并给出正确失败提示 |
| I8 | Pioneer 串口启动返回 `-104` | 自动清理串口、重新确认目标 profile、重新注册并重试；最终成功或给出明确错误，不应卡死；日志可见 `Pioneer serial startCandidate result=[-104]` |
| I9 | 开机/包替换后进入桌面，再进 DiPlay 返回桌面 | `PioneerCardStartupService` 正常启动；授予 Usage Access 时返回桌面触发一次卡片刷新（1.5s 防抖）；无权限时记录 `DiPlay-PioneerCard: Desktop detection requires usage access` 且不崩溃 |
| I10 ⚠️ | 反复返回桌面 / 锁屏 / 切换应用 / 导航刷新 | 卡片刷新不刷屏、不卡顿；观察 `NavigationWidgetUpdater` 启动窗口后的刷新频率（由 `CarPlayGlance` 变化触发） |
| I11 | 断线重连退避与上限 | 重连延迟 2s×2^n（上限 30s）；通用重连最多 12 次，耗尽后停止并显示 Retry；日志 `retrying in <ms>` / `generic reconnect budget exhausted` |
| I12 | 后台会话被前台 Activity 接管 | 最多 60 次 × 500ms（30s）重试 adopt；成功继续，超时日志 `adopt background session gave up after 60 retries` |
| I13 | 仅关闭「显示表情和祝福语」，保留「显示 CarPlay 状态」 | 丰云悦享卡片不再更新表情/祝福语；CarPlay 状态、目的地和距离仍正常；重新开启后恢复 |
| I14 | 仅关闭「显示 CarPlay 状态」，保留「显示表情和祝福语」 | 丰云悦享卡片不再更新 CarPlay 状态/目的地/距离；表情/祝福语仍正常；重新开启后恢复 |
| I15 | 两项都关闭 | `PioneerCardStartupService` 不启动/停止；不再有 `send.score`/`send.message` 广播；重新开启任一项后服务恢复并刷新卡片 |

## J. 音频缓冲 / 播放（本次新增）

| # | 操作 | 预期 |
|---|---|---|
| J1 | 设置 → 声音 → 音乐缓冲（无线） | 档位为 100/150/200/300/500/1000 ms（默认仍 300）；切档后保存并在下次连接生效 |
| J2 | 首次用 USB 有线（未手动改过音乐缓冲） | 音乐缓冲（USB）初始化为 100ms（`WIRED_DEFAULT_MILLIS`），不再继承无线 300ms |
| J3 | 短缓冲档（100/150/200）实播 | 低延迟生效；弱 Wi-Fi 下可能更易 underrun，记录现象即可（与 0.6.6 行为一致） |

## 实测后需反馈的现象

- E6 电话接听/挂断方向相反。
- G1 ARROWGUIDE 报错 / G3 图标错位。
- D3/D4 双手机选机异常、把非 iPhone 当 iPhone。
- I1~I4 卡片文本、目的地或距离显示不刷新/错误，附桌面截图和 `DiPlay-PioneerCard` / `DiPlayAutoConnect` 日志。
- I5/I6 断开后未走 `reconnectAfterLoss`、旧会话残留、AP 广播未触发或 `AP_STATION_COUNT` 探测异常。
- I7 蓝牙重连后 CarPlay 仍无法连接、误跳转或没有失败提示。
- I8 `-104` 重试仍未成功或出现串口状态机异常。
- G6 HUD 首次输出重试无效 / 一直不刷新。
- I11 重连退避/上限异常（无限重连、过早放弃、无 Retry 按钮）。
- I12 后台会话 adopt 超时（30s）仍未接管。
- J1/J2 缓冲档位缺失或默认值不对；F5 仪表歌曲失败后不恢复；H5/H6 出现跨会话残留或空转。
- 其它任何失败项：附对应 logcat 片段和复现步骤，便于按参考逻辑精修。

## 本轮刻意未改（需参考 / 实车 / 决策）

- M4 开机 settling 单向等待；M5 开机 iPhone 过滤；M6 `apModeReady`/`persistOemMode` 语义；M8 轮询频率压力；M9 proof 复用稳定窗口。
- L6 瞬态 USB 重枚举触发预热；L8 `validateReadyLight` 放弃射频校验；L3 “就绪”超时口径统一（纯整理，可选）。
- 方向盘共享单线程 `registrationWorker` 的头阻塞（依赖原车 Binder 行为）。
- HUD 方向 int 码 / `METER_GUIDE_STATE_ARROWGUIDE` 常量（无 SDK stub，需实车）。
- 仪表 `onNowPlaying` 在 IAP2 帧线程持锁做同步 Binder（B2，继承设计，可考虑隔离到专用 worker）。
- 仪表 `togglePersist` 死代码（F4 决策项）。
- root card-logo 注入当前受 `RUNTIME_COMPATIBILITY_VERIFIED=false` 保护，未作为本轮实测通过项。
