# P146 · 旧运行路径切换、旧入口删除与死代码清理

| 字段 | 值 |
|---|---|
| 包 ID | P146 |
| 名称 | 旧运行路径切换、旧入口删除与死代码清理 |
| 模块 | 迁移/质量 |
| 重要度 | P1 |
| 波次 / 并行组 | W7 / W7-B |
| 顺序 | 见 `03` |
| 前置包 | P014、P143、P144、P145；以及全部标准/可选模块相关包 |
| 后继影响 | P147、P148、P149、P151 |
| 写集 | 删除旧 `src/main/java/com/gtnhrts/**`（保留 `src/main/java/com/gtnhrts/forge/**`）；删除旧 `src/test/java/com/gtnhrts/**` 中非 `rts` 包/旧测试；删除旧 `src/minecraftTest/java/com/gtnhrts/**` 中未迁移的旧测试；删除旧 `src/uiCore`、`src/uiKit`；改 `src/main/resources/mcmod.info`、`build.gradle.kts` 的旧 jar/manifest 段、旧 mixin 配置/资源；保留 `LICENSE`/致谢 |
| 完成后仓库状态 | 构建产物只含 `com/gtnhrts/rts/**`、`com/gtnhrts/forge/**`、新资源；无旧任务/相机/UI/交互/服务端类；旧 `rtsbuilding` 条目/旧 Mixin 配置删除；`test build` 全绿 |

## 1. 目的与四层边界

**做什么**：在 R2 全部标准能力与迁移通过后，彻底切断旧运行路径并删除旧实现/旧测试/旧资源；确保 JAR 中不存在旧 `com.gtnhrts.*`（除 `forge`）、旧 `rtsbuilding` mod 条目、旧 Mixin 配置、旧 UI/core 类；保留迁移所需的历史证据在 git/tag。

**不做什么**：不改变 R2 行为（除非清理暴露的引用）；不删除 `com/gtnhrts/forge/**`（唯一 Forge 壳）；不删 `LICENSE`、README 致谢、第三方许可；不删 R2 API/迁移 fixtures/验收证据；不删 git 历史/tag；不删旧数据文件；不顺手重构 R2。

**以什么形式**：删除旧目录/文件；`mcmod.info` 只保留 `gtnhrts` 一个条目；`jar` manifest 只留 `mixins.gtnhrts.rts.*.json`（动态）；旧 `com.gtnhrts.mixin` 类与 `mixins.gtnhrts.json`、`mixins.rtsbuilding_gtnh_early.json`、`mixins.gtnhrts_late.json` 删除；旧 `uiCore/uiKit` 源集从构建移除；`GtnhRtsMod` 保留并仅委托 R2；`RtsForge`/`com.gtnhrts.forge` 保留。

**做到什么程度**：`rg`/`grep` 无旧运行类引用；`jar tf` 无旧包（白名单 `com/gtnhrts/forge`、`com/gtnhrts/rts`、根 `mcmod.info`）；`mcmod.info` 仅 `gtnhrts`；`test build` 通过；`r2Test`/`rtsPureTest` 全绿；无旧 `@Mod`（`rtsbuilding`）与旧 `@Mixin`；`VERSION` 仍由 P148 管（本包不改）。

## 2. 上下文包

- `08` §2（运行/死代码清单）、`09` ADR-02/04、`04` §5、`C10` §1/§5/§6。
- `P014` 入口切换、`P143–P145` 导入完成后才能删旧；`P147` 验收必须在删除前后对照；`P149` 打包。
- 基线旧路径：`src/main/java/com/gtnhrts/{api,ai,building,client,compat,dev,features,mixin,navigation,network,production,ui,world}/**`、`com/gtnhrts/{GtnhRtsMod,ClientProxy,CommonProxy,RtsConfig,FailureLog}.java`（`GtnhRtsMod` 保留并委托）；`src/uiCore/**`、`src/uiKit/**`；`src/main/resources/mixins.gtnhrts*.json`、`mixins.rtsbuilding_gtnh_early.json`；旧 `assets/gtnhrts/lang/**`（若 R2 不使用）；`src/test/java/com/gtnhrts/**` 旧包；旧 `src/minecraftTest` 旧包。

## 3. 精确操作（写集）

```text
删除：src/main/java/com/gtnhrts/{api,ai,building,client,compat,dev,features,mixin,navigation,network,production,ui,world}/**
删除：src/main/java/com/gtnhrts/{ClientProxy,CommonProxy,RtsConfig,FailureLog}.java
保留：src/main/java/com/gtnhrts/GtnhRtsMod.java（只委托 R2）
保留：src/main/java/com/gtnhrts/forge/**
删除：src/uiCore/**、src/uiKit/**
删除：src/test/java/com/gtnhrts/**（保留/迁移所需的新 R2 测试在 src/test/java/com/gtnhrts/rts/**）
删除：src/minecraftTest/java/com/gtnhrts/**（保留 src/minecraftTest/java/com/gtnhrts/rts/**）
修改：src/main/resources/mcmod.info（删 rtsbuilding 条目/依赖；只留 gtnhrts）
删除：src/main/resources/mixins.gtnhrts.json、mixins.rtsbuilding_gtnh_early.json、mixins.gtnhrts_late.json
修改：build.gradle.kts（移除 uiCore/uiKit srcDir 与 exclude；jar manifest 不再列旧两配置；保留 R2 动态收集；移除旧 source set 引用）
保留/核对：LICENSE、README 致谢、docs/releases、docs/r2、R2 lang/assets
```

