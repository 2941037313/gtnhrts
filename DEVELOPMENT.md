# GTNH RTS 合成系统开发指南

第一次读代码，可以从 [ProductionPlanner.planWithPreview](src/main/java/com/gtnhrts/production/recipe/ProductionPlanner.java) 和 [ProductionJob.tick](src/main/java/com/gtnhrts/production/execution/ProductionJob.java) 开始。前者生成生产计划，后者每个游戏刻推进正在执行的任务。计划与界面之间通过 [ProductionPlan](src/main/java/com/gtnhrts/production/recipe/ProductionPlan.java) 和 [RecipeTreeNode](src/main/java/com/gtnhrts/production/recipe/RecipeTreeNode.java) 传递结果。

玩家操作见[当前源码玩家指南](docs/main-build.md)。查代码可以看[代码目录](#代码目录)，构建和运行测试见[在本机验证](#在本机验证)。

## 界面和测试

[LiquidCommanderScreen](src/main/java/com/gtnhrts/ui/screen/LiquidCommanderScreen.java) 保留现有的游戏容器、背包点击和 NEI 事件入口。[CommanderWindow](src/main/java/com/gtnhrts/ui/screen/CommanderWindow.java) 在该容器内挂载客户端 ModularUI2 面板。库存和样板里的物品、流体是展示控件，点击时调用原有操作。不要给这些预览添加服务端槽位。输入法、合成树画布和专用工具通过同一个面板接入。世界框选仍由 WorldBinding 和建造视口负责。

[主题索引](src/main/resources/assets/gtnhrts/themes.json) 为浅色、暗色、深铁和像素分别注册独立的 ModularUI2 主题。修改 JSON 后用 [CommanderWidgetTest](src/minecraftTest/java/com/gtnhrts/ui/screen/CommanderWidgetTest.java) 检查 ModularUI2 加载结果和弹窗命中。[InventoryGridTest](src/minecraftTest/java/com/gtnhrts/ui/screen/InventoryGridTest.java) 和 [DeviceGridTest](src/minecraftTest/java/com/gtnhrts/ui/screen/DeviceGridTest.java) 检查网格滚动和点击。库存列数随可用宽度变化，背包保留九列。

自动化客户端和界面性能测试使用独立的鼠标处理器，切换世界和界面时不抓取或移动桌面指针。截图时仅忽略界面内的悬停位置，模拟点击直接传给控件。交互式测试 `final_keepopen` 完成后恢复原鼠标处理器。

在独立的开发客户端工作目录写入 **gtnhrts-e2e.trigger**，文件内容选用下面一项。这些检查都需要图形环境，会新建临时存档，结束后将结果写入同目录的 **e2e_report.txt** 并退出客户端。

- **ui_themes_e2e** 在独立单人存档里盘点箱子、保存工作台样板。在设置页依次点击四个主题，检查总览、库存、样板、右侧编辑和外观页的布局及颜色，保存 20 张截图到 `screenshots`。验证库存筛选与复原、全局搜索遮挡和退出、左侧切换样板与右键直接删除，最后恢复原来的主题和库存偏好。
- **ui_e2e** 从实际的新建样板按钮进入目标选择，验证 NEI 拖入、分开和合并布局、搜索与书签同步。点下单预览里的 **合成树** 应保留数量和做法，不应提交订单。在总览连续修改总量、点箭头上下移、置底、置顶、直接移除，再左键打开剩余订单的树。用箱子检查进入木板替换、返回上级和放弃编辑，搜索白桦木板，应用后核对八格木板都已指定。切库存再回来，在工作区关窗重开，再在合成树关窗重开。三次都检查两个箱子、手选的白桦木板、当前预览和原来的队列。再点数量加号，同一刻关窗，重开核对三个箱子和白桦木板。截图存入 screenshots。取消一笔订单，从合成记录打开草稿、返回和删除记录，确认没有重复入队。再点总览样板预览，右键最近合成的物品并选「再下一单」，核对只有复购提交了一笔新订单。还会核对世界探索的 LootGames 搜索与主动清空。NEI 书签使用独立的内存面板。加载 GregTech 时还会核对铁制锻造锤配方、选材弹窗和搅拌机将粗制氟云母粉分到多个输出格时的合计产量。没有手动爱心的临时存档还会检查 LV 泵、7 号电路和组装机的 144 L 熔融橡胶线缆配方。
- **ui_craft_e2e** 在生存模式中放置工作台，保持指挥官界面打开，使用 16 个圆石制作两个熔炉。检查后台工作台、实际收货、扣料和鼠标上是否留有物品。另用实际索引中的箱子配方和受控库存，分别检查指定白桦和允许矿辞替代时的木板用量。
- **ui_patterns_e2e** 用同一套材料检查 **仅样板** 模式。无样板时订单必须保留且不得扣料，本单手选后能做出两个熔炉，完成后不写入样板。确认合成记录中原订单已更新为完成。
- **parallel_machines_e2e** 同时给两台机器分配任务。在服务端采样两台机器的实际加工进度，核对重叠运行时间、原料消耗和六份产出。检查总览和合成树截图中的运行状态、分步进度、估时和瓶颈。
- **ui_assembler_e2e** 让 LV 组装机用 144 L 熔融橡胶制作一根铜线缆。核对成品、32,000 L 罐里从 2,016 L 减至 1,872 L 的橡胶和空光标。以下场景共享 [AssemblerRemainderCheck](src/main/java/com/gtnhrts/dev/AssemblerRemainderCheck.java)。
  - **ui_assembler_chest_e2e** 和 **ui_assembler_below_e2e** 开启物品自动输出，分别导出到侧箱和正下方的投掷器。核对只收本单新增的线缆，投掷器里原有两根不动，角色返回原机收液。**ui_assembler_blocked_e2e** 改用被机器压住箱盖的原版箱子，必须在投料前提示箱盖受阻。
  - **ui_assembler_disabled_e2e** 和 **ui_assembler_disabled_blocked_e2e** 保持输出面正对侧箱或下方挡盖箱，关闭物品自动输出。在服务端观察开窗，角色应直接从机器收货，箱子从未打开且两根旧线缆都在。GT 方块朝向只用于预留位置，开箱前从机器本次窗口读取 `itemAutoOutput`。
  - **ui_assembler_residual_e2e** 和 **ui_assembler_polyethylene_e2e** 分别用熔融橡胶做线缆、用熔融聚乙烯做小型电池外壳。机内已有 524 L，四批需要 576 L。用定量单元补足缺少的 52 L，核对机内余量，再下一批核对没有重复抵扣。聚乙烯用例最后保留同一台机器和背包，给玩家补一只空罐、铜线和橡胶。换液做线缆后，核对五个外壳仍在、聚乙烯余液已取回且只消耗 144 L 橡胶。
- **workstation_order_e2e** 给组装机预放 524 L 熔融聚乙烯，背包放 23 个 144 L 定量单元和 20 个空定量单元。下单 4 台工作站，指定普通二极管和塑料电路板。二极管工序先补一整只，另一道聚乙烯板工序仍需 576 L。检查两端都收到 4 台工作站、机器全部停机、没有多做二极管、光标为空，背包剩 2,592 L，机内剩 92 L。只要跳过其中一道用液工序，测试就失败。
- **workstation_stock_e2e** 同一张工作站订单，背包只放一只 144 L 单元，箱内放其余 22 只和空的大型钢流体单元。核对角色补足后续工序用量，在交货前从原机收回 92 L，机内无余液，背包和箱子共剩 2,684 L。
- **workstation_bulk_e2e** 同一张订单只给一只装有 32,000 L 聚乙烯的铝单元，换用可整罐接收的 HV 组装机。检查最后一批二极管开工时还剩 31,948 L，角色回收后才有液体做后续板材。固化器末批工作时开关应已关，抽空后才恢复，最终余量 31,372 L。
  - 在缺少 GTNH CoreMod 的精简开发客户端中，同时设置 `-Dgtnhrts.e2e=true` 和上述触发文件。此时 [WorkstationTestRecipes](src/main/java/com/gtnhrts/dev/WorkstationTestRecipes.java) 按 GTNH CoreMod 2.9.106 补齐四条做法。若缺少暮色森林，只处理精确匹配的三条空产物占位配方。普通游戏、其他测试场景和完整整合包不会注册这些测试配方。
  - 多道工序共用一种流体时，选槽前扣除需要当物品使用的容器，投料确认后再按实际背包复核。只有其他工序仍有足量供液、输入槽可独立保管余量、且不会超产时，才允许整只定量单元留下尾数。退液义务与槽内余量使用同一份回执。
- **ui_work_range_e2e** 在未安装 ServerUtilities 的开发客户端中，把旧工作半径设为 56 格，从中点出发，先到西边 40 格外的线材轧机加工铜锭，再到东边 40 格外的组装机制作线缆。检查两端的设备和仓库保持可用，并在完工后恢复跟随玩家。需要加载两台机器所在的区块。
- **hammer_demolition_e2e** 在生存测试世界里检查排队的普通泥土长草后仍可拆、换成铁矿后拒绝拆除。加载 GT5U 时用钢制锻造锤实际挖掉铁矿，核对服务端手持工具、相邻石头和掉落物。同时加载匠魂时，改用钴头大锤开采另一块铁矿，额外检查服务端收到了潜行状态。
- **oresim_e2e** 会重建开发客户端的 `gtnhrts-e2e-world` 测试世界。扫描出生点周围已加载的区块，再用独立扫描器把 5×5 范围内的观测写入测试目录。等待写完后新建扫描器读取，核对区块数、结构、矿点、群系和各列地表高度。换模拟服务器或维度应读不到这些记录。另将手填的完整种子保存再读回，检查自动结果无法覆盖它。完整场景还会对照集成服务器里的矿脉和油田。加载匠魂时，在生存模式开采预测矿石，并等候规划、必要的库存检查和加工结束，再核对背包里新制的燧石镐。
- **smeltery_e2e** 需要加载匠魂。先检查工坊箱，再用原料制作铸模、浇铸铁镐头并组装铁镐。核对镐头铸模留在背包、原箱只少一锭铁。第二单提供 500 mB 熔融末影，等待客户端看到炉内存量后合成一个末影珍珠，检查剩余 250 mB。两单都检查回箱取木料时没有多拿已投炉的金属。
- **smeltery_copper_e2e** 另需 GT 和 IC2。移除金锭原料，迫使工坊熔铝铜制作铸模。取料后调用 GT 的背包统一逻辑，核对转换后的铜锭能按原计划投入炉内，原箱中的铜锭从 16 降到 15。
- **steel_rod_e2e** 用进阶流体固化器 II 和杆模做两根钢杆，每根 72 L。分别给 144 L、152 L 和 8,000 L，另测机内已有 8 L 时补入一只 144 L 单元或一只 8,000 L 大单元、背包混装两种装量、已有杆模。加工中按暂停，等过一个额外周期后继续，核对服务端没有多做、模具归属正确、液量守恒且两端光标为空。给原机杆模打标记，用 8 L 底液和 32,000 L 铝单元验证开关控量，服务端逐刻检查模具未离槽，排空后再恢复开关，余量 31,864 L。原机有模具这一轮的九个快捷栏槽位都放满，主背包只留一格，核对操作结束后两端逐格恢复。另验角色从低优先级箱借模并归还原箱，高优先级空箱不收。
- **inventory_overflow_e2e** 用 128 个金锭合成 1,152 个金粒。初始背包和快捷栏都满，核对背包和目标箱实收之和、原快捷栏、光标、填充物及更高优先级的只取箱。
- **tin_rotor_e2e** 只给一只装满 8,000 L 熔融锡的大型钢流体单元。另放锡锭和通电的提取机，检查实际只铸一个锡转子、模具在机器停机前已取出，单元剩 7,388 L，锡锭没动。
- **tin_pump_e2e** 在 GT 自带的低压电动泵工作台做法下验证同样的锡转子作为中间件。背包另有空单元。核对合成计划只含固化与装配，服务端实收一台泵、零个多余转子，余液回到大型钢流体单元。
- **storage_sleep_e2e** 在同一临时存档依次验收超级缸、锻造锤和夜间睡眠。开窗读取 16,000 mB 后重扫，库存应保留。用同一把锻造锤执行 96 次工作台加工，优先用 GT 粗铁矿粉碎。核对总产量、原料、剩余锤子和光标，至少一次在一刻内收到 32 次加工的产量。最后保留挡在床前的超级缸，确认角色找到能点到床的位置并进入睡眠。需要启用完整的开发模组及其 Mixin。
- **storage_controls_e2e** 用实际鼠标和键盘分别在常规宽度和窄窗口操作仓储。检查可取、可存两个勾选框和正负整数输入，输入不完整时不能保存。验证取消不写入、拉黑再解除不改变用途、多选只改一个方向时保留另一个方向。两项全空时暂停存取，原列表仍能找到箱子。核对右上角暂停标记在恢复后消失。
- **storage_scope_e2e** 在没有 ServerUtilities 的临时世界放两只普通箱，打开仓储设置并搜索“指定仓储”。限制开启后空名单应拒绝两只箱子。右键指定第一只、再取消指定，核对两箱读写权限。尝试关闭限制时先按 Esc 取消，再明确确认关闭。
- **storage_details_e2e** 主动检查一次存有 16,000 L 水的超级缸、装有 23 个铁锭和 7 个金锭的箱子、已空的陷阱箱。验证两个箱子相邻，打开详情前水罐的角标、名称和升数正确。单击仓储格分别在宽屏和窄屏查看三者的详情。检查首次进入保持收起、切换时内容更新、返回时保留选中项。浏览期间服务端容器编号不变，不得发起新的开箱任务。
- **order_storage_e2e** 借出钢研钵后只送还原箱。车床加工只把本单多出的两份副产物存入高优先级箱，背包原有的三份、成品和自带工具都要保留。塞满高优先级箱时应改存低优先级箱，跳过只取和已拉黑的箱子。再分别将原箱改成只取、在原位置换成另一种箱子，两次都应保留借来的工具。
- **furnace_batch_e2e** 在八台冷熔炉旁用同一个箱子供应原料和煤。按实际烧制时间安排每炉一块煤可烧的份数。每件 200 刻时共 64 份，100 刻时共 128 份。盘点后只开一次供料箱，八炉同时工作，备用煤留在箱内。
- **furnace_small_e2e** 保持八台熔炉，把订单减到 16 份。每件 200 刻时开两炉，各装八份原料，消耗两块煤。每件 100 刻时只开一炉，消耗一块煤。
- **window_delay_e2e** 在隔离集成服拒绝第一次盘点，确认会重试。随后供料箱和第一座熔炉分别延迟 75、125 个客户端刻才响应，超过默认等待时间。核对没有重复右键、没有前台弹窗，原料和燃料只取一次，成品及光标与服务端一致。
- **furnace_receipt_e2e** 在八炉场景中让第二台熔炉收货后的客户端背包暂时显示旧数量。仅允许重新打开原炉核对一次，不得再次取货。最后比对服务端和客户端的产量、余料及光标。
- **inventory_return_e2e** 需要 GT5U。仅放一个普通箱子，在主面板连下两笔订单。第一笔从箱子取钢研钵，关箱后直接用背包的 2×2 合成格把黏土块磨成粉。第二笔复用同一把研钵，拿起箱内 48 个煤炭的整组时调用暂停快捷键对应的操作。核对箱内退回 47 个，背包只留 1 个，恢复后才产出煤粉。两笔都检查内置服务器和客户端的实收、工具、材料和光标。
- **cursor_suite_e2e** 需要 GT5U。一次启动在同一临时世界完成下面两组检查。测试会重置背包，只能用独立的临时存档。
  - 先用研钵各做一份黏土粉和煤粉。遇到目标格被其他物品占用、服务器拒绝点击并重同步、玩家主动暂停这三种情况，箱内的 48 个煤炭最终都应剩 47 个。另测拆分期间捡到 64 个煤炭，原箱应保留 48 个，背包剩 63 个。两端都要清空光标并保留研钵。
  - 组装机两轮都把服务端分为 3 根、1 根的殷钢杆在客户端暂时显示成一叠。第一轮拿起后由测试端发送窗口和光标，检查自动合堆和补投。第二轮 `SILENT_DELIVERY` 不由测试端补发同步。先确认机器内有 3 根、背包有 1 根且客户端认为已投完，再检查正式代码是否在同一窗口补齐。每轮只做出 1 个框架，箱内 16 根备用材料不动，两端光标为空。
- 光标和异常投料回归无需启动游戏。运行 `gradlew.bat --offline test --tests "*MachineInputVisitTest" --tests "*IntegratedMachineSyncTest" --tests "*MachineResyncTest" --tests "*PausedStorageWithdrawalTest" --tests "*ConcurrentStorageTransferTest" --tests "*HeadlessPaperCraftTest" --tests "*CraftStationReceiptTest"`，覆盖满包退回、部分实收、换窗、手动暂停和误补投。
- **machine_refill_e2e** 需要 GT5U。在独立测试世界用基础车床下单做 2 根殷钢杆。下单时背包有 2 锭，第一次开机窗时由测试端模拟其中 1 锭已被其他操作用掉。核对车床先加工手头这 1 锭，再从普通箱子只补取另 1 锭，原机完成订单。箱内应从 16 锭变为 15 锭，两端背包都收到 2 根杆且光标为空。
- **assembler_refill_e2e** 同样需要 GT5U。组装机的单个框架要 4 根殷钢杆，开窗时让背包里只剩 1 根。确认这一根已经入机，随后从箱里只补取 3 根，箱内剩 13 根，成品恰好 1 个。精简的开发环境有一条仅含 4 号电路、产物为空的配方，所以测试场地会在 4 根杆到达后启用这台机器。正常游戏中不会替玩家开关设备。
- **steam_refill_e2e** 用蒸汽压缩机把 162 个铁锭压成 18 个铁块。服务器逐刻检查首批到第二次补料之间有没有断料，核对首次投料、两次运行中补料和最终收货共开四次窗口。
- **steam_machines_e2e** 需要 GT5U。在独立开发世界放置青铜蒸汽研磨机和压缩机，由测试端补充蒸汽。从打开的主面板下单，用 22 个铁锭先磨 4 份铁粉，再压 2 个铁块。每单检查加工中是否交回玩家控制权、服务端是否只在投料和收货时开窗，以及两端的库存和光标。需要额外覆盖不同耗时和补料时，可另用高压机和 9 个铁块的订单复测。
- **steam_recovery_e2e** 从磁盘恢复中断订单。青铜蒸汽压缩机内预放 12 个压缩耐火黏土。等收货已写入恢复记录、双端光标为空且没有未决点击后，由集成服关闭一次后台机器窗口。应只重开原机核对一次，背包只增加一次，恢复记录自动清除。实现见 [SteamRecoveryE2E](src/main/java/com/gtnhrts/dev/SteamRecoveryE2E.java)。
- **infinity_workbench_e2e** 需要在独立开发客户端加载 Avaritiaddons、Avaritia 和 WanionLib。把 2,816 个圆石放进无限箱的同一格，打开主面板检查库存，连续取 64、64、17、32、63、1、19、128 件。每次都从服务端核对箱内余额、背包和光标，再下单制作 64 个熔炉，自动补取剩下的 124 个圆石。主面板应始终保持打开，收货后箱中还剩 2,304 个圆石，背包没有圆石，客户端和服务端光标都为空。
- **ae2_search_e2e** 在 ME 合成终端搜索不存在的物品，列表为空时快速关窗。核对整网的 512 个圆石和 17 个玻璃仍可见，连续两次通过终端制作熔炉，操作期间持续检查未使用的 17 个玻璃，每单结束再核对实际扣料、光标和缓存。若终端自动补回九宫格，收起后把余料存回网络，再核对元件剩余 496 个圆石及 17 个玻璃。
- **ae2_workbench_e2e** 将 512 个圆石放入 ME 存储元件。在生存模式下分六次从终端取 17、32、63、64、117、219 件，每次核对元件余额、背包、光标，最后在后台工作台制作 64 个熔炉。
- **ender_io_e2e** 需要在独立开发客户端加载 Ender IO、EnderCore 和 GTNH 的三份机器配方覆盖文件。测试在临时生存存档中放置并供能，按实际配方提供原料，依次下单磨制 2 个圆石，烧制 3 个石英玻璃和 3 个纯净玻璃，再拼接 2 个僵尸电极。纯净玻璃需要把玻璃粉放入三个输入格。在启用 NEI 爱心且没有手动收藏的临时世界，先从对应的 NEI 爱心生成样板，再用该做法下单。检查设备识别、原料与工具槽的区分、队列执行、中途进度、收货、扣料和光标。
- **peaceful_e2e** 在新建测试世界中改为困难并开启刷怪，检查下一次刷怪前是否恢复和平，然后退出并重新进入同一存档，核对内置服务器、客户端和全局难度设置。最后新建一个无测试标记的独立世界，检查困难难度和刷怪能否保持。两次退出前都保留未提交的合成树，检查再次进服或换存档后临时选择已清空。

RTS 自动测试存档、UI 临时世界和抽屉墙沙盒使用存档内的测试标记。内置服务器加载这些世界时强制和平并关闭自然刷怪。开发环境也会识别旧测试目录。在正式客户端打开无标记的旧测试存档时，须同时匹配专用目录名和原有测试规则（保留背包、关闭昼夜循环及自然刷怪）。玩家的普通世界和全局难度设置不受影响。

### 按玩家操作复测

从玩家的操作入口下单，保留前一次操作留下的库存和界面状态。缺料、满背包、点得快和关闭后重开都可能改变结果。对同一场景分别记录订单、实收、设备余量与光标，尽可能先在修改前复现。单机和远程服务器的验证结果分开记录。

| 连续操作 | 核对结果 |
| --- | --- |
| 准备工作台和 16 个圆石。分别预览 2 个、3 个熔炉。从样板右键菜单的「编辑合成树」和总览队列左键进入合成树，分别测试分开和合并布局 | 设备匹配的做法排在缺设备的前面。缺少 8 个圆石时仍可手选。订单刷新不应出现空树。切换订单后不能操作上一个订单的节点 |
| 为同一个箱子配方分别指定原木和木板。用搜索和背包各替换一次，再检查开启与关闭矿辞替代、直接开工和保存样板 | 点击箱子的「改用料」只改变箱子用的木板。点击木板的「改用料」只改变木板用的原木。背包有对应材料时可拖到高亮槽位，没有时隐藏整行。直接开工不写样板，主动保存只记录根节点和手改过的工序。精确指定后不能消耗其他木种 |
| 在无限箱放一个超过一组的堆叠，依次开箱、取整组、取零头、重复取、加入大单。另用两个空桶连续做八份返桶配方 | 对每次取料检查服务端扣量和背包净增。物品已在手时不发第二次拾取。返桶单完成后两个空桶都要收回 |
| 用研钵磨煤粉，箱中有 48 个煤炭，只需 1 个。刚拿起整组就暂停。分别让程序完成拆分、手动把整组放进背包后关箱、手动全放回原槽后关箱，再继续 | 每次只做 1 份。第一种原箱剩 47 个，第二种背包剩 47 个且不再取料，第三种重开原箱后再取 1 个。背包和原箱的余量合计都是 47。换箱、回执不明或数量对不上时应停下来核对 |
| 在同一座匠魂炉布置一至三台，分别测试模具已装、需要搬运、缺模具和快捷栏已满。再让开发服务端拒绝首次取件，保留台面成品 | 同时冷却的台数不超过可用模具数。拒绝后只重试未完成的取件。核对剩余熔液、实收、留在台上的模具、归还的模具和快捷栏原物 |
| 设两条独立支线 1、2 合成 3，3 和 4 合成 7。准备独立设备和原料，让 2 的电解水用时最长 | 2 优先开工，1、4 不必等 2 或 3。核对预览瓶颈、队列剩余时间、分步收货和等待关系。断料或同机占用时不能重复投料 |
| 禁止自动把金属锭磨粉，分别预览铁粉和不锈钢粉，再手选其中一种并返回 | 两种金属都受偏好约束。手选仍可用，只有显式保存才写入样板。旧的后台预览不能覆盖新偏好 |
| 用两台熔炉同时排入 120 个石头和 240 个玻璃，把短工序放在前面。备足燃料和原料，并让两台都跑完 | 长工序先投料。首组满 64 后能及时收货再装料。另一台完成不影响剩余批次 |
| 青铜研磨机磨 5 个铁锭，熔炉烧 1 个玻璃。再换成磨 2 个铁锭、烧 3 个玻璃。把较短的一步排在前面，给两台机器持续供能 | 两个方向都应优先启动长工序。先完成的一台能单独收货，另一台仍工作时应重新释放控制。没有补料时每台只打开两次 |
| 在 992×660 和 1440×900 窗口把背包格放大到 54。在第三行第八格放 7 根木棍，抽屉已有 128 根。检查库存后，在提示消失前立即 Shift + 左键存入 | 提示和关闭按钮不挡背包。抽屉应有 135 根木棍，原格及光标清空。再测样板筛选、合并布局、折叠背包和两条提示的布局 |
| 同场放一个 Functional Storage 框架抽屉和控制器、一个 Storage Drawers 抽屉及一个 JABBA 桶。点检查库存，给抽屉外部补一件，再用 Shift + 左键连续存入同类的两叠 | 已同步的抽屉无需开箱。外部增加的一件能在库存页看到。控制器不重复计数，每次只存所点的那一叠。核对三个仓储方块的实数、库存格、背包和光标 |
| 在普通、合成和无线 ME 终端分别取出并存回已有流体。在库存格取 1,000 mB，再对背包的装液容器按 Ctrl + Shift + 左键。另测 144 mB 只剩 100 mB 空间和完全满盘 | 驱动器里的元件不出现在可取库存。普通 Shift + 左键只存物品。卸液只处理一件，部分接收后剩余 44 mB 保留在背包，满盘拒收后确认原容器已回位，再读一次库存，不能重复卸液或把整网显示为空 |
| 在小窗口打开血祭坛、注魔或坩埚任务，开始后关窗再开。切换搜索词。血祭坛等回血时点暂停，关掉本单献血，随即继续 | 高亮、配方、设备和数量属于同一单。提示不能挡住继续按钮。回满后不再自动献血，外部供血后能完成原单 |

### 终端取料和工作台的对照方法

用相同的 **ae2_workbench_e2e** 场景运行两次，分别加载旧版和新版的生产代码。旧版只核对数量、光标清空与收货，新版还要求部分取料时光标能一次拿到多个物品，并且用一个计划阶段完成 64 次合成。核对每次的实收与余额后，再比较从提交请求到任务退出的客户端游戏刻。取料时间包括打开和关闭窗口，不含场景搭建、初次盘点和两次请求之间的检查。工作台测试从开始订单计到任务收尾结束。

单机开发环境的一次对照使用 AE2 rv3-beta-1095，工作台和终端都离玩家两格。0.1.21 的六笔取料共 1,179 刻，合并版为 259 刻，其中整组取 64 个两次都是 36 刻。随后做 64 个熔炉从 8 批、183 刻降为 1 批、33 刻。合并版换用 AE2 rv3-beta-1104 后复测，六笔取料共 259 刻，合成 64 个熔炉用时 36 刻。物品的堆叠上限、配方返还物、走位和服务器延迟都会影响结果。

## 跟一笔订单

假设合成一件工具需要 5 个锭，手头有 5 份矿石和两台相邻的同级熔炉，每批烧制耗时 200 tick。这个例子只讨论工序和数量，燃料由执行时的补料逻辑处理。

1. **选择路线**。队列和手动预览都可以调用 `ProductionPlanner.plan`。若玩家要求库存达到某个数量，已有成品可以抵扣目标。若要求额外生产，已有成品不能直接抵扣本次产量。
2. **查配方**。[InGameRecipeSource](src/main/java/com/gtnhrts/production/recipe/InGameRecipeSource.java) 用产物索引找到合成工具和冶炼矿石的配方。[RecipeSearch](src/main/java/com/gtnhrts/production/recipe/RecipeSearch.java) 尝试可用路线，扣除本次搜索中的库存。某条路线失败时，`Snapshot.restore` 还原库存、保留工具、冶炼炉流体和已追加的工序。
3. **安排工序**。搜索成功后，`RecipeSearch.finishPlan` 负责整理工序。[StageDependencies](src/main/java/com/gtnhrts/production/recipe/StageDependencies.java) 记录每批材料来自哪个工序。[StageMerger](src/main/java/com/gtnhrts/production/recipe/StageMerger.java) 合并兼容且互不依赖的工序。[ParallelScheduler](src/main/java/com/gtnhrts/production/recipe/ParallelScheduler.java) 将 5 批矿石分给两台炉子，分别处理 3 批和 2 批。工具合成依赖两台炉子全部完成。
4. **执行订单**。[TaskManager](src/main/java/com/gtnhrts/production/execution/TaskManager.java) 创建 `ProductionJob` 并调用 `tick`。执行时会再看机器是否被占用、玩家背包能带多少、箱子里能取到多少。具体点击和移动由 [execution/actions](src/main/java/com/gtnhrts/production/execution/actions) 下的动作完成。
5. **查看缺料**。如果配方链没有算通，[PlanDiagnostics](src/main/java/com/gtnhrts/production/recipe/PlanDiagnostics.java) 汇总当前诊断树上的缺口。不同分支用掉的同一种材料需要相加，可重复使用的同一工具只计一次。界面可以先显示预览，执行前要确认 `ProductionPlan.success`。

对应的例子见 [StagePlanningTest](src/test/java/com/gtnhrts/production/recipe/StagePlanningTest.java) 的 `oddBatchSplitPreservesInputsAndWaitsForBothFurnaces`。

## 按问题找代码

| 遇到的问题 | 从哪里开始 |
| --- | --- |
| 工作台、IC2、MineTweaker、AE2 的配方格子读错 | [CraftingRecipeReader](src/main/java/com/gtnhrts/production/recipe/CraftingRecipeReader.java) 负责格子、替代材料和可达性判断需要的输入组 |
| 熔炉的通配原料或烧炼结果不对 | [FurnaceRecipeReader](src/main/java/com/gtnhrts/production/recipe/FurnaceRecipeReader.java) 建索引并核对实际烧炼结果 |
| GT 机器的流体、特殊输入或副产物读错 | [GtRecipeReader](src/main/java/com/gtnhrts/production/recipe/GtRecipeReader.java) 读取 GT 配方，[GtIngredientAlternatives](src/main/java/com/gtnhrts/production/recipe/GtIngredientAlternatives.java) 判断槽位允许的替代物 |
| 该走哪条路线，为什么没有采用固定配方 | [ProductionQueue](src/main/java/com/gtnhrts/production/recipe/ProductionQueue.java) 和 [PinnedRecipeSpec](src/main/java/com/gtnhrts/production/recipe/PinnedRecipeSpec.java) 保存与匹配选择，`RecipeSearch.solve` 从目标开始递归调用 `produce`，根据 [RecipeSelection](src/main/java/com/gtnhrts/production/recipe/RecipeSelection.java) 的规则尝试候选配方 |
| 并行批次数或输入槽位不对 | [StageMetrics](src/main/java/com/gtnhrts/production/recipe/StageMetrics.java) 计算工时与槽位，`StageMerger` 和 `ParallelScheduler` 使用这些计算结果 |
| 需要先合成多少空单元 | [FluidCellBootstrap](src/main/java/com/gtnhrts/production/recipe/FluidCellBootstrap.java) 计算尝试数量，`RecipeSearch.prependFluidCellStages` 仅用剩余的初始库存安排前置工序 |
| 机器被占用、已有管道供液或选择了远处的机器 | [MachineDispatch](src/main/java/com/gtnhrts/production/execution/MachineDispatch.java) 选择可用站点，`ProductionJob.getStandingInputFluidCredits` 按机器分配已有流体 |
| 中间产物被当成多余物品，或流体重复计入库存 | [JobReservations](src/main/java/com/gtnhrts/production/execution/JobReservations.java) 分别计算全局预留与玩家背包所需预留 |
| 收料时少带空单元、燃料、工具或水桶 | [StageSupplies](src/main/java/com/gtnhrts/production/execution/StageSupplies.java) 计算补料清单，[FluidContainers](src/main/java/com/gtnhrts/production/execution/FluidContainers.java) 计算取液和排液容器 |
| 取料超出背包容量，或有半组物品仍无法归仓 | [StorageCapacity](src/main/java/com/gtnhrts/production/execution/StorageCapacity.java) 根据实际容器、堆叠上限和可合并空间计算 |
| 任务停在某个实际操作 | 从 `ProductionJob.getCurrentStepText` 和当前 `IExecutionStep` 的 `tick` 查起，接着检查对应动作的状态转换 |

## 缺料时怎样选配方

先看 `RecipeSearch.buildDiagnosticTree`，再看 [ShortageRoutes](src/main/java/com/gtnhrts/production/recipe/ShortageRoutes.java) 和 [ShortageInventory](src/main/java/com/gtnhrts/production/recipe/ShortageInventory.java)。例如芯片和外壳各需要一根线，1 个铜锭能拉出 2 根线。假设仓库没有线和铜锭，两条分支合起来只缺 1 个铜锭。第一批的第二根线会标成余料，仓库的实际数量保持不变。

1. **筛选配方**。先过滤成品回收，再应用玩家钉选。自动选择跳过直接循环，对缺货的拆块、压粒和雕刻配方检查来源。若同一条路径再次需要祖先物品，则停止展开该分支。
2. **试算整单**。每次从原库存出发，按批次扣除现货。可替代材料会尝试不同的使用顺序，让后面只有一种选择的工序也有机会用到现货。工具只预留一次，可复用确定的副产物和批次余量。机器槽位、等级、洁净室和温度条件沿用实际生产的检查。
3. **比较路线**。先看能否展开、已有机器能否完成、是否需要从更晚阶段的物品反推，再比较缺口总量、缺料种类、消耗的库存、单位产量的用料和工时。相同用料和产率时优先减少炼药锅洗矿。材料沿用 `RecipeStep.materialUnits` 折算，固体按件，普通流体每 144 mB 算一份，水每 10,000 mB 算一份。这里没有物品市场价。
4. **补料复算**。把清单里的缺口补到库存副本，用选中的配方再调用 `RecipeSearch.solve`。只对无缺机、可展开的前几条路线复算，最多 4 条。遇到循环、超时或无法复现时，界面会提示仍需核实。试算不会创建执行任务，只有真实库存通过求解的订单才能执行。

预览有时间和规模限制。每个分叉通常最多考虑 12 项，整单最多试 48 次，每轮诊断共用 1,024 个节点和约 120 毫秒的预算，其中预留 40 毫秒用于补料复算。补料复算按剩余时间共用 40 至 100 毫秒。后台完整求解失败且预览未核实时，有可达图的订单会再试一轮。有原料可达图时，首次完整展开最多用 1,200 毫秒，超过 600 毫秒就停止继续试其他分叉。同步查询保留原有时间限制。大配方图可能只检查到部分组合。修改排序时，先运行 [ShortagePlanningTest](src/test/java/com/gtnhrts/production/recipe/ShortagePlanningTest.java)，其中有一个小配方图会枚举 343 种库存组合，对照穷举所得的最小缺口。

### 追溯到粗矿和化工原料

[RawMaterials](src/main/java/com/gtnhrts/production/recipe/RawMaterials.java) 根据矿辞、物品注册名和流体名称识别采集物。GT 的 `rawOre*` 和矿石方块可以作为起点，`crushed*`、矿粉、金属锭和合金仍继续向上游找配方。红石等原版掉落物有洗矿路线时也能追到对应的粗矿。GT 把部分正向工序也标成回收。磨矿、金属锭制粉和橡胶条熔化等基础材料转换仍可使用。

化工原料沿实际配方展开，每一步按整批生产并抵扣仓库现货。原油、水等可直接采集的来源不再从废液反推。若原料能从现有材料或被动产线取得，优先利用已有条件。仍可用的钉选按玩家选择处理。

同一张配方表可以做两次正向推导。第一次只放入实际库存，供正式求解使用。第二次另加常见采集物和主世界矿脉中的粗矿，帮助诊断选出有原料来源的分支。两次都按当前机器能力计算。第二次只影响排序，不能由此增加库存、假定缺失的机器已经安装，或断定玩家能进入某个维度。

[RecipeDirection](src/main/java/com/gtnhrts/production/recipe/RecipeDirection.java) 同时过滤已标记和未标记的回收。按机器、产物、实际消耗的材料和矿辞共同判断。例如电弧炉能炼锻铁，但不能回收机器外壳。合金炉里的模具作为工具保留。一个槽位同时接受原料和成品时只移除成品选项。右键列表、缺料预览、执行规划和旧钉选都要通过这道筛选。GT 和 NEI 注册的配方不变。新增规则时，在 [RecoveryRecipeFilterTest](src/test/java/com/gtnhrts/production/recipe/RecoveryRecipeFilterTest.java) 和 [RecipeDirectionTest](src/test/java/com/gtnhrts/production/recipe/RecipeDirectionTest.java) 里同时测试回收和正常生产。

补料验证只开放诊断树选中的工序。[RefillRoutes](src/main/java/com/gtnhrts/production/recipe/RefillRoutes.java) 在当前配方索引中最多记住 16 个目标的配方选择。同一物品分批使用不同工序时，按所需数量优先试各批原来的配方。再次规划会复查目标数量、玩家钉选、机器属性、配方内容及补料数量，再按真实库存试算。验证失败就回到正常搜索。

树上“待采集”显示还要取得的数量，界面以 L 显示流体数量，每 1000 L 为一桶。标成“缺少中间产物”的材料缺少可继续追溯的正向配方，仍可自行补入。遇到缺机器、循环或查找超时，分别查看机器要求和“待核实”提示。测试配方的倍率仅用于验证数量计算，详见 [RawMaterialTracingTest](src/test/java/com/gtnhrts/production/recipe/RawMaterialTracingTest.java)。

### 流体供给与副产物

[FluidSupply](src/main/java/com/gtnhrts/production/recipe/FluidSupply.java) 判断一道工序能不能作为目标流体的来源。GT 的物品槽和流体槽分别从零编号，做硝石时，蒸汽也可能排在流体槽零。自动合成不能为了蒸汽生产硝石。订单本来需要硝石时，已产出的蒸汽仍能供后续工序使用。投入、返还同一种流体的配方，只有净增加时才能用来生产这种流体。

普通蒸汽和 IC2 蒸汽分开算。库存不足时可以用登记的供汽产线、热力锅炉或流体加热器烧水，也可以提取现有容器中的蒸汽。锅炉的额定产能不能抵扣储罐缺口。可达图按每个蒸汽槽的单批用量初筛，实际求解再按批次数扣料。改动供给来源时，同步检查 GT 配方索引、可达图和缺料树，见 [FluidSupplyTest](src/test/java/com/gtnhrts/production/recipe/FluidSupplyTest.java)。

缺料时，制气优先考虑水和空气，炼油优先考虑原油脱硫和直接裂化。库存已有可用中间体时仍可走更短的加工路线。普通水默认从水源和现成材料取得，手动仍可指定蒸馏等配方。

### 匠魂冶炼炉何时参与自动合成

例如铁砧订单要分两次补做铁锭。每次先用库存，再尝试普通熔炉和 GT 机器等能完成这批需求的路线。即使炉里已有熔融铁，或者浇铸更省矿，自动规划也优先避开匠魂冶炼炉。普通路线无法完成时允许熔化、炉内合金、浇铸台和浇铸盆。玩家钉选的配方仍然优先，匠魂工具站和部件加工台不受这条规则影响。

`RecipeSelection.OrderCost` 比较单步和整条路线。`RecipeSearch.produce` 还会检查当前分支新增的工序，防止工作台配方间接引入可避免的浇铸。`ShortageRoutes` 先保留能做完的方案，再比较匠魂炉的使用情况。补齐缺料后，若旧方案自动选了匠魂炉，会按新库存限时复查。回归场景见 [SmelteryFallbackTest](src/test/java/com/gtnhrts/production/recipe/SmelteryFallbackTest.java)。

### 工业高炉和整单校验

[MultiblockPower](src/main/java/com/gtnhrts/world/MultiblockPower.java) 按坐标合并控制器和结构扫描得到的普通能源仓。单个普通能源仓按 1 A 计算，多个普通仓按平均输入电压乘以工作电流之和计算。两个 32 V、每仓可用 2 A 的普通能源仓可以满足 MV 配方。炉温另行检查，优先读控制器的实际值。仓室、电路和炉温都符合时，自动规划优先尝试工业高炉。某一批原料不足时保留砖高炉作为备选，明确钉选砖高炉也有效。

整单失败时只汇总最终选中树的缺料叶节点。预览全部可做时，用真实库存重新执行求解，必须得到完整工序才能进入队列。复算失败的分支标为“待核实”，不能拿另一路线的失败物品充当本路线的缺口。参见 [MultiblockPowerTest](src/test/java/com/gtnhrts/world/MultiblockPowerTest.java) 和 [IndustrialFurnacePlanningTest](src/test/java/com/gtnhrts/production/recipe/IndustrialFurnacePlanningTest.java)。

## 工作区、产线和供液

[工作范围](docs/workspace.md#扫描范围)由 [ServerUtilitiesClaims](src/main/java/com/gtnhrts/compat/ServerUtilitiesClaims.java) 同步。ServerUtilities 2.5.4 的范围答复提供队伍成员标记，消息类名含 Navigator，客户端无需安装该地图模组。原生认领窗口的答复缺少成员标记，不能据此授权。

[ClaimedWorkspaceCache](src/main/java/com/gtnhrts/compat/ClaimedWorkspaceCache.java) 按玩家、存档或服务器和维度保存已确认的区块与设备显示信息。只有工作区会取出历史记录，规划器、库存和权限判断始终使用实时范围。验证重连时，先在有工作台和机器的领地保存未完订单，重载后延迟首个答复 12 秒。核对期间设备记录可见，角色不开箱，订单不记失败。放行后检查原单、手动绑定和自动识别。撤销认领后再次确认不能开箱。

[ClaimSync](src/main/java/com/gtnhrts/compat/ClaimSync.java) 按顺序区分范围查询和地图查询。建立新连接时丢弃旧连接的待答请求。同一连接内换维度或修改领地时保留占位，丢弃对应的旧答复。答复到达后最多使用 10 秒，且不超过请求发出后的 30 秒。超时或等待队列溢出时，先停用旧权限。此时利用 ServerUtilities 同一服务端队列里普通认领查询会回显起点的行为，确认之前的消息已经处理完。该查询只读认领表，使用世界边界以外的起点，回包由客户端拦截，不更新地图。恢复后须重新收到本队范围答复才能开箱。升级 ServerUtilities 时应复核队列顺序、起点回显和成员标记，并在未安装 Navigator 的环境实测无领地、丢包、跨区双箱和撤权。

玩家流程和实机检查见[工作区与产线](docs/workspace.md)。普通设备按 `StorageAccessConfig` 过滤，`StationRegistry` 给规划用的机器副本附加 `ProductionLine.Setup`。`RecipeStep.atStation` 仅在选定设备后扣除该机已经常驻的工具和管道供液。`StandingSupplyCheck` 开窗复核，驻留物料不能变成全局库存。

1. 从 [FacilityDraft](src/main/java/com/gtnhrts/production/lines/FacilityDraft.java) 和 [FacilityEditor](src/main/java/com/gtnhrts/ui/screen/FacilityEditor.java) 看编辑和校验。`UnifiedBindDraft.select` 只返回当前步骤的点选结果。`ProductionLineUiApi.putLine` 保存前检查区域、设备归属和双箱。在途编辑按世界会话暂存，由 `TaskManager` 在可以安全重算或收尾后应用。保留旧模式的序列化及三点绑定接口。
2. 规划器仍选机器原生配方。`ProductionJob` 按最终分配的机器坐标查找绑定，派发 [ProductionLineAction](src/main/java/com/gtnhrts/production/execution/actions/ProductionLineAction.java)。首次访问复用收货路线，只记录输出箱内原有数量。补料不刷新这份记录。
3. [LinePortInventory](src/main/java/com/gtnhrts/production/execution/actions/LinePortInventory.java) 负责槽位与背包读数。物品可能刚放进箱就被抽走，投料按背包减少量确认。收货同时受已投齐的配方批次、箱内新增库存和订单剩余量限制，按背包实收记账。
4. [PortClickReceipt](src/main/java/com/gtnhrts/production/execution/actions/PortClickReceipt.java) 按连接、窗口和交易号核对箱子点击。漏斗改动源堆导致点击被拒时，先停掉剩余点击，等服务器同步。收货时光标上可能还有旧货，必须退回输出箱。一次开箱的上限由首次读数确定，`MachineIoProgress.OutputWindow` 按背包累计增量去重，新到货留到下次。
5. [MachineIoProgress](src/main/java/com/gtnhrts/production/lines/MachineIoProgress.java) 决定访问间隔和无进展超时。机器运转、投料和实收会刷新进度。影子模拟器的预测值可以提前触发一次验货，不能直接完成订单。

[FluidDelivery](src/main/java/com/gtnhrts/production/execution/FluidDelivery.java) 依据每批消耗量与固体限产判断直投上限。`FluidGuiHelper` 在副本中验证容器回收，`ActiveMachineRun.confirmFluidInput` 只按回执抵扣需求并记录余液。多方块按实际仓室清账，共用固体总线允许按整批改派。`JobRecoveryManager.FluidBalance` 保存初始读数、实际投料和待回收量。每次回收都要扣减记录。混合物流中，恢复只能进入已记录的直投输入槽。

回归测试用 `--tests "*MachineIo*Test" --tests "*SharedMachineOutputTest" --tests "*StationProtectionTest" --tests "*WorkspaceAccessTest" --tests "*FacilityPlanningTest" --tests "*FluidDeliveryTest" --tests "*DirectFluidInputTest" --tests "*SharedBlastFurnaceTest"`。实机检查时在输出箱预留 8 个同种成品，把原料放在第三个仓库箱，下 257 件订单。另试输入箱只空一格、途中暂停再继续、红石暂锁输出漏斗。检查原料只投一遍、输出箱留下 8 件、其他仓储任务不会征用两个端口。

同一输出箱可以绑定多台机器。两个点选入口和运行时都调用 `ProductionLine.conflictsWithBinding`。在 `MachineDispatch.findMachine` 里，用当前在途工序判断另一台机器的产物能否计入同一箱的收货量。可能混淆的工序在第一次核对原有库存前就要错开，直到前一工序完成收货。检查两台机器分别绑定同一大箱的两半、主产物相同、副产物与另一主产物相同、产物完全独立四种情况。中途拆分或合并箱子时，旧基线失效。

## 升级地图和现场回归

旧存档可能同时包含不同版本生成的区块。当前算法、过渡版放矿规则和 GTNH 2.8.4 的全局矿池分别验证，见 `VeinVersionTest` 和 `VeinPlacementResolverTest`。过渡规则参考 [XuRainbow 的 PR #42](https://github.com/2941037313/gtnhrts/pull/42)。旧全局权重依据 [GT5U 5.09.51.482 的世界生成器](https://github.com/GTNewHorizons/GT5-Unofficial/blob/5.09.51.482/src/main/java/gregtech/common/GTWorldgenerator.java#L341-L355)，仅对默认主世界、下界和末地启用，且要求当前维度仍注册对应矿种。少于 12 个有效矿点时使用一种规则。混合样本按坐标去重，每处只计一次。未扫描区块按当前维度的首选规则预测，扫描证据改变规则时清空预测缓存。

其余实机复核可按以下步骤进行。

1. 在负坐标单箱和双箱内预放材料，重登后等待 HoloInventory 显示。首次打开合成树前不要手动开箱，核对库存数量、移除记录和旧权限。用两根同材质短杆确认锻造锤长杆配方可选，回收零件仍被过滤。
2. 用可回抽的输入槽测试每批 18 L 的配方，带 30 L 直投，核对实收 12 L 和一批产物。只靠液体即可连续加工时，36 L 需要可控开关或可取模并能回抽。再用装有 3,072 mB 熔融铜的大型钢流体单元制作一个铜块，核对停机或取模、回抽 1,776 mB、开关复原和单元归仓。再试输入槽已有液体、满背包、回收时暂停和中途换窗。复查物品箱加直投流体的混合路线以及共用进料总线的多仓订单。
3. 在高延迟服务器分别测试第一次等待、换站位时到达的回包和始终未开窗三种情况。确认已开始的转移动作不会随开窗重试再次发出，手动窗口和光标物品保留。

## 改代码时容易踩的坑

- 生产规划需要回溯。新增可变的搜索状态时，检查快照是否应该保存和恢复它。运行中的库存预留则要读取最新的工序完成标记和机器状态。
- `PlannedStage.dependsOn` 存储工序下标。合并、拆分或重新排序时，同步更新依赖和 `fluidCellBootstrapStageIndex`。检查下游是否仍能等到每个上游产物。
- GT 电路槽位要区分指定型号、等级占位符和配方明确提供的替代列表。修改替代规则时，同时检查实际配方与可达性图的输入。
- 玩家背包中的满流体单元可以同时出现在实体物品和虚拟流体快照里。需要保留实体单元时，应从可自由使用的流体数量中扣除对应体积。
- Forge 监听器由 [ClientEventRegistrar](src/main/java/com/gtnhrts/client/lifecycle/ClientEventRegistrar.java) 发现。Mixin、NEI 和可选模组还有配置文件或反射入口。删除看似没有直接调用的方法前，检查这些入口。

## 发布版本

正式版使用三段版本号，如 `0.2.0`、`0.2.1`。在项目根目录运行 `.\package.ps1 -ReleaseVersion 0.2.0`，成功后核对 [VERSION](VERSION) 和脚本输出的 JAR。每个新版本的说明放在 `docs/releases/<标签>.md`，比较范围从上一个公开标签开始。

推送 `v0.2.0` 标签后，[发布流程](.github/workflows/release.yml)读取[该标签的更新说明](docs/releases/v0.2.0.md)，按标签中的版本编译并校验 JAR 内的 `mcmod.info`。本地测试包运行 [package.ps1](package.ps1) 时省略版本参数，脚本自动递增第四段。

## 种子反推的扫描记录

主世界可从 GT 小矿开始。以本机当前 GT 世界生成器的注册顺序、高度和数量重放散布，先核对原点批次覆盖的 X/Z 8～23，优先核对两个相邻批次。一个相邻批次加一处天然石油喷口，或至少四处独立喷口，也能核验原点给出的候选。完整世界种子另用分散在至少六个区块的 GT 岩体核验，也可在原版地形下用群系核验。样本不足或结果不唯一时保留结构扫描。已有矿脉记录与候选冲突时不自动应用。改过地表的 RWG2 仍能用地下岩体，改过小矿或岩体规则的服务器需要另行验证。

[天然油池采样](src/main/java/com/gtnhrts/features/mining/seedcracker/OilSpringSurvey.java)只读主世界已加载区块，检查 BuildCraft 石油源、连续油柱和大型喷口的四股分流。边缘缺失时等邻区到达后补查。按[整合包生成规则](https://github.com/GTNewHorizons/NewHorizonsCoreMod/blob/2.9.106/src/main/java/com/dreammaster/modfixes/oilgen/OilGeneratorFix.java#L125-L175)识别独立喷口。[候选核验](src/main/java/com/gtnhrts/features/mining/seedcracker/OilSpringEvidence.java)检查可能的起点、喷口位置与大小，在结构候选截断前执行。未发现石油不算反证。每五份独立证据允许一处喷口不吻合，四处喷口有一处变化时可用一批匹配的邻区小矿补验。若所有候选都不符合油池记录，保留原有独立证据的结果。油池不能区分高 16 位，也不读取地下油田预测。

联机时优先使用服务器列表地址。直连缺少列表信息时使用本次连接的远端地址，不解析域名。默认端口省略与显式写出时共用记录，同时兼容旧键。地址暂不可用时不写入公共的 unknown 档案。

扫描器按单人存档文件夹或服务器地址、维度分别写入 `config/gtnhrts/seed-scans/<世界标识>_d<维度>.json`。每 200 个客户端 tick 检查一次变更，手动扫描后安排保存，开始反推、切换维度和断线时立即保存。再次进入会恢复原点附近的小矿、地下岩石、天然石油喷口、结构、手动标记、精确陨石坐标、矿点、群系、地形证据、地牢和附魔台。雷达另保留最多 8,192 个区块的群系与地表高度，和种子核验样本分开。已扫描区块计数按坐标去重，重新加载的区块仍可刷新。旧扫描文件可继续读取，缺失的雷达数据需要重新扫描。

手填并应用的种子和自动核验通过的结果写入 `config/gtnhrts/oresim_seeds.properties`。自动得到的 S48 单独标记，重新载入后要用当前维度的矿点再次核验。若证据不足，暂停预测。候选不唯一、仅供复核或无法识别当前存档时，不自动保存新种子。

实机复核时，在允许测试的世界按 **O → 种子反推**，关闭自动扫描，手动扫描并记下区块数、矿点和附近雷达信息。应用已知种子后退出重进，核对原维度数据恢复。切到另一维度后核对扫描记录独立，再切回原维度。仅有 S48 时油田预测应保持关闭。另在测试采区用未加范围改造的匠魂大锤挖矿，确认人物先潜行、仅采目标格，工具失效时停止。相关回归见 `MiningSeedTest`、`NaturalRecoveryTest`、`SurveyServerTest`、`SeedScanStoreTest`、`MiningHammerInputTest` 和 `BuildingAuditTest`。

同一地址的服务器重开地图后，请用种子反推页的“清除本维度样本”清理旧观测。自动扫描打开时会重新采集附近区块。“删除本维度保存的种子”只删除种子。扫描文件包含坐标，分享前请确认可公开范围。

核验失败时，查看“已扫矿点”和 `logs/fml-client-latest.log` 中的 `SeedCracker vein check failed`。标记只针对一个被拒绝的候选，不能据此断定观测错误。预测无矿、矿种不符、高度不符分别对应生成概率、矿池抽取和矿层覆盖检查。多次放矿后才达到共识的候选只供人工复核，要求所有结构一致、至少 12 个可核对高度的矿点、吻合率至少 70% 且候选唯一。

## 在本机验证

仓库的 Gradle 守护进程使用 [Java 25](gradle/gradle-daemon-jvm.properties)，项目的 [编译工具链](gradle.properties) 和 [测试进程](addon.gradle) 使用 Java 17。首次运行需要下载构建插件、Minecraft 和模组依赖。

在 Windows 上，只要系统代码页能表示完整路径，项目和 Gradle 缓存就可以放在含中文和空格的目录。Java 17 启动器按系统代码页读取测试进程的参数文件，Gradle 守护进程通过 `-Dfile.encoding=COMPAT` 使用相同编码。[编译和资源处理](build.gradle.kts) 仍明确使用 UTF-8。无需复制类路径或设置全局环境变量。在 Windows PowerShell 5.1 中检查源码或文档时，用 `Get-Content -LiteralPath '文件路径' -Encoding UTF8`，避免把文件内容误读为本地编码。

同一份源码上同时运行多个 Gradle 进程时，为每个并行构建分别指定输出目录（`layout.buildDirectory`）、独立的项目缓存（`--project-cache-dir`）和客户端工作目录。只换输出目录，另一进程仍可能根据同一份任务历史清理正在使用的类文件。依赖缓存可以共用。没有隔离这些目录时，等一个构建结束后再启动下一个。

普通单测放在 [src/test/java](src/test/java)。直接使用 Minecraft 物品栈、NBT 的兼容性测试放在 [src/minecraftTest/java](src/minecraftTest/java)。Gradle 的 `test` 任务会运行这两组测试，无需启动游戏。

在 Windows 项目根目录运行以下命令。Linux 和 macOS 可将 `.\gradlew.bat` 换成 `./gradlew`。

```powershell
.\gradlew.bat test --tests '*ShortagePlanningTest' --tests '*RawMaterialTracingTest'
.\gradlew.bat test --tests '*StagePlanningTest' --tests '*JobReservationsTest' --tests '*FluidContainersTest'
.\gradlew.bat test build --no-daemon
```

测试报告位于 `build/reports/tests/test/index.html`。对比重构前后结果时，用相同运行环境，按测试类、方法和失败原因逐项核对。配置与本地化检查见 [CI 工作流](.github/workflows/ci.yml)。

涉及游戏内交互时，建议在测试存档中分别试一下固定 NEI 配方、两台机器并行收料、箱子和无线 AE2 取料、背包接近满载时排液，以及暂停后继续执行。无头测试不能覆盖这些交互的全部细节。

构建产物在 `build/libs/`。本地版本默认读取 [VERSION](VERSION)。

## 代码目录

```text
gtnhrts/
├── src/main/java/com/gtnhrts/       # 模组入口、代理和全局配置
│   ├── client/                     # 快捷键、输入保护、事件注册和数据预热
│   ├── world/                      # 通用坐标、机器识别、工作站和仓储
│   ├── navigation/                 # 寻路目标、路径计算、移动控制和路线绘制
│   ├── production/                 # recipe 规划配方，execution 执行任务，lines 管理产线
│   ├── building/                   # topdown 俯视建造，projection 投影和拆除
│   ├── features/                   # mining 矿脉和挖矿，crops 作物，bees 蜜蜂，thaumcraft 神秘时代
│   ├── ui/                         # 指挥界面、叠加提示、主题和动画
│   ├── api/ui/                     # 界面调用各项功能的公开接口
│   ├── ai/                         # 指挥官和本地工具接口
│   ├── compat/                     # 外部模组适配和可选注入加载器
│   ├── mixin/                      # early 启动时注入，late 按模组加载情况注入
│   ├── network/                    # 网络接口
│   └── dev/                        # 开发调试和实机测试
├── src/uiCore/java/com/gtnhrts/ui/core/  # 通用界面基础能力
├── src/uiKit/java/com/gtnhrts/ui/kit/    # 可复用界面组件和布局
├── src/main/resources/              # Mixin 配置、mcmod.info、zh_CN / en_US 本地化文件
├── src/test/java/com/gtnhrts/       # 无头 JUnit 5 回归测试套件
├── src/minecraftTest/java/com/gtnhrts/ # 用到游戏类的兼容性测试
├── ui-template/                     # UI 设计稿原型与样式参考
└── UI_API_REFERENCE.md              # 界面与本地 HTTP 接口参考
```

从具体功能找代码，可以从这些入口读起。下表中的包都位于 `src/main/java/com/gtnhrts/`。

| 想看什么 | 从哪里开始 |
| --- | --- |
| 游戏启动和事件监听 | 从 [ClientProxy](src/main/java/com/gtnhrts/ClientProxy.java) 进入 [ClientEventRegistrar](src/main/java/com/gtnhrts/client/lifecycle/ClientEventRegistrar.java)。俯视建造由 [BuildingModule](src/main/java/com/gtnhrts/building/topdown/BuildingModule.java) 单独初始化。两个入口共用 Forge 的 `ASMDataTable`，分开注册各自的 `@SubscribeEvent` 监听器。 |
| 点击坐标后发生了什么 | [WorldNavUiApi](src/main/java/com/gtnhrts/api/ui/WorldNavUiApi.java) 和 [AiToolExecutor](src/main/java/com/gtnhrts/ai/AiToolExecutor.java) 都调用 `TaskManager.walkTo`。半径为零时走到目标格，有半径时到附近即可。 |
| 玩家如何找路、沿路移动 | [NavigationEngine](src/main/java/com/gtnhrts/navigation/NavigationEngine.java) 是入口，[AStarPathFinder](src/main/java/com/gtnhrts/navigation/pathing/AStarPathFinder.java) 算路，[PathExecutor](src/main/java/com/gtnhrts/navigation/pathing/PathExecutor.java) 执行每一步。 |
| 地上的蓝色引路线 | [PathRenderer](src/main/java/com/gtnhrts/navigation/render/PathRenderer.java) 读取当前路线和执行进度，[GuideRibbon](src/main/java/com/gtnhrts/navigation/render/GuideRibbon.java) 负责圆角、线宽、颜色和流光。 |
| 仓储取料 | [ChestIndexAction](src/main/java/com/gtnhrts/production/execution/actions/ChestIndexAction.java) 负责巡查，[DirectFetchAction](src/main/java/com/gtnhrts/production/execution/actions/DirectFetchAction.java) 负责跨仓续取，[StorageFetchAction](src/main/java/com/gtnhrts/production/execution/actions/StorageFetchAction.java) 核对单个来源的转移。 |
| 生产计划和任务调度 | [跟一笔订单](#跟一笔订单) 介绍各模块和测试入口。[ProductionPlanner](src/main/java/com/gtnhrts/production/recipe/ProductionPlanner.java) 规划生产，[TaskManager](src/main/java/com/gtnhrts/production/execution/TaskManager.java) 管理执行。 |
| 矿脉预测 | [features/mining](src/main/java/com/gtnhrts/features/mining) 包含预测逻辑，从 `MiningManager` 开始读。 |
| 蜜蜂、作物、神秘时代和匠魂 | [features](src/main/java/com/gtnhrts/features) 按玩法拆为 `bees`、`crops`、`thaumcraft`，[compat/tinkers](src/main/java/com/gtnhrts/compat/tinkers) 对接匠魂。 |
| 指挥界面 | [ui/screen](src/main/java/com/gtnhrts/ui/screen) 负责页面和交互，规划树布局在 [ui/planner](src/main/java/com/gtnhrts/ui/planner)。 |
