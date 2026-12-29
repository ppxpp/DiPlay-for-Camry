# 先锋方向盘按键输入

适用：已识别并开启先锋适配（凯美瑞适配）的车机。CarPlay 会话连接后，DiPlay 注册先锋系统 `key_manager` 按键服务并接管方向盘的电话、Siri、播放控制和上下曲按键；`WheelKeyService`（如已启用无障碍服务）收到同样的键码时也进入同一个分发器，避免双触发。爱趣听 companion 的媒体控制转发在先锋路径下停用。

## 按键映射

| 功能 | 键码 | 触发条件 | CarPlay 动作 | 提示音档位 |
|---|---|---|---|---|
| 电话 | `561` | 仅 ACTION_UP；按住 `<500ms` / `≥500ms` | `answerCall()` / `endCall()` | 4 / 5 |
| Siri | `231`、`570` | DOWN 且 `repeatCount == 0` | `requestSiri()` | 4 |
| 下一曲 | `87`、`554` | DOWN 且 `repeatCount == 0` | NEXT（4） | 4 |
| 上一曲 | `88`、`555` | DOWN 且 `repeatCount == 0` | PREVIOUS（5） | 5 |
| 播放/暂停 | `85`、`79`、`567` | DOWN 且 `repeatCount == 0` | PLAY_PAUSE（3） | 4 |
| 媒体动作 1 | `126` | DOWN 且 `repeatCount == 0` | PLAY（1） | 4 |
| 媒体动作 2 | `127` | DOWN 且 `repeatCount == 0` | PAUSE（2） | 4 |

- 电话键：DOWN 吞掉，不执行；只在 UP 时按 `eventTime - downTime` 计算按住时长，`<500ms` 走接听，`≥500ms` 走挂断。重复 DOWN 不重复触发。
- 其它键：只有 DOWN 且 `repeatCount == 0` 才执行；repeat 和 UP 不重复发送。
- 同一物理按下如果同时从 `key_manager` 和无障碍两个入口到达（相同 `downTime`），只执行一次。
- 只有当前 CarPlay 会话有效时才处理；无会话或旧会话的事件不发送。
- 如果 `WheelKeyService` 的摇杆/按键学习/自定义 Siri 或播放键重映射正在使用同一按键，优先保留 `WheelKeyService` 的原有行为。

## 设置开关

设置 → 凯美瑞 → 凯美瑞 A 导航设置 → **方向盘按键** 为每个通过 `key_manager` 监听的按键提供独立开关（默认全部开启）：

| 开关 | key_manager 键码 | 键码常量 |
|---|---|---|
| 方向盘上一曲键 | `555` | `KEYCODE_EXTEND_WIRED_DOWN` |
| 方向盘下一曲键 | `554` | `KEYCODE_EXTEND_WIRED_UP` |
| 方向盘 Mode 键（映射为播放/暂停） | `567` | `KEYCODE_EXTEND_WIRED_MODE` |
| 方向盘电话键 | `561` | `KEYCODE_EXTEND_WIRED_PHONE` |
| 方向盘语音键 | `570` | `KEYCODE_EXTEND_WIRED_VR` |

PhoneWindowManager 会把 HOME/BACK/MENU 以及 `284..999` 的键码转给 `key_manager`；方向盘用到的这五个键码都在 `284..999` 内，所以上表是实际经 `key_manager` 到达的方控键。`87/88/85/79/126/127/231` 等标准键码不在 key_manager 路径上，但同一功能的开关也会拦截这些路由别名，避免关闭后的按键从无障碍入口继续生效。关闭某个开关后，该键由 DiPlay 返回未消费，交还原车处理；修改立即生效，无需重新连接 CarPlay。

## 链路

```text
key_manager 回调 ─┐
                   ├→ PioneerWheelKeys → CarPlayController（按会话校验） → iPhone
WheelKeyService ──┘
```

`PioneerDirectSteering` 负责按 CarPlay 会话注册/注销 `key_manager`（注册事务 1、注册参数 5、注销事务 2；监听接口 `jp.pioneer.ceam.KeyManager.IKeyManagerListener`），并把原始 `KeyEvent` 交给 `PioneerWheelKeys`。如果注册时 `key_manager` 尚未就绪、注册失败或服务死亡，会在当前 CarPlay 会话内每 250ms 重试，直到注册成功、会话切换或关闭；避免首次进 CarPlay 方控失效后必须重连才恢复。分发到 `CarPlayController` 的接口都带会话校验：

- `sendMediaButton(index, "vehicle_key_manager", expectedSession)`
- `requestSiri(expectedSession)`
- `answerCall(expectedSession)` / `endCall(expectedSession)`

参考实现 v72 在启动页、无障碍服务连接/轮询、会话服务和 CarPlay 界面创建等多处调用全局 `ensure()` 来兜底注册；本实现按 CarPlay 会话注册并在会话内重试，因此不需要这些全局落点，也不会在没有 CarPlay 会话时抢按键。

## 提示音

`PioneerBeepClient` 反射 `ServiceManager.checkService("VoicePlaybackService")`，使用 descriptor `voiceplaybackservice` 和 `transact(27)`：

- `play(4)` → 类型 2（短按电话、Siri、播放/暂停、媒体动作 1/2、下一曲）
- `play(5)` → 类型 1（长按电话挂断、上一曲）

提示音在后台线程发送，服务不可用或事务失败只记录 warning，不影响按键动作本身。

## 与爱趣听 companion 的关系

- 先锋路径下，爱趣听 companion Binder code 1/2 的 PLAY、PAUSE、NEXT、PREVIOUS 一律只确认收到，不再转发给手机，也不再回退到旧控制链路；旧转发代码仍保留在仓库中，但运行时不启用。
- `key_manager` 不可用、注册失败或会话断开时不会回退到爱趣听中转；`steeringWheel.state=failed` 表示直连不可用，需重新连接 CarPlay 或排查原车按键服务。
- 爱趣听 companion 的播放保护和歌曲/播放状态同步仍然保留。
- 系统 MediaSession 的 PLAY/PAUSE/PLAY_PAUSE 仍通过 `CarPlayMediaButton` 的独立媒体回调处理；本页的显式 PLAY/PAUSE（126/127）只用于先锋按键路由。
- 方向盘音量键仍由原车处理；本次没有合入“按声音通道路由音量”。

## 诊断

`steeringWheel.policy=DIRECT_KEY_MANAGER`，`state` 为 idle/registering/registered/stopped/failed/closed，`commands` 为已接受的先锋按键动作数，`error` 为失败原因。日志 `Vehicle: direct wheel state=...` 表示 key_manager 注册状态；`accepted=false` 或 `state=failed` 表示原车按键服务不可用或当前会话已失效，此时没有 companion 回退，需要重新连接 CarPlay 重试。

## 验收

后续统一实车验证时检查：

- 电话：来电短按接听、长按拒接，通话中按键挂断；无通话时行为符合预期；确认接听/挂断方向是否与 `answerCall`/`endCall` 命名一致。
- Siri：短按唤起 Siri，长按不重复。
- 播放/暂停、媒体动作 1/2、上下曲：按下只触发一次，长按/松开不重复；不受 `WheelKeyService` / MediaSession 双触发影响。
- 提示音：短按/长按档位正确；服务缺失时不影响按键。
- 断开/重连：旧会话事件不作用于新会话；`key_manager` 注册失败时不回退爱趣听。
- 与 `WheelKeyService` 的摇杆/缩放/按键学习共存。
