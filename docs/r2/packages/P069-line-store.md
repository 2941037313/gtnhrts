# P069 · 产线绑定、持久化与恢复

| 字段 | 值 |
|---|---|
| 包 ID | P069 |
| 名称 | 产线绑定、持久化与恢复 |
| 模块 | `automation`（持久化经 P009 `DataStore`；本包不新增纯模块） |
| 重要度 | P1 |
| 波次 / 并行组 | W3 / W3-H |
| 顺序 | 69（见 `03`） |
| 前置包 | P009、P055 |
| 后继影响 | P070、P073、P111（只读消费） |
| 写集 | `src/rtsAutomation/java/com/gtnhrts/rts/automation/production/line/store/**`；`src/test/java/com/gtnhrts/rts/automation/production/line/store/**`；`automation.production.line.store.lang` |
| 完成后仓库状态 | 产线绑定/外置 IO 绑定/被动线记录按 scope 版本化持久化、恢复并校验；停用保留、删除仅显式；未确认绑定不进入执行与规划；缓存不当现场 |

## 1. 目的与四层边界
**做什么**：实现 `automation.production.line.store.*`：`LineBinding`（PROXY/BLACK_BOX/PASSIVE）、`ExternalIoBinding`、`PassiveLine` 的读写、版本化/迁移、启用/停用、恢复核对与基线存取；向 P070/P073/P111 提供只读、经现场核对的绑定投影。
**不做什么**：不计算增量/不执行收料/不判输出箱满（P070）；不申请/释放端口或共享组（P068）；不规划、不选站、不改 `Plan`；不读/改世界方块与容器（只读 P029/P055 快照）；不自动启用/重绑/删除；不做 UI；不写团队/服务端。
**以什么形式**：`automation.production.line.store.*` 的 store 服务 + 编解码/校验/迁移/恢复组件；经 P009 `DataStore` 按 scope 命名空间读写（`production/line/bindings`、`production/line/external-io`、`production/line/passive`），schema 版本自管；不直接碰磁盘/配置文件；值对象全取 C05/C06。
**做到什么程度**：三模式绑定往返保真；版本/迁移/停用保留/坏行跳过/坏文件保留；重登/重启恢复只认已确认现场，未确认/漂移不执行并留诊断；D01–D05 产线部分与边界 8–10、19 有正反例；写集内持久化/恢复/迁移测试全过。

## 2. 上下文与接缝
- 契约：C05 §2（`LineBinding`、`ExternalIoBinding`、`PassiveLine`、`LineMode{PROXY,BLACK_BOX,PASSIVE}`、`IoRole{INPUT,OUTPUT,PASSIVE_OUTPUT}`）、§4.5、§3 恢复、§6 边界 8–10/19、D01–D05；C04 §5（P069 只供已确认绑定/外置 IO/被动线，未确认产量不当现货）；C09（作用域/版本/迁移）；P009 `DataStore`；C02/C03（`StorageSnapshot`/`Observation`/`Confidence`）；C06（`GridPos`）。
- 上游：P055 提供 `PortTopology`/站点能力确认；P029 提供 `WorldSnapshot`；P030 提供 `ItemKey` 规范键（`passiveOutputKeys` 排序稳定）；P009 提供作用域内版本化存取与原子写。
- 下游：P070 读绑定执行外置 IO/被动读/增量收料并写回 `baseline`/`observedAt`；P078 将已确认绑定作为不可换站/固定端口约束；P111 只读展示；P073 恢复时读绑定。
- 不读旧产线/绑定源码；不改 C04/C05/C09、P009/P055、`api.*`、build/CI。

## 3. 精确写集
```text
src/rtsAutomation/java/com/gtnhrts/rts/automation/production/line/store/
  package-info.java LineBindingStore.java ExternalIoStore.java PassiveLineStore.java
  LineStoreCodec.java LineStoreMigrator.java LineBindingValidator.java LineRecoveryService.java
src/test/java/com/gtnhrts/rts/automation/production/line/store/
  LineBindingStoreTest.java LineRecoveryTest.java LineBindingMigrationTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.production.line.store.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.production.line.store.lang
```
**禁止**：不改 `autocore.production.line.*`/`automation.production.line.*`（P070）；不改 `autocore.production.shared.*`（P068）；不重定义 C05 类型或另造别名；不直接读写磁盘/配置文件（只经 `DataStore`）；不改 P009/P055/API/build/CI/旧代码；不写团队/服务端。

## 4. 契约与类型
- 直接使用 C05：`LineBinding(lineId, name, mode, enabled, dimension, machinePos, inPort, outPort, recipeRef, passiveOutputKeys, version)`、`ExternalIoBinding(bindingId, lineId, role, portPos, baseline, observedAt)`、`PassiveLine(lineId, recipeRef, outputKeys, predictable /*恒 false*/)`；不改字段/枚举/包名。
- 校验规则：`lineId`/`bindingId` 唯一；`PROXY` 需 `machinePos`+入/出端口；`BLACK_BOX` 仅协议端口；`PASSIVE` 仅 `passiveOutputKeys` 且 `predictable=false`；`ExternalIoBinding.lineId` 指向存在绑定；`IoRole` 与端口方向一致；`version` 单调递增；`dimension`/`GridPos` 合法。
- 对外的只读契约：`snapshot(scope)` 返回已落盘记录 + 恢复核对状态；`confirmed(scope)` 仅返回与最新现场/拓扑核对通过的记录；`baseline(bindingId)` 返回持久化基线；未确认/`STALE`/`MISSING` 不可进入执行、规划或 `BOUND_STATION`。
- 缺 P009 `DataStore`、C05 类型或 `GridPos` 时 `BLOCKED`，不自行落盘、不复制类型。

