# P096 · 线缆/管道类型、连接规则与图模型

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P096 · 线缆/管道类型、连接规则与图模型 |
| 模块 / 源集 | `architect` 域（纯算法）；`rtsArchCore`（`archcore.wire.model`；零 MC/Forge/GT/Gson/旧代码）；测试 `rtsPureTest` |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-H |
| 前置包 | P006（`api.wire`/`api.blueprint`/`api.build`）、P029（快照/`BuildWorldView` 约定）、P030（`ItemKey` 身份约定） |
| 后继包 | P097（路由）、P098（放置/回读）、P103（诊断）、P142（基准） |
| 写集 | 见 §3（`archcore/wire/model` 与 `rtsPureTest/.../archcore/wire`） |
| 完成后仓库状态 | 5 族规则、显式端点、交叉/拐角/接头/复用相容、连接位/图/网络分量/所需件可纯测；无路由/放置/读世界 |
| 引用不重定义 | API `api.wire.*`、`api.blueprint.{GridPos,Face}`、`api.build.{BuildWorldView,BlockIdentity}`、`api.resource.ItemKey`、`api.core.CancelToken`；不定义第二套线缆/载荷/端点/图类型；不实现 `WiringRouter` |

## 1. 四层边界
- **做什么**：在 `archcore.wire.model` 冻结 5 族语义（`GT_CABLE`/`GT_FLUID_PIPE`/`GT_LASER`/`AE_CABLE`/`OC_CABLE`）、`WireTypeSpec`/`WireTypeCatalog`（`cableId`→方块/元数据/`ItemKey`/拐角件/接头件/端点件/最大连接数）、显式端点校验（`pos`=端点格、`side`=连向端口的面、端口格=`pos+δ(side)` 不入路径）、6 位连接位与面序、交叉/共格/接头/复用/拐角/端点规则、`WireGraph`（节点/边/连接位/所需件/网络分量/交叉接头/分叉）及 `WireGraphBuilder`/`WireGraphValidator`（预期图 vs 回读图），作为 P097/P098 的唯一规则源。
- **不做什么**：不实现 A*/成本/预算/取消（P097）；不读世界、不实现 `BuildWorldView`/`WireObservedView`（P098 适配 P029）；不构造真实 `cableId`/物品映射（P098 `ForgeWireTypeCatalog` + P030 规范身份）；不放置/拆除/开窗/点击/合成输入（P098）；不判负载/频道/电压（P098）；不定义接线路由/执行新 API 类型；不写任务/UI/网络/团队/服务端。
- **以什么形式**：不可变 record/枚举 + 无状态纯工具；输入 `WiringSpec`/`WireConstraints`/`WireEndpoint`/`ItemKey`/`GridPos`/`Face` 与包内 `WireObservedView`；输出 `WireGraph`/`WireRuleIssue`/`WireRuleCheck`/`WireReuseDecision`；无 IO、无全局可变、无线程；失败只用 C06 `RTS-BLD-*`（`022/023/024/025`），不新增码。
- **做到什么程度**：`compileRtsArchCoreJava` 与 4 个纯测试通过；5 族矩阵、显式端点、交叉不连、显式接头、拐角件、复用安全续接、连接位/网络分量/回读对比可由签名与测试直接判定；不声称路由/放置/实机可用。

