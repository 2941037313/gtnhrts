# P082 · 蓝图导入导出：NBT / Schematic / Litematic / Building Gadgets — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `2d8500b`**（最终clean分支 `pkg/P082-blueprint-formats @ d43b185`，已merge最新代码8627e34/docs882b288；提交 `dabcff8` feat / `44ebe03` test / `76d7889` docs / 5043289、d43b185 merges；2026-12-25 12:17 总控复核合入；最新ASCII镜像实际 `compileRtsArchitectJava r2Check --no-daemon` BUILD SUCCESSFUL 1m46s，**1083 PASSED/0 FAILED** = 纯测试723（既有，171套件bad0，P082无纯测）+ r2Test360（既有339+P08221：FormatRoundTrip5/FormatSafety6/Sponge3/Litematic4/BuildingGadgets3；全部bad0；P016 ArchUnit/语言/源规则全绿）；与年糕旧基线723+360=1083一致。diff28路径=architect.blueprint.format18生产+architect.format.lang en/zh各15键+src/test5类+fixture21+docs2（含旧README文字），仅本包无API/P079/P080/P083/build/旧源修改。实现：R2JsonFormat完整模型v1读写复用P079 Builder/Digest/Keys/Privacy/BeFieldCodec、排序/隐私过滤/字节确定；VanillaNbtFormat现代palette/blocks与legacy WidthHeightLength+BlocksData读写、gzip NBT确定字节；Sponge v2/v3 Palette+VarInt只读且坏/截断/尾部字节限额、BE config_unknown忽略、v4过新/v1不支持；Litematic v4-v6多区排序合并/位压缩跨long/重叠warning/BE白名单/版本与限额；BuildingGadgets version0 row-major与version1 positioned objects/重复键/深度/限额；ZipSafety gzip/zip安全单payload白名单/zip-slip/控制字符/盘符/../嵌套zip/多payload/条目/压缩比/64MiB；NbtCodec全标签/深度/截断；JsonSupport严格解析；BlueprintCodec API decode/encode+registry字节嗅探R2/Vanilla/Sponge/Litematic/BG安全zip。**总控裁决接受为DONE_WITH_CAVEAT但明确仅fixture/契约验证，不宣称真实外部文件兼容已验**：全部21测试为自生成合成bytes/JSON/NBT/zip，非真实Sponge/Litematic/BG/NBT样机，真实schema/字段未核对（BG旧/新真实JSON键、Litematic BlockEntities pos、Sponge v3嵌套Offset/legacy NBT）；BG schema、Litematic BE/重叠合并、Sponge仅v2/v3及Offset/旋转不支持/无v1、Vanilla现代palette非标准Meta int保真/roles仅ANY/name-id-source重建不保留/legacy仅30常见块其余UNKNOWN、knownBlockIds默认有限未接P030/实机需注入、entities/TileEntities忽略warning等披露接受；未知方块UNKNOWN占位+RTS-BLD-002 warning，未知属性保留但P079 validator可blocker且不自动validate；无BE config_unknown；R2 write不逐项隐私诊断；同步解析无后台分帧取消但安全限额有界；SPI与API枚举同名全限定；未接P080/P083/P093/P147未实机/未打包/无独立reviewer仅总控复核)
- 分支 / worktree：`pkg/P082-blueprint-formats` @ `.agents/worktrees/P082-blueprint-formats`
- 基线：从 `rewrite-v2@8384a1c` 新建；merge 最新主线 `8627e34`（含 P077/P121/P125/P117/P106/P079 等）；最终同步 docs tip 见 HEAD 说明。
- 执行者：年糕（dsh-3）

## 实际写集（严格 §3，仅新增）

