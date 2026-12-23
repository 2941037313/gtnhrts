# P079 · 蓝图模型、捕获规格与锚点

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P079 · 蓝图模型、捕获规格与锚点 |
| 模块 / 源集 | `rtsArchCore`（纯；零 MC/Forge/GT/Gson/旧代码） |
| 重要度 / 波次 / 并行组 | P0 / W4 / W4-A |
| 前置包 | P006（`api.blueprint`/`api.build`）、P030（身份规范化约定） |
| 后继包 | P080、P081、P082、P083、P093、P095、P099、P100、P101、P112 |
| 写集 | 见 §3（`archcore/blueprint/model` 与 `rtsPureTest/.../archcore/blueprint`） |
| 完成后仓库状态 | 模型/锚点/角色/版本/隐私/摘要可编译并通过纯测试；无 MC、无 NBT、无捕获实现 |

## 1. 目的与四层边界

- **做什么**：冻结蓝图内容模型与不变量（`Blueprint`/`BlueprintCell`/`BlueprintMeta`/`BlueprintIssue` 的构建、校验、规范化）、锚点默认与合法性（`Pivot`/`controllerCell`/`PivotRule`）、结构角色规则、格式版本读/写分类（`BlueprintVersion`）、BE 白名单与隐私排除（`BlueprintPrivacy`/`PrivacyResult`/`BlueprintKeys`）、`beFields` 类型化字符串（`BeFieldCodec`）、确定性内容摘要（`BlueprintDigest`）和 P093 捕获规格（`BlueprintCaptureSpec`）；输出是 P080/P081/P082/P093 共用的唯一模型入口。
- **不做什么**：不做第一角/局部坐标换算与 `T`/阵列/控制器世界落点（P080）；不做差异/材料/放置计划/占用/保护（P081/P086）；不做格式读取/导出、NBT/JSON、方向 metadata 归一（P082）；不做世界捕获/方块实体读取（P093）、库/索引/版本（P083）、结构模板/成型（P084/P085）、施工/放置/拆除/布线/MM（P086–P102）；不写 MC 适配、反射、旧代码；不含团队/服务端/网络/权限。
- **以什么形式**：`com.gtnhrts.rts.archcore.blueprint.model` 下不可变 record、枚举与无状态纯工具；输入输出只用 `api.blueprint`/`api.core` 与 JDK；集合 `copyOf`；无全局可变状态、无 IO、无线程；阻断用冻结 `RTS-BLD-*` 码 + `BlueprintIssue`，警告用 `WARN_*`（不是错误码，不参与控制流）。
- **做到什么程度**：`compileRtsArchCoreJava` 与 P079 六个纯测试通过；C06 §4.1/§4.8、§3.1–§3.3 中的模型、锚点、角色、版本、隐私、摘要可由签名与测试直接判定；不声称捕获、导入、变换、施工或实机可用。

## 2. 上下文与接缝

只读：`C06` §2–§6（类型/公式/错误码/边界 #6、#7、#22）、`P006` §4、`P001`（源集与命令）、`04` §2–§5、`02` §9/§14、`09` ADR-10、`06` §T15、`P030` 身份规范；不读旧代码与研究长文。
- **P080**：消费 `AnchorResolver`（锚点默认/校验）、`BlueprintRoles.isMultiblock`、`BlueprintKeys`、`BlueprintDigest`；第一角/`A,B,size`/本地换算、`T`/阵列/控制器公式、`002/003/004/005` 归 P080。
- **P081**：消费缺失格 `011` 判定、`BlueprintDigest.sha256`、`meta.sourceHash`、`missingCount`；材料只由内容推导，不信任文件材料表。
- **P082**：消费 `BlueprintVersion`、`BlueprintPrivacy`（`PrivacyResult` 分流 `props/config/beFields`）、`BeFieldCodec`、`BlueprintDigest.contentId`；写 `BlueprintMeta`/`sourceHash`（`sha256:`+hex）/`blueprintId`/`anchor`/`roles`。
- **P093/P083/P095/P100/P101**：捕获消费 `BlueprintCaptureSpec`/`PivotRule`/`BlueprintKeys`/隐私分类，不另写白名单；库/选择/MM 只读蓝图与锚点，不另立锚点语义，不写 NBT、不模拟右键。

## 3. 精确写集

```text
src/rtsArchCore/java/com/gtnhrts/rts/archcore/blueprint/model/{package-info,BlueprintModel,BlueprintBuilder,BlueprintValidator,AnchorResolver,BlueprintRoles,BlueprintKeys,BlueprintPrivacy,PrivacyResult,BeFieldCodec,BlueprintVersion,BlueprintLimitsSupport,BlueprintDigest,BlueprintCaptureSpec,PivotRule,BlueprintIssues}.java
src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/blueprint/{BlueprintPrivacyTest,BlueprintModelTest,BlueprintVersionTest,AnchorModelTest,BlueprintDigestTest,BeFieldCodecTest}.java
```
- 共 16 个生产文件 + 6 个测试文件；不新增/不改其它文件、不建资源目录；禁止修改：`src/rtsApi/**`、`src/rtsArchCore` 其它包、`build.gradle.kts`、P001–P078 及他人文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约、类型与错误码