## 2. 上下文与接缝
- 只读：C06 §2、§3、§4.7–§4.8、§4.10、§5、§6 #16–#18、§7；P006 §4；P029（快照/`BuildWorldView` 约定）；P030（`ItemKey` 规范，不读显示名）；P097/P098；`04 K3/K8`；不读旧代码/研究。
- **P006/C06**：引用 `WiringFamily`（5 值）、`WireEndpoint(pos,side,family,cableId)`、`WireConstraints(maxLength,maxBends,avoid,canPassThroughMachines,minSeparation)`、`WiringSpec(wiringId,dimension,family,cableId,endpoints,constraints,junctionAllowed,reuseExisting)`、`WireRoute(path,connections,requiredBlocks,loadStates,materialCost)`、`WireResult(route,failureCode,failureAt,detail)`、`LoadState`、`BuildWorldView(chunkLoaded,blockAt,isReplaceable,cableIdAt,connectionsAt,revision)`、`BlockIdentity`、`ItemKey`；只读 `WireConstraints.WIRE_MAX_NODES=4096`/`WIRE_MAX_LENGTH=1024`/`WIRE_MAX_BENDS=256`，不重定义；不实现 `WiringRouter`。
- **P029/P030/P098**：`WireObservedView`（`loaded`/`wireAt`/`siteAt`/`revision`）由 P098 适配器从 P029 快照 + 真实连接位/方块实体/保护分类构建；P096 不读世界、不构造 NBT/显示名；`WireTypeSpec.itemKey` 由 P030 规范身份提供；真实 GT/AE/OC 的 `cableId`/`blockId`/`meta` 只由 P098 `ForgeWireTypeCatalog` 给出，P096 不猜 id。
- **P097**：消费 `WireFamilyRules`/`WireTypeCatalog`/`WireEndpointValidator`/`WireSiteRules`/`WireReuseRule`/`WireJunctionRule`/`WireConnections`/`WireGraphBuilder`；路由失败映射到 `WireResult`；P097 不得另写 bit 顺序、拐角、交叉、复用或端点规则。
- **P098/P112/P103/P142**：P098 将回读图交 `WireGraphValidator`，放置件取 `WireGraph.requiredPieces()`，只在连接位/异线共格/交叉违规时用 `025`；P098 不复制规则表；P112/P103 只读 `WireGraph`/`WireRuleIssue`；P142 可作基准输入。

## 3. 精确写集
```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/wire/model/{package-info,WireFamilyRule,WireFamilyRules,WirePiece,WireTypeSpec,WireTypeCatalog,WireConnections,WireObservedCell,WireSiteClass,WireSiteRules,WireObservedView,WireReuseDecision,WireReuseRule,WireJunction,WireJunctionRule,WireRuleIssue,WireEndpointValidator,WireRequiredPiece,WireGraphNode,WireGraphEdge,WireNetwork,WireGraph,WireGraphBuilder,WireGraphValidator}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/wire/{WiringRulesTest,WireGraphModelTest,WireFamilyRuleTest,WireEndpointRuleTest}.java
```
- 24 个生产文件 + 4 个测试文件；不建资源/语言片段；禁止修改：`src/rtsApi/**`、`src/rtsArchCore` 其它包、`build.gradle.kts`、P029/P030/P097/P098 文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约、类型与错误码
- 引用不重定义：`WiringFamily`/`WireEndpoint`/`WireConstraints`/`WiringSpec`/`WireRoute`/`WireResult`/`LoadState`/`BuildWorldView`/`BlockIdentity`/`GridPos`/`Face`/`ItemKey`；`CancelToken` 仅由 P097 A* 消费，本包不建长操作取消入口；不实现 `WiringRouter`。
- 规则类型：`WireFamilyRule`（`connectionSource{EXPLICIT,AUTO}`、`supportsJunction`、`cornerRequiresMirror`、`endpointPieceRequired`、`colorSensitive`、`voxelSensitive`、`defaultMaxConnections`）、`WireFamilyRules.standard()` 冻结 5 族；`WirePiece(blockId,meta,itemKey)`；`WireTypeSpec(family,cableId,blockId,meta,itemKey,Optional<WirePiece> cornerPiece,junctionPiece,endpointPiece,boolean junctionConnects,int maxConnections)`；`WireTypeCatalog`（`of(List<WireTypeSpec>)` 校验唯一/非空/族一致/激光必有拐角件/接头件仅支持族；`find(family,cableId)`；`EMPTY` 合法但任何规格→`023`）；`WireJunction(pos,family,Set<String> networkIds,int mask,boolean connectsNetworks)`；`WireJunctionRule`；`WireRuleIssue(code,pos,detail)`、`WireRuleCheck(valid,issues)`、`WireEndpointValidator.check(spec,catalog)`。
- 位/观察/图类型：`WireConnections`（`Face` 序 `DOWN,UP,NORTH,SOUTH,WEST,EAST`→bit 0..5；`opposite`、`delta`、`bit`、`count`、`has/with/without`、`edge(a,b)`）；`WireObservedCell(pos,blockId,meta,cableId,connectionMask,junction,loaded)`；`WireSiteClass{FREE,REPLACEABLE,SAME_WIRE,OTHER_WIRE,MACHINE,AVOID,UNLOADED,UNKNOWN}`；`WireSiteRules`；`WireObservedView`（`loaded(pos)`、`Optional<WireObservedCell> wireAt(pos)`、`siteAt(pos)`、`revision()`）；`WireReuseDecision{REUSE,OCCUPIED,CROSS_NOT_CONNECTED,UNSUPPORTED,STALE}`；`WireReuseRule`；`WireJunctionRule`；`WireRequiredPiece(pos,blockId,meta,itemKey,Face attachFace,PieceKind kind)`；`WireGraphNode(pos,family,cableId,Set<String> networkIds,int mask,boolean endpoint,boolean junction,boolean reused)`；`WireGraphEdge(from,to,Face face,networkId,existing)`；`WireNetwork(networkId,family,cableId,Set<GridPos> cells)`；`WireGraph`（`nodes/edges/networks/requiredPieces/connectionCounts()/connectionCount(pos)/bends()/length()/endpoints()/isConnected()`）；`WireGraphBuilder.build(spec,path,catalog,observed)`；`WireGraphValidator.validate(spec,expected,observed)`。
- 错误码：仅 `022`（无路/被占/超长/超弯/超节点/未加载/未知/回读缺块）、`023`（不支持族/型号/拓扑/件组合）、`024`（端点/路径非法、端口缺失）、`025`（异线非法共格、交叉/接头/连接位违规）；`026` 由 P098 负载阶段使用，本包不产；不新增 `RTS-BLD-*`；目录/入参编程错误抛 `IllegalArgumentException`，不冒充契约码；`detail` 用稳定 token（`unsupported-family`、`endpoint-invalid`、`cross-not-connected`、`junction-required`、`corner-piece-missing`、`unloaded` 等）。