- `src/rtsArchitect/java/com/gtnhrts/rts/architect/blueprint/format/` **18 生产文件**：
  `package-info, FormatDiagnostic, FormatOptions, FormatResult, BlueprintFormat(SPI), NbtTag, NbtCodec, ZipSafety, NbtMapper, JsonSupport, FormatSupport(package-private), R2JsonFormat, VanillaNbtFormat, SpongeSchematicFormat, LitematicFormat, BuildingGadgetsFormat, FormatRegistry, BlueprintCodec`。
- `src/test/java/com/gtnhrts/rts/architect/blueprint/format/`：5 测试类 + `FormatFixtures` 辅助 = **21 @Test**：
  `FormatRoundTripTest` 5、`FormatSafetyTest` 6、`SpongeSchematicFormatTest` 3、`LitematicFormatTest` 4、`BuildingGadgetsFormatTest` 3。
- `src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/architect.format.lang`：各 **15 键**（`rts.architect.format.diag.*`，UTF-8 无 BOM，diff0）。
- 本交接 + README 证据。未改 API/P079/P080/P083/构建/CI/旧源码/旧测试/其它语言/VERSION；未新增依赖（无 Gson、无 MC/Forge import、纯 JDK + P079 archcore 模型）。
- §3 允许的 `src/minecraftTest/java/...` 与 `src/test/resources/fixtures/blueprint/**` 本包未新增文件：全部格式样例由测试用自写 NbtTag/NbtCodec/JSON 在内存生成（真实外部样机文件未验证，见 caveat）。

## 实现摘要

- **SPI/结果/诊断**：
  - `BlueprintFormat(id/apiFormat/canRead/canWrite/read(bytes,options)/write(blueprint,options))`；`FormatResult(success,Optional<Blueprint>,encodedBytes,diagnostics)`；`FormatOptions(BlueprintLimits limits, knownBlockIds, maxUncompressedBytes=64MiB, maxArchiveEntries=64, maxCompressionRatio=100.0, maxRegions=32)` + standard/with* 拷贝构造；`FormatDiagnostic(code,Severity,messageKey,detail)` 前缀 `rts.architect.format.diag.`；`FormatRegistry` 内置 5 格式，字节嗅探（R2/ BG JSON、gzip NBT 根名/Version/Regions、安全 zip 单 payload）；`BlueprintCodec` 实现 `api.blueprint.BlueprintCodec`（decode 失败返回带 BLOCKER issues 的 rejected Blueprint、encode R2/ Vanilla 成功或对只读目标抛 IAE）并提供 read/write 详细结果。
  - 编码失败分类复用既有 P079 码：`RTS-BLD-009 corrupt`、`RTS-BLD-007 limit_exceeded`、`RTS-BLD-008 unsupported_format`、`RTS-BLD-010 too_new`、`RTS-BLD-002` 未知方块/属性 warning、既有 `WARN_BE_FIELD_DROPPED/WARN_BE_UNAVAILABLE/WARN_ENTITIES_IGNORED/WARN_LEGACY_MIGRATED/WARN_ROLE_DEFAULTED/WARN_CONFIG_UNREADABLE/WARN_REGION_OVERLAP` 警告；**不新增 RTS 错误码**；所有输出诊断带双语 messageKey（15键成对）。
