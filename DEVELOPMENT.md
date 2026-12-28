# GTNH RTS R2 开发指南

> 适用 R2 工程（`rewrite-v2`），不是旧 v0.1 合成系统的开发说明。旧入口/旧类/旧流程已由 P146 清理；历史仅见 git 与 `docs/releases/`。当前仍为待发布工程，实机验收 NO-GO；本指南不把无头测试写成实机通过。

## 1. 架构与 source set

单 Gradle 工程、单 Forge 模组、单 JAR；各 source set 编译期隔离：

| source set / 目录 | 职责 | 关键边界 |
|---|---|---|
| `src/rtsApi` | 冻结 API/值对象/接口（C01–C10） | 仅 JDK；不依赖实现/Forge |
| `src/rtsCore` | 运行时、数据/存储、任务、配置、迁移、更新等纯逻辑 | 仅 JDK + rtsApi；必要 Gson 2.2.4 兼容 API |
| `src/rtsAutoCore` / `src/rtsArchCore` / `src/rtsUiCore` / `src/rtsUiKit` | 自动化/建筑/UI 纯核与控件 | 不依赖 MC/Forge/旧代码/业务实现互越界 |
| `src/rtsAutomation` / `src/rtsArchitect` / `src/rtsUi` / `src/rtsAddons` | MC/宿主适配、动作/采集/UI 页面/可选模块 | 只经 API/核心接缝；不复制纯逻辑 |
| `src/main/java/com/gtnhrts/forge` | 唯一 Forge 壳/事件/Mixin/网络/配置/平台适配 | 只有 main 可有 `@Mod`/`@SubscribeEvent`/Mixin；`GtnhRtsMod` 只委托 R2 |
| `src/rtsPureTest` | 纯逻辑/ArchUnit JUnit5 | 无 MC/Forge classpath；P016 守卫 |
| `src/test/java/com/gtnhrts/rts` | R2 无头集成/契约测试（r2Test） | 含 MC/Forge classpath 但不启动游戏 |
| `src/rtsBench` | 性能基准入口（r2Bench） | 不计入实机性能证据 |

模块通过 `@RtsModuleType`/注册表发现，状态经 `RtsContext` 注入；模块默认与可选项以 [docs/r2/](docs/r2/) 与源码探针为准。**不得从纯模块 import MC/Forge/旧 `com.gtnhrts.*`**；UI 不得依赖业务实现/服务类型；依赖/版本/构建文件仅特定包改，PR CI 有 diff 守卫。

## 2. 构建、测试与常用任务

```powershell
.\gradlew.bat rtsPureTest --console=plain
.\gradlew.bat r2Test --console=plain
.\gradlew.bat r2Check --offline --no-daemon --console=plain
.\gradlew.bat test build --no-daemon --console=plain
.\gradlew.bat r2Bench --console=plain
```

- `rtsPureTest`：六纯模块 + 纯测试 + ArchUnit/源码/语言守卫；**没有 MC**。`r2Test`：R2 包/适配/无头契约；**不启动客户端，不是实机 R 证据**。`r2Check` 依赖两者；整树验证优先 `r2Check --rerun-tasks --offline --no-daemon`（防 UP-TO-DATE）。
- 验收手册的标准命令/门禁见 [acceptance/README.md](docs/r2/acceptance/README.md) 与 [manual.md](docs/r2/acceptance/manual.md)。注意 `07-验收与发布.md` 中 `r2PureTest` 是笔误，真实任务名是 `rtsPureTest`。
- 非 ASCII 工程路径可能导致 Gradle argfile/worker 问题：使用纯 ASCII 镜像工作目录运行；**镜像只用于运行，不复制进 git worktree、不把 Gradle 缓存/构建产物提交**。构建/测试不打包、不递增 `VERSION`、不安装；正式打包只在用户明确要求且经 P148/P149 授权时使用 `package.ps1`/operations 文档。
- 不要用 `--rerun-tasks` 外的 `--no-daemon` 混用旧 daemon 或省略 `--offline` 在有离线缓存时拉网；提交前工作树 clean、仅改本包 §3 写集。

## 3. 新增模块、页面、命令、配置、语言与数据

