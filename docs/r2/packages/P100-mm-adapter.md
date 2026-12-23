# P100 · 物质操纵仪能力、状态、坐标与限权（只读）

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P100 · 物质操纵仪能力、状态、坐标与限权（只读） |
| 模块 / 源集 | `rtsArchitect`（MC 兼容层；`architect.mm.state`；只读；零旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 | P1 / W4 / W4-I |
| 前置包 | P006（API）、P029（世界快照）、P079（蓝图模型/角色/键集）；MM 0.1.77 基准 |
| 后继包 | P101（映射/引导/验收）、P102（原生计划/降级）、P103、P112 |
| 精确写集 | 见 §3 |
| 完成后仓库状态 | MM 安装/版本/手持物/模式/坐标/变换/电荷/升级/权限/范围只读可判；`027/028/029` 可断言；无 NBT 写、无内部调用、无输入注入 |

## 1. 目的与四层边界
- **做什么**：只读探测 MM 安装/版本（0.1.77 基准）、手持物、模式、`coordA/B/C`、`arraySpan`、`transform`、电荷、升级、权限/AE/uplink，产出 `ToolCapability` 与 `MmState`；范围按玩家当前位逐块判定；不可用/能力不足/越界分别给出 `027/028/029` 与证据。
- **不做什么**：不写 NBT、不调 MM 内部类/网络包、不模拟右键、不在 RTS 相机下驱动原生输入；不映射计划、不引导、不验收（P101/P102）；不执行/不扣料/不改世界；不写 UI/相机；不把“手持 MM”或“有电量”当可执行；无团队/服务端。
- **以什么形式**：`architect.mm.state` 只读探测/读取/校验包；输出 API `MmState`/`ToolCapability`；输入 P029 只读世界/玩家状态与 P079 模型语义；MM 版本/反射访问集中 try/catch+降级，失败不缓存成功。
- **做到什么程度**：`compileRtsArchitectJava` 与 4 个 `r2Test` 测试类通过；`027/028/029`、只读无副作用、坐标/变换、权限/范围可断言；实机另列。

