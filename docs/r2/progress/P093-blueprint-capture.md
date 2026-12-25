# P093 · 方块实体、机器配置与覆盖板捕获 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `b81c6e3`**（最终clean分支 `pkg/P093-blueprint-capture @ 0f1dbb9`，基fad3119，提交 `5266c19` feat / `4b7762c` test / `0f1dbb9` docs；2026-12-25 13:14 总控复核合入；最新含P083/P076/P080/P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsArchitectJava r2Check --no-daemon` BUILD SUCCESSFUL 2m38s，**1265 PASSED/0 FAILED** = 纯测试803（既有，189套件bad0）+ r2Test462（既有443+P09319：CapturePrivacy3/CaptureAnchor6/CaptureTest10；全部bad0；P016 ArchUnit/语言/源规则全绿）；与面包旧基线778+436=1214一致无回归。diff16路径=architect.blueprint.capture12生产+src/test2类9+src/minecraftTest CaptureTest10（随r2Test）+交接，仅本包无语言/资源/build/API/旧源。实现：只读抓取流水线(CaptureRequest/RESULT/READSource端口)、CaptureIssueCollector/CapturePrivacyFilter先禁根只计数值不留名、BlockEntityCapture/MachineConfigCapture/CoverCapture/MachineCatalogLookup/CaptureOrientationResolver/CaptureAnchorResolver；隐私禁止根零值、BE白名单typed JSON、目录唯一匹配不猜、朝向取真实状态不默认北、角色/控制器真实pivot、反向选区确定同blueprint；未知方块RTS-BLD-011保留原始id/meta不读raw、不可读014不猜、known无朝向002警告不补facing、限制issues完整稳定排序等详交接。**总控裁决①**：P079实际validator把`cover_faces`作为GEOMETRIC键禁放config，应写入**props**；接受P093在`props.cover_faces`采用规范串 `FACE=coverId@tier{k=v,...};...`（Face声明序/config key字母序/白名单值），按P079 opaque props value保真并由P080几何变换/P081/P082原样保留消费，P093 §5.6“写config”文字以实际P079约束为准纠正并披露，不改P079/P080/P082。**裁决②**：P029实际WorldSnapshot无BE读视图、P054目录无角色位置/覆盖板配置，P093定义只读neutral `ReadSource`端口供P147实机接线，记录CONTRACT-GAP/NEED_SHARED_CHANGE不改共享API/build。**披露接受**：CaptureTest在src/minecraftTest为MC兼容类路径+neutral Facts+合成目录，未真实MC/GT/runClient/实机，不称实机通过；revision变化不自动重取；真实角色/目录/覆盖板/机器与实机待P147；maxBytes归P082；未实机/未打包/无独立reviewer仅总控复核)
- 执行者：面包（dsh-4rxv8）；总控山楂直接派工并同步副队长豆沙
- 分支 / worktree：`pkg/P093-blueprint-capture` @ `.agents/worktrees/P093-blueprint-capture`
- 基线：`rewrite-v2 @ fad3119`（代码 `833dfa4`，59 包，1195/0；最新文档 tip 含 P100 合入）
- 提交：
  - `5266c19` feat(r2-architect)：12 个生产 Java 文件（`architect.blueprint.capture`）
  - `4b7762c` test：3 个测试类、**19 个 `@Test`**（`src/test` 2 类 9 用例 + `src/minecraftTest` 1 类 10 用例）
  - 本交接文档 docs 提交随后（`docs/r2/progress/P093-blueprint-capture.md`）
- 写集：严格 §3 的 **15 个新增文件**（12 生产 + 2 `src/test` + 1 `src/minecraftTest`），无语言/资源/构建/API/旧源/他包改动；未改 P079/P054/P029/P082/P083/P080 等；工作树最终 clean。
- 依赖：P006/P079 冻结类型 `Blueprint`/`BlueprintCell`/`BlueprintMeta`/`BlueprintAnchor`/`Pivot`/`BlueprintIssue`/`StructureRole`/`BlueprintLimits`/`Face`/`GridPos`/`Severity`；`MachineSpec`（P054 API）、`MachineCatalog`/`MachineCatalogEntry`/`MachineSignature`/`MachinePowerKind`（P054 autocore）；P029 `WorldSnapshot`/`BlockView`/`BlockPos`/`Observation`/`PlayerView` 等；P079 纯模型 helpers `BlueprintCaptureSpec`/`BlueprintKeys`/`BlueprintPrivacy`/`PrivacyResult`/`BlueprintRoles`/`BlueprintBuilder`/`BlueprintValidator`/`AnchorResolver`/`PivotRule`/`BlueprintIssues`/`BeFieldCodec`。

