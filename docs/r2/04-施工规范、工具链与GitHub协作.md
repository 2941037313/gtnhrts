# 04 · 施工规范、工具链与 GitHub 协作

> 所有工程包共用本文件。每个包说明只补充本包特有内容；若包说明与本文件冲突，以更具体、更严格的一方为准，并在回执中报告冲突而不自行改契约。  
> 你是执行者，不是决策者。遇到本包没有写死的情况，停工并在回执/PR 中报告；不要“合理处理”。

## 1. 必须记住的十条

1. 只写本包“写集”列出的文件；不改其它包文件、不改旧实现、不改共享注册/配置/语言总表、不改 CI 规则来放过自己。
2. 不新增依赖、不换库、不换版本、不换构建拓扑。工具清单见 §3；需要新依赖就是契约缺口，停工上报。
3. 先读契约与上下文包，再动手；不读旧代码“照抄风格”。旧代码只用于理解真实行为与反例。
4. 逻辑与游戏交互分离：纯算法进 `rtsAutoCore`/`rtsArchCore`/`rtsCore`；MC/Forge 只在 `rtsAutomation`/`rtsArchitect`/`rtsUi`/`rtsAddons`/`main`。
5. 世界动作只走 `InteractionPort`/`StoragePort`/统一指令；不在业务模块直接调用 `Minecraft` 的点击、开窗、放置、拆除。
6. 所有读取到的库存/窗口/机器状态都可能是旧的；发送动作前重新读；收据以实际变化为准；未知不等于 0。
7. 未确认的动作不重放；故障/重登/换服后只核对，不自动重发。
8. 玩家手动接管、暂停、急停、界面输入优先；自动输入必须能让出并清理。
9. 测试必须能在无头环境跑；涉及 MC 真实交互的必须明确“未实机”并给出实机步骤，不把无头测试写成实机通过。
10. 完成后给出可复制命令与输出；不写“应该可以”“已基本完成”。

## 2. 写集、路径与所有权

### 2.1 路径规则

| 内容 | 路径 |
|---|---|
| API 契约 | `src/rtsApi/java/com/gtnhrts/rts/api/...` |
| 通用运行时（纯） | `src/rtsCore/java/com/gtnhrts/rts/core/...` |
| 生产/仓储/寻路纯算法 | `src/rtsAutoCore/java/com/gtnhrts/rts/autocore/...` |
| 建筑/布线纯算法 | `src/rtsArchCore/java/com/gtnhrts/rts/archcore/...` |
| UI 纯状态/布局 | `src/rtsUiCore/java/com/gtnhrts/rts/ui/core/...` |
| UI 纯绘制/控件 | `src/rtsUiKit/java/com/gtnhrts/rts/ui/kit/...` |
| MC 自动化适配 | `src/rtsAutomation/java/com/gtnhrts/rts/automation/...` |
| MC 建筑适配 | `src/rtsArchitect/java/com/gtnhrts/rts/architect/...` |
| MC 默认 UI | `src/rtsUi/java/com/gtnhrts/rts/ui/...` |
| 可选玩法/AI/DevTools | `src/rtsAddons/java/com/gtnhrts/rts/addons/<id>/...` |
| Forge 入口/事件/配置/Mixin | `src/main/java/com/gtnhrts/forge/...`、`src/main/java/com/gtnhrts/forge/mixin/...` |
| 旧实现（只读） | `src/main/java/com/gtnhrts/...` 中除 `forge` 外的旧包 |
| R2 资源 | `src/main/resources/assets/gtnhrts/rts/...`、`src/main/resources/assets/gtnhrts/rtslang/...` |
| 纯测试 | `src/rtsPureTest/java/com/gtnhrts/rts/test/...` |
| MC 可运行无头测试 | `src/test/java/com/gtnhrts/rts/...` |
| 物品栈/NBT 兼容测试 | `src/minecraftTest/java/com/gtnhrts/rts/...` |
| 文档/索引 | `docs/r2/...` |
| 构建/CI/发布 | `build.gradle.kts`、`addon.gradle`、`dependencies.gradle`、`package.ps1`、`VERSION`、`.github/workflows/...`（仅 P001/P016/P148/P149/P151 写） |

