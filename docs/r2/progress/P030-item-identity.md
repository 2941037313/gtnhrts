# P030 · 物品/流体身份、NBT 规范化与显示 — 交接

- 状态：**DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS · 已合入本地 `rewrite-v2` @ `d08c112`**（最终 clean 分支 `pkg/P030-item-identity @ fb63442`，提交 `6720a39`/`dd0150c`/`fb63442`；2026-12-24 22:30 总控复核合入；独立 ASCII 镜像实际重编 `compileRtsAutoCoreJava compileRtsAutomationJava` 成功、在含 P021/P023/P018 addendum/P016 ArchUnit 门禁最新主线运行 `r2Check --no-daemon` BUILD SUCCESSFUL 1m37s，**520 PASSED / 0 FAILED** = 纯测试491（既有469 + P030新增22：CanonicalKeyFormat6/NbtNormalizer7/ItemMatchPolicy5/ItemDisplayFallback4；115纯测试套件bad0）+ r2Test29。**按总控a120裁决保留 BLOCKED_MC_TEST_HARNESS**：4类真实MC ItemStack/FluidStack/OreDictionary兼容测试17项在无头JUnit因LaunchClassLoader/注册未初始化全部失败，已不提交红灯类，accepted分支无minecraftTest/src/test；本回执/整树520不包含P030 MC测试通过，MC运行时读真实NBT/注册名/本地化/图标/矿辞路径仅生产编译与pure逻辑验证，未实机，后续须LaunchClassLoader harness/实机补测追项）
- 分支/worktree：`pkg/P030-item-identity` @ `.agents/worktrees/P030-item-identity`；基线 `rewrite-v2@ed3bc35`（含 P004/P010/P016/P023/P029；最新文档90446b3仅进度）；执行者桃酥。
- 提交：`6720a39 feat(r2-item): add canonical item/fluid identity, NBT normalization and safe display`（25生产Java+2lang）、`dd0150c test(r2-item): cover key order, type widening, equivalence and display fallback`（4纯测类）；docs另提交。
- **accepted写集**：`rtsAutoCore/.../autocore/item/**` **17** 文件；`rtsAutomation/.../automation/item/**` **8** 文件（package-info、ForgeNbtReader、ForgeItemKeyReader、ForgeFluidKeyReader、ForgeOreNameSource、ForgeOreEquivalenceLookup、ItemDisplayReader、FluidDisplayReader）；`rtsPureTest/.../test/autocore/item/**` **4** 类；`rtslang/{en_US,zh_CN}/automation.item.lang`。**未提交任何 minecraftTest/src/test 红灯类**，临时4类已从worktree/TEMP删除；分支clean；无其它既有文件/构建/API/版本/CI修改。

## 交付内容与冻结格式