## 1. 已完成（实现）

### 1.1 12 个生产文件与职责

| 文件 | 职责 |
|---|---|
| `package-info.java` | 包边界声明：只读、无文件/世界/NBT/AE/库存/网络写、无执行 |
| `CaptureRequest.java` | `(int dimension, BlockPos firstCorner, BlockPos secondCorner, String sourceName, BlueprintLimits limits)`；`bounds()` 归一为 `Bounds(min,max,sizeX,sizeY,sizeZ)`（long、溢出防护、`local()`/`localSize()`/`volume()`）；first/second 原样保留，反向选区归一相同 |
| `CaptureResult.java` | `CaptureResult(Optional<Blueprint> blueprint, CaptureEvidence evidence, String failureCode)`；`success()`/`success(...)`/`failure(...)`；成功必有蓝图、失败必无部分蓝图；`failureCode` 限冻结 `RTS-BLD-001/006/007/014/016`；嵌套 `CaptureEvidence(revision,dimension,firstCorner,secondCorner,size,cellCount,missingCount,privacyFieldsDropped,codes,notes)` 仅诊断、不进蓝图/导出 |
| `CaptureIssueCollector.java` | 收集 `BlueprintIssue`：`warning/blocker/issue/addAll`；稳定排序去重（local x/y/z、整蓝图问题在后；code/severity/detail）；`codes()`、`hasCodeAt`、`countCode`；常量 001/002/006/007/011/014/016；detail 限 1..200、无控制字符、不含值 |
| `CapturePrivacyFilter.java` | P079 `BlueprintPrivacy` 之上的隐私/白名单边界：禁止根（P079 表 + spec，根大小写不敏感加强）先剔除，只累计 `privacyFieldsDropped`，不记名/值/issue；未知字段→`RTS-BLD-014` 只记字段名；其余交 P079 `BlueprintPrivacy.sanitize(blockId, allowedRaw, spec)` 分流 `props(geometry)`/`config`/`beFields` 并经 `BeFieldCodec` 校验；被 P079 丢弃的 typed 值→014 只记字段名；`sanitizeSourceName` 取最后路径段、保留 `[A-Za-z0-9_-]`（连字符保留、其他→`_`）、去尾 `_`/`-`、max64、空→`capture` |
| `BlockEntityCapture.java` | 只读端口 `ReadSource.read(BlockPos worldPos, BlockView block)` → `BlockObservation(knownBlock, readable, meta, properties, typeId, rawFields, covers, role)`；`BlockObservation.plain/unreadable`；观测校验（meta 0..65535、字符串/键长/控制字符、typeId≤256、maps 复制不可变）；`project(...)`：未知方块不读 raw；不可读已知块不检查 raw、记 014、保留 meta/raw block；可读已知块经隐私过滤，剥掉 raw BE 的 `facing/frontfacing/upwards_facing`（只允许真实方块状态提供朝向）；`Projection(knownBlock,readable,meta,props,config,beFields,privacyFieldsDropped)` 排序不可变 |
| `CaptureOrientationResolver.java` | 仅读真实方块状态属性 `facing`/`frontfacing`/`upwards_facing`（键名 trim 小写）→ `Result(present, face, problem)`；值仅接受 6 个 `Face` 名（trim、大小写不敏感）→ valid；缺失=`present=false,problem=""`；非法值=`unsupportedFacing`；多键值冲突=`conflictingFacing`；绝不默认 NORTH，不读 BE/NBT |
| `MachineCatalogLookup.java` | 包装 P054 `MachineCatalog`；`lookup(blockId,stateKey,typeId)`：typeId 空→null；`MATCHED`（唯一 entry）/`UNMATCHED`/`AMBIGUOUS`（candidateIds 排序）；不猜 |
| `MachineConfigCapture.java` | 用目录唯一匹配供 `machineId`；`tier` 仅从观测 `config.tier` 实读并校验 `1..spec.maxTier`（缺则不加默认；非 tier 机 maxTier<=0 拒绝 tier）；`circuit` 仅 `circuitCapable` 且落在 `circuitRange` 内才保留；raw machineId 与目录冲突记 014 字段名，目录身份权威；`validateCommon` 校验：`enabled/autoInput/autoOutput` 布尔归一 true/false；`recipe/mode/inputMode/outputMode/maintenance` token；`voltageTier` 0..1e6（有 matched 时还须 ≤maxTier）；`parallel` 1..1e6；`overclock` 0..1e6；`circuit` 1..24；非法值丢弃→014 只字段名；未知/歧义目录或 machine-like（typeId 非空或 raw 带机器配置 hint）→014 `machine catalog unknown/ambiguous`，丢弃/不写 `machineId`、`tier`，其余安全观测 config 保留；普通已知方块不匹配目录不报 014 |
| `CoverCapture.java` | 按真实面逐面捕获 `Map<Face, Probe>`；`Probe` 状态 `PRESENT/ABSENT/UNSUPPORTED/UNREADABLE`；`CoverReading(coverId,tier,config)`；`capture` → `Result(props)`：支持的覆盖板以 P079 现有几何键 `cover_faces` 写入 **props**（见 §2 偏离），规范串 `FACE=coverId@tier{k=v,...};...`（Face 声明序；config key 字母序；只允许 `COVER_CONFIG_KEYS` 内且 P079 允许的键，value token `[A-Za-z0-9_./:+-]{1,64}`；非法键/值→014 只记面与键名）；`UNSUPPORTED/UNREADABLE`→014 只记面+稳定原因；`ABSENT` 无字段无 issue；不旋转/合并面 |
| `CaptureAnchorResolver.java` | `RoleProbe(readable, roles)`（规范化 `BlueprintRoles`，拒绝 ANY/OPTIONAL 与其他角色混用及不可读带 roles）；`resolve(size, roleProbes, catalogRequiresStructure, spec, collector)`→`Outcome(anchor?, multiblock, failureCode)`：唯一 CONTROLLER 且界内→`AnchorResolver.defaultAnchor(size, CONTROLLER, controller)`（pivot=controller=该局部格）；控制器格越界→`RTS-BLD-001`；多控制器/需要结构时不可读或选区无控制器/结构角色存在却无控制器→`RTS-BLD-014` 无锚点；无任何结构且非目录 requiresStructure→P079 默认 `spec.ruleFor(false)`（standard=ORIGIN，P=A 本地原点，无 controller）；size≤0→006；不可读角色仅在多块语境下记 014 角色/控制器 |
| `BlueprintCapture.java` | 唯一流水线入口：`capture(request,snapshot,source,catalog)` / 带 `BlueprintCaptureSpec baseSpec`；以 `request.limits()` 构造有效 spec；流程与失败语义见 §1.2；用 P079 `BlueprintBuilder` 构建，最终校验 `BlueprintPrivacy.assertClean`、`BlueprintValidator.blocking`、missingCount 一致；不产生部分蓝图；输出确定性 `sha256:` sourceHash 与 P079 自动内容 id `bp_...` |