### 2.2 共享资源不直接改

- **语言**：每个包在自己的 `src/main/resources/assets/gtnhrts/rtslang/en_US/<module>.lang` 与 `zh_CN/<module>.lang` 放本包新增键；不得改 `gtnhrts` 旧语言文件或别人的模块文件。键名必须带本模块前缀（`rts.<module>.<area>.<name>`）。P011 定义加载器；UI 用 `TextResolver`，不用 `StatCollector` 读 R2 字符串。
- **配置**：不编辑统一的配置类。模块在自己的 `ConfigSchema` 中声明键、类型、默认值、校验、是否需重启；P008/P009 汇总并输出到 `config/gtnhrts-r2.cfg`。包说明必须列出键名。
- **模块注册**：不写中心清单。模块类加 `@RtsModuleType`，由 `main` 的 `ASMDataTable` 发现；纯测试显式传入。模块安装时向 `RtsContext` 注册服务/命令/页面/任务类型/搜索项。
- **Forge 事件**：包不得在非 `main` 源集写 `@SubscribeEvent`/`@Mod`/`@Mixin`。需要 tick/渲染/键鼠事件时，向 `main` 注册 `ClientTickSink`/`RenderSink`/`InputSink` 等 sink；`main` 是唯一转发者。2.0 不注册 Forge 网络通道/服务端事件；团队协作与服务端增强为延期项（未获明确许可不做）。若包需要在 `main` 增加 Forge 桥类，必须把该路径列入写集，且由本包唯一拥有。
- **Mixin**：只有本包的兼容/注入包可新增 `src/main/java/com/gtnhrts/forge/mixin/<area>/...` 与 `src/main/resources/mixins.gtnhrts.rts.<area>.json`；不修改已有 Mixin 配置或旧 Mixin 类。P001 的 jar 任务会收集所有 `mixins.gtnhrts.rts.*.json`。每个 area 只属于一个包。优先用 Forge 事件/反射/API；Mixin 是最后手段，必须写清目标方法、可选模组、缺失时降级、实机验证方式。
- **蓝图/数据格式**：由所属包定义一个 `formatVersion` 与 codec；改格式必须同时给旧版本读取与迁移测试。
- **测试资源**：放在 `src/rtsPureTest/resources/` 或 `src/test/resources/` 下本包命名的子目录；不要改公共 fixtures。

### 2.3 一个包一个写集

- 包说明的“写集”列出的每个路径都必须能被检查：新增写“新增”，修改写“修改（仅此文件/仅此方法）”。未列出的文件一律禁止。
- 若确需改共享文件，先停在回执中说明 `NEED_SHARED_CHANGE`，不要先改。由总控改或另开前置包。
- 测试不得修改既有测试的断言来通过；新增回归测试可以。若既有测试与新契约冲突，停止并报告。

## 3. 工具链锁定