- API 类型（P006 提供，不重定义）：`Blueprint`/`BlueprintCell`/`BlueprintMeta`/`BlueprintIssue`/`BlueprintAnchor`/`Pivot`/`Bounds`/`GridPos`/`StructureRole`/`BlueprintFormat`/`Severity`/`BlueprintLimits`。`CancelToken` = `com.gtnhrts.rts.api.core.CancelToken`（C01/P002：`isCancelled()`、`none()`）；本包不消费、不重定义、不建同名类型；不定义 `ItemKey`。
- 本包类型：`BlueprintModel`（构建/校验/规范化入口）；`BlueprintBuilder`（收集 cell/anchor/issue，统一生成 `meta`/`cellCount`/`missingCount`/`warnings`/缺省 `blueprintId`）；`BlueprintValidator`（不变量→issues）；`AnchorResolver`（锚点默认/越界/控制器一致性）；`BlueprintRoles`（归一/组合合法性/`isMultiblock`）；`BlueprintKeys`（几何/非几何/配置/禁止根冻集）；`BlueprintPrivacy`+`PrivacyResult`（白名单与分流）；`BeFieldCodec`；`BlueprintVersion`；`BlueprintLimitsSupport`；`BlueprintDigest`；`BlueprintCaptureSpec`+`PivotRule`；`BlueprintIssues`（`WARN_*` 与 issue 构造）。
- 错误码只用 C06 §5：`001` 锚点越界、`006` 范围/角色非法、`007` 超限、`008` 版本不支持、`009` 模型/元数据不一致、`010` 版本过新、`011` 未知方块，**不新增 `RTS-BLD-*`**；警告码（`BlueprintIssue.code`，非错误码）只有 `WARN_BE_FIELD_DROPPED`、`WARN_BE_UNAVAILABLE`、`WARN_LEGACY_MIGRATED`、`WARN_ENTITIES_IGNORED`、`WARN_ANCHOR_DEFAULTED`、`WARN_ROLE_DEFAULTED`、`WARN_OVERLAP_ALLOWED`、`WARN_CONFIG_UNREADABLE`、`WARN_MATERIAL_IGNORED`、`WARN_REGION_OVERLAP`、`WARN_OPTIONAL_KEPT`，未列场景不得造码，阻断用 `RTS-BLD-*`。
- 字段绑定：`meta.cellCount == cells.size()`；`missingCount` = `issues` 中 `code=RTS-BLD-011`、`local` 非空且命中 `cells` 的去重格数；`issues` 不进内容摘要；`sourceHash` 为 `sha256:<64 hex>`（P082 计算），P079 只校验非空；`blueprintId` 非空，默认 `bp_`+内容摘要前 16 hex；锚点只存局部坐标。

## 5. 实现规格

