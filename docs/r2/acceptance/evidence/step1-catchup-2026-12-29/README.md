# rewrite-v2 追赶第一步 · 验收证据索引（2026-12-29 UTC）

**候选提交：** `1ea287882c334ae4cff16c487214ae6a4c48f34b`（`w/catchup-step1` → `rewrite-v2`）
**基线：** `rewrite-v2` = `b8a986a8f17a471588f488af401a5367ac1999c5`；行为参照 `new` = `b15852cfbae727f2fa9ec0276aa14695a33e60e0`
**实机状态：** **S01–S10 全部 NOT_RUN**。本步未获打包/安装/实机授权；未启动 GTNH 客户端、未构建正式包、未安装 JAR、未写存档。
**无头状态：** PASS_L（逻辑证据，不替代 PASS_R）。最终全量门禁：`r2Check` BUILD SUCCESSFUL；`rtsPureTest` 1435 tests / 0 failed；`r2Test` 1749 tests / 0 failed（3184 total，0 skipped）。

## 场景状态

| 场景 | 名称 | 实机状态 | 无头预验（L 证据） |
|---|---|---|---|
| [S01](S01/result.md) | 开屏与真实库存 | **NOT_RUN** | Step1StorageCheck/CommandsTest、Step1StockPanelTest、Step1UiBridgeTest、Step1RuntimeAssemblyTest、RegistrationTest |
| [S02](S02/result.md) | 仓储取放守恒（取7/放3、半栈、满包、光标） | **NOT_RUN** | Step1StorageTransferTest、OrderFetchStockSyncTest、Step1StorageRecoveryTest |
| [S03](S03/result.md) | 配方预览与缺口 | **NOT_RUN** | RecipePreviewCommandTest、RecipePlanSnapshotSourceTest、VanillaCraftingIndexTest、RecipeStep1FlowTest |
| [S04](S04/result.md) | 真实合成一单（取料→工作台→3×3→成品入包） | **NOT_RUN** | CraftOrderFlowTest、OrderFetchStockSyncTest、CraftOrderFailureTest、WindowCraftingTableTest、OrderQueueSemanticsTest |
| [S05](S05/result.md) | 顺序队列（等待/暂停/继续/取消、A-B-C） | **NOT_RUN** | OrderQueueSemanticsTest、CraftOrderFlowTest、Step1OrderQueueTest、Step1RuntimeAssemblyTest |
| [S06](S06/result.md) | 失败/中断安全（拒绝/超时/丢窗/不重复投料不丢物） | **NOT_RUN** | CraftOrderFailureTest、Step1StorageTransferTest、WindowReceiptIntegrationTest、Step1StockPanelTest |
| [S07](S07/result.md) | 重启/切世界安全（不自动重放、RECOVERING 取消、释放预留） | **NOT_RUN** | Step1StorageRecoveryTest、OrderQueueSemanticsTest、CraftOrderFailureTest、Step1RuntimeAssemblyTest |
| [S08](S08/result.md) | 控制权/急停（手动/开窗/暂停/急停/禁用不自动恢复） | **NOT_RUN** | PhysicalTakeoverWiringTest、ManualWindowTakeoverTest、ForgeInputAdapterTest、SyntheticReleaseTest、Step1StorageCommandsTest |
| [S09](S09/result.md) | UI/命令/状态（真实数据与分态） | **NOT_RUN** | RecipeStep1FlowTest、Step1StockPanelTest、Step1OrderQueueTest、Step1UiBridgeTest、UI 回归 225/0 |
| [S10](S10/result.md) | 实机合成/回执/工作台/输入全链路 | **NOT_RUN** | 未执行（仅开发 jar manifest/refmap 静态校验） |

## 复跑条件

1. 用户明确授权打包/安装到隔离 GTNH 实例（本步未请求/未执行；`VERSION` 保持 0.2.0.5，未正式打包）。
2. 按 `docs/r2/acceptance/manual.md` 与 `scenarios.md` 执行 S01–S10，回填各 `result.md` 的真实证据路径、环境与 SHA-256；实机失败/阻塞保留原记录，不删失败。
3. 补跑重点：真实 Mixin 应用/refmap、真实 S32/S30/S2F 回执顺序、工作台 46 槽与右击逐格/Shift 取结果、真实 `CraftingManager`/矿辞/NBT、真实 Forge 输入/焦点/NEI/IME/加载屏、真实重启/切世界/RECOVERING 取消与预留结算。
4. 在实机 PASS_R 之前，本目录与 `docs/r2/progress/step1-catchup.md` 均不得改写成“已实机/已追平 0.2.8”。

## 脱敏

本目录只含路径、测试类名、稳定错误码与候选 SHA；无存档、配置、密钥、token、服务器地址、聊天、种子、精确玩家坐标或玩家名。开发 jar 仅用于 manifest/refmap 校验，未安装、未上传。