- **NBT模型**：`NbtKind`12原始tag；`NbtNode(kind,value)`原始不可变record，严格包装类型Byte/Short/Integer/Long/Float/Double/byte[]/int[]/long[]/String/List<NbtNode>/Map<String,NbtNode>，数组/列表/Map防御复制，错类型/null/错成员IAE。`CanonicalNbt` final不可变规范值：整数统一LONG/long、浮点统一DOUBLE/double、数值数组统一LONG_ARRAY/long[]副本、字符串原文、列表List.copyOf保序、compound按String.compareTo排序不可变Map，`EMPTY`空compound；-0.0→0.0，NaN/Infinity规范稳定；内容equals/hashCode。工厂 `ofLong/ofDouble/ofString/ofLongArray/ofList/ofCompound`；数组getter返副本。
- **NbtNormalizer**：无状态；null raw→EMPTY；根depth=1，`maxDepth=32,maxNodes=8192,maxChars=131072`，递归/构造前检查；chars=string值长度+compound键UTF16 chars（不含数值文本）；整数拓宽、byte[]/int[]/long[]逐元素保号转long[]、列表保序保长、混合/嵌套逐元素规范、compound排序；超限→`ItemIdentityException(RTS-RES-015, too-deep|too-many-nodes|too-long, limit)`，不支持tag→unsupported-nbt-tag；不截断/不返回半成品。
- **CanonicalNbtText**：write冻结单行：`L<long>;`、`D<double>;`（Double.toString；NaN/Infinity/-Infinity；-0.0→0.0）、`S<utf16len>:<raw>`、`A<count>:<L..>;`（每元素L..;后总终止;，例`A2:L1;L-2;;`）、`X<count>:[<元素文本>..]`、`C<count>:{<keyLen>:<key><value>..}`（非空排序键）；`EMPTY`→`""`；`read("")=EMPTY`，null/超限/任何非严格规范→015 non-canonical-nbt；读后write(parsed).equals(input)才接受，round-trip稳定；不接受C0:{}、+1、前导0、非规范浮点/排序/重复键/尾随。
- **canonical/工厂/校验**：`ResourceKeyCanonical`独立实现 `i:<itemId.length>:<itemId>:<meta>:<nbt.length>:<nbt>` 与 `f:<fluidName.length>:<fluidName>:<nbt.length>:<nbt>`（UTF16长度），与P004 `ItemKey.canonical()`/`FluidKey.canonical()`实测逐字一致，无CONTRACT-GAP。`ItemKeyFactory.item`/`FluidKeyFactory.fluid` 对NbtNode/CanonicalNbt重载（static且public默认构造，可经实例调用）；itemId `[a-z0-9_.-]+:[a-z0-9_./-]+`、meta0..32767、fluid `[a-z0-9_.-]+(:[a-z0-9_./-]+)?`；非法id→003 unknown-item-id、meta→003 bad-meta、fluid→003 unknown-fluid，NBT非法/超限→015；null/EMPTY NBT→normalizedNbt=""；返回P004 of值。`ResourceKeyValidator.problem/requireValid`校验kind/unit/id/meta/规范NBT round-trip；问题码unknown-item-id/bad-meta/unknown-fluid（表列外细化）/non-canonical-nbt/unit-mismatch；requireValid非规范→015、其它→003。
- **等价**：`EquivalenceLookup.oreNames/recipeGroups`只读；`MatchDecision(matched,basis,evidenceMissing)` basis稳定小写 exact/recipe/ore/none/evidence-missing，额外便捷`executionAllowed()`/`executionAllowed(Mode)`。`ItemMatchPolicy.executionAllowed(mode)`仅EXACT true；`exact` record相等；`match`：EXACT仅相等；RECIPE_EQUIVALENT先exact短路再显式recipe/ore交集；ORE_EQUIVALENT仅共享显式ore名；lookup null/返回null/含null/抛RuntimeException→matched=false+evidenceMissing=true；空集为有效显式证据(false)；不读显示名/不模糊/meta通配；对称。
- **展示**：`ItemDisplay(itemId,meta,displayName,plainName,iconKey,modId,customName:String,reliable,messageKey)`、`FluidDisplay(fluidName,displayName,plainName,iconKey,reliable,messageKey)`仅展示，不入key/Map/持久身份。`ItemDisplayKeys`=`rts.automation.item.display.{unknown-item,unknown-fluid,fallback,icon-fallback}`。`ItemDisplay.plain`仅去§+下一码格式对。iconKey固定 `itemId+":"+meta`（item）/fluidName（fluid）；显示名/语言变化不改ID/key。
- **automation只读适配（主线程、未建线程/未写回）**：`ForgeNbtReader`读真实NBTTagCompound全部MC1.7.10 tag(id1..11，无LongArray tag；EN D/未知→015 unsupported)，列表通过私有`NBTTagList.tagList`反射读副本；`ForgeItemKeyReader.keyOf` null/空→empty，`Item.itemRegistry.getNameForObject`注册名，忽略stackSize/显示名，真实NBT规范构造key；`ForgeFluidKeyReader.keyOf` null/fluidnull→empty，fluid.getName，忽略amount/容器，FluidStack.tag规范；失败→empty+DiagnosticSink事件(RTS-RES-003/015，fields item_id/fluid_name?/reason/limit，无raw NBT/异常文本)，不修改/保留MC引用。`ForgeOreNameSource`函数式接口默认`oreDictionary()`只读`OreDictionary.getOreIDs/getOreName`不可变集；`ForgeOreEquivalenceLookup`由ItemKey取注册Item构建临时只读ItemStack调source，recipeGroups恒空；source null/异常/缺注册名→空集+003 fields area=ore/item_id/reason。`ItemDisplayReader/FluidDisplayReader`实例级≤256诊断去重，无静态缓存；正常getDisplayName/getLocalizedName（去§ plainName）→reliable=true,messageKey=""；Throwable/空/去格式空→注册id/name回退reliable=false+fallback key+RTS-MOD-011；未知未注册/null→unknown记录+unknown-item/fluid key+reliable=false+RTS-RES-003（null无额外诊断）；不回显异常/NBT。返回非Optional展示record。
- **语言**：automation.item.lang en/zh各4键（display.unknown-item/unknown-fluid/fallback/icon-fallback），UTF-8无BOM同键集，仅rts.automation.item.*。