| 项目 | 锁定值 | 备注 |
|---|---|---|
| Minecraft / Forge | 1.7.10 / 10.13.4.1614 | 不升级 |
| Java 编译/测试 | Java 17（toolchain） | 现有 `forceToolchainVersion=17` |
| Gradle daemon | Java 25 | 现有 `gradle/gradle-daemon-jvm.properties`；不改 |
| Gradle wrapper | 9.4.0 | 不改 |
| GTNHGradle | 2.0.26 | 不改 |
| RFG | 2.0.2 | 不改 |
| 语法 | Jabel：允许 record/var/switch 表达式/pattern instanceof；**禁止 sealed、text block、Java 17 以上 API** | 运行在 GTNH 的 Java 17–26 |
| 测试 | JUnit Jupiter `5.10.2`；launcher `1.10.2` | 已有 |
| 架构测试 | `com.tngtech.archunit:archunit-junit5:1.3.0` | P016 引入；仅在纯测试 classpath |
| JSON | Gson **2.2.4 兼容 API**（`new JsonParser().parse(...)` 等），不得用 `parseString/parseReader` 或新 API | 运行期是 MC 自带 Gson；见知识卡 |
| 日志 | log4j2（MC/Forge 自带），业务纯模块只依赖 `RtsLog` 抽象 | 不引入 slf4j/logback |
| HTTP | JDK `com.sun.net.httpserver.HttpServer` + `java.net.http.HttpClient` | 不引入 Netty/OkHttp |
| 加密 | JDK 17 `KeyPairGenerator`/`KeyAgreement`/`Signature`/`Cipher`/`Mac`（X25519、Ed25519、AES-GCM、HMAC-SHA256） | 不引入 BouncyCastle/Tink |
| 断言 | JUnit `Assertions` + 自写断言辅助 | **不引入 Mockito、AssertJ、jqwik**；用 fakes/固定种子循环 |
| 基准 | `r2Bench` 纯 Java harness（预热 + 固定输入 + 固定种子 + p50/p95/最大） | 不引入 JMH；不把墙钟目标当 CI 硬门禁，见 P142 |
| 文件/时间 | `java.nio.file`、`java.time.Clock` | 生产用平台时钟；测试用 `FakeClock`/`FakeFileOps` |
| 格式化/lint | 现有 spotless/checkstyle 关闭；不新增 formatter | 保持 4 空格、包前缀、无通配 import |
| 依赖审计 | `.\gradlew.bat dependencies` 只读核对 | 不新增运行期依赖 |

**不得使用**：Kotlin、Lombok、Java 21 虚拟线程、`sealed`、`record pattern`、外部缓存/数据库/消息队列、反射调用 R2 私有字段。允许反射访问旧模组/第三方模组 API；必须 `try/catch` 并降级。

### 3.1 当前可用命令（Windows PowerShell，项目根）

```powershell
# 完整纯模块测试（无 MC/Forge classpath）
.\gradlew.bat rtsPureTest --console=plain

# 单个 R2 纯测试
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.ledger.*" --console=plain

# R2 无头测试（有 MC/Forge classpath，不启动客户端）
.\gradlew.bat r2Test --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.plan.*" --console=plain

# R2 快速门禁（纯测试 + R2 测试 + 架构）
.\gradlew.bat r2Check --console=plain

# 完整构建（旧测试 + R2 测试 + JAR/reobf；首次解压/重映射很慢）
.\gradlew.bat test build --no-daemon --console=plain

# 仅构建 JAR
.\gradlew.bat build --console=plain

# 查看测试报告
start build\reports\tests\test\index.html
```

**非 ASCII 路径**：Gradle 的 worker/argfile 在部分 Windows 非 ASCII 工作目录下可能失败。处理方式：把工作副本放到纯 ASCII 路径，或在 Windows 使用 ASCII 盘符映射后从映射后的项目根运行（不要修改仓库脚本来写死个人路径）。CI（Ubuntu）路径天然 ASCII。若在非 ASCII 路径直接运行失败，不得把失败归因于代码；改用 ASCII 工作副本/映射路径重跑，并在 PR 中写明实际环境。

### 3.2 测试分层

| 层 | 位置 | 可以 import | 用途 |
|---|---|---|---|
| 纯测试 | `src/rtsPureTest/java` | JDK、JUnit、ArchUnit、纯模块 | 契约、账本、任务、规划、蓝图、布线、UI 布局；必须秒级 |
| R2 无头 | `src/test/java/com/gtnhrts/rts` | MC/Forge 类、R2 MC 适配器 | 配方读取、窗口状态机、容器/流体、动作、适配器；不启动游戏 |
| MC 兼容 | `src/minecraftTest/java/com/gtnhrts/rts` | ItemStack/NBT、AE2 槽位等 | 物品键/NBT/双视图/槽位；必须覆盖真实类型 |
| 实机 | 手册 | 真实客户端（可连普通服务器） | 与 GTNH 实例交互；不能由无头测试替代；2.0 不测试服务端增强 |

