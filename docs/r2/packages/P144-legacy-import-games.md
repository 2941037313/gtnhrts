# P144 · 旧队列/手选/收藏/名单/农田/产线/蓝图导入

| 字段 | 值 |
|---|---|
| 包 ID | P144 |
| 名称 | 旧队列/手选/收藏/名单/农田/产线/蓝图导入 |
| 模块 | 迁移/质量 |
| 重要度 | P1 |
| 波次 / 并行组 | W7 / W7-A |
| 顺序 | 见 `03` |
| 前置包 | P017、P065、P073、P083、P121、P143 |
| 后继影响 | P146、P147 |
| 写集 | `src/rtsCore/java/com/gtnhrts/rts/core/migrate/legacy/**`；`src/rtsAutomation/java/com/gtnhrts/rts/automation/migrate/**`；`src/rtsArchitect/java/com/gtnhrts/rts/architect/migrate/**`；`src/rtsAddons/java/com/gtnhrts/rts/addons/crops/migrate/**`；`src/test/java/com/gtnhrts/rts/migrate/**`；`src/test/resources/fixtures/legacy-v015/**` |
| 完成后仓库状态 | 10 类旧数据可 dry-run/应用/回退；旧源只读；映射报告可读；不自动开工、不重发 LP/恢复任务 |

## 1. 目的与四层边界

**做什么**：实现 C09/06 列出的旧数据 importer：队列、手选/收藏、禁用、名单/过滤、仓储缓存、产线、农田、恢复、LP 订单、蓝图库（另 UI 状态/配置由 P145）；把旧 DTO 映射到 R2 模型并在导入报告中逐项计数。

**不做什么**：不写通用框架/备份/回滚（P143）；不写新任务/执行器/规划器/UI；不把旧库存缓存当当前实时库存；不重放旧点击/旧 LP 订单/旧恢复快照；不改旧源；不导入团队/服务端数据（延期）。

**以什么形式**：每类一个 `Importer` 实现 + 一个只读旧格式 codec；旧 JSON/Properties/压缩 NBT/蓝图文件由对应模块读取；映射只写 `DataStore` 的新 key；测试 fixtures 覆盖真实字段形态但不含玩家隐私。

**做到什么程度**：10 类均有 dry-run/apply/rollback 用例；源哈希不变；报告逐类计数；冲突按 P143；旧 LP 订单只标 `NEEDS_ATTENTION`；旧恢复只存参考不恢复；旧仓储缓存导入为 `STALE/UNKNOWN`，不参与可用量；失败保留原件。

## 2. 上下文包

