# P079 · 蓝图模型、捕获规格与锚点 — 交接

- 状态：**DONE_WITH_CAVEAT · DONE_PENDING_MERGE**（16生产+6纯测试，自验/整树全绿；未实机、无捕获/IO）
- 分支/worktree：`pkg/P079-blueprint-model` @ `.agents/worktrees/P079-blueprint-model`；基于 `rewrite-v2@cdc1bab`（含P047/P056/P033/P106等）
- 执行者：杏仁（dsh-l2nba）；最后更新：2026-12-25 11:30
- 提交：`79ee2d3 feat(r2-blueprint): add blueprint model, anchor, role and privacy rules`（16生产）+ `69731a7 test(r2-blueprint): cover privacy, model, version, anchors, digest and BE codec`（6纯测试）+ 本交接 docs 提交。
- 写集：仅新增 `src/rtsArchCore/java/com/gtnhrts/rts/archcore/blueprint/model/`（16文件）+ `src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/blueprint/`（6文件）+ 本交接。未改API/构建/CI/旧源/语言/资源/其它docs/他人worktree；零MC/Forge/Gson/GT/旧代码。

## 公开接口（FQCN `com.gtnhrts.rts.archcore.blueprint.model`）

- **`BlueprintIssues`**：冻结 selector 常量 `ANCHOR_OUT_OF_BOUNDS=RTS-BLD-001`、`UNSUPPORTED_STATE=002`、`BOUNDS_INVALID=006`、`LIMIT_EXCEEDED=007`、`FORMAT_UNSUPPORTED=008`、`MODEL_CORRUPT=009`、`FORMAT_TOO_NEW=010`、`BLOCK_MISSING=011`；11个 `WARN_*` 常量与 `WARNING_TOKENS`；`issue(code,local,severity,detail)`、`blocker`、`warning`、`info`、`droppedField(local,fieldName)`、`isWarningToken`、`isBlocking`（仅 `RTS-BLD-*`+BLOCKER）、`onlyBlocking`、`warningCodes`。`detail` 只写原因/字段名，从无字段值。
- **`BlueprintKeys`**：`GEOMETRIC` 冻集=`facing,frontfacing,upwards_facing,cover_face,ae_facing,output_face,cover_faces,connections,axis,half`，另 `isGeometric` 接受 `conn_DOWN|UP|NORTH|SOUTH|WEST|EAST`；`CONFIG_KEYS`=`machineId,tier,recipe,mode,enabled,autoInput,autoOutput,inputMode,outputMode,circuit,voltageTier,parallel,overclock,maintenance`；`NON_GEOMETRIC`=CONFIG_KEYS + `color,signal,display,activity,burnTime,cookTime,progress,tankMode,pumpMode`；`BE_FIELDS`=NON_GEOMETRIC + `energyMode,tierHint,channel,sideMode`；`FORBIDDEN_ROOTS` 严格为包§5.4列出的 `Items/Inventory/inventory/Fluid/Fluids/fluids/Energy/energy/EU/network/Network/AE/ae/player/Player/owner/Owner/team/uuid/chat/pos/world/dimension`；`root/isForbidden/isConfig/isNonGeometric/isAllowedProp/isAllowedBeField`。禁止根对本包所有判定优先。
- **`BlueprintVersion`**：`Compatibility {READ_WRITE,READ_ONLY,UNSUPPORTED,TOO_NEW}`；`Check(format,version,compatibility,readable,writable,code){valid()=code==null&&readable}`；`classify(format,version)`、`canRead/canWrite/code/currentWriteVersion`。矩阵与包§6一致：R2 读1写1，>1→010，≠1/≤0→008；NBT legacy0只读、1读写、>1→010、<0→008；Sponge2/3只读、>3→010、<2→008；Litematic4/5/6只读、>6→010、<4→008；BG0/1只读、>1→010、<0→008；写目标仅 R2_JSON1/VANILLA_NBT1，其余currentWriteVersion抛IAE；null format按008。未实现任何解析/序列化/迁移。
- **`BlueprintRoles`**：`normalize(roles)` 空/null→`[ANY]`、忽略null、去重、按 `StructureRole` 声明序；`isValid`（ANY/OPTIONAL仅可单独，否则与多角色并存非法）；`validate(roles,local)` 非法→BLOCKER006；`isMultiblock(Blueprint)`/`(BlueprintAnchor,Collection<BlueprintCell>)` = controllerCell存在或任一格角色∈{CONTROLLER,CASING,HATCH,COIL}；`controllerCount`。
- **`BlueprintLimitsSupport`**：`standard()`=`(16777216,262144,512,32)`；`withinBytes/withinCells/withinDimension/withinDepth`；`limitIssues(blueprint,limits)` 检查轴/格数/typed beFields深度（不截断）；`dimensionIssues(size,limits)` 非正→006、超maxDimension→007。
- **`BeFieldCodec`**：嵌套 `record Tagged(String type,Object value)`（公开构造器强校验）；工厂 `byteValue/shortValue/intValue/longValue/floatValue/doubleValue/boolValue/stringValue/compoundValue/listValue`；`encode(Tagged)` 产出规范JSON标签串（对象仅一键；compound键按自然序排序；无多余空白/末尾换行；字符串转义控制/引号/反斜杠，可保留非ASCII）；`decode(json[,maxDepth])` 严格解析（重复键/未知标签/错类型/范围溢出/非整数标签带小数或指数/NaN或Infinity/尾随输入/非法转义均IAE）；`normalize(raw,maxDepth)`、`sanitize→Optional<String>`、`validationCode(raw,maxDepth)`→null有效/`RTS-BLD-007`过深/`RTS-BLD-009`非法；`depth(Tagged)` 叶=1、每个compound/list嵌套+1（规范根=1）。
- **`PrivacyResult`** record `(geometry,config,beFields,issues)`：三map按key排序不可变；`props()`别名=geometry；issues副本。**`BlueprintPrivacy`**：`sanitize(blockId,rawBeFields[,BlueprintCaptureSpec])` 先剔禁止根（即使spec被直接构造为允许也优先），再 `facing/...`→geometry、CONFIG_KEYS→config、其余白名单→beFields（值经BeFieldCodec.normalize）；表外/非法typed/超深均丢弃并以 `WARN_BE_FIELD_DROPPED`（detail仅字段名）记录，不静默保留；`assertClean(Blueprint)` 扫每格props/config/beFields，任一禁止根→BLOCKER `RTS-BLD-002`，detail仅 `forbidden privacy field: <key>` 不含值，返回List（可能空）。
- **`BlueprintCaptureSpec`** record `(limits,allowedBeFields,forbiddenRoots,singleBlockRule,multiblockRule)`：`standard()` 用标准limits+BlueprintKeys.BE_FIELDS+FORBIDDEN_ROOTS+ORIGIN/CONTROLLER；`isForbidden/isAllowedField/ruleFor(boolean|Blueprint)/withExtraAllowedBeFields(extra)`；扩展只追加且过滤任何禁止根；纯策略，不执行捕获。
- **`PivotRule`** enum `ORIGIN,CONTROLLER`。**`AnchorResolver`**：`DefaultResult(anchor,issues){valid()}`；`defaultAnchor(size,rule,Optional<GridPos> controllerCell)`→ORIGIN `Pivot(0,0,0)`且无controller；CONTROLLER 需c存在且在界，返回Pivot(c)+controller(c)，缺失→006、越界→001且不夹取；`inBounds(size,p)`；`validate(GridPos,BlueprintAnchor,Collection<BlueprintCell>)`/`validate(Blueprint)`：pivot越界→001、controller越界→001、controller与唯一CONTROLLER角色格必须一一对应（有c无/多个CONTROLLER或不在c、无c有CONTROLLER→006）；显式anchor可pivot≠controller（仅默认规则使二者相等）。不实现世界公式C=W−T(P)。
- **`BlueprintValidator`**：`validate(Blueprint[,BlueprintLimits])` 返回去重issue列表（含原issues+生成项，不改输入）；`blocking(...)` 只保留BLOCKER；`missingCount(issues,cellLocals)`。检查：meta.cellCount、meta.missingCount 与 `code=RTS-BLD-011 && local∈cells` 去重数一致（否则009）；blueprintId非空、sourceHash非空（009）；format/version分类码008/010；size非正006/超限007、cellCount>maxCells007；cells键==cell.local（009）、local界内（006）；roles规范化合法（006）；props表外键/禁止根以外→BLOCKER002，config非CONFIG/NON_GEOMETRIC→002，beFields非白名单→002；typed beField非法→009、超深→007（不丢cell）；assertClean禁止根→BLOCKER002；anchor/controller问题001/006；011 severity必须WARNING否则009。未知方块不删除不改id；011仅WARNING不阻断（P081可升级）。缺省标准limits。
- **`BlueprintBuilder`**：每实例可变但无静态状态；`BlueprintBuilder([limits])`、`from(Blueprint)`、`blueprintId/name/sourceName/format/formatVersion/sourceHash/size(...)/anchor(...)/pivot/controllerCell/cell/cells/issue/declaredWarnings/limits()` fluent；`cell`统一做 `BlueprintRoles.normalize` 并以local为key；`build()` 统一生成 `meta.cellCount`、missingCount、warnings（declared+issues中所有WARNING code去重）、缺省 `blueprintId="bp_"+contentHash前16hex`（先算id再校验），然后调用 Same Validator，返回可能含BLOCKER的Blueprint（不抛、不截断、不丢cell）；sourceName/name默认空串，sourceHash默认空（不替用户伪造，未提供→009 invalid），format默认R2_JSON/version1。`BlueprintModel` facade：`builder()`/`builder(limits)`、`validate`、`isValid`（无BLOCKER；仅WARNING仍valid）、`blockingIssues`、`normalize`（经Builder规范roles/重算meta，不删内容/不改blockId）、`contentHash/contentId`。
- **`BlueprintDigest`**：`sha256(byte[])` 小写hex；`contentBytes(Blueprint)`/`contentHash(Blueprint)`/`contentId(Blueprint)`=`bp_`+hash前16hex。内容字节：长度前缀域 `"rts.blueprint.content.v1"` →size(x,y,z) →pivot(local) →controller可选标记+坐标 →cells数 →按 `cell.local` (x,y,z)升序每格 `(local,blockId,meta,props,config,beFields,roles)`；字符串UTF-8带int字节长度前缀；int大端；空map=`{0字节}`；map key按自然序；roles经normalize按枚举序；**忽略name/blueprintId/source*/meta/issues/warnings**；不依赖SHA实现状态。P081/P082必须调本函数，不要自写另一套digest。