- 纯测试不得 import MC/LWJGL/Forge；`rtsPureTest` 的 classpath 不含它们，编译失败即违规。
- `r2Test` 只跑 `com.gtnhrts.rts.*`；旧 `com.gtnhrts.*` 测试仍由 `test` 跑，不在本包验收范围（W7 迁移）。
- 每个包至少：1 个正常路径 + 1 个契约/边界路径 + 1 个失败/恢复路径；复杂包按包说明的边界表逐项覆盖。
- 测试名用英文语义名，例如 `transferPlannerSplitsStackWhenDestinationHasPartialStack`；不要用 `test1`。
- 测试不得依赖系统时钟、随机数未固定种子、真实网络/磁盘根目录、屏幕/OpenGL、玩家真实存档。
- 需要冻结时间用 `FakeClock`；需要故障注入用 `FakeFileOps`/`FaultInjector`；需要线程用同线程 `DirectExecutor`；需要随机用 `new Random(seed)`。

### 3.3 知识卡

**K1 · Gson 2.2.4 兼容**  
运行期 MC 1.7.10 自带 Gson 较老；测试 classpath 上可能出现较新版本，掩盖问题。  
允许：`new GsonBuilder().create()`、`new JsonParser().parse(String)`、`JsonObject`/`JsonArray`/`JsonElement` 的基础读取。  
禁止：`JsonParser.parseString`、`JsonParser.parseReader`、`JsonObject.asMap`、`Gson.toJsonTree` 的新重载、`Stream` 支持。  
验证：`grep -R "JsonParser.parseString\|parseReader" src/rts*` 必须为空。若必须序列化复杂类型，写显式 `Codec` 手工读写字段。

**K2 · Java 17 语法与 Jabel**  
可以：`record`、`var`、`switch` 表达式、`instanceof` 模式、`yield`。  
不可以：`sealed`、text block、`record` 解构模式、虚拟线程、`List.of` 之外的 Java 21 API。`List.of/Map.of/Set.of` 在 Java 17 可用。  
不要用 `sun.misc.Unsafe`、`AccessController`、内部 JDK 包。

**K3 · 纯模块不能碰 MC**  
ArchUnit 会检查 `rtsApi`、`rtsCore`、`rtsAutoCore`、`rtsArchCore`、`rtsUiCore`、`rtsUiKit` 不得引用 `net.minecraft..`、`cpw.mods..`、`net.minecraftforge..`、`org.lwjgl..`、`com.gtnhrts..`（旧代码）或 `com.gtnhrts.forge..`。需要时间/线程/文件/ID 一律走 API 的 `Clock`、`Executor`、`FileOps`、`IdGenerator`。

**K4 · 缓存不是事实**  
任何 `StorageView`/`MachineView`/`WindowSnapshot` 都带 `observedAt`、`source`、`confidence`。执行前必须重新读实际窗口/库存。缓存只用于 UI 和预规划；不得作为“已经收到/已经执行”的证据。AE2 空快照不等于空网络；未同步/无权限/未知网络返回 `UNKNOWN`。

**K5 · 点击与窗口**  
点击前必须确认：窗口 ID 非 0、打开序号/目标/容器类型一致、客户端已收到服务端开窗、槽位快照已同步。一次点击一条回执；拒绝/超时后不重放，先读回/重开。游标上的物品必须归还到允许位置；不能把“光标还拿着”当已存。

**K6 · 物品与 NBT**  
`ItemKey` = 注册名 + meta + **规范化 NBT**；默认取料用 exact 匹配。规范化必须排序键、统一数值类型、保留列表顺序；不要直接依赖 `NBTTagCompound.toString()` 或 `hashCode()`。流体用 `FluidKey`（流体名 + 规范化 NBT，若有），mB 与容器实体是同一实物的两个视图，不能重复计数。无 NBT 的物品键不得依赖显示名。