- `06` §旧数据 10 类、`contracts/C09`、`08` 数据面、`09` ADR-16。
- `P143` 框架、`P065` 队列、`P077` 收藏/手选、`P047` 名单/过滤、`P069/P070` 产线、`P121` 农田模型、`P073/P074` 恢复/诊断、`P071/P072` AE2/LP、`P082/P083` 蓝图库、`P117` 矿脉缓存。
- 旧文件路径：`config/gtnhrts/{queues,routes,patterns,pins,disabled,filters,blacklist,storage_cache,production_lines,crops_zones,recovery,lp_orders,oresim}.json`（实际以基线 08 的清单为准；缺失文件不等于空数据）；`rtsbuilding-blueprints/**`、`config/rts_building/**`。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/migrate/legacy/{package-info,LegacyQueueCodec,LegacyFavoriteCodec,LegacyRuleCodec,LegacyLineCodec,LegacyRecoveryCodec,LegacyLpOrderCodec,LegacyOreSimCodec}...
src/rtsAutomation/java/com/gtnhrts/rts/automation/migrate/{QueueImporter,FavoriteImporter,RuleImporter,LineImporter,LpOrderImporter,StorageCacheImporter,OreSimImporter}.java
src/rtsArchitect/java/com/gtnhrts/rts/architect/migrate/{BlueprintLibraryImporter,BlueprintFileScanner}.java
src/rtsAddons/java/com/gtnhrts/rts/addons/crops/migrate/{CropZoneImporter,CropCodec}.java
src/test/java/com/gtnhrts/rts/migrate/{LegacyQueueImportTest,LegacyFavoriteImportTest,LegacyRuleImportTest,LegacyLineImportTest,LegacyCropImportTest,LegacyBlueprintImportTest,LegacyLpOrdersImportTest,LegacyRecoveryImportTest}.java
src/test/resources/fixtures/legacy-v015/{queue.json,pins.json,favorites.json,line_external.json,crops_zones.json,lp_orders.order,recovery.properties,blueprint_meta.json}
```

**禁止**：不改旧源；不把旧数量直接写入 `StorageSnapshot` 当现货；不把旧 LP 请求文件当“待发包”重放；不把旧恢复快照直接变成 RUNNING；不改 P143/P065/P083 等实现；不写团队/服务端。旧蓝图二进制只读复制/索引；不解析成当前世界方块。

## 4. 数据映射（写死）

| 旧数据 | 目标/包 | 映射规则 | 失败/特殊 |
|---|---|---|---|
| `queues/*.json` | P065 ProductionQueue/QueueEntry | 保留标题/目标/数量/顺序/手选；正在执行项导入为 `WAITING_MANUAL`（不自动续跑），已确认量保留；队列 `running=false` | 目标物品无法解析 → rejected + 诊断；不猜 |
| 手选/固定配方/`pins` | P077 favorites/pins | 按配方稳定标识匹配；等价唯一配方可重绑；多候选保留待修复项 | 找不到唯一 → skipped/待修复；不启用旧配方 ID |
| 收藏/常用方案 | P077 | 名称/目标/工艺特征/选择；同名不同内容追加序号 | 与 P143 冲突策略一致 |
| 禁用/过滤/名单 | P047 | 旧区域/坐标/维度/规则；旧黑白名单与工作区语义分开；冲突报 | 旧服务器 key 不含明文地址；不可映射规则保留报告 |
| 仓储缓存 | 仅报告/诊断 | 导入为 `STALE` 元数据（来源/位置/标签），**不生成实时库存** | 绝不作为可用量/预留依据 |
| 产线/外置 IO/被动线 | P069/P070 | 绑定坐标/维度/输入输出箱/产线模式；迁移后标 `NEEDS_REVERIFY`，需现场绑定复核 | 坐标不在/配置不符 → 保留记录 + 诊断 |
| 农田/育种数据 | P121/P124 | 7×7/多田/目标作物/优先级/亲本/进度；只保留配置与历史，不自动开始 | 缺模组 → 保留数据；可重建 |
| 恢复快照 | P073/P074 | 只存为 `RecoveryArchive`（参考）；不直接恢复/重放 | 旧 in-flight 动作一律不重发 |
| LP 订单 | P072/P074 | 保留订单记录，状态 `NEEDS_ATTENTION`；不提交/不重发；提示玩家核对 | 旧 `.order` 不删除；导入后由玩家决定 |
| 蓝图库 | P083 | 扫描 `rtsbuilding-blueprints` 元数据/旧 NBT；复制为只读文件；库条目重建；未知格式保留 | 不解析成新世界；超大/损坏不覆盖；旧坐标不导入为新锚点 |
| 矿脉/油田缓存 | P117 | 只导入为实测/预测历史（带证据等级/时间），不当作已探明矿块 | 预测与实测分开；缺种子不重建预测 |

## 5. 不变量与边界

1. 任何旧数量/缓存都不进入新账本的“可用库存”；`StorageCacheImporter` 只产出 `STALE` 记录。
2. 不自动开工/恢复/提交/重发；导入完成后仍需玩家确认。
3. 旧 LP 订单/恢复快照/在途点击保持“需核对”，不能被新执行器当已发送动作。
4. 旧数据中的服务器地址/坐标只在本地 scoped 数据中；导入报告/导出脱敏（P010/C09）。
5. 旧蓝图/蓝图库文件不改；如复制，按内容 sha256 去重，重名按 P143 冲突策略。
6. 映射失败/未知格式/缺模组：保留记录 + 诊断；不静默丢弃、不把空当成功。
7. 目标 fixity：apply 后报告 `accepted+skipped+conflicts+rejected` 与输入计数关系可核对。

## 6. 边界条件表

| # | 情况 | 输入 | 期望 | 测试 |
|---:|---|---|---|---|
| 1 | 旧队列含 RUNNING | 运行中队列文件 | 导入为等待人工；不自动跑 | `LegacyQueueImportTest` |
| 2 | 旧队列目标未知 | 物品/配方不存在 | rejected + 诊断；其余继续 | 同上 |
| 3 | 收藏同名不同内容 | 两个条目同名 | 目标保留 + 新条目追加序号 | `LegacyFavoriteImportTest` |
| 4 | 手选配方多个候选 | 旧 ID 对应多个新配方 | 待修复；不启用；报告 | `LegacyFavoriteImportTest` |
| 5 | 旧区域跨维度 | 多维度规则 | 分别映射；维度未知则拒绝/报告 | `LegacyRuleImportTest` |
| 6 | 黑名单/白名单冲突 | 同格两规则 | 按 P047 优先级；报告生效规则 | `LegacyRuleImportTest` |
| 7 | 仓储缓存量大 | 旧 `storage_cache` | 仅 STALE 元数据；无可用量 | `LegacyImportDryRun`（P143） |
| 8 | 外置 IO 坐标失效 | 机器/箱不在 | 保留绑定 + NEEDS_REVERIFY；不执行 | `LegacyLineImportTest` |
| 9 | 农田缺 CropsNH | 数据存在模组缺失 | 数据保留为配置；不启动 | `LegacyCropImportTest` |
| 10 | 旧恢复 in-flight | recovery 文件 | 只存参考；无任务恢复/重放 | `LegacyRecoveryImportTest` |
| 11 | 旧 LP 订单 | `.order` 文件 | NEEDS_ATTENTION；不发包/不删文件 | `LegacyLpOrdersImportTest` |
| 12 | 蓝图库损坏/超大 | 旧文件 | 保留原文件；跳过/诊断；不覆盖 | `LegacyBlueprintImportTest` |
| 13 | 旧蓝图无对应新模板 | 旧投影/模板 | 仅档案；不生成施工单 | 同上 |
| 14 | 旧矿脉预测 | oresim | 导入为历史预测；不标实测；不自动挖 | `LegacyOreSimImportTest` |
| 15 | 目标已存在 | 同名 key | P143 默认 SKIP/KEEP_BOTH；不覆盖 | `LegacyImportApplyTest`（P143） |
| 16 | 导入后回退 | rollback | 新 key 清除；旧目标恢复；源不动 | `LegacyImportRollbackTest`（P143） |

## 7. 施工步骤与验证

1. 以基线 08 列的旧路径/样例构造 fixtures（去隐私；最小真实字段）。
2. 每类实现 codec + importer；先 dry-run，再 apply；映射写 `DataStore` 新 key。
3. 写各 importer 测试；旧 LP/恢复/缓存必须单独断言“不重发/不恢复/不现货”。
4. 运行：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.migrate.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.migrate.*" --console=plain
```
5. 蓝图/旧 NBT 用 `src/minecraftTest` 或 `test` 的 MC 兼容测试；不启动游戏。

## 8. GitHub / 红线

- 分支 `pkg/P144-legacy-import-games`；PR `[P144] 旧玩法数据导入`；标签 `r2` `wave-7` `priority-p1` `module-quality`；里程碑 `R2 W7`。
- 不导入团队/服务端；不把旧缓存当库存；不重放；不自动开工；不改旧源；不改 P143/P065/P083 实现；不写 UI。回执 `DONE/BLOCKED`、逐类 importer 清单、测试命令/通过数、未实机项（真实旧存档样例由 P147 补）。