- **纯 JDK 解析基础**：
  - `NbtTag/NbtCodec`：NBT 0~12 全部基础/数组/List/Compound 二进制读写；限制 maxDepth、maxBytes、maxNodes，防截断/尾随/坏类型/负长度/越界，异常区分 limit/corrupt；无反射/无 MC。
  - `ZipSafety`：gzip 有界解压（maxUncompressed、压缩比、截断/坏流诊断）、zip 单 payload 提取（条目白名单 `.schem/.schematic/.litematic/.nbt/.json`、条目数、解压总量/压缩比、zip-slip/控制字符/绝对或盘符/`..`/嵌套 zip/多 payload 拒绝）、文件名去控制字符与路径分隔符/前导点下划线。
  - `JsonSupport`：严格 JSON 解析/转义工具；拒绝重复键/尾随/非法数字/控制字符，限制 maxDepth/maxChars；支持 unicode/常用转义。
  - `NbtMapper`：1.7.10 legacy id→block 名映射（内置30项常见方块；未知→`gtnhrts:unknown_block`）、`parseBlockState`/canonical `formatBlockState`、`clean` 统一 unknown block→UNKNOWN 占位+warning RTS-BLD-002、未知属性/方向保留+warning（不猜）、禁止字段从 props/config/beFields 一律丢弃+WARN_BE_FIELD_DROPPED；config 仅允许 `BlueprintKeys.isConfig`，beFields 仅允许 `BlueprintKeys.isAllowedBeField && !isConfig` 且经 `BeFieldCodec.validationCode` 校验；NBT 配置/typed BE 字段与 `BeFieldCodec.Tagged` 互转；隐私/白名单不导入库存/能量/玩家/网络。
- **格式读取/导出**：
  1. **R2JsonFormat**（读写）：完整模型 JSON（format/formatVersion=1、blueprintId/name、meta sourceName/format/formatVersion/sourceHash、size、anchor+pivot/controllerCell、cells local/blockId/meta/props/config/beFields/roles）。读取严格 UTF-8/JSON/容器版本/limits，基于 P079 `BlueprintBuilder` 保留 meta/id/name 并重建校验；未知 role→warning回退默认；forbidden 字段丢弃+诊断。导出 cells 坐标排序、字段 TreeMap 排序、隐私过滤 forbidden/非法 typed BE，字节确定性；回读与有效原始 Blueprint 完全相等（测试）。
  2. **VanillaNbtFormat**（读写）：gzip NBT；现代 structure (`size`/`palette`/`blocks`/`entities`/`DataVersion`) 与 legacy 1.7.10 (`Width/Height/Length`+`Blocks`/`Data`、可选 `Entities/TileEntities`) 只读；未知块→UNKNOWN 不转空气，legacy 未知 id→UNKNOWN+unknown_block warning；entities 忽略+WARN_ENTITIES_IGNORED；BlockEntities `nbt` 仅白名单 config/typed beFields、forbidden 丢弃诊断；legacy 迁移 WARN_LEGACY_MIGRATED。导出 gzip deterministic NBT：排序 palette+blocks，props 进 palette Name/Properties，**非零 meta 写入 palette 附加字段 `Meta`** 以保真 R2 meta；block `nbt` 仅写白名单 config/typed beFields（typed 值转真实 NBT tag）；无库存/能量/玩家；排除 forbidden；entity 列表空。R2→Vanilla→R2 回读 blocks/states/meta/props/config/beFields 一致，roles 回退默认 ANY（测试；name/id/source 元数据按 Vanilla 结构重建）。
  3. **SpongeSchematicFormat**（只读）：gzip NBT，要求 Version=2 或3（>3 RTS-BLD-010 too_new，<2 RTS-BLD-008）；v2 根 `Palette`+`BlockData`，v3 `Blocks.Palette`+`Blocks.Data`；尺寸必须正且过 limits；palette state→id 唯一非负；逐 volume 解码 VarInt（最多5字节/截断/越界/未知 palette id/trailing bytes→corrupt）；方块按 y/z/x 行优先（x最快）；palette props 保留未知方向/属性 warning；未知方块 UNKNOWN+diag；**不读 BlockEntities**，全局 WARN_BE_UNAVAILABLE config_unknown 诊断/CONFIG_UNKNOWN；导出返回 RTS-BLD-008 unsupported（import-only）。
  4. **LitematicFormat**（只读）：gzip NBT，Version=4..6（>6 too_new，<4 unsupported）；`Regions` compound 多区域按区域名排序读取；每区域 Position/Size（支持负 Size 取绝对值并按方向定位）、`BlockStatePalette` compounds（Name/Properties）、`BlockStates` 长整型位压缩（bits=ceil(log2(paletteSize))，连续位流可跨 long 边界，含跨64位测试）、`BlockEntities` pos/nbt 白名单提取（forbidden 丢弃诊断）；区域数>maxRegions→limit；各区域体积求和/最终 cells 超 maxCells→limit；多区域按全局包围盒合并，重叠后者按区域名排序覆盖并 WARN_REGION_OVERLAP；未知块→UNKNOWN，未知属性保留 warning，缺/短 states、非法索引、空区域等→corrupt；导出 unsupported。
  5. **BuildingGadgetsFormat**（只读）：UTF-8 JSON；version 缺省0，支持0/1；>1→too_new，<0→unsupported；size/Width-Height-Length 必填正数过 limits；旧代(row-major strings array，长度必须等于体积，包含 air)与新代(positioned objects pos `[x,y,z]`或 `{x,y,z}` + state/block/blockState 字符串、可选 meta、可 sparse)两种形态；row-major 按 x→z→y；未知块→UNKNOWN，未知 props 保留 warning；重复坐标/越界/坏 state/缺失 blocks→corrupt；JSON 深度/字符数/大小限制；不读方块实体，全局 config_unknown 诊断；导出 unsupported。