**K7 · 资源预览与提交**  
预览只读快照，不产生预留；提交时用最新快照重算，再写预留/意图。计划中的未来产出不是现货；只有 `SupplyClaim` 且带确认时间/产出的才可归本任务。超时/取消不得把未完成计划当可执行。

**K8 · 不允许静默降级**  
遇到不认识的容器/配方/机器/窗口/模组版本：返回显式的 `UNSUPPORTED`/`UNKNOWN`/`UNAVAILABLE` 诊断；不得当作空、当作成功、或跳过而不记录。可选依赖缺失时模块 `UNAVAILABLE`；单条配方不支持时该路线不可用并说明原因。

**K9 · 非 ASCII 与编码**  
源码/资源/语言文件一律 UTF-8 无 BOM；文件名用 ASCII；日志/聊天用 UTF-8。路径比较用 `Path` 而非字符串拼接；Windows 大小写不敏感，测试不要依赖大小写区分文件。

**K10 · 实机验证**  
无头测试只证明逻辑。涉及开窗、点击、容器、AE2、LP、GT 多方块、StructureLib、全息、MM 的包，必须在 PR 写：实例、模组版本、存档、操作步骤、实际结果、截图/日志路径。做不到就写“未实机”，不要把逻辑测试标成已实机。

## 4. 代码风格与边界

- 包名小写，类名/记录名大驼峰；接口名不加 `I` 前缀；record 用不可变集合（`List.copyOf`/`Map.copyOf`/`Set.copyOf`），避免暴露可变引用。
- 公共 API 全部在 `rtsApi`；实现类的 `public` 只暴露给同模块/测试所需。跨模块只用 API 接口，不依赖实现类。
- 异常：内部编程错误用 `IllegalArgumentException`/`IllegalStateException`；用户/环境失败用 `Diagnostic`（错误码 + 消息键 + 字段 + 严重度 + 恢复建议），不要用异常文本当 UI 消息。错误码在包说明列出，命名 `RTS-<AREA>-<NNN>`。
- 日志：不打印密钥、token、服务器地址、聊天、种子、精确玩家坐标（诊断导出默认脱敏）；需要坐标时用相对/局部坐标或在受控诊断事件中标记敏感。业务层不直接 `System.out`。
- 线程：API 明确 `@MainThread`/`@AnyThread`（用注释/命名约定）；主线程入口不得做重计算、网络、磁盘大文件。后台结果应用前核对代次/世界版本/任务状态。
- 时间：领域逻辑用 tick 或 `Clock`；不建议墙钟做正确性判断。超时用 tick/clock 可注入。
- 数据写入：一律通过 `DataStore`（原子写/备份/格式版本）；禁止直接 `Files.write` 到数据目录。模块只提供 codec/DTO。
- 配置：只读快照；需要重启的键标明；密钥不写入普通配置/日志，走 `SecretStore`（明文文件权限 600，导出隐藏）。
- 本地化：所有玩家可见字符串用 `MessageKey`；`en_US` 与 `zh_CN` 同键；缺键回退英文并记录诊断，不把 key 直接显示给玩家（开发模式除外）。
- 版本/格式：修改任何持久格式都提高 `formatVersion` 或 `dataVersion`，写旧→新迁移测试；不得无损假设旧字段存在。

## 5. GitHub 协作约定

### 5.1 分支与合并

- 集成分支：`rewrite-v2`（`56102a5` + 规划文档）。**不要**向 `main`、`rewrite-v2` 直接推送；只提 PR。
- 本包分支：`pkg/Pxxx-<slug>`，从最新 `rewrite-v2` 拉出，只包含本包写集；一个包一个 PR。
- PR 标题：`[Pxxx] <中文/英文短标题>`；例：`[P045] 输入所有权与合成输入隔离`。
- 标签：`r2`、`wave-0`…`wave-7`、`priority-p0/p1/p2`、`module-core/automation/architect/ui/addons/quality`；里程碑：`R2 Wx`（由维护者建）。
- 提交：Conventional Commits，小步；每个 commit 可编译（至少 `r2PureTest` 或 `r2Test` 相关通过）。示例：`feat(r2-task): add task state transitions`、`test(r2-ledger): cover duplicate reservation`、`fix(r2-window): reject local predicted window`。
- 不 force push 共享分支；不 squash 历史前先确认 PR 允许；合并由总控/维护者 squash merge，执行者不自行合并。
- 冲突：先停下，记录 `CONFLICT(Pxxx, files)`；不要改别的包来消冲突。
- 大文件/二进制/生成物/密钥不提交；截图放 PR 附件或 `docs/r2/evidence/`（仅确有必要时）。