## 5. 实现规格
1. **族矩阵**：`GT_CABLE`/`GT_FLUID_PIPE`：`EXPLICIT` 连接位、可显式接头、直连拐角、端点件可选；`GT_LASER`：`EXPLICIT`、无接头、拐角必须 `cornerPiece`、端点件必需并按 `side` 朝向、复用仅直行或既有点位；`AE_CABLE`/`OC_CABLE`：`AUTO` 邻接、无接头、直连拐角、端点件可选；颜色/体素由 `cableId` 精确相等，不做模糊匹配；物品管/其它族不新增枚举→`023`。
2. **端点/路径**：端点 ≥2 且互异；每个端点 `family`/`cableId` 必须等于 spec；`side` 非空且不得等于端点格到相邻路径格的方向；`path` 6 邻接、轴对齐、无重复、首尾/全部端点均被覆盖；端口格 `pos+δ(side)` 不在 path、不放置、不扣料；端点格连接位含 `side`；单格路径（两端点相邻）合法；重复/不足/错族/错型/端点入 `avoid`→`024`/`023`。
3. **连接位/拐角/所需件**：相邻路径格互相置 bit；端点置 `side` bit；拐角=两相邻 bit 非对向，直线=对向；弯数=拐角数；`GT_LASER` 拐角格所需件=cornerPiece，其它族=线缆件；接头格=junctionPiece；端点格=endpointPiece（存在则）否则线缆件；每格至多一件，优先级 `endpoint > junction > corner > cable`，族规则要求两件不可兼得→`023`；`requiredPieces` 按 `(x,y,z)` 排序。
4. **交叉/共格**：不同 `cableId`/不同接线不得同格；路径格已有异型线→仅当 `junctionAllowed && 族 supportsJunction` 且显式接头时允许共格（由 `WireJunctionRule` 生成 `WireJunction`），否则 `025`（`failureAt`=该格）；`junctionConnects=true` 才合并连通分量，默认 `false`→交叉不连；同格不得推断连接；`junctionAllowed=false` 或族不支持时不得共格。
5. **接头/分叉**：度 >2 或共格必须显式接头件；`junctionAllowed=true` 且族支持才可生成；否则需分叉的拓扑：族不支持→`023`（`junction-unsupported`），仅开关关闭→`022`（`junction-required`）；`WireJunctionRule` 校验接头格件、连接位、`connectsNetworks`、网络集合；不把相邻当接头。
6. **复用**：仅 `reuseExisting=true` + 同族同 `cableId` + 安全续接；`WireReuseRule` 判：非端点件/非他网接头、`existingCount+newBits≤maxConnections`、激光拐角仅当既有点位=cornerPiece、`AUTO` 族相邻同型可合并但不得跨异型；可复用→继承既有 bit 并标 `existing=true`；`reuseExisting=false` 同格→占用 `022`；异型同格→`025`；复用格不重复计材料；不继承异型/异网连接。
7. **穿越/障碍**：`WireSiteClass`→准入：`FREE`/`REPLACEABLE` 可放（替换由 P098 复核）；`SAME_WIRE` 复用/占用；`OTHER_WIRE` 交叉/接头；`MACHINE` 不可入；`AVOID`（机器正面/维护/保护折叠）不可入；`UNLOADED`/`UNKNOWN` fail-closed；`canPassThroughMachines=true` 仅允许 `SAME_WIRE` 的机器格复用穿越，不授权向机器格放线；不把未加载/未知当空气；保护裁决不在本包，由 P098 折入 `avoid`/`AVOID`。
8. **图构建/校验**：`WireGraphBuilder` 合并路径与回读既有格，节点按 `(x,y,z)`、边按 `(from,to)`、网络按 `networkId` 排序；`connections`=popcount(mask)；`requiredPieces` 每格一件；`WireGraphValidator` 逐格核对 loaded/blockId/meta/cableId/mask（新格严格全等；复用格=既有|路径；`AUTO` 族允许邻接自动连接但不得出现异型/异网位）、端点端口位、拐角/接头/端点件、交叉不连、全端点同网连通；不符→`025`（连接/交叉）或 `022`（缺块/障碍/回读失败），缺端口→`024`；不判负载（P098）。
9. **线程/幂等**：图构建/校验 `@AnyThread` 只读不可变入参；不持有世界对象；O(路径+回读格)；无随机/墙钟/IO；输入集合与路径不被修改；同输入同图同 issues 顺序。