## 偏离 / caveat / 需总控知悉

1. **键表细化**：包/ C06只给出禁止根与几何键/P080消费名，未逐项枚举全部BE/NON_GEOMETRIC/CONFIG键；本包按§5冻结了上列小allow-list（GEOMETRIC严格按P080列出的名字+conn_*；CONFIG_KEYS包含machineId等；NON_GEOMETRIC/BE_FIELDS为最小安全集），全部在 `BlueprintKeys` 常量与本文档公开；P093/P080/P082请按这些常量消费，如需新增安全键由P079后续裁决/在本包修订，不在别包私自加名。
2. **002用途**：按P079 §5.1 props表外→模型层记`RTS-BLD-002`；`assertClean`只要求BLOCKER未指定码，本实现统一用 `RTS-BLD-002` 表示禁止/表外状态键（C06原始语义为TRANSFORM_UNSUPPORTED但P079明确复用给props表外）。006用于bounds/roles/controller一致性；007 limits；008 unsupported format；009 meta/typed/tamper；010 too new；001 anchor；011 missing warning。未新增任何错误码/警告token。
3. **版本009口径**：矩阵对所有非null format的整数version都给出明确结果（readable/write/008/010），`BlueprintVersion`不另造“非法组合”；`RTS-BLD-009`用于meta计数/源哈希/id/键不一致、非法typed beFields等模型损坏。若总控认为某format/version组合应009而非008/010，请裁决（当前严格按§6矩阵）。
4. **`assertClean`返回类型/码**：返回List<BlueprintIssue>，不抛异常/不返回boolean；只扫cell的props/config/beFields（不扫name/sourceName/detail/文本值）；命中禁止根才BLOCKER；空/合法返回空。sanitize的raw禁止根先于白名单；直接构造spec允许`Items`仍被isForbidden优先剔除，已测。
5. **BeFieldCodec**：实现纯JDK严格JSON tag parser/serializer，不新增Gson/JSON依赖；未知标签/错类型/非法值抛IAE（validator映射009、过深007）；privacy对invalid typed丢弃并WARN_BE_FIELD_DROPPED不保留原串；float/double经有限校验后规范Double.toString；depth按Tagged根=1，compound/list嵌套层+1。`sanitize`用Optional；未来导入P082可按validationCode映射009/007。
6. **Builder** 非冻结/不可变类（per-instance mutable，构建后产物Blueprint不可变）；`from(bp).build()`规范roles并重算meta但保留cell内容（含未知方块），可能把外部非法角色组合保留为非法并产生006而不静默修复成合法；sourceHash不自动生成（P082/P093必须传），缺省sourceHash空会产生009；缺省id为内容摘要前16hex，name/id/source不计摘要。
7. **Digest字节布局为本包自定 deterministically**（非C06逐字节冻结）；域字符串和长度前缀编码已公开在本文；跨包一律调用`BlueprintDigest`。已验证同内容不同name/id/issues/warnings/source/插入序/角色重复顺序摘要相同；角色/属性/锚点/size/block改变摘要改变。未与旧RTS/Gson摘要互操作（不做迁移）。
8. **无捕获/无IO/无实机**：P079不读世界/不读NBT/JSON文件/不建资源/不写P093适配；真实捕获、材料、放置、施工、保护、结构成型、库/索引均不做。`BlueprintCaptureSpec`仅策略+默认PivotRule。未跑真实捕获/导入/导出；P080/P081/P082/P093负责各自消费与实机适配。**未实机、未打包、无独立reviewer（仅自验），待总控复核**。
9. 未改README（禁止本包外docs），仅本交接。P106 docs等其它进展不影响本分支；最终基线cdc1bab（高于总控通知750a170，为当时本地最新主线，包含更多已合入包）。

