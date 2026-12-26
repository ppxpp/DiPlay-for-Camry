# 每次连接车机后的基线检查

车机**重启**会清掉所有进程内状态：

| 项目 | 重启后 | 位置 |
|---|---|---|
| ptrace 注入的 payload / hook | **全部丢失** | 进程内存 |
| root helper（PioneerRootSessionHelper） | 丢失 | 进程 |
| 探针 App | 丢失 | 进程 |
| `/data/local/tmp/*.so`、`pioneer_inject.cfg`、`fakeusb/` | **通常保留** | 磁盘 |
| USB 拓扑（2-1.1 / 2-1.2） | 重新枚举 | 内核 |

所以**每次连上车机，先跑**：

```bash
cd DiPlay/ipod-channel-probe/tools
./preflight.sh <serial>
```

`preflight.sh` 会检查并标记 `[OK]/[MISS]/[WARN]`：

1. 设备型号/版本/uptime（uptime 小 → 刚重启，必须补齐）
2. connectmanager / sysd / mediamanager / SMARTPHONEPlayer 的 pid
3. 两个目标进程里是否还有 `libpioneer_*` 映射（残留）
4. injector 与关键 payload 是否在 `/data/local/tmp`
5. 探针 App、root helper
6. USB 拓扑（2-1.1/2-1.2 被什么设备占用）
7. `fakeusb/` 是否就绪

加 `--restore` 会顺手补齐：fakeusb、push payload、启动 App（不自动测试）。

## 补齐顺序（重启后标准流程）

```
1) push /data/local/tmp/libpioneer_inject.so   （已修复的注入器，勿用旧版）
2) push libpioneer_cm_245.so（connectmanager 伪造 iPod 接入）
3) ./prepare_fakeusb.sh <serial>
4) 启动探针：am start ... --ez auto false
5) cfg 指向 245 + connectmanager → cmd inject
   → 期望：findParam 序列 DEVPATH→PRODUCT→DEVNAME×2；sysd 出现 BitDataChanged BD2 ..->28
6) 注入 SMP 补 createDevice（当前仍卡在 libipod .bss/偏移，见下）
```

## 必须记住的两个坑

1. **注入器必须用修复版**（`/tmp/libpioneer_inject.so` → `/data/local/tmp/`）。
   旧版会"假成功"：`result=1` 但构造函数不执行。
   - 根因：dlopen 在 linker 而非 libdl（偏移 0x2c51 错，应为 linker 内偏移）
   - 根因：`module_for_addr` 0=成功，判断写反
   - 根因：dlopen 栈余量 64 字节被覆盖 → 改 0x800

2. **dlopen 缓存**：同一路径在同一进程只跑一次构造函数。
   重做实验必须换文件名（245→246→…）或重启目标进程。

## 仍未打通的最后一步

SMP 内补 `IpodDeviceManager::createDevice(0)`：

- `dlopen("libipod.so")` / `dlsym(RTLD_DEFAULT,…)` 会卡 linker 锁 → 不可用
- `getInstance()` 返回 **void**，首次调用会 `MediaManager::create` 阻塞 → 不可直接用
- 直接读 `m_self`（base+0x4d0c0）会崩：设备上 libipod 的 `.bss` 未按固件布局映射
  （rw-p 仅 0x1000，而 `.bss` 需要到约 0x4121）

**下一步**：提取设备实际 `/system/lib/libipod.so`，按它的 dynsym/PT_LOAD 重算
`m_self / getInstance / createDevice` 的运行时地址，再重做 SMP 侧注入。

## 判定标准

- 切源成功的铁证：`getSourceStatus(203) == 3`，且 `change2Source(1,203)` 返回 0
- 出声：iPod 通道有实际 PCM（不使用正弦/和弦音，测试曲固定《唯一》）
