# P145 · 旧配置、密钥与 UI 状态导入

| 字段 | 值 |
|---|---|
| 包 ID | P145 |
| 名称 | 旧配置、密钥与 UI 状态导入 |
| 模块 | 迁移/质量 |
| 重要度 | P1 |
| 波次 / 并行组 | W7 / W7-B |
| 顺序 | 见 `03` |
| 前置包 | P008、P011、P143 |
| 后继影响 | P146、P147、P149 |
| 写集 | `src/rtsCore/java/com/gtnhrts/rts/core/migrate/config/**`；`src/main/java/com/gtnhrts/forge/migrate/**`；`src/test/java/com/gtnhrts/rts/migrate/config/**`；`src/test/resources/fixtures/legacy-v015/config/**`；`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/core.migrate.lang` |
| 完成后仓库状态 | 旧 `gtnhrts.cfg`/`rts_building/*.cfg`/旧 UI 状态可 dry-run；旧键映射到 R2 配置/偏好；密钥只进 SecretStore；未知键保留报告；旧文件不动 |

## 1. 目的与四层边界

**做什么**：把旧配置面（约 68 + 40 键）收敛到 R2 的 ~35–45 个配置/偏好；把旧 AI token/密钥迁移到 `SecretStore`，不写明文 cfg；把旧 UI 状态/主题/键位/页面偏好（不含业务数据）导入到 R2 偏好；输出逐键报告与未知键保留表。

**不做什么**：不改旧配置源文件；不把旧密钥写进日志/报告/语言/`ConfigSnapshot`；不迁移团队/服务端配置（延期）；不迁移业务数据（P144）；不自动启用可选模块；不覆盖 R2 已有用户值；不把旧未知键直接塞进新 cfg。

**以什么形式**：`LegacyConfigReader`（MC/Forge 侧读取旧 cfg/properties；可读不到则报告）→ `LegacyConfigMapper`（纯映射表）→ `ConfigService`/`SecretStore` 写入；旧 UI 状态读取器 → 偏好 key（`ui.*`、`keybinds.*`）写 `global`；未知键保留在 `imports/<id>/unknown-keys.json` 报告。

**做到什么程度**：键名/类型/默认值/校验/重启标记有完整映射表；密钥 0 明文出现在任何非 SecretStore 文件；旧值新值冲突按 dry-run 报告；未知键不丢；旧文件哈希不变；回退可恢复；测试覆盖令牌/旧值/未知键/损坏 cfg。

## 2. 上下文包

- `06` 数据/配置/回退；`contracts/C09`（`config/gtnhrts-r2.cfg`、`SecretStore`、导入规则）；`contracts/C07`（ConfigSchema、ConfigOption、ConfigService、secret）；`08` 配置现状（68+40 键、密钥明文、旧 UI/主题）；`09` ADR-15/16。
- 旧配置：`config/gtnhrts.cfg`、`config/gtnhrts/**` 中配置；`config/rts_building/*.cfg`；旧 UI 状态（`rtsbuilding`/UI 状态文件，实际路径以 08 为准）。
- 新配置：P008/P009 的 `ConfigService`/`SecretStore`；P011 文本；P115 设置页；P148 发布。

## 3. 精确写集

```text
src/rtsCore/java/com/gtnhrts/rts/core/migrate/config/{package-info,LegacyKeyMap,LegacyConfigValue,LegacyConfigReport,LegacyConfigMapper,LegacyUiStateMapper}.java
src/main/java/com/gtnhrts/forge/migrate/{ForgeLegacyConfigReader,ForgeLegacyUiStateReader,LegacyConfigImportCommand}.java
src/test/java/com/gtnhrts/rts/migrate/config/{LegacyConfigDryRunTest,LegacySecretImportTest,LegacyUnknownKeyTest,LegacyConfigApplyTest}.java
src/test/resources/fixtures/legacy-v015/config/{gtnhrts-cfg.txt,rts-building.cfg,ui-state.json}
src/main/resources/assets/gtnhrts/rtslang/en_US/core.migrate.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/core.migrate.lang
```

**禁止**：不改 `config/gtnhrts.cfg`/`rts_building/*.cfg`；不改 P008/P009 的 ConfigService/SecretStore；不把密钥明文写任何文件；不读业务数据（P144）；不碰团队/服务端；不改 `VERSION`/`package.ps1`（P148/P149）。

## 4. 映射表（写死，不允许执行者任意选）

| 旧类别 | 新键/去向 | 规则 |
|---|---|---|
| 模块/功能开关（旧 `B:...Enabled` 等） | `rts.modules.<id>` | 旧 `true` 且对应模块存在 → 迁移为启用；旧 `false` → 禁用；未知模块 → 保留报告，不自动启用新模块 |
| AI 本地开关/端口/供应商 | `rts.ai.enabled/port/provider/model` | 默认 false；旧开启不自动保持开启（需用户确认）；端口只接受 1024–65535；默认回 `25575` |
| AI token/API key/密钥 | `SecretStore` 的 `rts.ai.token`/`rts.ai.apiKey` | 只写 SecretStore；报告显示“已迁移/已存在/缺失”，不回显值；不写入 cfg/语言/日志 |
| 自动建造/挖掘/农业/养蜂开关 | 对应 `rts.modules.<id>` 或 `rts.<module>.enabled` | 只迁移用户显式值；不把旧默认值当显式启用 |
| 界面外观（主题/透明度/动画/线宽/字号） | `rts.ui.theme`、`rts.ui.glass`、`rts.ui.animation`、`rts.ui.scale` 等 | 未知/越界值回退默认并报告；旧自定义色不在 2.0 支持范围 → 报告不静默套用 |
| 键位（旧 B/G/P/…） | `rts.keybinds.*` | 只迁移旧 RTS 自身键位；与其它模组冲突报告；不覆盖用户在 R2 已设值 |
| 旧 UI 页面位置/上次页/列宽 | `rts.ui.page.*`（global） | 仅当键仍存在；不迁移业务数据/任务/列表内容 |
| 仓储/工作区/名单/过滤 | **不迁移配置**；由 P144 映射业务数据 | 不在此包 |
| 旧 `rts_building` 外观/删除/投影设置 | `rts.architect.*` 受限映射 | 仅可映射的视觉/确认偏好；未知键报告；不迁移旧投影队列/撤销栈 |
| 旧团队/服务端键（若存在） | 不映射 | 保留在 unknown-keys 报告；不启用服务端/团队 |