## 验证证据

> 当前会话 TEMP ASCII镜像 `p079-build-ascii` + 离线完整 `GRADLE_USER_HOME`；JDK25 daemon/JDK17 工具链。

| 验证 | 命令 | 结果 |
|---|---|---|
| P079 定向纯测（最终源码） | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.blueprint.*" --console=plain` | `BUILD SUCCESSFUL in 36s`；6类 **20 tests /0 failures /0 errors /0 skipped**：BlueprintModelTest6、BlueprintPrivacyTest3、AnchorModelTest3、BlueprintVersionTest2、BlueprintDigestTest3、BeFieldCodecTest3。覆盖§7全部12边界（反向/乱序cells同摘要；pivot/controller越界001；controller/角色三种006+合法；标准/小限额dim513/cells/深度007不截断；未知方块保留011警告missingCount去重/不删不改id；禁止根16项与白名单优先级、geometry/config/beFields分流、WARN不含值；typed合法全10标签往返、非法/NaN/∞/范围/未知/深度32/33；版本全矩阵/只读不可写；同内容不同name/issues/source/warnings/插入序同摘要、内容变更变摘要、bp_id16hex+sha256标准向量；空/重复/ANY/OPTIONAL/isMultiblock/by-anchor/controller；捕获规格ORIGIN单块/CONTROLLER多块缺c006与带c合法）。 |
| 全树门禁（最终提交树） | `gradlew.bat compileRtsArchCoreJava r2Check --console=plain` | **BUILD SUCCESSFUL in 2m 4s**；JUnit XML `rtsPureTest` **164 classes /687 tests /0 failures /0 errors /0 skipped**（基线纯667+P07920；含P016 ArchUnit/语言/源码守卫全绿），`r2Test` **38 classes /148 tests /0 failures/0 errors/0 skipped**；合计 **835 PASSED /0 FAILED**。 |
| 静态/越界 | 文件计数/import搜索/git diff --cached --check | 16生产（含package-info）+6测试+本交接；生产包只引用api.blueprint/JDK（无MC/Forge/Gson/GT/旧代码/automation/addons/ui/core/IO/时间/线程）；无静态可变缓存；仅§3新增路径，未改其它文件。 |
| 实机 | — | **未实机**（纯模型/校验/纯内存digest；无世界/BE捕获、无导入导出、无施工/实机测试）。 |