1. **内容/范围/限制**：只含方块身份/状态、必要 BE 白名单 `beFields`、`config`（含可选 `machineId`）、`roles`、`anchor`、`meta`、`issues`；不含库存/物品/流体/能量/私人网络/AE 存储/玩家/坐标/聊天/实体；`props` 只允许 `BlueprintKeys` 几何键 + 非几何白名单，表外键在模型层记 `002`；`size` 每轴 `1..MAX_DIM(512)`、`local ∈ [0,size)`、`cells` 键与 `cell.local` 一致；字节/格/尺寸/深度超限→`007`，不截断、不部分接受，`standard()` = `(16777216, 262144, 512, 32)`。
2. **锚点/角色**：`ORIGIN`→`Pivot(0,0,0)`；`CONTROLLER`→要求 `controllerCell` 存在且 `Pivot=controllerCell`；`pivot`/`controllerCell` 越界→`001`；`controllerCell` 与唯一 `CONTROLLER` 角色格一一对应（否则 `006`）；`BlueprintRoles.normalize`：空→`[ANY]`、去重、按枚举声明序，`ANY`/`OPTIONAL` 只能单独出现（否则 `006`）；`isMultiblock` = 有 `controllerCell` 或任一格角色 ∈ `{CONTROLLER,CASING,HATCH,COIL}`；单块默认原点，多方块默认 `controllerCell`。
3. **版本**：按 §6 分类；`meta.format` 与 `meta.formatVersion` 一致（R2 为 1）；非法组合→`009`，前缀不支持→`008`，高于支持→`010`；写目标仅 `R2_JSON`（1）与 `VANILLA_NBT`（1），其余→`008`。
4. **隐私**：`sanitize(blockId, rawBeFields)` 先判 `FORBIDDEN_ROOTS`（`Items/Inventory/inventory/Fluid/Fluids/fluids/Energy/energy/EU/network/Network/AE/ae/player/Player/owner/Owner/team/uuid/chat/pos/world/dimension`，键路径含点号前缀）→ 丢弃并记 `WARN_BE_FIELD_DROPPED`；再按白名单分流：几何键→`geometry`、`CONFIG_KEYS`→`config`、其余白名单→`beFields`；表外丢弃并告警，禁止根优先；`assertClean(Blueprint)` 对任一 map 命中禁止根记 `BLOCKER`。
5. **`beFields` 类型化**：值为规范 JSON 类型标签：`{"byte":n}`、`{"short":n}`、`{"int":n}`、`{"long":n}`、`{"float":n}`、`{"double":n}`、`{"bool":true}`、`{"string":"..."}`、`{"compound":{...}}`、`{"list":[...]}`；键排序、无 NaN/Infinity、深度 ≤ `MAX_NBT_DEPTH`；非法/超深→丢弃并告警或 `007`（导入时 `009`）；`config`/`props` 保持普通字符串。
6. **摘要/缺失**：`contentHash` = SHA-256（小写 hex）覆盖 `size`+`pivot`+`controllerCell`+按 `local` 升序的 `(local,blockId,meta,props,config,beFields,roles)`；排除 `name`/`blueprintId`/`source*`/`issues`/`warnings`；`contentId="bp_"+前16hex`；`sha256(byte[])` 供 P081/P082 复用；未知方块不删除、不改 `blockId`（保留原名或 `legacy:<id>`）、不当空气，`011` 为 `WARNING`（P081 升级为阻断）。
7. **捕获规格**：`BlueprintCaptureSpec.standard()` = 标准限制 + 默认白名单/禁止根 + `PivotRule`；单块 `ORIGIN`、多方块 `CONTROLLER`；要求 P093 归一方向入 `props`、不捕获库存/能量/网络/玩家/实体、未知方块保留 `011`、不读材料表；P079 不执行捕获。

## 6. 算法预置

- **锚点默认**：`defaultAnchor(size, ORIGIN, _)` = `BlueprintAnchor(Pivot(0,0,0), empty)`；`defaultAnchor(size, CONTROLLER, c)` = `BlueprintAnchor(Pivot(c), c)`，`c` 缺失→`006`；`C = W − T(P)` 与控制器落点归 P080，本包只保证 `P`/`c` 是合法局部坐标。
- **版本分类**（读/写/过新→`010`/不支持→`008`）：`R2_JSON` 读 1、写 1、>1→`010`、≠1→`008`；`VANILLA_NBT` 读 legacy 0 与 1、写 1、>1→`010`、<0→`008`；`SPONGE_SCHEM` 读 2/3、不可写、>3→`010`、<2→`008`；`LITEMATIC` 读 4/5/6、不可写、>6→`010`、<4→`008`；`BUILDING_GADGETS_JSON` 读 legacy 0 与 1、不可写、>1→`010`、<0→`008`。
- **隐私路径**：键路径 = 顶层键或 `a.b`；命中禁止根先丢；白名单扩展只能由 `BlueprintCaptureSpec` 追加且不得覆盖禁止根；冲突时禁止优先；不把告警当控制流。
- **摘要规范**：字段按固定顺序拼接，字符串带长度前缀、集合按 `local`/键排序、空 map 写 `{}`；`roles` 按枚举序；`sourceHash` 与内容摘要互不替代；`missingCount` 只计命中 `cells` 的 `011` 去重数，`BlueprintValidator` 与 `BlueprintBuilder` 双向核对，不一致→`009`。

## 7. 边界表（12 行）