### 1.2 流水线/错误/证据

1. 校验非空；`snapshot.dimension()!=request.dimension()`→** `RTS-BLD-006`**（`dimensionMismatch`）；`Bounds` 归一并取 long 尺寸，`volume` 溢出防护。
2. 有效上限 `min(request.limits.maxDimension, BlueprintLimits.MAX_DIM=512)`、`min(request.limits.maxCells, BlueprintLimits.MAX_CELLS=262144)`；任一轴超限或体积超限→** `RTS-BLD-007`**（`limitExceeded`）整体拒绝、不截断、不读 source；`maxBytes/maxNbtDepth` 非捕获门槛（`maxNbtDepth` 仍用于 typed BE 字段过滤；`maxBytes` 留给 P082）。
3. 选定区整盒从 `snapshot.blocks()` 建 loaded 索引；任一格缺失或 `loaded=false`→** `RTS-BLD-016`**（note `unloadedCells:<n>`）整体拒绝、无部分蓝图、不调用 source。
4. 逐格按本地 x,y,z 升序（世界 A=min 到 B=max）：调 `source.read(world,block)` 恰一次；null/抛非致命异常→** `RTS-BLD-014`**（`sourceFailed`，不泄异常文本、无部分蓝图；Java `VirtualMachineError`/`ThreadDeath` 重抛）。
5. `!knownBlock`：保留原始 `blockId`/`meta`、空 props/config/beFields、roles ANY，记 **WARNING `RTS-BLD-011`**（local，detail `unknown block`），missingCount++；不读 raw 字段、不当空气。
6. 已知块：`BlockEntityCapture.project` 过滤隐私/白名单；不可读读视图→014 `block entity unreadable`、保留 raw blockId/meta、仍从真实方块 properties 取朝向；可读→`MachineConfigCapture`（目录/配置）、`CoverCapture`（覆盖板）、`CaptureOrientationResolver`（只取真实方块状态朝向）+ 其余允许的方块状态 props，组装 `BlueprintCell`。
   - machine-like（typeId 非空或 raw 带机器 hint 或目录匹配）且无任何朝向值→WARNING `RTS-BLD-002`（`orientation missing`、不加 facing）；属性值非法/冲突→WARNING `RTS-BLD-002`（`orientation <problem>`、不加 facing）；有效朝向→`props.facing=<Face.name()>`；raw BE 的 facing 不参与。
   - 允许的方块状态 props：`BlueprintKeys.isAllowedProp(normalizedKey)` 的几何/非几何键（如 axis/half/connections/ae_facing/output_face）才从 `observation.properties` 补充；朝向键由 resolver 统一；其他不支持属性不读取/不猜测。
   - 隐私字段只累计 `privacyFieldsDropped`（不写 issue/证据名称/值）；未知字段/非法 typed BE 字段/非法机器/覆盖板配置→WARNING 014，detail 只字段名/面+原因，无值。
