# P030 · 物品/流体身份、NBT 规范化与显示

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P030 · 物品/流体身份、NBT 规范化与显示 |
| 模块 / 源集 | `automation`：`rtsAutoCore`（`autocore.item`，纯 Java）+ `rtsAutomation`（`automation.item`，MC 适配）；测试 `rtsPureTest` + `r2Test`（`src/minecraftTest/java` 真实 ItemStack/NBT） |
| 重要度 / 波次 / 并行组 | P0 / W2 / W2-A |
| 顺序 / 前置 | 顺序 30；前置 P004（`api.resource`）、P029（观察/tick/诊断接缝）；契约 C02 §2–§4/§6/§8、C03 §2、`04 K6` |
| 后继影响 | P031（快照 key 校验）、P032/P033/P034/P038/P050/P054/P076/P079/P096/P117/P121/P125；本包不写这些包 |
| 写集 | 新增 `autocore/item/**`、`automation/item/**`、`rtsPureTest/.../autocore/item/**`、`minecraftTest/.../automation/item/**`、`rtslang/{en_US,zh_CN}/automation.item.lang`；修改：无 |
| 完成后仓库状态 | exact `ItemKey`/`FluidKey` 构造与校验、NBT 规范文本、exact/recipe/ore 匹配策略、显示回退安全可测；显示名不参与身份；双视图/mB 仍归 P038 |
| 契约引用 | C02 §2（`ItemKey`/`FluidKey`/`MatchMode`）、§3（exact/recipe/ore）、§4 不变量、§6 边界 15/16 相关、`RTS-RES-003/004/015`；C03 §2；C07 §4 M7/`RTS-MOD-011`；`04` K1/K2/K3/K6/K9 |
## 1. 四层边界
- **做什么**：在 `autocore.item` 实现纯 NBT 值树与规范化（排序键、统一数值类型、保留列表顺序）、规范文本、`ItemKey`/`FluidKey` 构造与校验、`canonical` 参考编码、显式等价表驱动的 exact/recipe/ore 匹配、显示回退记录；在 `automation.item` 用真实 `ItemStack`/`NBTTagCompound`/`FluidStack`/`OreDictionary` 只读适配；提供 `automation.item.lang` 回退文案。
- **不做什么**：不计算 mB、不做物品/流体双视图、整桶、部分装液、容器实体（P038）；不做配方/矿石替代规划与等价表构建（P050/P057，仅消费注入的显式等价）；不做转移/预留/库存（P017/P032/P034）；不读容器/背包；不写/改 `ItemStack`/NBT/矿辞；不实现搜索索引/拼音（P076）；不做 UI；不改 `rtsApi` 的 `ItemKey.canonical()` 实现；不把显示名/图标当身份；不写 `main`/旧代码/团队/服务端。
- **以什么形式**：`com.gtnhrts.rts.autocore.item` 为不可变纯 Java 值/无状态算法（零 MC/Forge/Gson/旧代码，`@AnyThread`）；`com.gtnhrts.rts.automation.item` 只做 MC 只读适配（`@MainThread`，不保留 MC 引用）；语言片段只含 `rts.automation.item.*` 键，双语言同键、UTF-8 无 BOM。
- **做到什么程度**：`compileRtsAutoCoreJava`/`compileRtsAutomationJava` 通过；纯测试覆盖规范化/规范格式/匹配/限制/幂等；MC 兼容测试用真实 `ItemStack`/`NBTTagCompound`/`FluidStack` 覆盖 key 与显示回退；P031/P032/P034 可只经本包构造/校验 key；`ItemKey.canonical()` 与规范编码不一致时 `CONTRACT-GAP(P030,C02/P004)`+`BLOCKED`，不私改 API；真实名称/本地化/矿辞为实机项，记“未实机”与步骤。
## 2. 上下文与接缝（只读）
- 只读：`02` §7/§14、`04` §3（K1–K3/K6/K9）、`09` ADR-07/08/17、`C02` §2–§4/§6/§8、`C03` §2、`C07` §4、`P004`、`P029`、`P010`、`P011`、`index/packages.csv` P030 行；不读旧代码/研究。
- **P004/C02**：`ItemKey`/`FluidKey`/`ResourceKey`/`MatchMode` 冻结；`ItemKey.of(itemId,meta,normalizedNbt)` 不做规范化（`normalizedNbt` 必须已是规范串）；C02 指定 `canonical` 编码由 P030 唯一实现，但方法体在 P004 的 API record 上：本包冻结规范编码并提供 `ResourceKeyCanonical` 参考实现与交叉校验测试；若 P004 落盘的 `canonical()` 与规范不一致，按 `04 §5.4` 报 `CONTRACT-GAP`/`BLOCKED`，不改 `rtsApi`、不另造第二套 canonical。
- **P029/P010/P011**：只共享主线程观察/诊断模式与 tick 注入；身份在读取 `ItemStack` 的同一 tick 生成，不跨 tick 拼接，不 import 世界查询内部类型；诊断经注入 `api.diag.DiagnosticSink`；文案键由 P011 加载 `automation.item.lang`；本包不写共享语言/日志/导出。
- **P038/P050/P031/P032/P034**：双视图/整桶/mB 归 P038，配方替代/矿石词典语义归 P050；本包只定义 `EquivalenceLookup` 与消费它的 `ItemMatchPolicy`，无等价表/读取失败=不等价（仅 exact），不按显示名/通配 meta/模糊匹配猜，执行取料只允许 `EXACT`；`P031` 用 `ResourceKeyValidator` 校验 provider 快照 key；`P032` 用 `ItemMatchPolicy` 做规划等价、执行前按 EXACT 重读；`P034` 用 `ForgeItemKeyReader`/`ForgeFluidKeyReader` 产 key；这些包不得直接用显示名或 raw NBT 字符串构造身份。
## 3. 精确写集
```text
src/rtsAutoCore/java/com/gtnhrts/rts/autocore/item/
  package-info.java  NbtKind.java  NbtNode.java  CanonicalNbt.java  NbtNormalizer.java  CanonicalNbtText.java
  ResourceKeyCanonical.java  ItemKeyFactory.java  FluidKeyFactory.java  ResourceKeyValidator.java
  ItemIdentityException.java  EquivalenceLookup.java  ItemMatchPolicy.java  MatchDecision.java
  ItemDisplay.java  FluidDisplay.java  ItemDisplayKeys.java
src/rtsAutomation/java/com/gtnhrts/rts/automation/item/
  package-info.java  ForgeNbtReader.java  ForgeItemKeyReader.java  ForgeFluidKeyReader.java
  ForgeOreNameSource.java  ForgeOreEquivalenceLookup.java  ItemDisplayReader.java  FluidDisplayReader.java
src/rtsPureTest/java/com/gtnhrts/rts/test/autocore/item/
  NbtNormalizerTest.java  CanonicalKeyFormatTest.java  ItemMatchPolicyTest.java  ItemDisplayFallbackTest.java
src/minecraftTest/java/com/gtnhrts/rts/automation/item/
  ForgeItemKeyTest.java  ForgeFluidKeyTest.java  ForgeOreEquivalenceTest.java  ForgeItemDisplayTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/automation.item.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/automation.item.lang
```
- 只新增上列文件；`autocore.item` 零 MC/Forge；`automation.item` 只读、不写数据/世界；语言片段只含 `rts.automation.item.*`。禁止修改：`build.gradle.kts`、`rtsApi/**`、P004/P029/P038/P050 文件、`automation.storage/**`、其它包语言、旧源码/旧测试、资源总表、`VERSION`、`package.ps1`、`.github/**`、`docs/r2` 其它文件。
## 4. 契约与类型（FQCN 前缀 `com.gtnhrts.rts.autocore.item`；MC 适配在 `...automation.item`）
| 类型 | 关键字段/方法 | 语义 |
|---|---|---|
| `NbtKind` / `NbtNode` | 枚举 `BYTE,SHORT,INT,LONG,FLOAT,DOUBLE,BYTE_ARRAY,INT_ARRAY,LONG_ARRAY,STRING,LIST,COMPOUND`；`NbtNode(kind, value)` 原始不可变输入 | 由 `ForgeNbtReader` 从真实 NBT 读入；不排序/不统一类型；非法结构抛 `IllegalArgumentException` |
| `CanonicalNbt` | 不可变规范值：整数 `long`、浮点 `double`、字符串原文、数值数组 `long[]` 副本、列表 `List.copyOf`、compound 按 `String#compareTo` 排序的不可变映射；`EMPTY` | 构造即校验；`-0.0`→`0.0`，NaN/±Inf 用稳定文本 `NaN/Infinity/-Infinity`；空 compound 规范为空 |
| `NbtNormalizer` | `CanonicalNbt normalize(NbtNode raw)`；限制 `maxDepth=32, maxNodes=8192, maxChars=131072` | 键排序、标量数值统一（整→`long`、浮→`double`）、数值数组统一 `long[]`、列表保序保长、混合/嵌套列表逐元素规范；超限/不支持 tag 抛 `ItemIdentityException(RTS-RES-015)`，不截断、不出半成品 |
| `CanonicalNbtText` | `String write(CanonicalNbt)`；`CanonicalNbt read(String)` | 冻结文本：`L<long>;`、`D<double>;`、`S<len>:<utf16>`、`A<count>:<L..>;`、`X<count>:[..]`、`C<count>:{<keyLen>:<key><value>..}`；`read` 仅接受规范输出（round-trip 相等），否则 `RTS-RES-015` |
| `ResourceKeyCanonical` | `String canonical(ItemKey)`、`canonical(FluidKey)`、`canonical(ResourceKey)` | 冻结编码：`i:<len>:<itemId>:<meta>:<len>:<normalizedNbt>`；`f:<len>:<fluidName>:<len>:<normalizedNbt>`；长度按 UTF-16 字符计；无歧义、可作 Map/持久键；与 P004 `canonical()` 交叉校验 |
| `ItemKeyFactory` / `FluidKeyFactory` | `ItemKey item(String itemId,int meta,NbtNode/CanonicalNbt)`；`FluidKey fluid(String fluidName,NbtNode/CanonicalNbt)` | 校验 `itemId` 匹配 `[a-z0-9_.-]+:[a-z0-9_./-]+`、`meta∈[0,32767]`、`fluidName` 匹配 `[a-z0-9_.-]+(:[a-z0-9_./-]+)?`；无 NBT/空 compound→`normalizedNbt=""`；非法 id→`RTS-RES-003`，NBT 非法/超限→`RTS-RES-015`；返回 `ItemKey.of`/`FluidKey.of` |
| `ResourceKeyValidator` | `Optional<String> problem(ResourceKey)`、`void requireValid(ResourceKey)` | 校验 kind/unit、id/meta 模式、`normalizedNbt` 能经 `CanonicalNbtText.read` 且 round-trip 相等；问题码 `unknown-item-id/bad-meta/non-canonical-nbt/unit-mismatch`；供 P031/P017 拒绝非法 key |
| `EquivalenceLookup` / `MatchDecision` / `ItemMatchPolicy` | `Set<String> oreNames(ItemKey)`、`Set<String> recipeGroups(ItemKey)`；`MatchDecision(boolean matched, String basis, boolean evidenceMissing)`；`executionAllowed(MatchMode)`；`exact(a,b)`；`match(query,candidate,mode,lookup)` | `EXACT`=key 相等（record equals，即 `itemId+meta+normalizedNbt`）；`RECIPE`=exact 或共享 ore/recipe group；`ORE`=共享 ore 名；仅显式等价，lookup 缺/异常→不匹配+`evidenceMissing` 并记诊断；**从不读显示名**；`executionAllowed` 仅 `EXACT`，执行方用 `RECIPE/ORE` 报 `RTS-RES-004` |
| `ItemDisplay` / `FluidDisplay` / `ItemDisplayKeys` / `ItemDisplayReader` / `FluidDisplayReader` | `ItemDisplay(itemId,meta,displayName,plainName,iconKey,modId,customName,reliable,messageKey)`；`FluidDisplay(fluidName,displayName,plainName,iconKey,reliable,messageKey)`；常量 `rts.automation.item.display.{unknown-item,unknown-fluid,fallback,icon-fallback}`；读取 `@MainThread` | 仅展示：`iconKey=itemId+":"+meta`（非贴图/显示名），`plainName` 去 `§` 格式码，`reliable=false`=回退；显示文本不进入 key/Map/持久身份；读取回退链：真实显示名→注册名/id，`getDisplayName` 抛 `Throwable`→回退+`reliable=false`+1 条 `RTS-MOD-011`；未知→`RTS-RES-003`；按实例有界去重、不用静态缓存、不改身份 |
| `ForgeNbtReader` / `ForgeItemKeyReader` / `ForgeFluidKeyReader` / `ForgeOreNameSource` / `ForgeOreEquivalenceLookup` | `NbtNode read(NBTTagCompound)`；`Optional<ItemKey> keyOf(ItemStack)`；`Optional<FluidKey> keyOf(FluidStack)`；注入 `OreNameSource` 读取 `OreDictionary` 的 `EquivalenceLookup` 实现 | 全部 `@MainThread` 只读；栈空/空气→empty（不是 key）；注册名缺失/流体名为空→empty+`RTS-RES-003`；NBT 异常/超限→empty+`RTS-RES-015`；忽略 stackSize/amount；不读显示名、不写栈/NBT；矿辞只读、返回不可变集合，不注册/不改矿辞，异常/未初始化→空集+`RTS-RES-003`（`area=ore`）；`recipeGroups` 为空（由 P050 等价实现补） |
## 5. 实现规格
- **状态**：无持久/会话状态；规范化器、文本编解码、key 工厂、校验器、匹配策略无状态；`Forge*Reader`/显示读取器只持有有界诊断去重集合（实例级，不跨会话）；等价表由调用方每次传入不可变快照；不缓存 key/显示/矿辞；不写任何数据/配置/语言文件。
- **输入/输出**：输入=`NbtNode`/`CanonicalNbt`/真实 NBT、`ItemStack`、`FluidStack`、`MatchMode`、`EquivalenceLookup`；输出=`CanonicalNbt`/规范文本/`ItemKey`/`FluidKey`/`MatchDecision`/`ItemDisplay`/`FluidDisplay`；纯模块无副作用，适配层只读+诊断；入参（栈/NBT/集合）不得被修改；空输入/未知→显式 `Optional.empty` 或 `ItemIdentityException`，不填默认 key。
- **错误**：不新增契约错误码；`ItemIdentityException` 仅携带 `RTS-RES-003`（未知 id/不支持）、`RTS-RES-015`（NBT 非法/超限/非规范），字段 `reason`（`unknown-item-id|bad-meta|unknown-fluid|unsupported-nbt-tag|too-deep|too-many-nodes|too-long|non-canonical-nbt`）；`RTS-RES-004` 由 P017/P032 在执行取料遇 `RECIPE/ORE` 时报告，本包只提供 `executionAllowed` 判定；显示回退用 `RTS-MOD-011`、未知显示对象用 `RTS-RES-003`；诊断带 `itemId/fluidName?/reason/limit`（显示字段不含 NBT 内容/玩家数据）；异常文本不进玩家文案。
- **线程/幂等/性能**：`NbtNormalizer`/`CanonicalNbtText`/`CanonicalNbt`/`ResourceKeyCanonical`/`ItemKeyFactory`/`FluidKeyFactory`/`ResourceKeyValidator`/`ItemMatchPolicy` 为 `@AnyThread`（只处理不可变值，无共享可变状态）；`ForgeNbtReader`/`Forge*KeyReader`/`ForgeOreNameSource`/`ForgeOreEquivalenceLookup`/`ItemDisplayReader`/`FluidDisplayReader` 为 `@MainThread`，只读 MC 对象、不保留 `ItemStack`/`NBTTagCompound`/`FluidStack` 引用；不建线程/定时器、不 sleep、不后台读 MC。`normalize` 对同一 raw 结果确定且幂等；`write/read` round-trip 稳定；同一 `(itemId,meta,rawNbt)` 任意顺序输入得到同一 `normalizedNbt`/`ItemKey`；显示名可随语言/资源变化但永不改变 key；匹配对称；不使用 `NBTTagCompound.toString()/hashCode()` 或显示名做键；复杂度 O(nodes + 各 compound 键排序)，热路径不读语言/显示/矿辞；限制在规范化前检查，防深度递归/超大字符串。
## 6. 边界条件表（8 条）
| # | 输入/触发 | 期望行为 | 测试 |
|---:|---|---|---|
| 1 | 同物品：compound 键序不同、byte/short/int/long 同值、float/double 同值、byte[]/int[]/long[] 同值 | 归一后 `normalizedNbt`/`ItemKey` 相同，`exact` 为真；不依赖原 NBT 顺序/宽度 | `NbtNormalizerTest`、`CanonicalKeyFormatTest` |
| 2 | 列表顺序不同 `[1,2]` vs `[2,1]`；重复元素 | 列表不排序，键不同；`[1,2]` 与 `[1,2]` 相同；长度保留 | `NbtNormalizerTest` |
| 4 | 仅显示名不同/切换语言/两物品同名 | 不同 NBT 的显示名产生不同 key（exact）；仅语言变化不改 key；不同物品同名永不互相匹配；未知物品不按名称回退 | `ForgeItemKeyTest`、`ItemDisplayFallbackTest` |
| 5 | NBT 超深度/节点/长度、未知 tag、非法结构 | `RTS-RES-015`；reader 返回 empty+1 条诊断；不截断/不产半 key/不静默丢 tag | `NbtNormalizerTest`、`ForgeItemKeyTest` |
| 8 | P004 `canonical()` 与 `ResourceKeyCanonical` 输出不一致 | 交叉校验测试失败；报 `CONTRACT-GAP(P030,C02/P004)`+`BLOCKED`；不修改 `rtsApi`、不定义第二套 canonical | `CanonicalKeyFormatTest` |
| 9 | exact 与 recipe/ore：不同 meta 但同 ore；无等价表/表抛异常；执行方要求 RECIPE | exact 仅 key 相等；ORE/RECIPE 仅在显式等价命中时为真；等价缺失→false+`evidenceMissing`，不回退显示名；`executionAllowed(RECIPE/ORE)=false`，执行方报 `RTS-RES-004` | `ItemMatchPolicyTest`、`ForgeOreEquivalenceTest` |
| 10 | 显示名读取抛异常/缺语言/无图标/空显示名 | 回退到注册名/id；`reliable=false`+`RTS-MOD-011` 1 条（冷却去重）；`iconKey` 仍为 `itemId:meta`；身份不变、不崩 UI 读取 | `ForgeItemDisplayTest`、`ItemDisplayFallbackTest` |
| 11 | 流体 NBT 键序/数值类型不同、不同 amount/容器、未知流体；重复规范化 | 同流体+NBT 归一键相同；amount/容器不参与 `FluidKey`；未知流体 empty+`RTS-RES-003`；normalize 幂等、输入 NBT/栈不变、纯调用可并发只读 | `ForgeFluidKeyTest`、`NbtNormalizerTest` |
## 7. 施工步骤
1. 核对 P004 落盘 `api.resource`、C02 §2、`ItemKey.canonical()` 实际实现与 `P029`/`P010` 接缝；确认规范编码与 P004 一致，否则停在本步报 `CONTRACT-GAP`。
2. 写 `autocore.item`：`NbtKind`/`NbtNode`/`CanonicalNbt`→`NbtNormalizer`→`CanonicalNbtText`→`ResourceKeyCanonical`/工厂/校验器→`EquivalenceLookup`/`ItemMatchPolicy`→`ItemDisplay`/`FluidDisplay`/`ItemDisplayKeys`/`ItemIdentityException`。
3. 写 `automation.item`：`ForgeNbtReader`→`ForgeItemKeyReader`/`ForgeFluidKeyReader`→`ForgeOreNameSource`/`ForgeOreEquivalenceLookup`→`ItemDisplayReader`/`FluidDisplayReader`；全部只读、主线程、异常转诊断。
4. 写双语言片段 `automation.item.lang` 与 4 个纯测试、4 个 MC 兼容测试；真实 `ItemStack`/NBT 不得用假对象替代；覆盖 §6 全表与输入不变/幂等。跑 §8 命令与静态检查；若 `ForgeOreNameSource` 真实 `OreDictionary` 无头不可用，用注入 fake 测逻辑并在 PR 标“矿辞实机未做”，不得跳过断言；记录输出、提交 PR，缺口/冲突写回执。
## 8. 验证命令（可复制）
> 在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档）；CI 用 ASCII 路径。
```powershell
.\gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.item.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.item.*" --console=plain
.\gradlew.bat r2Check --console=plain
Select-String -Path (Get-ChildItem src\rtsAutoCore\java\com\gtnhrts\rts\autocore\item -Filter *.java) -Pattern "net\.minecraft|cpw\.mods|net\.minecraftforge|org\.lwjgl|com\.gtnhrts\.(?!rts)|JsonParser\.parse(String|Reader)"
```
期望：均 `BUILD SUCCESSFUL`；纯测试 4 类 + MC 兼容 4 类全通过、0 failed；最后一条无匹配（纯模块零 MC/旧代码/Gson 新 API）。**实机：未做**；无头 `r2Test` 只加载 MC 类、不启动客户端；真实物品/流体名称、本地化回退、矿辞等价与 NJ 图标由 P050/P076/P111 实机串联（在 GTNH 实例中用改名物品、不同 NBT 变体、矿辞等价物、流体单元/细胞核对 key 与显示；记录实例/版本/存档/结果/日志到 PR）。若 `r2Test` 无法在无头构造真实 `ItemStack`（注册未初始化），按 `04 §5.4` 报 `BLOCKED` 并给最小复现，不以假 stack 冒充真实类型测试。
## 9. GitHub 交付
- 分支 `pkg/P030-item-identity`（从含 P004/P029 的 `rewrite-v2` 拉出，只含 §3 写集）；提交 `feat(r2-item): add canonical item/fluid identity, NBT normalization and safe display`、`test(r2-item): cover key order, type widening, equivalence and display fallback`；不合并、不 force push。PR 标题 `[P030] 物品/流体身份、NBT 规范化与显示`；标签 `r2` `wave-2` `priority-p0` `module-automation`；里程碑 `R2 W2`。
- 正文按 `04` §5.2：写集；canonical/规范化/文本格式冻结规则；与 P004 canonical 的交叉校验结果、与 P029/P038/P050/P031 接缝；真实 ItemStack/NBT 测试清单；命令输出；实机未做+步骤；偏离/未解决。
## 10. 红线与回执
- 红线：只写 §3；不改 `rtsApi`/C02、不另造 canonical 或 key 别名；不以显示名/图标/未本地化名/`.toString()`/`hashCode()` 作身份；不丢 NBT tag、不截断超限 NBT、不把空/未知当某默认物品；不在纯模块 import MC/Gson/旧代码；不实现 mB/双视图/配方/转移/预留；不写 `ItemStack`/NBT/矿辞/世界；不写 `main`/UI/团队/服务端；不写占位选择、不写工期。
- 回执（`04` §5.4）：`DONE/DONE_WITH_CAVEAT/BLOCKED`；实际新增文件；命令/通过数；实机未做+步骤；偏离/未解决；`CONTRACT-GAP`/`NEED_SHARED_CHANGE`：① P004 `ItemKey/FluidKey.canonical()` 与 `ResourceKeyCanonical` 不一致；② 无头 `r2Test` 不能构造真实 `ItemStack`；③ P011 未按 `automation.item.lang` 加载回退键。给后继：P031 用 `ResourceKeyValidator`；P032 用 `ItemMatchPolicy`（执行仅 EXACT）；P034 用 `ForgeItemKeyReader`/`ForgeFluidKeyReader`；P038 用 `FluidKey` 做双视图但不在本包算 mB；P050 实现 `EquivalenceLookup` 的 recipe/ore 数据源。