| # | 边界输入 | 必须结果 | 对应测试 |
|---|---|---|---|
| 1 | 正向/反向/跨轴框选（由 P080 归一后传入同 `size`/cells） | 同 `Blueprint`、同内容摘要、同 `blueprintId`；不隐式丢最低层 | `BlueprintDigestTest`、`AnchorFormulaTest`（P080） |
| 2 | 锚点越界 | `pivot` 或 `controllerCell` 出 `[0,size)`→`001`；不夹取 | `AnchorModelTest` |
| 3 | 控制器/角色不一致 | 有 `controllerCell` 无 `CONTROLLER`、无 `controllerCell` 有 `CONTROLLER`、多个 `CONTROLLER`→`006` | `BlueprintModelTest` |
| 4 | 尺寸/格数/深度超限 | 轴 >512、格 >262144、深度 >32→`007`；不截断 | `BlueprintModelTest` |
| 5 | 未知方块 | 保留 cell、`011`、`missingCount` 正确、不当空气；`blockId` 不改写 | `BlueprintModelTest` |
| 6 | BE 隐私 | Items/Inventory/Fluid/Energy/network/AE/player/chat/坐标等→丢弃 + `WARN_BE_FIELD_DROPPED`；`assertClean` 报 BLOCKER；禁止根优先于白名单 | `BlueprintPrivacyTest` |
| 7 | 白名单外字段/分流 | 几何→`geometry`、配置键→`config`、其余白名单→`beFields`；表外丢弃并告警；不静默保留未知字段 | `BlueprintPrivacyTest` |
| 8 | 类型化 `beFields` | 合法类型标签往返一致；非法类型/NaN/Infinity/超深→丢弃或 `007`；不保留原始未知标签 | `BeFieldCodecTest` |
| 9 | 版本矩阵 | R2 1 可读、2→`010`；Sponge 4→`010`、1→`008`；Litematic 7→`010`、3→`008`；BG 2→`010`；写 Sponge/Litematic/BG→`008` | `BlueprintVersionTest` |
| 10 | 内容摘要 | 同内容不同 `name`/`issues`/`source*`→同摘要；反向框选同摘要；`blueprintId`=`bp_`+16hex | `BlueprintDigestTest` |
| 11 | 空/重复/组合角色 | 空→`[ANY]`；重复去重；`ANY`/`OPTIONAL` 与其它角色并存→`006`；`isMultiblock` 判定正确 | `BlueprintModelTest` |
| 12 | 捕获规格 | 单块默认 `ORIGIN`；多方块 `CONTROLLER` 缺 `controllerCell`→`006`；P093 不另写白名单/不捕获隐私 | `BlueprintModelTest` |

## 8. 施工步骤

1. 读 §2 上下文；核对 P006 的 `api.blueprint`/`api.core` FQCN、字段与 `CancelToken`；缺字段/改名→`BLOCKED`，不改 API。
2. 写无依赖层：`BlueprintIssues`、`BlueprintKeys`、`BlueprintVersion`、`BlueprintLimitsSupport`、`PivotRule`、`BeFieldCodec`、`BlueprintPrivacy`/`PrivacyResult`、`AnchorResolver`、`BlueprintRoles`、`BlueprintDigest`。
3. 写 `BlueprintBuilder`/`BlueprintValidator`/`BlueprintModel`/`BlueprintCaptureSpec`；确保 `meta`/`missingCount`/`warnings` 由同一入口生成。
4. 落盘 6 个纯测试覆盖 §7；不写 MC/NBT/JSON/捕获/变换；跑 §9，若工作目录含非 ASCII 字符导致 Gradle 失败，改用纯 ASCII 工作副本/映射路径，记录输出。
5. 自检 `model` 包无 `net.minecraft`/`net.minecraftforge`/`cpw.mods`/Gson/旧 `com.gtnhrts.*`；提交 PR。

## 9. 验证命令

> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsArchCoreJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.archcore.blueprint.BlueprintPrivacyTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.BlueprintModelTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.BlueprintVersionTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.AnchorModelTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.BlueprintDigestTest" --tests "com.gtnhrts.rts.test.archcore.blueprint.BeFieldCodecTest" --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；6 个测试类全部通过（0 skipped/0 failed）。本包不跑 `r2Test`、不做实机；P080/P081/P082 的测试由各自包落盘。

## 10. GitHub 交付

- 分支 `pkg/P079-blueprint-model`（从最新 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-blueprint): add blueprint model, anchor, role and privacy rules`。
- PR 标题 `[P079] 蓝图模型、捕获规格与锚点`；标签 `r2` `wave-4` `priority-p0` `module-archcore` `blueprint`；里程碑 `R2 W4`。
- 正文：16+6 文件、模型/锚点/角色/版本/隐私/摘要规格、`WARN_*` 与 `RTS-BLD-*` 分工、§7 边界与 C06 #6/#7/#22 对应、零 MC/Gson 证据、与 P080/P081/P082/P093 的接缝；不合并、不 force push。

## 11. 红线与回执

- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写捕获、NBT、JSON、变换、差异、材料、库、结构、保护、施工、MM；不写团队/服务端/网络/权限。
- 不新增 `RTS-BLD-*`；警告只用本包 `WARN_*` 且不做控制流；不以文案做判断；不把未知字段静默保留；不把未知方块当空气；不信任材料表；不恢复 `minY+1`/“点击格=控制器”旧行为。
- 缺 API/字段/FQCN 或与 C06/P006 冲突→`BLOCKED`，附差异；不自行补 API/改契约；不读旧代码；回执含 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`、实际文件、§9 命令与输出、覆盖边界行、偏离/未解决；不声称 `r2Test`/实机/捕获通过。