7. `CaptureAnchorResolver`：如 §1.1。失败→对应 014/001/006，无蓝图（evidence 记已处理格计数/缺失/隐私、codes、note `anchor unresolved`）。
8. 构建：`BlueprintBuilder(limits)` 设 `name/sourceName=sanitizeSourceName(raw)`、`format=R2_JSON`、`formatVersion=1`、`size`、`anchor`、`sourceHash`（本包规范串 SHA-256：revision+size+anchor+cells 的 local/blockId/meta/排序 maps/规范化 roles，不包含世界坐标或维度；同一 revision+选区稳定，反向同值），逐格 `cell`、逐 issue `issue`；`build()` 调 P079 校验。若构造异常/隐私 assertClean 非空/存在 blocking/P079 missingCount 与包内不一致→ `RTS-BLD-014` `modelInvalid` 整体失败（正常路径测试均不会）。
9. 成功 `CaptureResult.success(blueprint,evidence)`：evidence 含 revision、dimension、原始 first/second corner、归一 size、cellCount、missingCount、privacyFieldsDropped、排序 codes、notes（成功为空）；蓝图只含 local 坐标，无世界坐标、玩家、库存/能量/流体/网络/AE/聊天/原材料表。
10. 所有失败 evidence `codes` 含失败码/已有 issue 码；`CaptureResult.failure` 不携带 blueprint。未新增 `RTS-BLD-*` 码；`RTS-BLD-014/016` 因 P079 `BlueprintIssues` 尚无常量，用包内 `CaptureIssueCollector` 常量字符串（001/002/006/007/011/014/016 语义照合同）。

## 2. 偏离/口径与待披露（重要）