- 新键默认值仍由各模块 `ConfigSchema` 定义；P145 只提供旧→新值。
- 旧值等于旧默认值的键：**不迁移**（避免把旧默认误当用户选择）；只迁移与旧默认不同的显式值，报告中列出 skipped-default。
- 旧值/新值冲突：默认保留新值，报告差异；不覆盖 R2 用户值。
- 校验失败/越界/类型不符：拒绝该键并报告；不中止其它键。
- 未知键：写入 `imports/<id>/unknown-keys.json`，原样保留 key=value（密钥类值先脱敏）；不写入新 cfg。
- 旧 UI 状态：只读；不迁移任务列表、仓储缓存、蓝图库、农田、生产执行状态（P144）。

## 5. 不变量

1. 旧 cfg/状态文件哈希前后不变；R2 配置只经 `ConfigService`/`SecretStore` 写。
2. 密钥值绝不出现在报告/语言/日志/`ConfigSnapshot`（`ConfigSnapshot` 对 secret 恒为 `***`）；`LegacySecretImportTest` 必须扫描所有输出文件确认无明文。
3. 不覆盖 R2 已有值；不启用用户未显式启用的可选模块；不把旧 AI 默认开启带入 2.0。
4. 未知键/跳过默认/冲突/拒绝均有报告；报告可读、可回退。
5. 旧配置读取失败（缺文件/损坏/权限）不崩溃；给出诊断并允许用默认启动。
6. 不写团队/服务端键。

## 6. 边界条件表

| # | 情况 | 输入 | 期望 | 测试 |
|---:|---|---|---|---|
| 1 | 旧 AI token 明文 | `B:aiToken=abc` | 写 SecretStore；报告“已迁移”；cfg/日志无 abc | `LegacySecretImportTest` |
| 2 | 旧 AI 默认开启 | `aiLocalServerEnabled=true`（旧默认） | 不自动开启；报告 skipped-default/需确认 | `LegacyConfigDryRunTest` |
| 3 | 新值已存在 | R2 已设 `rts.ui.theme=light` | 保留新值；报告冲突；不覆盖 | `LegacyConfigApplyTest` |
| 4 | 旧值=旧默认 | 未改的旧键 | 不迁移；报告 skipped-default | `LegacyConfigDryRunTest` |
| 5 | 未知键 | `B:foo=bar` | 写入 unknown-keys（值脱敏）；不写 cfg | `LegacyUnknownKeyTest` |
| 6 | 类型/范围错 | 端口 70000、颜色非法 | 拒绝该键+报告；其它继续 | `LegacyConfigDryRunTest` |
| 7 | 损坏 cfg | 截断/非 UTF-8 | 不崩溃；报告；默认启动；源不动 | `LegacyConfigDryRunTest` |
| 8 | 旧 UI 含任务列表 | 旧状态文件带业务缓存 | 只迁移页面/主题/键位；业务不迁 | `LegacyConfigDryRunTest` |
| 9 | 旧团队/服务端键 | 存在 `team.*`/`server.*` | 不映射；保留报告；不启用 | `LegacyUnknownKeyTest` |
| 10 | 旧键位与其它模组冲突 | G/B/P 被占 | 不静默覆盖；报告冲突；用户可在 R2 改 | `LegacyConfigApplyTest` |
| 11 | 密钥已在 SecretStore | 已配置 | 不覆盖；报告已存在；值不显示 | `LegacySecretImportTest` |
| 12 | 回退 | apply 后 rollback | 恢复旧目标/偏好；旧源不动；secret 按策略清理/保留 | `LegacyConfigApplyTest` |
| 13 | 旧配置缺失 | 无旧文件 | 不报错；报告无旧配置；默认启动 | `LegacyConfigDryRunTest` |
| 14 | 旧服务端地址 | 配置含服务器地址 | 不写日志/报告/导出；仅 scoped 数据 | `LegacySecretImportTest` |

## 7. 施工步骤与验证

1. 依据 08/06 建立旧键表（只读源码/文档可查；不能用任意值）；实现 `LegacyKeyMap` 与映射。
2. 实现 MC 侧旧 cfg/状态读取器（Forge `Configuration`/properties/JSON），只读；错误捕获。
3. 实现 dry-run 报告/应用/回退；密钥走 SecretStore；写 unknown 报告。
4. 测试：
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.core.migrate.config.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.migrate.config.*" --console=plain
```
5. 用真实旧配置样例人工核对（P147 验收 S11/S15）。

## 8. GitHub / 红线

- 分支 `pkg/P145-legacy-config`；PR `[P145] 旧配置/密钥/UI 状态导入`；标签 `r2` `wave-7` `priority-p1` `module-quality`；里程碑 `R2 W7`。
- 不迁移/启用团队或服务端；不把 AI 旧默认开启带进来；不写密钥明文；不改旧文件；不覆盖新值；不改 P008/P009/P144；不写 UI 页面。回执 `DONE/BLOCKED`、旧键覆盖统计、密钥零明文证据、测试命令/数量、未实机项。
