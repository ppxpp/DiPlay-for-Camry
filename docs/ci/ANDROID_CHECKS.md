# Android CI 与手动出包

## PR 验证

`Android checks (diplay)` 保留 `check` job，避免改变现有分支保护需要的检查名称。同一个 PR 新提交会取消旧提交的检查。

`scripts/ci_android_tasks.py` 选择 Gradle 任务：

- 文档、网站、更新服务、安装器目录的变更不启动 Android 工具链，仍执行仓库凭据检查和轻量脚本检查。
- 普通 Android 代码：运行改动模块的 lint 和受影响的单元测试，并编译主应用，默认不打 APK。先锋模块变更包含 shared/common 测试，shared 变更包含 common 测试。
- 资源、Manifest、assets 变更：增加主应用 APK 构建；示例变更只增加相应示例的测试、lint、APK 构建；示例资源变更还会执行 common 中的翻译约束测试。
- Gradle、JNI/C++、CI 脚本或其他未分类路径：执行原有完整任务集，包含三个 APK。
- main 推送始终执行完整任务集。手动运行默认开启 `full_validation`；关闭后只验证最近一次提交的改动范围。

源码验证使用 `--build-cache` 复用可缓存任务输出。首次运行、缓存未命中或不可缓存任务仍需正常执行。正式发布不启用该选项，避免把含私有认证资源的构建输出放进可复用任务缓存。

修改路径规则时运行：

```sh
python3 -m unittest discover -s scripts/tests -p 'test_*.py'
```

## 出包与发布

所有 tag 推送都不会自动触发 Actions。`Publish DiPlay update` 仅通过 Actions 页面手动运行，选择 stable/beta/alpha 渠道：

- 默认只构建签名 Release，上传并验证发布快照。
- `full_validation` 默认关闭，开启后额外执行 Android 单测和 Debug lint。
- `deploy_update_site` 默认关闭。网站改动优先运行独立的 `Deploy DiPlay update site`；需要同时部署时再开启此选项。
- `version_name` 对 alpha/beta 渠道必填（`DiPlay凯美瑞A导航适配版_x.y.z-alpha.NN` 或 `DiPlay凯美瑞A导航适配版_x.y.z-beta.NN`）；stable 使用 `mobile/build.gradle.kts` 中的 `defaultVersionName`（`DiPlay凯美瑞A导航适配版_x.y.z`）。
- 签名、认证文件、版本号、更新渠道、校验和与上传结果的检查继续执行。手动选择 tag 出包时仍会校验 tag 与 APK 版本的一致性。
- 上传并校验快照后自动创建并推送 annotated tag `v<APP_VERSION>`（如 `v0.7.0`、`v0.7.0-beta.01`，已存在则跳过）。
- `Build DiPlay Android TV source APK (diplay)` 默认只打源码验证包；需要重复测试和 lint 时开启 `full_validation`。此包不包含 CarPlay 私有认证资源。

### 版本命名与 versionCode

| 类型 | 分支 | versionName | versionCode 示例 |
| --- | --- | --- | --- |
| alpha | `alpha/x.y.z` | `DiPlay凯美瑞A导航适配版_x.y.z-alpha.NN`（NN 两位，01–99） | `…_0.6.7-alpha.01` → `6070001` |
| beta | `beta/x.y.z` | `DiPlay凯美瑞A导航适配版_x.y.z-beta.NN` | `…_0.6.7-beta.01` → `6075001` |
| stable | `main` | `DiPlay凯美瑞A导航适配版_x.y.z` | `…_0.6.7` → `6079000` |

`versionCode` 由 `versionName` 自动推导（`mobile/build.gradle.kts`）：

```
versionCode = x*100_000_000 + y*1_000_000 + z*10_000 + stage*1_000 + sequence
stage: alpha=0, beta=5, stable=9；sequence: alpha/beta 的 NN（stable 为 0）
```

排序保证 `alpha.01 < alpha.02 < 同版本 beta < 同版本 stable < 下一版本 alpha.01`，且新方案大于旧方案（`0.6.6` 旧值 `6006`）。本地可用 `./gradlew -q :mobile:printVersion -PdiplayVersionName=DiPlay凯美瑞A导航适配版_0.6.7-alpha.01` 查看推导结果；CI 构建时用 `-PdiplayVersionName`（或 `DIPLAY_VERSION_NAME`）传入完整版本名。manifest 的 `version` 为去掉前缀的短版本（如 `0.6.7-alpha.01`）。

### Alpha/Beta 每日构建

`.github/workflows/prerelease-daily.yml` 每天 03:00（Asia/Shanghai，cron `0 19 * * *` UTC）扫描远程 `alpha/x.y.z` 和 `beta/x.y.z` 分支：

- 分支自上次成功构建以来没有新提交时跳过，不出包也不升版本号。
- 有改动时，按该渠道已有快照计算下一个 `NN`，构建 `-PdiplayUpdateChannel=<channel>`、`-PdiplayVersionName=DiPlay凯美瑞A导航适配版_x.y.z-<channel>.NN` 的签名包。
- 上传 APK、校验和与带 `sourceBranch` / `sourceCommit` 的快照后，自动通过 `update-service/scripts/promote-release.mjs` 设为该渠道当前版本（等价于 `/admin/` 的“设为当前版本”）。
- 快照与公开接口的版本、versionCode、渠道、签名证书都会在同一次运行中校验。
- 校验通过后自动创建并推送 annotated tag `v<APP_VERSION>`（如 `v0.7.0-alpha.01`，已存在则跳过）；job 使用 `permissions: contents: write`。
- 该 workflow 需要位于默认分支 `main` 才会触发定时任务；`environment: release` 不能配置人工审批，否则定时任务会等待审批。