1. **覆盖板写入 `props`（几何），不是 `config`**：包说明 §5.6 文字写“记入 config（键名取 P079 捕获规格）”，但实际 P079 `BlueprintKeys` 将 `cover_faces` 归入 `GEOMETRIC`，`BlueprintValidator` 的 config 键检查只允许 `CONFIG_KEYS`/`NON_GEOMETRIC`，几何键放 config 会报 blocking `RTS-BLD-002`。本包遵循已合入 P079 实际冻结规则：覆盖板的唯一冻结键 `cover_faces` 放在 `props`（geometry）；`config` 只放机器/非几何配置。覆盖板字段编码为 `cover_faces` 值：按 Face 声明序 `DOWN,UP,NORTH,SOUTH,WEST,EAST`，`FACE=coverId@tier{k1=v1,k2=v2};...`（config key 字母序；无 config 时 `FACE=coverId@tier`；coverId 限 `[A-Za-z0-9_./:-]{1,128}`；config 值 token 限 `[A-Za-z0-9_./:+-]{1,64}`）。**此编码为 P093 新增约定**（P079 只冻结键名/白名单，未冻结 cover 串格式），P080 变换 faces、P082 编解码/后继必须按此解析/保留；如总控要改编码或改放 `config`（需 P079/P080 裁决），需新指示/后续包，不在本包私改 P079。已实际测试 EBF 的 DOWN/UP/NORTH 不同 tier/配置与不支持/不可读覆盖板 014。
2. **BE typed 字段值须是 P079 `BeFieldCodec` JSON tag 字符串**（如 `{"string":"red"}`、`{"int":5}`），不是裸字符串；真实 P147 读只读 view 后需映射为这种字符串；非法/超 `limits.maxNbtDepth` 的 typed 值被 P079 `sanitize` 拒绝并丢字段+014（只字段名）。机器 `config` 值是普通字符串（布尔/整数/token），覆盖板 config 是 token 串。未知/危险字段不进入 `beFields`。
3. **P029 实际 WorldSnapshot 没有 BE/NBT/配置/覆盖板读视图**（仅 BlockView blockId/stateKey/tags/loaded/observation 与 MachineView 能力摘要）；P054 `MachineCatalog` 也只有机器签名/规格，无配置键值/覆盖板/控制器位置。因此本包定义只读端口 `BlockEntityCapture.ReadSource`（纯 neutral `BlockObservation`）供 P147/MC 集成注入；`capture` 仍只消费 P029 immutable snapshot + P054 `MachineCatalog` + 该只读端口。无需改共享 API/build（不属 Option B），但**真实 MC/GT 读取适配、真实机器/覆盖板捕获未包含在本包**；P029 无 BE 读视图属已识别接缝/缺口，已在回执披露。
4. **未实机**：`CaptureTest` 放在 `src/minecraftTest`、随 `r2Test` 在 MC 兼容类路径运行，但只用 neutral Facts + 合成的 P054 `MachineCatalog`（Fixture 模拟 `gt.electric_blast_furnace`、`railcraft.coke_oven` 目录条目与覆盖板）验证逻辑；没有读取真实 World/TileEntity/GT/IC2/Railcraft 类、没有 `runClient`、没有 GTNH 2.9.3 存档/EBF/Railcraft 实机记录。**不得声称实机通过**；P054 实际 `MachineCatalogTable` 在 `rtsAutomation`（rtsArchitect 非其依赖），本包不直接 import，由调用方注入 `MachineCatalog`；真实目录/角色/配置/覆盖板需 P147 实机核对。
5. **锚点/角色仅来自观测 `RoleProbe`**（不猜角色/控制器，不用点击格=控制器；无结构角色且目录不要求结构时 P079 默认 P=A 原点）；P054 目录不提供控制器格/角色，P147/结构探针必须实读。目录 entry matched `requiresStructure=true` 或任意结构角色存在而无控制器/不可读/多控制器→**整体失败 014 无部分蓝图**；越界控制器/枢轴→001；不存在默认结构控制器假设。
6. **目录不认识的机器/歧义机器**：只要 typeId 非空或 raw 带机器 hint 或目录歧义→WARNING 014（detail `machine catalog unknown/ambiguous`），保留原始方块、其他白名单安全观测 config（如 mode）保留，**不写 machineId/tier、不写默认配置**；未知机器不强制 anchor 结构（默认无 controller→原点），按“保留原始方块并记 014”口径。P054 `maxTier` 只用于校验观测 tier 上限，不用于补写 tier；没有真实 tier 观测时 config 无 tier。
7. **隐私**：`privacyFieldsDropped` 只计数；禁止根匹配在 P079 `FORBIDDEN_ROOTS`/spec 基础上加根大小写不敏感匹配（更保守）。未知字段名会写入 `RTS-BLD-014` detail（只字段名/键名，规范要求，不含值）；typed 非法字段只字段名；覆盖板不支持/不可读只面+原因 token；不输出 raw BE 值/异常原文/聊天/库存/容器/能量/流体/网络/AE/玩家数据。`CaptureEvidence` 含原始第一/二角（§4/§5.6 允许的选区诊断），但绝不写入 `Blueprint`/`BlueprintCell`/输出文件；`Blueprint` 只 local 坐标。`sourceName` 清洗为中性文件/区域名，最多 64、只留 `[A-Za-z0-9_-]`；无法自动识别任意玩家名（调用方应传区域/文件名，不传玩家名）；路径段/控制字符被去除。
8. **输入来源只读边界**：生产零 MC/Forge/反射/MM/旧 `com.gtnhrts.building.*` import、零文件/网络/线程/静态可变/System.out；不写 World/NBT/文件/库，不放置/拆除/右键/输入注入/团队/服务端。`BlockObservation.rawFields` 可能含禁止字段（测试用），`CapturePrivacyFilter` 为纵深防御丢弃且不转储；真实 ReadSource 不应主动读取容器/能量/网络。`BlockObservation` 构造复制并不可变 map；`WorldSnapshot`/source 输入不修改。
9. **失败/限制口径**：006=维度不匹配/边界非法（Bounds 归一总正；resolver size≤0 也 006）；007=有效维度/格数超限，硬上限 `BlueprintLimits.MAX_DIM=512`、`MAX_CELLS=262144` 与 request limits 取小，整拒绝不截断；016=选定区任一缺失/loaded=false，整拒无部分蓝图且不读 source；014=source null/throw、控制器/结构角色不可读/缺失/歧义、模型自检异常；001=控制器/锚点越界（直接 resolver 可触发；整包管线中控制器来自选区内格一般不出界）；002/011/014 单元格级可恢复问题作为 WARNING 保留在成功 Blueprint 的 issues/meta.warnings 与 evidence codes，不使整体失败（除上述控制器/source 致命 014）。`RTS-BLD-002` 只列方向/属性不支持，不新增码。`RTS-BLD-011` 每个未知格一条、missingCount=未知格数（去重格），P079 builder 与证据一致。
10. **revision 一致/重取**：本包固定消费传入的单个 immutable `WorldSnapshot` revision，所有格/证据同 revision；没有 live WorldQuery 因而**不实现“捕获中 revision 变化→自动重取”**（无读数来源可比较/重取）；调用方/P147 需在每次快照后调用 capture，若世界变化用新快照重调，不混修订不写缓存。未做 `runClient`；未改 P029。
11. **不产出**：无 P080 变换/锚点公式世界坐标、无 P081 差异/材料表、无 P082 编码/导出、无 P083 库、无 P091/092 放置/拆除、无 P112 UI、无蓝图持久化/文件/库覆盖。`Blueprint` 无材料表；捕获不读材料清单/不信任文件自带材料表（本包不从文件读任何蓝图）。
12. `maxBytes` 非捕获门槛（test limits.maxBytes=1 仍成功）；`maxNbtDepth` 用于 typed BE 字段 sanitize；P082 导出/解码自行校验 `maxBytes`；`BlueprintBuilder` 的 sourceHash 为本包规范串 SHA-256，P082 导出可重算/覆写 `meta.sourceHash='sha256:'+hex`，不影响捕获确定性。