## 5. 实现规格
- **持久化**：按 scope 存版本化文档（schema 版本 + `revision` + 记录列表）；经 `DataStore` 命名空间原子写；写前校验；无变化不写；`revision` 乐观并发，旧 revision 写入冲突重读后合并或拒绝，不静默覆盖。
- **模式与启停**：`upsertBinding` 新增/改绑 `version++`；`setEnabled(lineId, enabled)` 只改启用位、保留记录与基线（停用不删）；`removeBinding` 仅玩家显式，先确认无在途/未清尾（P070/P068）否则拒绝；`rebind` 产生新 `version` 并作废旧基线待 P070 重建。
- **基线存取**：`ExternalIoBinding.baseline`/`observedAt` 由 P070 在开工/绑定确认时写入；store 只保存、不重算；恢复时保留为历史值，P070 重读现场后再决定沿用或重建；旧基线不当作现库存。
- **恢复核对**：启动/重登/重载读 store → 逐条按最新 `WorldSnapshot`/`PortTopology` 核对维度、坐标、端口、机器/容器类型、环路/共享组 → 结果 `CONFIRMED | STALE | MISSING`；仅 `CONFIRMED` 可用；`STALE`/`MISSING` 保留原记录并出诊断，不自动重绑、不自动启用、不把缓存坐标当现场。
- **迁移**：旧 schema 逐版本迁移并保真；无法迁移的记录保留原文件并报告；未来/更高版本不覆盖、不降级；迁移后 `revision++`。
- **容错**：坏行跳过并诊断（不整文件丢弃）；坏文件保留备份、不覆盖；文件缺失/空按空 store；重复 id 保留首条并报告；`passive` 的 `predictable` 强制 `false`，拒绝外部置 `true`。
- **投影响应**：停用记录保留在快照但 `enabled=false`，不参与执行/规划；`LineBinding` 的 `recipeRef` 与 `passiveOutputKeys` 原样保真，不由 store 推断或补全。

## 6. 算法预置
- **版本化**：schema 版本 + 记录 `version` 双轨；`revision` 单调；`LineStoreMigrator` 逐版本升/拒绝；未来版本不覆盖。
- **停用保留**：`enabled=false` 仅状态位；不删记录、不清基线、不清被动键；重启用须重新核对现场并标未确认。
- **恢复核对**：`stored → validate → liveConfirm → CONFIRMED|STALE|MISSING`；仅 `CONFIRMED` 进执行；`STALE`/`MISSING` 保留记录 + 诊断，不自动修复。
- **显式删除**：仅玩家确认且无在途/未清尾；否则拒绝并报 `RTS-EXEC-014`/`013`；不自动清理。

## 7. 边界表
| # | 场景 | 冻结行为 | 错误码 |
|---:|---|---|---|
| 1 | 三模式绑定往返/重载 | 字段/模式/端口保真；`PASSIVE` 的 `predictable` 恒 `false` | 014 |
| 2 | 停用绑定 | 仅置 `enabled=false`，保留记录/基线/被动键；不参与执行与规划 | 014 |
| 3 | 重启/重登恢复 | 读 store + 最新现场/拓扑核对；仅确认记录可用 | 015 |
| 4 | 坐标/维度/端口/机器漂移 | 标 `STALE`；保留原记录；不自动重绑、不执行 | 015 |
| 5 | 缓存绑定当现场 | 禁止；执行/规划前必须重新核对；旧缓存不作依据 | 014/015 |
| 6 | 记录损坏/坏行/坏文件 | 跳过坏行并诊断；坏文件保留备份不覆盖；其余记录可用 | 014 |
| 7 | 未来/更高 schema | 不覆盖、不降级；保留原文件并诊断 | 014 |
| 8 | 并发写/旧 revision 提交 | 冲突拒绝或重读后合并；不静默覆盖新记录 | 014 |
| 9 | 删除有在途/未清尾绑定 | 拒绝删除；先收料/清尾（P070/P068） | 013/014 |
| 10 | 被动线绑定输出 | 只作只读记录与 `passiveOutputKeys`；不当可用库存/供给；不驱动批次 | 016 |
| 11 | 未确认绑定进入规划/执行 | 禁止；只读投影标未确认，不产生 `BOUND_STATION` | 014 |
| 12 | 未结基线恢复 | 保留历史基线；重读现场后再由 P070 决定沿用/重建 | 015 |

## 8. 施工步骤与验证命令
1. 核对 P009 `DataStore`、C05 类型与 `GridPos` 可用；缺则 `BLOCKED`。
2. 写 codec/migrator/store/validator/recovery：文档模型、校验、原子写、命名空间、恢复核对；只经 `DataStore`。
3. 写 `r2Test` 三类：绑定往返/启停/删除、恢复与漂移、迁移与坏数据；覆盖 D01–D05 产线部分与边界表 12 行。
4. 运行验证：
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.production.line.store.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

## 9. GitHub 交付与红线/回执
- 分支 `pkg/P069-line-store`；PR `[P069] 产线绑定、持久化与恢复`；标签 `r2` `wave-3` `priority-p1` `module-automation`；里程碑 `R2 W3`；提交 `feat(r2-production): versioned line/external-io binding store`、`test(r2-production): cover line binding recovery and migration`。
- 红线：停用不删除；删除仅显式且无在途；不把缓存当现场；不自动重绑/启用；坏数据不覆盖；不计算增量/不收料（P070）；不写团队/服务端；不改 API/build/CI/旧代码；不留未决项。
- 回执：`DONE`/`BLOCKED`；变更文件清单；测试命令与通过数；持久化/恢复/迁移证据；未实机项；缺 API 或契约冲突写 `NEED_CONTRACT_CHANGE`/`BLOCKED`。