- **模块**：在可选/标准注册处声明 `@RtsModuleType`/描述符与默认关闭策略；缺模组 `UNAVAILABLE`、禁用不删数据、恢复不自动开工；测试加纯模块/适配分层断言。
- **页面**：`CommanderPage`/`PageFrame`/`InputConsumer` 等纯 UI 核心接缝；`PageId`/页面注册由 P108/宿主，页面只读中性视图/白名单 `UiCommand`；核心 UI 不得 import 业务实现、存储/任务/交互服务。
- **命令/动作**：只新增 R2 命令表/动作类型内的白名单声明；不把 UI `ok=true` 当业务成功；动作须收据/读数确认，不重放未确认；错误码沿用冻结契约，不自行扩全局码表。
- **配置**：经配置 schema/registry（默认、范围、热更新策略与迁移）；不在代码中硬编码另一套玩家配置或密钥；敏感值只在密钥存储/受保护目录。
- **语言**：`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/<module>.lang` 成对；键前缀必须 `rts.<module>.`（文件名去 `.lang`，如 `core.update`→`rts.core.update.*`、`automation.production.driver`→`rts.automation.production.driver.*`），UTF-8 无 BOM、无空键/空值、文件间无重复；历史 `assets/gtnhrts/lang/**` 不再用于 R2。
- **数据 codec**：只经 P009 `DataStore`/`StoreHandle`（信封、dataVersion/formatVersion、checksum、严格解码、原子写/备份/失败策略）；不直接 `Files.write` 玩家数据；schema 变更带旧→新迁移；失败保留现场、不覆盖、不把坏数据当空值。
- **主线程/线程**：外部 IO/HTTP/任务计算走约定后台接缝；游戏/世界/交互和 UI 回调只在 main；诊断 sink/发布只在 main。

## 4. 数据、迁移、诊断、脱敏与性能

- 数据根 `config/gtnhrts/r2/`；旧源只读，不由 R2 自动改写；迁移/回滚规则见 [C09](docs/r2/contracts/C09-数据、作用域与迁移契约.md)、[迁移指南](docs/r2/operations/migration-guide.md)。
- 诊断事件有界字段、固定原因码/消息键；不打印完整 URL query/密钥/玩家标识/坐标/NBT/异常栈/内部路径；玩家文本用语言键。
- 身份/权限/预留/收据不本地猜：UNKNOWN/UNCONFIRMED 不落成功；取消不等于失败；不自动降级/重放；处理见各契约与包文档。
- 性能只以 `r2Bench` 逻辑基准 + 真实游戏实测（P147 S16）为准；无实机时只写未验证，不用墙钟基准冒充验收。严禁新增隐藏线程/静态可变状态/墙钟影响纯逻辑结果。

## 5. 排障入口

| 症状 | 先检查 |
|---|---|
| 测试在非 ASCII 路径失败/无法启动 | 用纯 ASCII 镜像（仅源码+必要资源），不把镜像/缓存入 git；重建 test results |
| 模块不加载/`UNAVAILABLE` | `@RtsModuleType`/注册表、依赖模组探测、配置默认关闭、日志/诊断（脱敏） |
| 任务卡住/待核对 | 驱动/队列/收据状态（UNCONFIRMED/STALE/UNKNOWN 保留现场，不重放）；用任务/订单 ID 与诊断码定位；不要重复点击或重启重放 |
| 缺料/规划无解/预算耗尽 | `PlanDiagnostic`/`ShortageProof`/terminal 权威标记；预算 `016`、库存未知 `001` 不报缺料；看任务/规划页诊断而非猜文案 |
| 旧数据导入失败/数据损坏 | 保留原件与 quarantine；C09 失败策略、P143–P145 报告；不覆盖/不删证 |
| 找不到 UI/按键无效 | 确认客户端实例/兼容范围、输入焦点/IME、无 UI 兜底命令；实机问题记 P147 手册证据 |
| 不能确定是否支持 | 查 [support-matrix.md](docs/r2/acceptance/support-matrix.md)；未验证不标支持 |

## 6. 交付与协作

- 每包从最新 `rewrite-v2` 新建 `pkg/Pxxx-*`，仅改包 §3 写集；不改他包/API/build/CI/历史/许可；不自行 merge/push。
- 提交前运行对应定向测试；涉及整树/共享/发布时强制 fresh `r2Check --rerun-tasks --offline --no-daemon`；记录实际 HEAD、路径数、测试读数。
- 回执/交接写 `DONE_WITH_CAVEAT`/`BLOCKED`/`NEED_SHARED_CHANGE` 与真实未实机/触碰边界；不得把 fake/recording 写成真实宿主，不得把 L 写成 R，不得伪造 P147/P150 证据。
- 发布流程、回退与 P147/P149/P150 门禁以 [docs/r2/operations/release-checklist.md](docs/r2/operations/release-checklist.md)、[docs/r2/acceptance/README.md](docs/r2/acceptance/README.md) 与 P148 发布说明为准；`VERSION` 仅受控发布写，普通 PR 不改。
- 安全/隐私范围见 [C08](docs/r2/contracts/C08-AI、HTTP与扩展模块安全契约.md)、[P150 签核](docs/r2/security/release-signoff.md)；团队/服务端 D01–D07 延期，不预埋协议/数据。