## 验证证据（最终合并代码树基线 8627e34）

- 环境：TEMP ASCII 镜像 `%TEMP%\gtnhrts-p082-ascii`，JDK25.0.1，GRADLE_USER_HOME `%TEMP%\gtnhrts-gradle-home-ascii`。
- 定向：`.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.blueprint.format.*" --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 36s**；**21/21 PASSED**（RoundTrip5/Safety6/Sponge3/Litematic4/BuildingGadgets3；0 failed/error/skipped）。
- 合并最新主线后整树：`.\gradlew.bat r2Check --console=plain --no-watch-fs` → **BUILD SUCCESSFUL in 2m 4s**；纯测试 **723/723 PASSED**（171 纯 XML 套件 bad0）；`r2Test` **360/360 PASSED**（80 类 = 集成基线 339 + P082 5类21）；总 **1083/1083 PASSED**。
- 语言 en/zh 各 **15** 键 diff0；production 18 / test 5类21 + helper；`architect/blueprint/format` import 仅 `api.blueprint`/`archcore.blueprint.model`/JDK（含 java.io ByteArray/Data 流、java.util.zip、java.nio.charset/security），无 MC/Forge/GT/Gson/旧 `com.gtnhrts.*`/StockKey/ClickOp/文件IO/线程/墙钟/System.out/静态可变。
- 覆盖 §3 边界 #1~#12 的已实现范围：未知方块 placeholder/diag、未知属性保留/diag、Sponge/BG config_unknown、版本过新/过旧、损坏截断/坏 JSON/NBT/VarInt/packed state、zip slip/炸弹/条目/嵌套/过大、超 block/区域/尺寸/深度/字符、BE 禁止字段丢弃、R2/Vanilla 导出回读、过滤隐私、重复导入内容 ID/摘要通过 P079、zip/多格式嗅探、确定性字节/重复求值。

## Caveat / 未验证与偏离

1. **真实外部样机未使用、未实机**：21测试全部用本包自行生成的合成 fixture（自制 NbtTag/NbtCodec/JSON/zip/gzip 字节），不是从真实 Minecraft/Sponge/Litematic/Building Gadgets/外部模组保存的样机文件；真实格式字段/命名/布局差异未验证（尤其 BG 旧/新代真实 JSON schema 与 Litematic BlockEntities 位置结构、Sponge v3 Blocks 子结构、1.7.10 legacy 结构字段命名）。本包未启动客户端/世界；未做 P083 库落盘、冲突/同名导入、UI预览、P093世界捕获、P147真实文件实机；未写任何文件/网络。
2. **Building Gadgets schema 为本包实现约定（未核对真实模组文件）**：支持旧代 version0 `width/height/length + blocks: [state strings...]` 与 新代 version1 `size:[w,h,l] + blocks:[{pos:[x,y,z]|{x,y,z},state|block|blockState:"...",meta?}]`；真实 BG JSON 可能使用其他键/编码（如状态压缩、作者/日期字段、不同 position 结构），不在本包保证；不读 BG 方块实体，显式 config_unknown 诊断。版本>1拒绝、<0拒绝。
3. **Litematic 约定/限制**：Version4-6；BlockStates 按连续位流跨 long 解码（已测40格3 palette 2bits 跨边界）；区域按名称排序后覆盖重叠并在最终 cells 上 warning；BlockEntities 仅接受 `pos` 为 `{x,y,z}` compound + `nbt` compound 的形态，真实 Litematic `BlockEntities` pos 可能为 int 数组或其他字段/绝对坐标，未实机核对；palette/region/limits细节按文档；多区域总体积求和超 maxCells 拒绝（重叠区域也计入），不支持区域选择参数（只读全部区域并按 maxRegions 限制）。未实现分帧/后台/取消/预算调度，解析同步但全程受字节/深度/节点/区域/单元限额约束。
4. **Sponge 约定**：Version2/3；v2 `Palette/BlockData`，v3 `Blocks/Palette`+`Blocks/Data`；VarInt 最多5字节，blockData 必须恰好解码 volume（多余或截断 fail corrupt）；坐标顺序按 Sponge v2 `x + z*w + y*w*l`；不读取 v3 BlockEntities（即使存在也忽略并全局 config_unknown 诊断）；无 Offset/旋转处理（旋转归 P080；Offset/原点映射未纳入，blueprint pivot 默认0,0,0）；legacy v1 `.schematic` 不支持（Version<2拒绝）。
5. **Vanilla NBT 约定/偏离**：现代 palette/blocks/entities 与 legacy 1.7.10 Width/Height/Length+Blocks/Data 两种路径；legacy 块映射仅内置30项常见方块，其它 id 按 UNKNOWN+unknown_block warning 保留，不代表完整1.7.10注册表；现代 NBT **非零 meta 通过额外 palette `Meta` int 字段导出**（为保真 R2 BlueprintCell.meta；真实外部结构不写该字段，读时缺省0；总控/后继如要求严格原版结构无扩展字段需裁决）；roles 不存于 Vanilla NBT，回读恢复默认 ANY；name/id/source metadata 在 Vanilla 回读按结构重建（不保留原 Blueprint 的 name/sourceHash/id）；config/beFields 存于 blocks[].nbt 白名单字符串/typed tag，外部真实方块实体 NBT 复合/库存被过滤；legacy TileEntities 不导入+诊断；`knownBlockIds` 默认有限常见 vanilla 集，未接 P030/MC 注册表真实查询，现代模组/新方块不在默认集时会 UNKNOWN，调用方需 withKnownBlocks 注入实机注册表集。
6. **R2 JSON / 安全 / 隐私**：R2 JSON formatVersion=1，meta 保留源 format/version/sourceHash；仅允许 readable 源格式（由 P079 validator）；读取重复键/嵌套深度/bytes 限额；导出对 forbidden 字段静默丢弃（未在 R2 write diagnostics 逐项报告 be_field_dropped；Vanilla write会报告），不输出库存/能量/玩家/密钥；未知方块/未知属性在外部格式保留+warning 可能同时触发 P079 validator blocker（蓝图仍返回 success=true 与 diagnostics/blueprint.issues 供预览确认，不自动视为有效规划模型）；R2 JSON write 不校验 BlueprintModel.isValid 全量，仅限额并过滤隐私，调用方应先 validate。
7. **Zip/json/nbt 安全**：gzip/zip 配比阈值对 <1024 字节不检查比例；zip 条目名允许安全子目录，不允许绝对/盘符/`..`/反斜杠/控制字符；单 zip 只允许一个白名单扩展 payload，多 payload/嵌套zip/无payload拒绝；外层 zip 嵌套 gzip 的双层压缩会按内容不符拒绝；`FormatRegistry` 嗅探 NBT 时解析整个根一次（大文件成本），gzip 非NBT/未知格式返回 RTS-BLD-008/009；未实现流式/异步/取消。
8. **接口命名**：写集新包内存在 `BlueprintFormat` SPI 接口，与 `api.blueprint.BlueprintFormat` 枚举同名；跨包引用需全限定，本包生产/测试已正确使用；未改 API。`BlueprintCodec` 是对 API `BlueprintCodec` 的实现并提供详细 `FormatResult` 方法；decode 失败返回 `rejected` 占位 Blueprint 携带 blockers（不抛）；encode 不支持目标抛 IAE。
9. 未接 P083 蓝图库/版本/冲突、P080 变换（未依赖未合入 P080 实现）、P093 捕获、P147 实机；未打包/未递增版本；无独立 reviewer（仅山楂复核）。

## 回执

```text
P082 blueprint-formats 最终回执（年糕，DONE_WITH_CAVEAT，待山楂复核合入）
- 分支 pkg/P082-blueprint-formats，clean；追加提交链：dabcff8 feat(r2-blueprint): add R2 JSON, Vanilla NBT and external blueprint format readers；44ebe03 test(r2-blueprint): cover format round trips, unknown blocks, safety and privacy；merge rewrite-v2@8627e34（baseline 5043289）+docs；最终HEAD见回执
- 写集：18生产（rtsArchitect/.../architect/blueprint/format）+5测试类21 @Test+FormatFixtures+architect.format.lang en/zh各15键+交接/README；严格§3，未改API/P079/P080/P083/构建/旧源
- 验证：定向 r2Test blueprint.format.* 21/21 PASSED（36s）；合并8627e34后整树 r2Check BUILD SUCCESSFUL 2m4s；纯723/723（171纯套件bad0）+r2Test360/360（80类=集成339+P08221）=总1083/1083 PASSED；语言diff0；静态红线0命中
- 实机：未做（外部真实格式样机未用，全部合成fixture；无客户端/无写盘/无P083库）；未打包/未递增版本/无独立reviewer
- Caveat：真实Sponge/Litematic/BG/NBT外部样机未验证；BG旧/新schema与Litematic BlockEntities位置结构为本包约定；Vanilla现代NBT非零meta附加palette Meta字段、roles丢失、legacy仅30项映射、knownBlockIds默认有限未接P030/MC注册表；Sponge/BG无BE config_unknown、Sponge不读v3 BlockEntities；同步解析无后台/分帧/取消；R2 write不报告被丢弃隐私字段且不自动validate；未知属性可能触发P079 blocker仍返回success+issues；未接P080/P083/P093/P147
```

## 给后继

- **P083 蓝图库/导入冲突**：以 `FormatRegistry.read`/`BlueprintCodec.read` 结果为准；只有 `success=true` 且有 blueprint 才可预提交；未知块/属性/blockers 必须在预览 UI 显式展示，不能当空气或自动规划；同内容 `blueprintId`/`BlueprintDigest.contentHash` 去重，冲突不覆盖。写盘归 P083（本包仅内存 bytes）。
- **P080 blueprint-transform**：本包导入后 anchor/pivot 默认 (0,0,0)、controllerCell空；源 Offset/旋转/镜像未处理，变换由 P080；本包不依赖 P080 未合入代码。
- **P093/P147 实机**：用真实 Sponge v2/v3、Litematic v4-v6、BG 旧/新 JSON、Vanilla 1.7.10/现代结构、真实 zip/gzip文件核对 schema/字段/坐标；扩展 knownBlockIds 接真实注册表；校正 Litematic BlockEntities pos、BG schema、legacy映射；验证 R2 JSON/Vanilla NBT 导出回读和隐私；P147记录实例/版本/证据。
