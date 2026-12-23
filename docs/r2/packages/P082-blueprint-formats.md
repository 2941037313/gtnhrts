# P082 · 蓝图导入导出：NBT / Schematic / Litematic / Building Gadgets

| 字段 | 值 |
|---|---|
| 包 ID | P082 |
| 名称 | 导入导出 NBT/Schematic/Litematic/Building Gadgets |
| 模块 | `rtsArchitect` |
| 重要度 | P1 |
| 波次 / 并行组 | W4 / W4-B |
| 顺序 | 见 `03` |
| 前置包 | P009、P079 |
| 后继影响 | P083、P093、P147 |
| 写集 | `src/rtsArchitect/java/com/gtnhrts/rts/architect/blueprint/format/**`；`src/test/java/com/gtnhrts/rts/architect/blueprint/format/**`；`src/minecraftTest/java/com/gtnhrts/rts/architect/blueprint/format/**`；`src/test/resources/fixtures/blueprint/**`；lang `architect.format.lang` |
| 完成后仓库状态 | 可只读导入 Vanilla NBT、Sponge `.schem/.schematic`、Litematic、Building Gadgets JSON；导出 R2 JSON + Vanilla NBT；未知/损坏/过新/超限/不支持显式拒绝或保留；不覆盖现有 |

## 1. 目的与四层边界

**做什么**：读取四种外部蓝图格式为 R2 `Blueprint`（方块状态+必要方块实体/配置+尺寸/锚点/来源信息）；导出 R2 自有 JSON 与 Vanilla NBT；处理旋转/第一角/元数据映射；未知方块/方向/属性、版本过新、损坏、zip/压缩炸弹、超大、缺模组、方块实体缺失、配额与文件名安全；逐格式测试样例。

**不做什么**：不把未知方块当空气；不执行放置/施工；不解析/写入 AE2 样板；不写第三方模组配置；不承诺四格式双向（只读四、导出二）；不覆盖蓝图库/现有文件；不读网络/路径外；不写团队/服务端；不改 P079/P083 实现。

**以什么形式**：`BlueprintFormat` SPI（`read(bytes, options)`, `write(blueprint, options)`）；`VanillaNbtFormat`、`SpongeSchematicFormat`、`LitematicFormat`、`BuildingGadgetsFormat`；`R2JsonFormat`；`FormatRegistry`；`BlueprintCodec`；`NbtMapper`（1.7.10 状态/meta/属性、BE 白名单/配置摘要）；`ZipSafety`（zip slip/炸弹/大小/条目）；`FormatDiagnostic`。**做到什么程度**：每种读取有真实/可核对样例或明确未验证；未知/不支持显式；损坏/超限不崩溃、不覆盖；导出 R2 JSON 与 Vanilla NBT 可回读一致；方块实体/配置按白名单（不放库存/隐私）；测试/实机标注。

## 2. 格式规则（写死）

- **Vanilla NBT**：结构文件（size/palette/blocks/entities?/dataVersion）；1.7.10 `BlockState`/meta/属性映射；未知方块保留为 `UNKNOWN` 占位（不转空气）；不导入实体/掉落/库存；方块实体只取白名单（机器配置/朝向/覆盖板摘要；不含库存/能量/玩家/网络身份）。
- **Sponge `.schem/.schematic`**：v2/v3 palette+VarInt；只读方块状态；不读方块实体（缺配置 → 诊断/未知）；支持/拒绝版本过新；尺寸/配额；不读实体/库存。
- **Litematic**：多区域/位压缩/调色板/方块实体；只读；合并/尺寸/区域选择；未知/版本/压缩安全；不导入实体/库存。
- **Building Gadgets JSON**：新旧两代；只读方块/状态；不读方块实体（缺配置诊断）；网格/尺寸/配额；未知版本拒绝。
- **导出**：R2 JSON（完整模型/版本/锚点/来源/配置白名单）；Vanilla NBT（方块/状态/必要 BE 白名单）；不带库存/能量/玩家/网络/密钥/服务器；导出前配额/预览；不自动覆盖。
- **安全/配额**：文件 ≤ 上限（如 64MiB 解压后/1e5 方块/区域数/字符串）；zip 条目白名单/路径穿越/压缩比/嵌套；NBT 深度/大小/列表；JSON 深度/大小；拒绝并保留原文件；不写绝对路径；文件名去控制字符；不覆盖（P083 库处理冲突）。
- **未知/缺模组**：方块 registry 不存在 → `UNKNOWN` + 诊断；未知属性/方向 → 保留/诊断，不猜；缺方块实体配置 → `CONFIG_UNKNOWN`，不放置/不覆盖；要求在预览/施工前确认。
- **锚点/第一角**：导入的尺寸/原点/区域映射到 P079 模型；保留原格式来源/变换信息；旋转由 P080 处理；导入不改变现有库。
- **性能/确定性**：解析在后台/分帧/预算；失败不半写入库（先解析成功再提交）；同文件稳定 ID/hash；重复导入去重（按内容 sha）。
- **兼容**：源格式版本/字段缺失/不同 NBT 类型（int/short/byte）规范；不因格式细节丢方块；记录 `sourceFormat/version`。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | 未知方块/缺模组 | UNKNOWN + 诊断；不当空气；不放置 |
| 2 | 未知方向/属性 | 保留/诊断；不猜；不静默丢 |
| 3 | Sponge/BG 无 BE | 配置未知；诊断；不覆盖现场 |
| 4 | 格式过新/不支持版本 | 拒绝；保留原文件；不写库 |
| 5 | 损坏/截断/坏 JSON/NBT | 诊断；不崩溃；不半写入 |
| 6 | zip slip/压缩炸弹/超大 | 拒绝；大小/条目/路径校验；不写盘 |
| 7 | 超限方块/区域/字符串 | 拒绝/诊断；不 OOM；不部分导入 |
| 8 | 方块实体含库存/能量/玩家 | 不导入；白名单/摘要；隐私排除 |
| 9 | 导出回读 | R2 JSON/Vanilla NBT 回读一致；无隐私 |
| 10 | 重复导入/同名 | 按内容 hash 去重/库冲突；不覆盖 |
| 11 | 实体/掉落 | 不导入 |
| 12 | 大文件/主线程 | 后台/分帧/预算；不卡；可取消 |

## 4. 验证与交付

- 纯/MC 测试：四种格式样例（最小/真实/未知/损坏/超限/过新/zip）；导出回读；隐私白名单；配额/预算；不启动世界；实机：真实 Sponge/Litematic/BG/NBT 文件/缺模组；记录版本/未实机。
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.architect.blueprint.format.*" --console=plain
```
- GitHub 交付：分支 `pkg/P082-blueprint-formats`；PR `[P082] 蓝图格式导入导出`；标签 `r2` `wave-4` `priority-p1` `module-architect`；不改 API/build/CI/旧代码；不写世界/不写库存隐私；不写团队/服务端；缺 API 写 BLOCKED。回执：格式/版本/样例、未知/损坏/超限、隐私、测试、未实机。