## 6. 算法预置
- **6 位序/对向**：`DOWN↔UP`、`NORTH↔SOUTH`、`WEST↔EAST`；`edge(a,b)` 在 a 置 `bit(a→b)`、在 b 置对向 bit；`count(mask)` 用 `Integer.bitCount`；`connectionCounts()` 只含 `mask!=0` 的格并按 `(x,y,z)` 排序。
- **端点/路径模型**：`path[0]` 与 `path[last]` 及分叉端点均为端点格；端口格=`pos+δ(side)`，不入 path/`requiredPieces`/材料；端点格 mask 含 `side` bit 与路径入边 bit；端点的 `side` 与首步方向相同→`024`；两端点相邻时 path 长度 2，仍各含自己的 `side` bit。
- **拐角/所需件优先级**：`endpointPiece`（若配置）> `junctionPiece`（若接头）> `cornerPiece`（若拐角且族要求）> 线缆件；直线格不换件；激光端点件按 `side` 给出 `attachFace=side`；拐角 mirror 的 `attachFace` 取路径入射/出射面（P098 据此朝向）。
- **复用继承/网络**：复用节点 `mask=existing|path`，`reused=true`；交叉接头 `connectsNetworks=false` 时各网络分量保持独立；`true` 时按接头合并分量；`EXPLICIT` 族只按显式 bit/接头连通，`AUTO` 族观察图把 6 邻接同型号线缆视为已连通（仍须回读确认），不因相邻推断异型连通；`isConnected` 要求全部端点在同一分量且端口位存在。
- **校验优先级**：逐格按 `024`（端点/端口）>`025`（交叉/连接/共格）>`023`（不支持/件冲突）>`022`（缺块/障碍/未加载）取主码，全部 issue 保留；失败不产出可执行图，不部分放置/扣料。

## 7. 边界表（9 行）
| # | 边界输入 | 必须结果 | 对应测试 |
|---|---|---|---|
| 1 | 5 族矩阵、未知/未注册 `cableId`、GT 物品管 | 各族规则按 §5.1；未知型号/物品管 `023`；不新增枚举/不猜型号 | `WireFamilyRuleTest` |
| 2 | 端点错族/错型/重复/不足/入 avoid/`side` 与首步同向 | `024`；不猜端口；端口格不入 path；路径含全部端点 | `WireEndpointRuleTest`、`WiringRulesTest` |
| 3 | 非 6 邻接/重复格/缺端点/超长 | `024`/`022`；不生成图；不部分放置；单格路径合法 | `WireEndpointRuleTest` |
| 4 | 异型同格、`junctionAllowed` 开/关、族不支持接头 | 未显式接头→`025`；开关关→`022`；族不支持→`023`；仅显式 junction 可共格 | `WiringRulesTest` |
| 5 | 交叉接头 `connectsNetworks=false/true`、三通/分叉 | 默认不合并网络；`true` 才合并；分叉需接头，缺件拒绝；不推断连接 | `WireGraphModelTest`、`WiringRulesTest` |
| 6 | 直线/拐角、激光无 mirror、端点件朝向、件冲突 | 连接位/弯数正确；激光拐角无件→`023`；端点件按 `side`；每格一件、优先级确定 | `WireGraphModelTest` |
| 7 | 复用开/关、同型/异型、激光拐角、继承既有连接 | 同族同型安全续接→继承 bit、`reused=true`、不扣料；关复用→`022`；异型→`025`；激光拐角仅既有点位 | `WiringRulesTest` |
| 8 | 机器/AVOID/未加载/未知格、`canPassThroughMachines` | 全部阻塞且 fail-closed；开关仅放行同型复用穿越；不当空气；保护由 P098 折入 | `WiringRulesTest` |
| 9 | 回读缺块/多连/异网位/缺端口/端点不连通 | 新格严格、复用格继承、`AUTO` 邻接；违规→`025`/`022`/`024`；不判负载、不伪造 `VERIFIED` | `WireGraphModelTest` |

