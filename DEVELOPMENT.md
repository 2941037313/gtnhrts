# GTNH RTS 合成系统开发指南

第一次读代码，可以从 [ProductionPlanner.planWithPreview](src/main/java/com/gtnhrts/recipe/ProductionPlanner.java) 和 [ProductionJob.tick](src/main/java/com/gtnhrts/execution/ProductionJob.java) 开始。前者生成生产计划，后者每个游戏刻推进正在执行的任务。计划与界面之间通过 [ProductionPlan](src/main/java/com/gtnhrts/recipe/ProductionPlan.java) 和 [RecipeTreeNode](src/main/java/com/gtnhrts/recipe/RecipeTreeNode.java) 传递结果。

## 跟一笔订单

假设合成一件工具需要 5 个锭，手头有 5 份矿石和两台相邻的同级熔炉，每批烧制耗时 200 tick。这个例子只讨论工序和数量，燃料由执行时的补料逻辑处理。

1. **选择路线**。队列和手动预览都可以调用 `ProductionPlanner.plan`。若玩家要求库存达到某个数量，已有成品可以抵扣目标。若要求额外生产，已有成品不能直接抵扣本次产量。
2. **查配方**。[InGameRecipeSource](src/main/java/com/gtnhrts/recipe/InGameRecipeSource.java) 用产物索引找到合成工具和冶炼矿石的配方。[RecipeSearch](src/main/java/com/gtnhrts/recipe/RecipeSearch.java) 尝试可用路线，扣除本次搜索中的库存。某条路线失败时，`Snapshot.restore` 还原库存、保留工具、冶炼炉流体和已追加的工序。
3. **安排工序**。搜索成功后，`RecipeSearch.finishPlan` 负责整理工序。[StageDependencies](src/main/java/com/gtnhrts/recipe/StageDependencies.java) 记录每批材料来自哪个工序。[StageMerger](src/main/java/com/gtnhrts/recipe/StageMerger.java) 合并兼容且互不依赖的工序。[ParallelScheduler](src/main/java/com/gtnhrts/recipe/ParallelScheduler.java) 将 5 批矿石分给两台炉子，分别处理 3 批和 2 批。工具合成依赖两台炉子全部完成。
4. **执行订单**。[TaskManager](src/main/java/com/gtnhrts/execution/TaskManager.java) 创建 `ProductionJob` 并调用 `tick`。执行时会再看机器是否被占用、玩家背包能带多少、箱子里能取到多少。具体点击和移动由 [execution/actions](src/main/java/com/gtnhrts/execution/actions) 下的动作完成。
5. **查看缺料**。如果配方链没有算通，[PlanDiagnostics](src/main/java/com/gtnhrts/recipe/PlanDiagnostics.java) 汇总当前诊断树上的缺口。不同分支用掉的同一种材料需要相加，可重复使用的同一工具只计一次。界面可以先显示预览，执行前要确认 `ProductionPlan.success`。

对应的例子见 [StagePlanningTest](src/test/java/com/gtnhrts/recipe/StagePlanningTest.java) 的 `oddBatchSplitPreservesInputsAndWaitsForBothFurnaces`。

## 按问题找代码

