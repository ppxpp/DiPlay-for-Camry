# 先锋方向盘切歌输入

适用：已识别并开启先锋适配（凯美瑞适配）的车机。CarPlay 会话连接后，DiPlay 直接注册先锋系统 `key_manager` 按键服务，不依赖配套爱趣听转发方向盘切歌。

```text
方向盘 → key_manager → PioneerKeyManagerClient → PioneerSteeringKeyRouter
  → CarPlayController（按会话校验） → iPhone
```

协议按参考 APK 移植：注册事务 1、注册参数 5、注销事务 2；监听接口 `jp.pioneer.ceam.KeyManager.IKeyManagerListener`，回调 code 1 返回 `KeyEvent`，code 2 返回 1，code 3 返回 `Process.myPid()`。原车键码 554 为下一曲、555 为上一曲。首次按下发送，按设备 ID 和按下时间识别同一次按键；重复按下和松开不再发送。断开会话立即禁用路由并后台注销；迟到的注册和回调不得作用于新会话。注册失败或原车服务死亡会记录失败，需重新连接 CarPlay 重试。

## 与爱趣听 companion 的关系

- 只有当前会话的 `key_manager` 注册成功（`PioneerDirectSteering.ready`）时，才忽略爱趣听 companion Binder code 1/2 的 PLAY、PAUSE、NEXT、PREVIOUS，避免同一次按键被发送两次；仍返回已处理，防止爱趣听回退到自己的播放器。
- `key_manager` 不可用、注册失败或会话断开时，恢复原有 companion 中转链路（`QQMusicPlaybackGuardClient` → `VehicleMediaRuntime` → `CarPlayController`），不会失去切歌能力。
- 爱趣听 companion 的播放保护和歌曲/播放状态同步始终保留。
- 系统 MediaSession 的 PLAY/PAUSE/PLAY_PAUSE 仍通过 `CarPlayMediaButton` 的独立媒体回调处理，硬件 PLAY/PAUSE 的 toggle 映射保持不变。
- 方向盘电话键、Siri、地图缩放、摇杆和其它按键仍由现有 `WheelKeyService` / `CarPlayCallKeys` 路径处理；本功能只接管 554/555。

## 诊断

`steeringWheel.policy=DIRECT_KEY_MANAGER`，`state` 为 idle/registering/registered/stopped/failed/closed，`commands` 为已接受的直连命令数，`error` 为失败原因。日志 `Vehicle: direct wheel command=NEXT/PREVIOUS accepted=true` 表示命令已交给控制器，不代表 iPhone 已实际切歌；`accepted=false` 或 `state=failed` 表示原车按键服务不可用或当前会话已失效，此时应回退到 companion 链路。

## 验收

停车时连接 CarPlay，分别短按上一曲和下一曲、快速连按两次、长按、退到后台、断开重连，以手机歌曲实际变化为准。同时验证未安装爱趣听、以及 `key_manager` 不可用/注册失败时的回退行为。注册成功或命令入队不等于物理按键已完成实车验收。