## 验证证据（TEMP ASCII镜像，无头）

| 验证 | 命令 | 结果 |
|---|---|---|
| 生产编译最终 | `gradlew.bat compileRtsAutoCoreJava compileRtsAutomationJava --no-daemon --console=plain` | **BUILD SUCCESSFUL**；首次两任务1m50s成功；最终autoCore小改后重编成功、automation UP-TO-DATE；无错误，真实Forge/MC类型API编译。 |
| P030定向纯测（最终） | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.autocore.item.*" --no-daemon --console=plain` | **BUILD SUCCESSFUL；4类22/22 PASSED，0 fail/error/skip**：NbtNormalizerTest7、CanonicalKeyFormatTest6、ItemMatchPolicyTest5、ItemDisplayFallbackTest4。最终整树再跑仍全过。 |
| 整树纯测+ArchUnit/语言（最终） | `gradlew.bat rtsPureTest --no-daemon --console=plain` | **BUILD SUCCESSFUL in 1m13s；111 XML suites / 469 tests / 0 failures / 0 errors / 0 skipped**（基线447+22）；P016 ArchUnit AutoCore闭包/六纯模块无环、语言配对/前缀/唯一全绿，新automation.item.lang4键实际检查。 |
| MC真实类型兼容测试（未采纳/未提交） | 曾临时写4个`src/minecraftTest/java/com/gtnhrts/rts/automation/item/`类跑 `gradlew.bat r2Test --tests "com.gtnhrts.rts.automation.item.*" --no-daemon --console=plain` | **r2Test FAILED：17 tests completed,17 failed/0 passed**，全部无头MC/Forge注册环境初始化失败（下节），非纯逻辑断言红、也不是绿；临时4类已从worktree和TEMP删除、未git add/未commit。accepted分支不执行本包MC测试；accepted分支未重跑全量r2Test/r2Check（仅上述红灯定向尝试），总控合入回归为准。 |
| 实机 | — | **未实机/未runClient**；真实注册名/本地化显示/名称变化/图标/矿辞初始化等价均未游戏验证。 |

## BLOCKED_MC_TEST_HARNESS — 原尝试4类与精确证据

按§3曾写真实类型测试（非假stack）：`ForgeItemKeyTest`4用例（真实new Item+`Item.itemRegistry.addObject(31830,"p030_test:probe",PROBE)`、真实ItemStack/NBTTagCompound、键序/宽度/meta/size/display/错误）；`ForgeFluidKeyTest`4（new Fluid+真实FluidStack(fluid,amount,tag)、规范/amount忽略/null/unknown/超限）；`ForgeOreEquivalenceTest`4（注册真实Item/Stack+注入fake ForgeOreNameSource、lookup/MatchPolicy对称/不可变/003/default OreDictionary只读）；`ForgeItemDisplayTest`5（真实ItemStack正常/custom、匿名Item子类覆盖getItemStackDisplayName抛异常/返回§空串、FluidStack匿名子类覆盖getLocalizedName抛、dedup/未知）。

