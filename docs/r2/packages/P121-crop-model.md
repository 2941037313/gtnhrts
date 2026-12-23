# P121 · 作物数据、突变、需求与农田模型

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P121 · 作物数据、突变、需求与农田模型 |
| 模块 / 源集 | 可选 `crops.model`（默认关）；`rtsAddons` 的 `addons/crops/model`；纯模型 + 可选 CropsNH 数据源 + 世界事实适配；测试 `rtsPureTest` + `r2Test` |
| 重要度 / 波次 / 并行组 | P2 / W6 / W6-C |
| 顺序 / 前置 | 顺序 121；前置 P004（资源值类型）、P029（世界快照/方块事实）、P030（`ItemKey` 身份与显示边界）；契约 C02/C03/C07 |
| 后继影响 | P122 用物种/亲本/突变/优先级规划；P123 用田块/需求/事实执行；P124 用田块/优先级调度并持久化；P144 只读导入；本包不写这些包 |
| 写集 | 仅 §3；无自有持久数据；作物种植/突变结果/世界改动归 P123/P124，字段定义持久化归 P124；本包只做纯模型与只读事实评估 |
| 完成后仓库状态 | 默认关；7×7 田/多田/土壤/水/光/优先级/物种/亲本/突变可确定计算；缺数据/未加载/未知显式失败；CropsNH 缺失或版本不支持不影响基础模型；不写世界/库存/文件 |
| 契约引用 | C02 §2（`ItemKey` 规范身份，不读显示名）；C03 §2/§9（`BlockView`/加载态、未知不等于空）；C07 §2/§4（模块/语言/无静态/失败隔离）；C09 §1/§9（本包不直接落盘）；P029/P030。 |
## 1. 四层边界
- **做什么**：定义不可变作物模型：物种/种子/产物键、亲本与属性、突变规则与候选、土壤/水/光需求；7×7 田块几何与多田集合；由只读世界事实评估田块合法性、缺失项与确定优先级；按版本与 digest 装载内置数据与可选 CropsNH 数据。
- **不做什么**：不规划育种/扩种/轮次/缺料（P122）、不建田/种植/收获/补亲本/用铲（P123）、不建任务/调度/持久化（P124）、不写世界/方块/库存/文件、不掷随机数/不模拟生长/不承诺突变必出、不解析 NBT/不按显示名定身份（P030）、不做 UI/扫描/种子预测/团队/服务端。
- **以什么形式**：`addons/crops/model` 内 record/enum/纯函数；`CropCatalog` 为带来源/版本/digest 的不可变目录；`CropSiteReader` 只读 `WorldSnapshot` 产出事实；`CropLightProbe` 注入光强；`MutationResolver` 只列候选；`CropRequirementEvaluator`/`FieldSetValidator` 无副作用；不出现 `Minecraft`/Forge/CropsNH 类。
- **做到什么程度**：7×7 与多田边界/优先级确定；土壤/水/光逐格核验；缺失/未加载/未观测/不支持一律显式 `UNKNOWN`/问题码而非默认通过；突变只给结构候选与相对权重；CropsNH 可选源隔离可用性；实机/CropsNH 实际数据与执行未做，按“未实机+步骤”。
## 2. 上下文与接口（只读）
- **P004/P030**：种子/产物用 `ItemKey` 等规范 `ResourceKey` 身份，不读显示名、NBT 原文或图标；`ItemKey` 必须已由 P030 规范化；缺 key/非法 key 的条目不出现在可用目录，不猜替代物品。
- **P029**：土壤/水/加载态只来自不可变 `WorldSnapshot`/`BlockView`；快照不含光强，光强由 `CropLightProbe` 提供；未加载格不是空气/干田/暗处；不强制加载；世界修订变化/快照过旧→`STALE`，不按旧事实评估。
- **CropsNH 可选**：`CropDataSource` 分为基础源与可选 CropsNH 源；只有模组存在、版本受支持、数据可归一为同一模型时注册；不得 import/硬依赖 CropsNH 类，缺模组零类加载；CropsNH 未就绪仅其条目 `UNAVAILABLE`，基础源继续工作；自定义需求无法映射土壤/水/光三轴时标不可用，不近似。
- **下游**：P122 只读 `CropCatalog`/`MutationResolver`/`FieldSet`/`FieldOrder`；P123 只读 `FieldEvaluation`/`CropField`/需求事实；P124 可持久化田块与计划，但不把执行结果写回模型；P121 不接收任务/库存/世界写回调。
- **模块/失败**：未启用不加载目录、不探测可选模组；启用时加载只读目录并报告来源状态；P122/P123/P124 数据不在本包删除；无模块单例/缓存；失败只影响缺项并诊断，不崩溃/不启动自动动作。
## 3. 精确写集
```text
src/rtsAddons/java/com/gtnhrts/rts/addons/crops/model/
  package-info.java  CropModelModule.java  CropModelDiagnostics.java  CropSpeciesId.java  CropTier.java  CropStats.java
  CropSpecies.java  ParentPair.java  CropRequirement.java  MutationRule.java  MutationCandidate.java  MutationResolver.java
  CropCatalog.java  CropDataSource.java  CropCatalogRegistry.java  FieldShape.java  FieldCell.java  CropField.java
  FieldPriority.java  FieldSet.java  FieldSetValidator.java  FieldEvaluation.java  FieldIssue.java  FieldOrder.java
  CropSite.java  CropLightProbe.java  CropSiteReader.java  CropRequirementEvaluator.java
src/rtsPureTest/java/com/gtnhrts/rts/test/addons/crops/model/
  CropCatalogTest.java  MutationResolverTest.java  FieldGeometryTest.java  FieldRequirementTest.java  FieldPriorityTest.java  CropsNhOptionalTest.java  fakes/
src/test/java/com/gtnhrts/rts/addons/crops/model/CropModelRuntimeTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/crops.model.lang
```
- 只新增上列文件；同目录只允许同族小类型/端口。禁止修改：`build.gradle.kts`、`src/rtsApi/**`、P004/P029/P030/P122/P123/P124/P144 文件、`main`/旧代码、其它源集、共享语言/配置/数据、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.rts.addons.crops.model`）
| 类型 | 关键字段/语义 |
|---|---|
| `CropSpeciesId` / `CropTier` / `CropStats` / `CropSpecies` | 物种 id 为 `modid:name` 规范小写；`nameKey` 仅本地化键，不是身份；`tier>=1`；`growth/gain/resistance` 各 0..31；`seedKeys`/`productKeys` 为 `ItemKey` 集合（不可变）；`requirement` 与来源；非法/重复字段拒绝建条目 |
| `ParentPair` / `MutationRule` / `MutationCandidate` / `MutationResolver` | 亲本对按无向规范排序（A/B 互换同对）；规则含父本/母本集合或对、子代、属性门槛、相对 `weight>0`、来源；解析返回全部可解释候选、未知门槛、不可用项；**不掷骰、不承诺概率/必出、不选唯一结果** |
| `CropRequirement`（`Soil`/`Water`/`Light` 子记录） | 数据驱动：允许土壤 blockId/必需湿度 0..7；水允许方块 id、水平半径（基线 4）、dy 范围（基线 0..+1）；光最小强度与通道；默认值来自数据源并带 digest，不写死在判定函数 |
| `CropCatalog` / `CropDataSource` / `CropCatalogRegistry` | 不可变目录：`speciesById`、`mutationsByPair`、来源/版本/digest、`availableSources`；基础源必选、CropsNH 可选；重复 id/冲突条目拒绝并诊断，不按加载顺序覆盖；缺源/版本不符=该源不可用 |
| `FieldShape` / `FieldCell` / `CropField` / `FieldSet` / `FieldSetValidator` | `FieldShape` 冻结 7×7（局部 `x,z∈[0,6]`，同 y、同维度）；`FieldCell` 角色 `CROP/WATER/UNUSED`，最多 49 格；`CropField` 含 `fieldId/dimension/origin/priority/disabled/cells`；一田最多 49 格、一集合最多 64 田、footprint 不重叠、至少 1 个 `CROP`；非法整批拒绝 |
| `CropSite` / `CropLightProbe` / `CropSiteReader` / `CropRequirementEvaluator` / `FieldEvaluation` / `FieldIssue` | `CropSite` 携带 position、土壤事实（blockId/moisture/loaded）、水事实（允许水源计数/覆盖是否完整）、光事实（blockLight/skyLight/loaded）；未加载/缺探测→`UNKNOWN`；评估输出 `VALID/INVALID/UNKNOWN`、逐格 `FieldIssue` 与 `worldRevision`，不写任何状态 |
| `FieldPriority` / `FieldOrder` / `CropModelDiagnostics` | 优先级 0..100，数值小者先；同优先级按 `fieldId` 自然序；禁用田不参与排序但不删除；`FieldOrder` 仅给稳定次序，不执行；诊断段 `CROPS.MODEL.*`，仅原因/字段/计数，不含坐标明细/显示名/旧数据 |
## 5. 实现规格
- **目录/来源**：`CropCatalogRegistry` 在启用时只读构建目录：基础源 + 可用 CropsNH 源；每个条目带 `sourceId/sourceVersion/digest`；同 id 冲突不覆盖、不合并，标不可用并计诊断；CropsNH 缺失不报错，版本不支持/自定义需求不可映射→其条目不可用；目录不可变，变更只能重建新目录版本；不写资源/文件。
- **物种/突变**：查询用规范 id/`ItemKey`；父本对无向归一；`MutationResolver` 不按名称/相似度回退，未知亲本/属性/门槛→不可用/未知，不产生候选；多个规则同子代保留候选并保留最高相对权重与来源；候选只表示“可能路径”，不保证成功率/顺序，概率与随机性归 P122 且不承诺。
- **田块几何**：`FieldShape` 7×7 局部网格；每田 `origin` 为最小角、同 y、同维度；所有 `CROP` 格须在网格内且无重复，footprint 不重叠；多田最多 64；中心水井/边沟是布局数据不是几何假设；无 `CROP`/越界/跨维/叠格/重复 `fieldId`/优先级越界整批拒绝，零部分评估；禁用田保留定义但不参与顺序。
- **需求评估**：每田每作物格读取 `CropSite`（只读快照；世界修订不匹配/过旧→`STALE`）；土壤：读取已加载 `BlockView`，farmland 的 moisture 由 `stateKey` 0..7 解析，按作物需求定义的允许土壤/最小湿度；非允许土壤/低湿/未加载/无法解析→失败或 `UNKNOWN`。水：以该格为中心水平 ±4、dy 0..+1 统计允许水源，仅已加载格；任一相关区块未加载→`WATER_UNKNOWN`，不当干燥。光：`max(blockLight, skyLight)`（sky 由 `CropLightProbe` 提供已按当前时间/维度调整的值）≥需求；缺探测/不支持→`LIGHT_UNKNOWN`，不按白天/露天推断。三轴全部确定且满足才 `VALID`；任一未知/不满足即 `INVALID`/`UNKNOWN`，绝不“默认通过”。
- **优先级/执行边界**：`FieldOrder` 只按优先级、`fieldId` 排序；禁用田跳过；同优先不随机，不改名称/位置；不估算完成时间/时限；不因字段顺序改变田块合法性；本包不推进轮次/不执行种植。`CropModelModule` 默认关，启用不自动评估/建田/写盘；禁用仅丢内存目录，不删 P122/P124 数据。
- **线程/性能**：模型不可变、评估纯读、可并发读取；无静态可变缓存；`CropSiteReader` 每次基于传入快照有界读取（`maxFields=64`、每田 49 格、固定半径），不触世界/不强制加载/不建线程；O(田数×格数×固定邻域)；异常仅影响当前条目/当前田并转诊断，不崩溃评估其他田。
## 6. 算法预置
- **7×7 与多田**：`FieldShape.SEVEN_BY_SEVEN` 固定 7×7=49 格；局部坐标 `x,z=0..6`；`origin` 为最小角；footprint 互不重叠，单集合上限 64；标准布局可在中心/合适位置放水格，但**不把中心水格当合法性条件**，水/光一律按事实核验；禁用田保留不排序；不自动扩田/合并田。
- **土壤预置**：默认候选 farmland（mod 作物可按数据允许其它方块）；farmland moisture 仅接受 `stateKey=m0..m7`；需求给出 `minMoisture`；未加载、非农田且不在允许表、未知 moisture→失败/未知；不因“看起来湿润/相邻水”猜通过。
- **水预置**：基线允许 `minecraft:water`，数据可覆盖；以作物格为中心水平 ±4、dy 0..+1；只计已加载水源；覆盖不完整→`WATER_UNKNOWN`；中心/邻田水源可共享但须每格独立实读；水不消耗；不把流动水/其它流体自动当水，除非需求数据显式允许。
- **光预置**：`effective=max(blockLight, skyLight)`；`skyLight` 由探针给当前有效值，不由本包按时段/露天猜；需求阈值来自物种/源数据（如 IC2 基线光强由版本化数据表给出）；缺探针/越界/不支持→`LIGHT_UNKNOWN`；光不足不通过。
- **突变预置**：亲本对无向归一；先取同对规则，再核属性门槛/环境要求；输出全部满足结构条件的候选+未知项；权重仅相对排序，不折算概率、不做随机抽样、不保证出现；无父本/未知物种/无规则→无候选而非回退近似种。
- **优先级预置**：`priority∈[0,100]` 小者先；相等按 `fieldId` 字典序；禁用田不参与；无随机/无时间戳排序；只给 `FieldOrder`，由 P122/P124 决定是否执行；不承诺具体轮次或时长。
- **CropsNH 可选**：启动只探测可用性，不加载其类；源版本/digest 与基础源同构才合并；不可归一的自定义需求→该物种/规则 `UNAVAILABLE`，不降级成“满足”；缺模组时基础物种/突变/评估照常。
## 7. 边界表（10 条）
| # | 输入/触发 | 期望行为 |
|---:|---|---|
| 1 | 格越出 7×7、重复格、跨维/不同 y、两田 footprint 重叠、超过 64 田 | `FieldSetValidator` 整批拒绝并给问题码；零部分评估、零写入；禁用田不绕开几何校验 |
| 2 | 中心格无水/非水格、仅远处外部水/邻田水 | 不按“7×7 中心必有水”假定；按每格实际水事实判；有水且已加载覆盖满足才通过，否则失败/未知 |
| 3 | 水平 ±4 外水、dy 不符、流动/其它流体、相关区块未加载 | 不计/不允许或 `WATER_UNKNOWN`；不把未加载当干燥、不把默认流体当任意液体 |
| 4 | 土壤不在允许表、非农田、moisture 低/缺失、未加载 | 对应问题码/`UNKNOWN`；不默认肥沃、不由相邻水推湿度；未加载不当干田 |
| 5 | 光强低于需求、光探针缺失、夜晚/遮蔽导致 sky 低、白天但实际 block light 低 | 不通过或 `LIGHT_UNKNOWN`；不以白天/露天推定；探测值按当前事实，不用墙钟猜 |
| 6 | CropsNH 未安装/版本不支持/来源加载失败/自定义需求不可映射 | 仅 CropsNH 条目不可用；基础源与田评估继续；不加载其类、不猜数据、不近似需求；不崩溃 |
| 7 | 亲本 A/B 顺序互换、多个子代候选、未知亲本/属性不满足、无突变规则 | 无序对查询结果一致；返回全部候选不保证必出；未知/不满足不产候选；不回退相似物种 |
| 8 | 多田优先级相同/越界/禁用/新增删除田 | 优先级越界拒绝；同值 `fieldId` 稳定序；禁用跳过不删除；顺序不改变田合法性、无随机 |
| 9 | 快照过旧/跨维度/未加载、评估异常、空田集合 | 旧快照 `STALE`，不沿用旧结论；跨维/未加载不通过；异常隔离到当前田并诊断；空集合显式空，不崩溃 |
| 10 | 模块禁用/重启用、CropsNH 运行时出现/消失、CropsNH 数据变更 | 禁用丢内存目录不删任何 P124 数据、不自动执行；重启用不自动评估/建田；可选源状态变化须重建目录，旧评估不冒充新事实 |
## 8. 施工步骤
1. 核对 P004/P030 的 `ItemKey` 规范身份、P029 `BlockView` 加载/状态字段与 P107/P011 语言加载方式；确认光探针与可选 CropsNH 源拥有可注入接缝；缺关键接缝写 `BLOCKED`，不私建世界读取/可选类硬依赖。
2. 写 `CropSpeciesId`/`CropTier`/`CropStats`/`CropSpecies`/`ParentPair`/`CropRequirement`/`MutationRule`/`MutationCandidate`/`MutationResolver` 与 `CropDataSource`/`CropCatalog`/`CropCatalogRegistry`，先冻结不可变/来源/冲突规则。
3. 写 `FieldShape`/`FieldCell`/`CropField`/`FieldPriority`/`FieldSet`/`FieldSetValidator`/`FieldOrder`，落实 7×7、多田非重叠、优先级与整批拒绝。
4. 写 `CropSite`/`CropLightProbe`/`CropSiteReader`/`CropRequirementEvaluator`/`FieldEvaluation`/`FieldIssue`，落实加载态、土壤/水/光三轴与 `UNKNOWN` fail-closed；再写 `CropModelModule`/`CropModelDiagnostics`，保持默认关、无写盘/自动动作。
5. 写 §7 十行、CropsNH 可选/异常隔离/语言双键测试；跑 §9；在 GTNH 实例以 IC2 作物和有无 CropsNH 两态核对土壤/水/光/突变/7×7 多田，记录实例/版本/存档/数据源 digest/结果到 PR；未实机项不标完成。
## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAddonsJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.addons.crops.model.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.addons.crops.model.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望 `BUILD SUCCESSFUL`、测试 0 failed；纯测试覆盖 §7 十行、7×7/多田、土壤/水/光未知、突变无向/多候选/不承诺、优先级稳定、CropsNH 可选隔离。静态检查纯模型不 import `net.minecraft`/Forge/CropsNH/旧代码、不出现文件写/线程/可变 `static`；语言双键同集、无硬编码可见文案。**实机：未做**；需在 GTNH 实例验证真实农田/水/光事实、7×7 多田、IC2 与可选 CropsNH 的物种/突变/需求差异、缺模组启动；记录实例/版本/存档/来源 digest/结果到 PR。
## 10. GitHub 交付
- 分支 `pkg/P121-crop-model`（从含 P004/P029/P030 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-crops): add crop catalog, mutation graph, requirements and 7x7 field model`、`test(r2-crops): cover soil/water/light facts, multi-field priority and optional CropsNH`；不合并、不 force push。
- PR 标题 `[P121] 作物数据、突变、需求与农田模型`；标签 `r2` `wave-6` `priority-p2` `module-addons`；里程碑 `R2 W6`。
- 正文按 `04` §5.2：写集；物种/亲本/突变候选、需求三轴、7×7/多田/优先级规则；与 P004/P029/P030/P122/P123/P124 接缝；§7 测试与命令输出；CropsNH 可选说明与实机未做+步骤；偏离/`BLOCKED`。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；测试通过数；实机未做及步骤；偏离/未解决；`BLOCKED`：P030 `ItemKey`/规范化身份不可用、P029 快照/加载态不足以判土壤/水、无光探针接缝、无 CropsNH 受支持数据源或版本映射、C09 持久化接缝不在本包；`NEED_SHARED_CHANGE` 只上报。
## 11. 红线与回执
- 红线：只写 §3；不改 `rtsApi`/P004/P029/P030/P122/P123/P124/P144/`main`/build/CI/旧代码；不写世界/方块/库存/文件/日志；不读 NBT/显示名定身份、不强制加载；不把未加载/缺探测/不支持的土壤/水/光当满足；不掷随机/不承诺突变概率/不保证必出；不硬编码物种/突变表或 import CropsNH 类；不做 UI/团队/服务端；不写悬置项、并列备选或时限承诺。
- 回执：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际文件；命令/通过数；实机未做+步骤；偏离；`BLOCKED` 条件：P030 身份/显示边界不足、P029 缺少方块状态/加载态或光探针、无可验证版本化数据源、CropsNH 数据源无法归一、C09/P124 持久化/调度接缝缺失；`NEED_SHARED_CHANGE` 只报告，不自行扩 API。