## 3. 验证（ASCII 镜像 + 真实 ASCII Gradle home）

环境：独立 ASCII 镜像 `%TEMP%\\r2-p093-capture`（复制本分支 `src/` 与构建脚本；共享真实 ASCII `GRADLE_USER_HOME` 副本；JDK25 启动、工具链 JDK17 编译/测试），未在中文路径直接跑 Gradle，未改 build/CI/版本。

1) 生产编译
```powershell
.\\gradlew.bat compileRtsArchitectJava --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 2m 46s`（初跑，0 error；后续源改动均经最终整树编译重新通过）。

2) 定向
```powershell
.\\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.blueprint.capture.*" --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 58s`；**3 类 / 19 tests / 0 failures / 0 errors / 0 skipped**（最终版在整树中再次全绿）：
- `CapturePrivacyTest` **3**：禁止根全族（Items/Inventory/Fluid/Energy/network/AE/owner/player/chat/team/uuid/pos/world/dimension）丢弃只计数、蓝图/证据/输出零泄漏（secret 值/路径/玩家名）；sourceName 清洗；未知/危险/非法 typed BE 字段 014 仅字段名无值、隐私只计数；未知字段不进入 props/config/beFields、白名单 typed 值保留；输入 raw/snapshot 未改、每格 source 恰读一次。
- `CaptureAnchorTest` **6**：controller 真实局部位置→pivot/controllerCell 不取点击格；反向选区同 Bounds/Blueprint/BlueprintId/sourceHash、firstCorner 各自保留；无结构/无控制器默认 P=A 原点；结构角色缺 controller/controller role 不可读/多 controller/目录 requiresStructure 无 controller →014 无部分蓝图；越界 controller→001、size 非法→006、非法 RoleProbe 拒绝；同 revision 重捕确定性、每格只读一次。
- `CaptureTest`（`src/minecraftTest`，10）：EBF 真实机型/East 朝向（raw BE facing SOUTH 被忽略）/完整机器配置/tier/circuit/typed BE/三面覆盖板（DOWN/UP/NORTH 不同 tier+config，EAST 不支持、WEST 不可读、NORTH 非法 config 键均 014 无值）/锚点/隐私计数；Railcraft coke oven+普通石头无默认 tier、方向/axis 捕获、原点锚；未知方块保留 raw blockId/meta+011 WARNING、missingCount=1、空属性、无隐私值；不可读普通方块保留块+014；不可读 EBF controller→014 整体失败；朝向缺失/非法/冲突→3 条 002 WARNING 且无默认 NORTH、有效 ` east `→EAST；未加载/缺失格→016 整体失败、无 source 读；维度错配→006、maxDimension/maxCells 与冻结 512/262144→007 不截断不读 source、maxBytes=1 不影响捕获；source null/throw→014 无部分蓝图无异常文本泄漏；未知/歧义目录→014 保留原始方块且不写 machineId/tier；非法配置值（machineId 冲突、tier99、circuit x、enabled maybe、voltageTier9）→014 仅字段名、安全值保留。