**实际**：17/17 failed（4+4+4+5）。XML轨迹摘要：

```text
java.lang.ExceptionInInitializerError ... ForgeItemKeyTest.<clinit>(ForgeItemKeyTest.java:34) // Item.itemRegistry.addObject(...)
Caused by: java.lang.ClassCastException: class jdk.internal.loader.ClassLoaders$AppClassLoader
  cannot be cast to class net.minecraft.launchwrapper.LaunchClassLoader
  at cpw.mods.fml.common.ModClassLoader.<init>(ModClassLoader.java:46)
  at cpw.mods.fml.common.Loader.<init>(Loader.java:197)
  at cpw.mods.fml.common.Loader.instance(Loader.java:176)
  at cpw.mods.fml.common.registry.GameData.addPrefix(GameData.java:960)
  at cpw.mods.fml.common.registry.GameData.register(GameData.java:790)
  at cpw.mods.fml.common.registry.FMLControlledNamespacedRegistry.addObject(FMLControlledNamespacedRegistry.java:135)
```

- FluidRegistry相关：`java.lang.NoClassDefFoundError: Could not initialize class net.minecraftforge.fluids.FluidRegistry`（先前`ExceptionInInitializerError: java.lang.NullPointerException`）；依赖addObject的Item/Ore/Display测试类在`<clinit>`即ExceptionInInitializerError，后续`NoClassDefFoundError: Could not initialize class ...`。原因普通Gradle JUnit `AppClassLoader` 无 `net.minecraft.launchwrapper.LaunchClassLoader`/FML Loader/Forge bootstrap，不是生产编译失败或断言不通过。
- 真实依赖：`net.minecraft.item.Item/ItemStack`、`net.minecraft.nbt.NBTTagCompound/NBTTagList/NBTTag{Byte,Short,Int,Long,Float,Double,ByteArray,IntArray,String}`、`net.minecraftforge.fluids.Fluid/FluidStack/FluidRegistry`、`net.minecraftforge.oredict.OreDictionary`、`net.minecraft.util.RegistryNamespaced/FMLControlledNamespacedRegistry`、FML `Loader/GameData/ModClassLoader`。
- 最小复现：r2Test中执行 `net.minecraft.item.Item.itemRegistry.addObject(31830,"p030_test:probe",new net.minecraft.item.Item())` 即上述ClassCastException；`new net.minecraftforge.fluids.Fluid("probe")` 触发FluidRegistry ExceptionInInitializerError NPE。
- 追测：后续用带FML LaunchClassLoader/正常游戏bootstrap的实机或专用harness（P041/P049/P050/P111/P141等）补原4类真实类型断言，记录实例、注册名、NBT变体、名称/语言、矿辞结果；之前不把MC真实读路径写成已验证，Forge适配器仅编译确认。

## 偏离、未验证边界与给后继