| 遇到的问题 | 从哪里开始 |
| --- | --- |
| 工作台、IC2、MineTweaker、AE2 的配方格子读错 | [CraftingRecipeReader](src/main/java/com/gtnhrts/recipe/CraftingRecipeReader.java) 负责格子、替代材料和可达性判断需要的输入组 |
| 熔炉的通配原料或烧炼结果不对 | [FurnaceRecipeReader](src/main/java/com/gtnhrts/recipe/FurnaceRecipeReader.java) 建索引并核对实际烧炼结果 |
| GT 机器的流体、特殊输入或副产物读错 | [GtRecipeReader](src/main/java/com/gtnhrts/recipe/GtRecipeReader.java) 读取 GT 配方，[GtIngredientAlternatives](src/main/java/com/gtnhrts/recipe/GtIngredientAlternatives.java) 判断槽位允许的替代物 |
| 该走哪条路线，为什么没有采用固定配方 | [ProductionQueue](src/main/java/com/gtnhrts/recipe/ProductionQueue.java) 和 [PinnedRecipeSpec](src/main/java/com/gtnhrts/recipe/PinnedRecipeSpec.java) 保存与匹配选择，`RecipeSearch.solve` 从目标开始递归调用 `produce`，根据 [RecipeSelection](src/main/java/com/gtnhrts/recipe/RecipeSelection.java) 的规则尝试候选配方 |
| 并行批次数或输入槽位不对 | [StageMetrics](src/main/java/com/gtnhrts/recipe/StageMetrics.java) 计算工时与槽位，`StageMerger` 和 `ParallelScheduler` 使用这些计算结果 |
| 需要先合成多少空单元 | [FluidCellBootstrap](src/main/java/com/gtnhrts/recipe/FluidCellBootstrap.java) 计算尝试数量，`RecipeSearch.prependFluidCellStages` 仅用剩余的初始库存安排前置工序 |
| 机器被占用、已有管道供液或选择了远处的机器 | [MachineDispatch](src/main/java/com/gtnhrts/execution/MachineDispatch.java) 选择可用站点，`ProductionJob.getStandingInputFluidCredits` 按机器分配已有流体 |
| 中间产物被当成多余物品，或流体重复计入库存 | [JobReservations](src/main/java/com/gtnhrts/execution/JobReservations.java) 分别计算全局预留与玩家背包所需预留 |
| 收料时少带空单元、燃料、工具或水桶 | [StageSupplies](src/main/java/com/gtnhrts/execution/StageSupplies.java) 计算补料清单，[FluidContainers](src/main/java/com/gtnhrts/execution/FluidContainers.java) 计算取液和排液容器 |
| 取料超出背包容量，或有半组物品仍无法归仓 | [StorageCapacity](src/main/java/com/gtnhrts/execution/StorageCapacity.java) 根据实际容器、堆叠上限和可合并空间计算 |
| 任务停在某个实际操作 | 从 `ProductionJob.getCurrentStepText` 和当前 `IExecutionStep` 的 `tick` 查起，接着检查对应动作的状态转换 |

## 缺料时怎样选配方

先看 `RecipeSearch.buildDiagnosticTree`，再看 [ShortageRoutes](src/main/java/com/gtnhrts/recipe/ShortageRoutes.java) 和 [ShortageInventory](src/main/java/com/gtnhrts/recipe/ShortageInventory.java)。例如芯片和外壳各需要一根线，1 个铜锭能拉出 2 根线。假设仓库没有线和铜锭，两条分支合起来只缺 1 个铜锭。第一批的第二根线会标成余料，仓库的实际数量保持不变。

1. **筛选配方**。先保留玩家明确指定的配方。自动选择跳过回收和直接循环，对缺货的拆块、压粒和雕刻配方检查来源。若同一条路径再次需要祖先物品，则停止展开该分支。
2. **试算整单**。每次从原库存出发，按批次扣除现货。可替代材料会尝试不同的使用顺序，让后面只有一种选择的工序也有机会用到现货。工具只预留一次，可复用确定的副产物和批次余量。机器槽位、等级、洁净室和温度条件沿用实际生产的检查。
3. **比较路线**。先看能否展开、已有机器能否完成、是否需要从更晚阶段的物品反推，再比较缺口总量、缺料种类、消耗的库存、单位产量的用料和工时。相同用料和产率时优先减少炼药锅洗矿。材料沿用 `RecipeStep.materialUnits` 折算，固体按件，普通流体每 144 mB 算一份，水每 10,000 mB 算一份。这里没有物品市场价。
4. **补料复算**。把清单里的缺口补到库存副本，用选中的配方再调用 `RecipeSearch.solve`。只对无缺机、可展开的前几条路线复算，最多 4 条。遇到循环、超时或无法复现时，界面会提示仍需核实。试算不会创建执行任务，只有真实库存通过求解的订单才能执行。

预览有时间和规模限制。每个分叉最多考虑 12 项，整单最多试 48 次，每轮诊断共用 1,024 个节点和约 120 毫秒的预算，其中预留 40 毫秒用于补料复算。若最后一个分叉超时，仍允许已完成的候选共用一次 40 毫秒的复算。首次加载配方可能挤占预览时间。完整求解失败且预览未核实时，有可达图的订单会再试一轮。大配方图可能只检查到部分组合。修改排序时，先运行 [ShortagePlanningTest](src/test/java/com/gtnhrts/recipe/ShortagePlanningTest.java)，其中有一个小配方图会枚举 343 种库存组合，对照穷举所得的最小缺口。

### 追溯到粗矿和化工原料