3) 整树最终（最后一次源码/测试修改后）
```powershell
.\\gradlew.bat r2Check --no-daemon --console=plain
```
→ `BUILD SUCCESSFUL in 2m 8s`；JUnit XML：
- `rtsPureTest`：**182 classes / 778 tests / 0 failures / 0 errors / 0 skipped**（P093 无纯测试，基线全绿；P016 ArchUnit/语言/源码守卫通过）
- `r2Test`：**95 classes / 436 tests / 0 failures / 0 errors / 0 skipped**（基线 `fad3119` 417 + P093 19）
- 合计 **1214 PASSED / 0 FAILED**（基线总控实测 1195 + 本包 19）；无红灯/占位测试。
- 未执行：`runClient`/实机 GTNH 2.9.3；未打包/安装/联网/push/合并。

## 4. 边界表 9 行覆盖

| # | 边界 | 实现/测试 |
|---:|---|---|
| 1 | 真实机器 EBF/Railcraft/带覆盖板 | `CaptureTest.capturesMachineModelTierOrientationConfigAndPerFaceCoversReadOnly`（合成 EBF 事实+P054目录，覆盖板各面）；`capturesRailcraftCokeOvenAndPlainBlocksWithoutInventingDefaults`（合成 Railcraft coke oven）；**仅无头 neutral Facts，非实机** |
| 2–3 | 方向读不到/不在 6 面；目录不认识/控制器不可读 | `CaptureTest.missingInvalidOrConflictingOrientationIs002…`（缺/非法/冲突 002 无默认 NORTH）；`unknownOrAmbiguousMachineCatalogIs014…`（014 不写 machineId/tier）；`unreadablePlainBlock…UnreadableController…`；`CaptureAnchorTest.missingUnreadableOrAmbiguousControllerFails014…`（角色不可读/缺/多/目录需结构无 controller→014 无蓝图） |
| 4 | 各面覆盖板/tier/配置/不支持 | `CaptureTest.capturesMachine…`（DOWN/UP/NORTH 不同 tier/config、EAST 不支持、WEST 不可读、NORTH 非法 config 键丢并 014 无值；`cover_faces` props 编码；不读容器/网络） |
| 5 | 锚点/控制器/结构角色/反向 | `CaptureAnchorTest.reverseSelection…`、`controllerPivotUsesRealControllerPosition…`、`noControllerUsesP079OriginDefault…`、`missingUnreadableOrAmbiguousController…`、`anchorOutOfBoundsAndInvalidSize…`；`CaptureTest` EBF/覆盖板锚点 |
| 6 | 隐私零泄漏 | `CapturePrivacyTest.forbiddenPrivacyFieldsAreDroppedCounted…`（14 类禁止根、计数、无值/名/路径/玩家名）、`allForbiddenRootFamilies…`（15 键循环、源名清洗、filter 无泄漏）；`CaptureTest.capturesMachine…`/`unknownBlock…` 输出不含 secret；`BlueprintPrivacy.assertClean` 空 |
| 7 | BE 白名单/未知/危险字段 | `CapturePrivacyTest.unknownDangerousAndInvalidTypedFieldsYield014…`（未知/自定义非法 JSON/隐私字段；014 字段名无值；白名单 typed color 保留）；`CaptureTest.unreadablePlainBlock…`、`invalidMachineConfigValuesAreDroppedWith014…`、`unknown…`；`CapturePrivacyFilter` 交 P079 sanitize |
| 8 | 未知方块/未加载/超限 | `CaptureTest.unknownBlockIsPreservedAsMissing011…`（raw blockId/meta 保留、011 WARNING、missingCount=1、非空气）；`unloadedOrMissing…016…`（整体无部分蓝图不读 source）；`invalidDimensionAndLimitsReject006Or007…`（006 维度/007 dim/cells/冻结 512/262144、不截断、无 source 读；maxBytes 留 P082） |
| 9 | 反向选区/原文件与库/材料 | `CaptureAnchorTest.reverseSelection…`（同 Bounds/Blueprint/anchor、firstCorner 证据保留）；`repeatedCapture…`（同 revision 确定性、每格只读一次）；生产无文件/库/材料/写入 import/API；`Blueprint` 无材料表字段、P093 不读文件/材料表；`BlockEntityCapture.ReadSource` 只读，输入未改 |