1. **MC运行时读路径未验证**：ForgeNbtReader反射NBTTagList.tagList、NBTTagString.func_150285_a_、registry名称、显示/本地化/异常回退/OreDictionary真实调用仅编译；headless未跑通对象初始化，运行期行为需harness/实机追测。ForgeNbtReader不支持MC1.7.10不存在LongArray raw tag；纯模型支持raw LONG_ARRAY用于规范/纯测，MC读取实际存在的tag，END/未知报015不丢tag。
2. **图标路径未完整**：有`ICON_FALLBACK`常量/语言及固定iconKey(itemId:meta/fluidName)；reader未调用MC图标API检测无图标，不会自动切icon-fallback或单独因无图标reliable=false。属未验证MC视觉追测，不伪造图标可用。
3. **内部签名自定**：CanonicalNbt为final class+工厂；工厂/匹配/校验/canonical方法static且public默认构造可经实例调用；reader返回非Optional展示record，未知itemId/fluidName `"unknown"`、iconKey `unknown:<meta>`（null对象无额外诊断，未注册对象003一次）；customName为String空串；ForgeOreNameSource顶层函数式接口；ForgeOreEquivalenceLookup构造 `(DiagnosticSink)`/`(ForgeOreNameSource,DiagnosticSink)`；MatchDecision basis小写稳定值；Validator非法fluid细化`unknown-fluid`。
4. **纯匹配诊断**：ItemMatchPolicy无sink注入，lookup缺/异常→evidenceMissing=true不直接发事件；“记诊断”由ForgeOreEquivalenceLookup source/registry失败→RTS-RES-003实现；调用方可据MatchDecision诊断。P050补真实recipeGroups/ore表；执行仅EXACT，RECIPE/ORE由调用方报RTS-RES-004。
5. **规范化边界解释**：depth根计1；maxChars只累计string值+compound键，不含数值文本；负零折叠/NaN±Inf稳定；read(null)严格015；非法值类型/null集合成员用IAE/NPE，业务NBT失败用ItemIdentityException003/015带安全reason/limit。数组/compound分隔符见上，以write/read round-trip为准不手拼非规范。
6. **显示/Ore范围**：getDisplayName/getLocalizedName抛Throwable或空/去§空→注册id/name回退reliable=false+RTS-MOD-011每实例1条；异常消息/原始NBT/玩家名不进fields。headless正常显示未实跑，本地化缺失检测只空/异常，不解析资源内部；plain只去§格式对。Ore recipeGroups空（P050）；不注册/不改矿辞、不读容器/背包/世界。
7. **范围/证据**：P004 canonical交叉通过，不改API/不造第二canonical；最终只跑compile+整树纯111/469/0、专项22/0；accepted分支无P030 MC测试、未跑r2Check全量（红灯尝试已删，缺口留追测），总控合入回归。未正式打包/安装/版本变更、无实机。

## 回执

```text
P030回执（桃酥）— DONE_WITH_CAVEAT / BLOCKED_MC_TEST_HARNESS（总控a120 Option A）
- 写集accepted：autocore.item 17 java + automation.item 8 java + 4纯测试类 + automation.item.lang en/zh；提交6720a39（25生产+lang2）、dd0150c（4纯测）+docs；无红灯/src/test/minecraftTest提交、无其它修改
- 验证：compileRtsAutoCoreJava/compileRtsAutomationJava BUILD SUCCESSFUL；P030纯测22/22（NbtNormalizer7/CanonicalKeyFormat6/ItemMatchPolicy5/ItemDisplayFallback4）；整树rtsPureTest 111 suites/469 tests/0fail/error/skip含P016 arch/language；P004 canonical逐字一致；语言4键en=zh无BOM
- MC兼容：原4类17用例真实ItemStack/FluidStack/NBTTag/OreDictionary依赖尝试，r2Test FAILED 17/17因AppClassLoader→LaunchClassLoader ClassCastException(Item.itemRegistry.addObject→Loader/GameData)及FluidRegistry ExceptionInInitializerError/NPE；未跑通、未提交红灯文件已删，accepted分支只绿部分；实机未做；真实读NBT/显示名/图标/矿辞待LaunchClassLoader/实机harness追测
- 偏离/追测：MC运行路径未验证；icon-fallback常数/语言有但未自动检测无图标；内部签名/格式/诊断范围见§偏离1–6
- 给后继：P031用ResourceKeyValidator；P032用ItemMatchPolicy执行仅EXACT；P034用ForgeItemKeyReader/ForgeFluidKeyReader须先harness验证；P038 FluidKey不算mB；P050真实EquivalenceLookup；P141/实机补原4类真实类型与图标回退追测
```