## 8. 施工步骤
1. 读 §2；核对 P006 `api.wire` 字段/`BuildWorldView` 与 `WireConstraints` 常量、P029/P030 约定；缺字段/常量→`BLOCKED`，不改 API。
2. 写 `WireConnections`/`WireSiteClass`/`WireObservedCell`/`WireObservedView`/`WireRuleIssue`/`WireReuseDecision`/`WireRequiredPiece`；固定 6 位序与对向。
3. 写 `WireFamilyRule`/`WireFamilyRules`/`WirePiece`/`WireTypeSpec`/`WireTypeCatalog`/`WireSiteRules`/`WireReuseRule`/`WireJunctionRule`/`WireEndpointValidator`；族规则只用 C06 值，不猜 id。
4. 写 `WireGraphNode`/`WireGraphEdge`/`WireNetwork`/`WireGraph`/`WireGraphBuilder`/`WireGraphValidator`；落 4 个纯测试覆盖 §7；跑 §9；自检零 MC/Gson/旧代码；提交 PR。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsArchCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.wire.*" --console=plain
.\gradlew.bat r2Check --console=plain
Select-String -Path (Get-ChildItem src\rtsArchCore\java\com\gtnhrts\rts\archcore\wire\model -Filter *.java) -Pattern "net\.minecraft|net\.minecraftforge|cpw\.mods|org\.lwjgl|com\.gtnhrts\.(?!rts)|JsonParser\.parse(String|Reader)"
```
期望：编译/`rtsPureTest`/`r2Check` 通过、4 个测试类 0 failed；第 4 条无匹配；`r2Test` 不被本包改动；**实机：未做**（纯规则/图，无运行面；真实 GT/AE/OC 连接位、镜像、颜色/体素由 P098 在 GTNH 实例按 `04 K10` 验证）。

## 10. GitHub 交付
- 分支 `pkg/P096-wiring-rules`（从含 P006/P029/P030 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-wire): add cable/pipe family rules, connection bits and wire graph`；PR 标题 `[P096] 线缆/管道类型、连接规则与图模型`；标签 `r2` `wave-4` `priority-p1` `module-archcore` `wire`；里程碑 `R2 W4`；正文按 `04 §5.2`：24+4 文件、5 族矩阵、端点/交叉/接头/拐角/复用规则、图模型与回读校验、C06 #16–#18 对应、命令输出、未实机+步骤、偏离/未解决；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写路由/放置/读世界/负载/UI/任务/网络/团队；不新增 `RTS-BLD-*` 或族/端点/负载类型；不猜 `cableId`/`blockId`/端口；不把交叉当互连、不把相邻当接头、不默认合并网络；不复用异型/不安全续接；不把未加载当空气；不把负载写成 `VERIFIED`；不写占位选择/备选方案/排期。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；命令/通过数；实机未做+步骤；偏离/未解决（P006 缺 `WireConstraints` 常量/字段、P098 未提供真实 `WireTypeSpec`、`BuildWorldView` 无连接位方向 → `CONTRACT-GAP`）；给后继：P097 用 `WireFamilyRules`/`WireTypeCatalog`/`WireEndpointValidator`/`WireSiteRules`/`WireReuseRule`/`WireJunctionRule`/`WireGraphBuilder`；P098 用 `WireGraphValidator`/`WireGraph.requiredPieces()`；P112/P103 只读 `WireGraph`/`WireRuleIssue`。