## 回执 / 给后继

```text
P079 回执
- 结论：DONE_WITH_CAVEAT（自验/整树全绿，待总控复核；未实机）
- 文件：16生产（archcore.blueprint.model）+6纯测试（com.gtnhrts.rts.test.archcore.blueprint）+本交接；无其它修改
- 测试：P079 6类20/20；整树 rtsPureTest687/0（164类）、r2Test148/0（38类），合计835/0
- 实机：未做；无捕获/NBT/JSON文件/迁移/差异/材料/施工/MM/网络
- 主要偏离：§3冻结键表细化；assertClean用RTS-BLD-002 BLOCKER；版本009口径；Builder sourceHash需调用方提供；Digest字节布局自定需统一调本函数。详见本文。
- 给后继：P080 消费 AnchorResolver/BlueprintRoles.isMultiblock/BlueprintKeys（GEOMETRIC含conn_*，NON_GEOMETRIC原样）；P081 用 BlueprintIssues/BLUEPRINT missingCount/BlueprintDigest.contentHash(byte统一)；P082 用 BlueprintVersion/BlueprintPrivacy(PrivacyResult geometry→props/config/beFields)/BeFieldCodec/BlueprintDigest.contentId，并写 meta.sourceHash='sha256:'+hex（P079只校验非空）；P093 用 BlueprintCaptureSpec/BlueprintKeys/PrivacyResult、真实BE只读白名单、未知方块交011；P083消费Blueprint模型/内容id不另立锚点。
```

## 下一步

- 待总控复核合入；如认为键表/002/reason需调整，在本包写集内追加修正提交（不改API/C06/P080等）。P106已合入无需再交；未自行合并/推送。
