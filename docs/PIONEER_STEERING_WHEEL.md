# 先锋方向盘切歌输入

适用：已识别并开启先锋适配（凯美瑞适配）的车机。CarPlay 会话连接后，DiPlay 直接注册先锋系统 `key_manager` 按键服务，不依赖配套爱趣听转发方向盘切歌；爱趣听 companion 的媒体控制转发在先锋路径下停用。

```text
方向盘 → key_manager → PioneerKeyManagerClient → PioneerSteeringKeyRouter
  → CarPlayController（按会话校验） → iPhone
```

协议按参考 APK 移植：注册事务 1、注册参数 5、注销事务 2；监听接口 `jp.pioneer.ceam.KeyManager.IKeyManagerListener`，回调 code 1 返回 `KeyEvent`，code 2 返回 1，code 3 返回 `Process.myPid()`。原车键码 554 为下一曲、555 为上一曲。首次按下发送，按设备 ID 和按下时间识别同一次按键；重复按下和松开不再发送。断开会话立即禁用路由并后台注销；迟到的注册和回调不得作用于新会话。注册失败或原车服务死亡会记录失败，需重新连接 CarPlay 重试。

## 与爱趣听 companion 的关系

- 先锋路径下，爱趣听 companion Binder code 1/2 的 PLAY、PAUSE、NEXT、PREVIOUS 一律只确认收到，不再转发给手机，也不再回退到旧控制链路；旧转发代码仍保留在仓库中，但运行时不启用。
- `key_manager` 不可用、注册失败或会话断开时不会回退到爱趣听中转；`steeringWheel.state=failed` 表示直连不可用，需重新连接 CarPlay 或排查原车按键服务。
- 爱趣听 companion 的播放保护和歌曲/播放状态同步仍然保留。
- 系统 MediaSession 的 PLAY/PAUSE/PLAY_PAUSE 仍通过 `CarPlayMediaButton` 的独立媒体回调处理，硬件 PLAY/PAUSE 的 toggle 映射保持不变。
- 方向盘电话键、Siri、地图缩放、摇杆和其它按键仍由现有 `WheelKeyService` / `CarPlayCallKeys` 路径处理；本功能只接管 554/555。

## 诊断

`steeringWheel.policy=DIRECT_KEY_MANAGER`，`state` 为 idle/registering/registered/stopped/failed/closed，`commands` 为已接受的直连命令数，`error` 为失败原因。日志 `Vehicle: direct wheel command=NEXT/PREVIOUS accepted=true` 表示命令已交给控制器，不代表 iPhone 已实际切歌；`accepted=false` 或 `state=failed` 表示原车按键服务不可用或当前会话已失效，此时没有 companion 回退，需要重新连接 CarPlay 重试。

## 验收

停车时连接 CarPlay，分别短按上一曲和下一曲、快速连按两次、长按、退到后台、断开重连，以手机歌曲实际变化为准。同时验证未安装爱趣听时直连切歌仍正常，以及 `key_manager` 不可用/注册失败时不会回退到爱趣听且不会重复发送。注册成功或命令入队不等于物理按键已完成实车验收。