[RawMaterials](src/main/java/com/gtnhrts/recipe/RawMaterials.java) 根据矿辞、物品注册名和流体名称识别采集物。GT 的 `rawOre*` 和矿石方块可以作为起点，`crushed*`、矿粉、金属锭和合金仍继续向上游找配方。红石等原版掉落物有洗矿路线时也能追到对应的粗矿。GT 把部分磨矿标成回收，自动选择只为消耗项全是矿石或选矿中间品的磨矿工序保留例外。

化工原料沿实际配方展开，每一步按整批生产并抵扣仓库现货。原油、水等可直接采集的来源不再从废液反推。若原料能从现有材料或被动产线取得，优先利用已有条件。已固定的配方仍按玩家选择处理。

同一张配方表可以做两次正向推导。第一次只放入实际库存，供正式求解使用。第二次另加常见采集物和主世界矿脉中的粗矿，帮助诊断选出有原料来源的分支。两次都按当前机器能力计算。第二次只影响排序，不能由此增加库存、假定缺失的机器已经安装，或断定玩家能进入某个维度。

[RecipeDirection](src/main/java/com/gtnhrts/recipe/RecipeDirection.java) 处理没有明确回收标记的工序。炉子熔化成品、组装机拆传感器卡片等配方需要玩家手动指定。现成的存储块、液体和模具仍然能用。缺少现货时，检查是否在不同模组的同种金属之间循环，优先选炼钢、聚合等正向工序。新增规则时在 [RecipeDirectionTest](src/test/java/com/gtnhrts/recipe/RecipeDirectionTest.java) 同时覆盖反例和仍应保留的正常用法。

补料验证只开放诊断树选中的工序。[RefillRoutes](src/main/java/com/gtnhrts/recipe/RefillRoutes.java) 在当前配方索引中最多记住 16 个目标的配方选择。再次规划时，只有目标数量和玩家指定的配方一致、库存满足上次缺口的条件，才先按这条路线试算。实际扣料和机器检查全部重新进行，失败则回到正常搜索。

树上“待采集”显示还要取得的数量，流体按 mB 计。标成“缺中间件”的材料缺少可继续追溯的正向配方，仍可自行补入。遇到缺机器、循环或查找超时，分别查看机器要求和“待核实”提示。测试配方的倍率仅用于验证数量计算，详见 [RawMaterialTracingTest](src/test/java/com/gtnhrts/recipe/RawMaterialTracingTest.java)。

## 改代码时容易踩的坑

- 生产规划需要回溯。新增可变的搜索状态时，检查快照是否应该保存和恢复它。运行中的库存预留则要读取最新的工序完成标记和机器状态。
- `PlannedStage.dependsOn` 存储工序下标。合并、拆分或重新排序时，同步更新依赖和 `fluidCellBootstrapStageIndex`。检查下游是否仍能等到每个上游产物。
- GT 电路槽位要区分指定型号、等级占位符和配方明确提供的替代列表。修改替代规则时，同时检查实际配方与可达性图的输入。
- 玩家背包中的满流体单元可以同时出现在实体物品和虚拟流体快照里。需要保留实体单元时，应从可自由使用的流体数量中扣除对应体积。
- Forge 监听器由 [ClientEventRegistrar](src/main/java/com/gtnhrts/core/ClientEventRegistrar.java) 发现。Mixin、NEI 和可选模组还有配置文件或反射入口。删除看似没有直接调用的方法前，检查这些入口。

## 在本机验证

仓库的 Gradle 守护进程使用 [Java 25](gradle/gradle-daemon-jvm.properties)，项目的 [编译工具链](gradle.properties) 和 [测试进程](addon.gradle) 使用 Java 17。首次运行需要下载构建插件、Minecraft 和模组依赖。

在 Windows 项目根目录运行以下命令。Linux 和 macOS 可将 `.\gradlew.bat` 换成 `./gradlew`。

```powershell
.\gradlew.bat test --tests '*ShortagePlanningTest' --tests '*RawMaterialTracingTest'
.\gradlew.bat test --tests '*StagePlanningTest' --tests '*JobReservationsTest' --tests '*FluidContainersTest'
.\gradlew.bat test build --no-daemon
```

测试报告位于 `build/reports/tests/test/index.html`。对比重构前后结果时，用相同运行环境，按测试类、方法和失败原因逐项核对。配置与本地化检查见 [CI 工作流](.github/workflows/ci.yml)。

涉及游戏内交互时，建议在测试存档中分别试一下固定 NEI 配方、两台机器并行收料、箱子和无线 AE2 取料、背包接近满载时排液，以及暂停后继续执行。无头测试不能覆盖这些交互的全部细节。