## 2. 上下文与接缝
只读：C06 §3.6/§4.9–§4.10/§5/§6(#19–#21)/§7、09 ADR-09、P006 §4、P029、P079；不读旧 MM 源码与研究长文。
- **P029/P079**：玩家位置/维度/区块加载/世界修订与方块身份只读；`GridPos`/`Transform`/`ToolKind`/`ToolCapability`/`MmState` 用 API，不复制；蓝图语义只作字段对照。
- **P101/P102**：消费本包 `MmState`/`ToolCapability`/只读证据；映射、引导、验收不属本包；坐标/变换/权限只从只读来源读取，缺失不猜、不补默认。
- **MM 0.1.77 事实**：无公开任务 API/事件/撤销/持久计划，进度/能量/权限/未加载丢弃只在服务端；故本包只读，不承诺暂停/续跑/撤销；`027` 未装/非 MM/版本不符，`028` 能力/权限/能量/AE/uplink 不足，`029` 超距/未加载/跨维；范围按玩家当前位逐块（非锚点），不接受静默丢块。

## 3. 精确写集
```text
src/rtsArchitect/java/com/gtnhrts/rts/architect/mm/state/{package-info,MmModDescriptor,MmProbe,MmHeldItemProbe,MmNbtSnapshot,MmNbtReader,MmSelection,MmCoordinates,MmTransformReader,MmPermission,MmPermissionReader,MmCapabilityEvaluator,MmRangeCheck,MmEvidence,MmReadOnlyAdapter,MmStateValidator}.java
src/test/java/com/gtnhrts/rts/architect/mm/state/{MmReadOnlyAdapterTest,MmCapabilityTest,MmCoordinatesTest,MmRangePermissionTest}.java
```
- 共 16 个生产文件 + 4 个测试文件；不新增资源/语言文件、不改其它文件；禁止修改：`api.*`、`src/rtsArchCore/**`、`build.gradle.kts`、P001–P099 及他人文件、`VERSION`、`package.ps1`、`.github/**`、旧源码/旧测试、其它 docs。

## 4. 契约与类型
- API 类型（P006 提供，不重定义）：`ToolKind.MATTER_MANIPULATOR`、`ToolCapability`、`MmState(detected,modVersion,kind,tier,placeMode,coordA,coordB,coordC,arraySpan,transform,charge,upgrades,deniedReasons,observedAtTick,source)`、`GridPos`/`Transform`/`Face`；`MmGuide`/`MmAcceptance` 不由本包产出。
- 本包类型：`MmModDescriptor`（detected/modVersion/compatible/source）；`MmProbe`/`MmHeldItemProbe`（手持物/注册名/类/版本/工具提示）；`MmNbtSnapshot`/`MmNbtReader`（只读白名单快照，无写入句柄）；`MmSelection`/`MmCoordinates`（coordA/B/C/arraySpan/模式，校验同维/范围）；`MmTransformReader`（forward/up/flip↔`Transform`，未知不猜）；`MmPermission`/`MmPermissionReader`（owner/security/AE/uplink/权限）；`MmCapabilityEvaluator`（tier/升级/能量/距离/网络/权限→`ToolCapability`）；`MmRangeCheck`；`MmEvidence`；`MmStateValidator`；`MmReadOnlyAdapter`（唯一入口）。
- 错误码：`027` 未装/非 MM/版本不符；`028` tier/升级/能量/AE/uplink/权限不足（`canExecute=false`、`deniedReasons` 非空）；`029` 超距/未加载/跨维（逐块列拒绝格并附 `016/015` 证据）；不新增码；未知按拒绝/降级，不猜坐标/变换/权限。

## 5. 实现规格
1. **探测**：按手持物注册名/类、工具提示/聊天、MM 版本只读识别；基准 0.1.77，未知/不符→`027`、`detected=false` 或 `compatible=false`，不推断可用；每次调用重新探测，不缓存成功。
2. **只读 NBT**：白名单 `placeMode/coordA/coordB/coordC/arraySpan/transform/cable/charge/installedUpgrades`；只读副本、不保留写入句柄、不写回、不调内部类/网络包；字段缺失→`Optional.empty`/denied，不补默认；解析设深度/长度上限，超限/损坏→`028` 并留证。
3. **坐标/模式/变换**：`coordA/B/C` 可空、必须同维且在 `int` 范围；`arraySpan` 原样保留；`Transform` 由 forward/up/mirrorMask 与 RTS 24×8 逐项对照，未知/缺字段→`028` 且不生成可用状态；`MOVING` 忽略 Transform 的语义只记录，不改 RTS 计划（P101 处理）。
4. **能力评估**：顺序 安装/版本(`027`) → tier/升级/能量/AE/uplink/权限(`028`) → 范围(`029`)；任一不足→`canExecute=false`、`readOnly=true`、`deniedReasons` 非空；`charge`/`energySufficient` 实读；不把“有电量”当“可执行”。
5. **权限只读**：owner/security/claim/AE 权限/uplink 从工具提示/聊天/只读 NBT 读取；未知/不可读→拒绝（`028`），不默认允许；记录来源/时间；不改权限、不绕过。
6. **范围**：按玩家当前位逐块（非锚点）判定距离、同维、区块加载；跨维/未加载/超距→`029` 前置拒绝并列出拒绝格；不静默丢块、不部分接收；切换维度/重登后重新判定。
7. **状态/证据**：`observedAtTick`/`source`/`modVersion`/`deniedReasons` 必填；`MmState` 不缓存为可用；换手/换维度/重登/升级变化重新探测；只读探测不改世界、物品或 NBT。
8. **隔离**：MM 反射/版本探测 try/catch+降级，`ClassNotFound`/版本不符→`027`；不 import 旧包/MM 内部类；不在 RTS 相机激活时驱动输入、不模拟右键；无团队/服务端。

## 6. 算法预置
- **探测决策树**：手持物注册名/类 → MM 版本 → 模式/tier/升级/charge → 能力与范围；`027` 优先于 `028`，`028` 优先于 `029`；`deniedReasons` 完整保留；未知模式/未知升级→`028` 且不参与引导。
- **只读 NBT 投影**：白名单键→不可变 `MmNbtSnapshot`；未知/危险键不读入引导、绝不写回；解析失败→`028`+证据；坐标/变换缺失不补默认值；读取只使用副本。
- **变换对照**：`forward/up/flip` 与 `Transform` 24×8 一一映射；缺项/非法→不可用；`arraySpan` 只读；`MOVING` 语义不改变 RTS 计划；不把 MM 朝向当作 RTS 计划朝向的替代。
- **范围/权限**：逐块列表；任一拒绝→`029`+拒绝格；权限未知→拒绝；能力/权限/范围同时失败时记录全部原因，按 `027 > 028 > 029` 选主码；不静默丢块、不默认放行。

## 7. 边界表（8 行）
| # | 边界输入 | 必须结果 | 错误码/证据 | 对应测试 |
|---|---|---|---|---|
| 1 | 未装/非 MM/版本不符 | 不推断可用，`detected=false` 或 `compatible=false`，不生成可用 `MmState`；不写 NBT | `027` | `MmReadOnlyAdapterTest` |
| 2 | 只读 NBT/坐标/模式/电荷 | `MmState` 字段取自只读；缺失→空/denied；不写回；证据含 version/source/tick | 证据 | `MmReadOnlyAdapterTest`、`MmCoordinatesTest` |
| 3 | tier/升级/能量/AE/uplink/权限不足 | `canExecute=false`、`deniedReasons` 非空；不执行、不扣料 | `028` | `MmCapabilityTest` |
| 4 | 权限未知/不可读 | 按拒绝，不默认允许；记录来源与不可读证据 | `028` | `MmRangePermissionTest` |
| 5 | 逐块范围（非锚点）/跨维/未加载/超距 | 前置拒绝并列出拒绝格；不静默丢块、不部分接收 | `029`（附 `015/016`） | `MmRangePermissionTest` |
| 6 | 变换/模式/升级未知或不可解析 | 不猜、不生成可用状态；不参与引导；记录未知项 | `028` | `MmCoordinatesTest` |
| 7 | 换手/换维/重登/版本变化 | 重新探测，不缓存旧状态；`observedAtTick` 更新 | 证据 | `MmReadOnlyAdapterTest` |
| 8 | 相机/输入隔离 | 不调内部包/不模拟右键/不驱动输入/不写 NBT；只读无副作用 | 无副作用证据 | `MmReadOnlyAdapterTest` |

## 8. 施工步骤
1. 核对 P006 `MmState`/`ToolCapability`/`ToolKind` 字段、P029 只读接口、P079 语义；缺字段/冲突→`BLOCKED`，不改 API/契约。
2. 写 `MmModDescriptor`/`MmProbe`/`MmHeldItemProbe` 与 `MmNbtReader`/`MmNbtSnapshot`；先固定版本白名单与只读边界。
3. 写 `MmSelection`/`MmCoordinates`/`MmTransformReader`/`MmPermission`/`MmPermissionReader`/`MmCapabilityEvaluator`/`MmRangeCheck`。
4. 写 `MmEvidence`/`MmStateValidator`/`MmReadOnlyAdapter`；产出 `MmState`/`ToolCapability`，失败带 `027/028/029`；不缓存成功。
5. 落盘 4 个测试覆盖 §7；跑 §9；非 ASCII 路径先 `ASCII 映射路径`；记录输出；实机另列。

## 9. 验证命令
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）。
```powershell
.\gradlew.bat compileRtsArchitectJava --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.mm.state.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
期望：编译 `BUILD SUCCESSFUL`；4 个测试类全通过（0 failed/0 skipped）；`027/028/029` 与只读断言可复现。实机另列：MM 0.1.77 版本/存档/步骤（手持 MM 读取模式/坐标/电荷/升级、tier/能量/权限不足、超距/跨维/未加载）；只读且无输入注入；无头测试不标“实机通过”。

## 10. GitHub 交付
- 分支 `pkg/P100-mm-adapter`（从最新 `rewrite-v2` 拉出；依赖未合并时栈式 PR 并注明）；提交 `feat(r2-mm): add read-only Matter Manipulator state adapter`；PR 标题 `[P100] 物质操纵仪能力/状态/坐标/限权`；标签 `r2` `wave-4` `priority-p1` `module-architect` `mm`；里程碑 `R2 W4`。
- 正文：16+4 文件、`027/028/029`、只读 NBT/能力/坐标/变换/权限/范围、MM 0.1.77 事实、与 P101/P102 接缝、无写/无注入证据、实机步骤与未实机项；不合并、不 force push。

## 11. 红线与回执
- 只写 §3；不改 API/build/CI/旧代码/其它 docs；不写 NBT、不调 MM 内部类/网络包、不模拟右键、不在 RTS 相机下驱动输入；不执行/不引导/不验收；不把手持/有电当可执行；无团队/服务端。
- 缺 `MmState` 字段/只读接口/版本白名单核验或与 C06 冲突→`BLOCKED`；不自行改契约/P006。
- 回执：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；§9 命令与通过数；边界 1–8 证据；实机步骤与结果或未实机项；偏离/未解决；不声称实机通过。