### 5.2 PR 正文模板

```markdown
## 包
- Pxxx · 标题
- 波次/重要度/并行组
- 关联文档：docs/r2/packages/Pxxx-*.md

## 目标
一句话说明本包完成后玩家/调用方能做什么。

## 写集
- 新增：...
- 修改：...
- 未做（明确排除）：...

## 实现要点
- 契约/类/状态机...
- 与其它包的接缝...

## 验证证据
### 无头
命令：
```powershell
.\gradlew.bat r2PureTest --tests "..." --console=plain
```
结果：...（粘贴通过行/失败 0）
### 实机（如适用）
实例/模组版本/存档/步骤/实际结果/截图或日志路径；未实施则写“未实机”及原因。

## 边界与风险
- 已知限制...
- 未覆盖情形...
- 下一步依赖...

## 回执
- 契约/写集/工具偏离：无 / 有（说明）
- 是否修改既有测试：否 / 是（理由）
- 未解决项：无 / 列表
```

### 5.3 CI 门禁

PR 必须通过（P016 落地后）：

1. `r2PureTest`：纯测试 + ArchUnit。
2. `r2Test`：R2 无头测试。
3. 构建 `build`（含旧测试；W7 前旧测试不作为 R2 包验收，但构建必须成功；W7 迁移后旧测试被替换/删除）。
4. 静态检查：纯模块无 MC/Forge import；无旧 `com.gtnhrts` import；无 Gson 新 API；语言片段键/编码配对；模块注册/配置键唯一；JAR 内含 R2 包。
5. 对涉及实机的包：PR 中的实机证据是人工审查项，不设自动门禁；不得伪造。

CI 变红时修代码/测试，不跳过检查、不删测试、不放宽规则。确需改 CI 规则，必须由 P016/P148 的写集负责并在单独 PR 中评审。

### 5.4 失败与回执

- **契约缺口**：缺少 API 类型/方法、写集外的共享文件必须改、依赖版本不存在、工具不可用 → 停止实现，在 PR/回执中写 `BLOCKED`，附文件、行号、需要的改动、影响包。
- **实现不可行**：给出最小复现、已尝试命令/结果、建议替代；不要自行改架构或换库。
- **发现旧代码/审计中的新 Bug**：只开 issue（标题 `[R2][out-of-scope] ...`）或写入回执，不顺手修。
- **回执格式**（PR 末尾与最终消息）：

```text
Pxxx 完成回执
- 结论：DONE / DONE_WITH_CAVEAT / BLOCKED
- 写集：实际新增/修改文件（必须与包说明一致）
- 测试：命令 + 通过/失败数量
- 实机：已做/未做 + 证据
- 偏离：无 / 列表（契约、写集、工具、测试）
- 未解决：无 / 列表 + 建议
- 给后继包的接口：类名/文件/注意事项
```

## 6. 施工顺序与评审

- 先读 `03-工程包目录与施工顺序.md` 的依赖与并行组；只在前置包已合入 `rewrite-v2` 后开工。前置包未合入时，不要用“临时 mock 一下”的方式绕过，停工报告。
- 一个包一个会话：不要在同一 PR 顺手完成下一个包；不要跨包重命名公共类型。
- 评审者按“四层边界”检查：做什么、不做什么、以什么形式、做到什么程度；并核对 write set、测试与证据。
- 所有包完成后由 W7 负责清理旧路径、迁移、验收、性能、发布；任何“旧代码仍在运行”的残留都算未完成。