- 不删除 `src/main/resources/assets/gtnhrts/rtslang/**`、R2 使用的 `assets/gtnhrts/rts/**`、新 `mixins.gtnhrts.rts.*.json`。
- 旧 `GtnhRtsMod` 的 `@Mod` 仍是唯一入口；其 `preInit/init/postInit` 只调 `R2Boot`；无 `@SidedProxy` 旧代理。
- 旧 Mixin 类全部随旧 `com/gtnhrts.mixin` 删除；R2 的 `com/gtnhrts/forge/mixin/**` 保留。
- 若某个旧资源仍被 R2 引用（例如纹理/音效/致谢清单），逐个改为 R2 资源或保留；不得用“旧类还在但不用”蒙混。
- 旧测试中有价值的场景已在 P144/P147 以 R2 测试/fixtures 迁移；未迁移的旧测试直接删除，不保留在 `r2Test` 外“求绿”。

## 4. 清理顺序（必须按此）

1. 先跑 `P147` 验收基线（旧入口已不跑、R2 功能可用、旧数据导入可回退）；保存报告。
2. 关闭旧 `rtsbuilding` 条目/旧 UI 资源前，确认 `jar` 内无任何类引用旧 `BuildingModule`/`uiCore`/`uiKit`。
3. 删除旧 `src/main/java/com/gtnhrts` 业务/UI/network/mixin 包；保留 `GtnhRtsMod` 与 `forge`。
4. 删除旧 `uiCore/uiKit` 与构建引用；删除旧 mixin 配置/class；更新 `mcmod.info`。
5. 删除旧测试/旧资源；保留 R2/迁移/验收 fixtures。
6. 全量构建；若编译失败，只修 R2/Forge 的引用，不恢复旧类。
7. 用 P147 复跑 18 场景中不依赖旧数据的部分 + 旧数据导入；记录 JAR 清单。

## 5. 验证

```powershell
.\gradlew.bat test build --no-daemon --console=plain
.\gradlew.bat rtsPureTest r2Test --console=plain
jar tf build\libs\gtnhrts-<version>.jar | Select-String "com/gtnhrts/"
# 期望：只有 com/gtnhrts/rts/** 与 com/gtnhrts/forge/**；无旧 production/building/navigation/ui/ai/features/network/mixin
Select-String -Path src\main\resources\mcmod.info -Pattern 'gtnhrts|rtsbuilding'
# 期望：只有 gtnhrts；无 rtsbuilding
Get-ChildItem src\main\resources -Filter 'mixins.*.json' | Select-Object Name
# 期望：只剩 mixins.gtnhrts.rts.*.json（若有）；旧三项不存在
```

- 静态检查：`rg "com\.gtnhrts\.(production|building|navigation|ui\.screen|ai|features|network|mixin)" src/rts* src/main/java/com/gtnhrts/forge` 应为空；旧包目录应不存在。
- 许可：保留 `LICENSE`、RTSbuilding 致谢/来源（不再有旧代码也可保留致谢）；不删除第三方许可文本。
- 若 `build.gradle.kts` 移除 source set 后旧 `test` 配置失败：清理 `addon.gradle` 的旧 staging 仅保留 R2 需要的；不改 CI 规则（P016/P148 评审）。

## 6. 边界表

| # | 情况 | 期望 |
|---|---|---|
| 1 | 旧类仍被 R2 import | 编译失败；修 R2，不恢复旧类 |
| 2 | `jar` 仍含旧类 | 清理不完整；回退本包直到 `jar tf` 干净 |
| 3 | 旧 `mcmod.info` rtsbuilding 仍在 | 删除条目；加载列表只剩 gtnhrts |
| 4 | 旧 Mixin 配置仍被 manifest 列出 | 删除配置/更新 manifest；Mixin 启动不报缺失 |
| 5 | 旧测试删除导致构建失败 | 删除旧测试引用/依赖；不保留旧测试求绿 |
| 6 | R2 语言/资源被误删 | `r2Test`/语言检查失败；恢复 R2 资源 |
| 7 | 旧数据导入失败 | 先修 P143–P145；不删旧数据 |
| 8 | 第三方致谢/许可丢失 | 恢复 LICENSE/致谢；不删历史 |
| 9 | 旧 `uiCore/uiKit` 源集仍编译 | 移出 build/删除；无旧 UI 类进 JAR |
| 10 | `VERSION` 被本包改 | 拒绝；版本由 P148 |
| 11 | 旧 `rtsbuilding` 配置/资源被 R2 误用 | R2 改用 `rts.*` 资源/键 |

## 7. GitHub / 红线

- 分支 `pkg/P146-legacy-cutover`；PR `[P146] 清理旧运行路径与死代码`；标签 `r2` `wave-7` `priority-p1` `module-quality`；里程碑 `R2 W7`。
- 必须在前置迁移/验收通过后执行；不得为了“先删干净”跳过 P147；不得删 git 历史/tag/旧数据；不得恢复旧类；不得改 R2 业务；不得删第三方许可。回执：删除文件统计、JAR 清单、`mcmod.info` diff、测试/实机结果、仍保留的旧引用（应为 0）。