## 5. Caveat / 未完成 / 后继

- **本包不能声称真实机器/覆盖板实机通过**：真实 MC/GT 适配（World/TileEntity/NBT/真实 P054 目录/结构角色/覆盖板读取）由 P147/实机集成提供 `BlockEntityCapture.ReadSource` 与 `MachineCatalog`；`CaptureTest` 仅 MC 兼容无头环境用 neutral Facts 模型测试，未运行 `runClient`，未读 GTNH 2.9.3 存档/真实 EBF/Railcraft/覆盖板。
- **覆盖板编码约定**需 P080/P082/P083/P112/总控知晓：`cover_faces` 在 `props`，格式见 §2.1（与包说明 §5.6 文字 config 偏离，因实际 P079 校验冻结）；如要求改口径或加入 P079/P080 的官方编码，请裁决并在后继包处理。
- **P029 BE 视图缺口**：已在 §2.3 说明；本包用只读端口，不直接 World、不改 P029/P054。真实 P147 映射需如实供 `knownBlock`/`readable`/meta/properties/typeId/rawFields/covers/RoleProbe，禁止写 NBT/强加载/读容器。
- **未完成/不在本包**：P080 变换/锚点公式、P081 差异/材料、P082 编解码/导出、P083 库、P091/092 执行、P112 UI、P147 真 MC 适配；revision 自动重取未实现（无 live query；调用方用新 snapshot 重调）；材料表不涉及；无实机记录。
- **验证范围**：仅上述 ASCII 镜像 `compileRtsArchitectJava`/定向 `r2Test`/整树 `r2Check` 1214/0；未打包/未安装/未推送/未合并；工作树 clean（docs 提交后）。
- 待豆沙预复核并转山楂终审；不自行合并/push。
