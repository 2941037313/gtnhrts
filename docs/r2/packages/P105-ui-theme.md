# P105 · 主题 token 与视觉系统

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P105 · 主题 token 与视觉系统（语义色、线宽、玻璃、动画、默认主题、对比度、切换） |
| 模块 / 源集 | `ui` / `rtsUiCore`（token/解析/对比度）+ `rtsUiKit`（玻璃/绘制样式/动效参数）；纯 Java，零 MC/Forge |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-A（与 P104 并行；写集不交） |
| 实现顺序 / 前置包 | 105 / P007；不依赖 P104；P106/P107/P108 依赖本包 |
| 写集 | 新增 `src/rtsUiCore/java/com/gtnhrts/rts/ui/core/theme/**`、`src/rtsUiKit/java/com/gtnhrts/rts/ui/kit/theme/**`、`src/rtsPureTest/java/com/gtnhrts/rts/test/ui/{core,kit}/theme/**`、`src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.theme.lang` |
| 完成后状态 | `default`/`light` 主题及自定义覆盖可解析为完整 `ThemeTokens`；对比度/范围校验、缺失回退、`RTS-UI-005`、主题切换与修订号可无头验证；`GlassSpec`/`ThemeStyle`/`MotionSpec` 供 P106/P107/P108/P116 读取；无硬编码配色 |
| 引用不重定义 | `api.ui.ThemeTokens`（C07/P007）只构造不改造；`DefaultTheme`/`RTS-UI-005` 以 C07 为准；不新增主题 API 类型；不定义配置键/语言总表/页面样式 |

## 1. 四层边界

- **做什么**：定义 C07 要求的全部语义 token 键及默认深色 `default`、浅色 `light` 两套主题；解析自定义主题（只允许覆盖已定义键，缺键补默认）；校验取值/范围与文本对比度；提供主题注册/切换/修订号与回退；把 token 映射为玻璃材质参数、动效时长/缓动和绘制样式。
- **不做什么**：不画控件/不生成 `DrawList`（P106）；不读页面/不持有页面态、不触发业务重算（P104/P108）；不保存主题偏好（`ui-state`/`prefs` 由 P104/P108/P115 负责）；不实现真模糊/着色器/GL；不注册配置键、不改 `gtnhrts-r2.cfg`；不处理输入/IME/NEI/布局。
- **以什么形式**：`rtsUiCore` 下 `ThemeKeys`/`ThemeDefinition`/`DefaultThemes`/`ThemeResolver`/`ThemeContrast`/`ThemeRegistry`/`ThemeController` + 结果 record；`rtsUiKit` 下 `GlassSpec`/`ThemeStyle`/`MotionSpec`/`Easing`；只返回不可变 `ThemeTokens`/`Map.copyOf`；无静态可变缓存/单例。
- **做到什么程度**：纯测试覆盖默认/浅色全套键、缺失/非法/低对比度回退、未知/重复主题、切换修订、玻璃/动效派生与 Easing 向量；`RTS-UI-005` 可被诊断消费；真实渲染观感由 P107/P147 实机项验证，本包**未实机**。

## 2. 上下文（只读）

- `C07 §2/§3/§5/§6/§7`（`ThemeTokens` 字段与必含键；U8 只读 token；`RTS-UI-005`）、`02 §10`、`09 ADR-12/17`、`04 §3/§4`；P007（`ThemeTokens` 冻结签名）；P104（主题变化只换 token，不重算业务）；P106（消费 `ThemeStyle`/`MotionSpec`/`GlassSpec`）；P116（NEI 对齐用同一 token）。
- 不读旧 `RtsMainlineTheme`/`RtsTheme`/`ui/theme` 源码与旧色板；不从旧类名/静态单例继承设计。

## 3. 精确写集（新增；其它路径一律禁止）

```text
src/rtsUiCore/java/com/gtnhrts/rts/ui/core/theme/
  ThemeKeys.java ThemeDefinition.java DefaultThemes.java ThemeResolution.java
  ThemeResolver.java ThemeContrast.java ThemeRegistry.java ThemeSwitchResult.java ThemeController.java
src/rtsUiKit/java/com/gtnhrts/rts/ui/kit/theme/
  GlassSpec.java ThemeStyle.java Easing.java MotionSpec.java
src/rtsPureTest/java/com/gtnhrts/rts/test/ui/core/theme/
  UiThemeTokensTest.java UiThemeContrastTest.java UiThemeSwitchTest.java
src/rtsPureTest/java/com/gtnhrts/rts/test/ui/kit/theme/UiThemeKitSpecTest.java
src/main/resources/assets/gtnhrts/rtslang/en_US/ui.theme.lang
src/main/resources/assets/gtnhrts/rtslang/zh_CN/ui.theme.lang
```

- 语言键：`rts.ui.theme.default.name`、`rts.ui.theme.light.name`、`rts.ui.theme.fallback`、`rts.ui.theme.contrastLow`；双语言同键；不改其它 `ui.*.lang`、旧语言/配置/文档。
- 禁止：改 `build.gradle.kts`/P007 API/旧 UI/旧主题/CI；新增依赖或 MC/Forge/Gson import；在 `rtsUiKit/theme` 引用 `Canvas2D`（P106 尚未落地）或页面类型；新增配置键。

## 4. 类型与契约

- 只引用 `api.ui.ThemeTokens`（`id, dark, colors: Map<String,Integer>, metrics: Map<String,Double>, glass, animation`），ARGB 为 32 位整数（`0xAARRGGBB`）；不改字段/键名；`id` 非空、`dark` 语义保留。
- `ThemeKeys`：冻结 C07 颜色键 `bg.screen/bg.panel/bg.panelAlt/border/text/text.muted/accent/danger/ok/warn/focus/scrim/map.region/map.path`（14）与指标键 `radius.sm/radius.md/radius.lg/border.width/glass.alpha/font.scale/spacing`（7）及必含集合；任何新键须先改 C07/P007，本包不新增。
- 本包实现类型：`ThemeDefinition(id, nameKey, dark, colors, metrics, glass, animation)`（可部分覆盖）；`ThemeResolution(tokens, accepted, code, messageKey, List<String> filledKeys)`；`ThemeSwitchResult(accepted, code, messageKey, tokens, revision)`；`ThemeController.active()/revision()/switchTo(id)/resolve(id)`；`ThemeRegistry.register/unregister/get/ids`。
- 内置主题 ID：`default`（dark=true，完整键）、`light`（dark=false，完整键）；自定义 ID 匹配 `[a-z0-9][a-z0-9._-]{0,63}` 且不得为 `default`/`light` 或覆盖内置；重复自定义 ID 拒绝且保留原定义。
- 语言键只用于显示名与诊断 `messageKey`；`ThemeTokens` 的 `colors/metrics` 不存文案/语言；主题选择/切换不写业务 store（由 P108/P104 持久化偏好）。

## 5. 实现规格

- **默认色板（ARGB，`default` 深色 / `light` 浅色）**：`bg.screen 0xFF10141A / 0xFFF3F5F8`；`bg.panel 0xFF171C24 / 0xFFFFFFFF`；`bg.panelAlt 0xFF1F2630 / 0xFFEEF2F6`；`border 0xFF2E3846 / 0xFFC9D2DC`；`text 0xFFE6EDF5 / 0xFF1A1F27`；`text.muted 0xFF9AA7B8 / 0xFF5A6675`；`accent 0xFF4FA3FF / 0xFF1F6FD0`；`danger 0xFFFF5C6C / 0xFFC62836`；`ok 0xFF46C98B / 0xFF1E8E5A`；`warn 0xFFF2B84B / 0xFFA66300`；`focus 0xFF9CCBFF / 0xFF1F6FD0`；`scrim 0x99070A0F / 0x66000000`；`map.region 0x664FA3FF / 0x664FA3FF`；`map.path 0xFF7AD1FF / 0xFF1F6FD0`。指标两套相同：`radius.sm=2.0`、`radius.md=4.0`、`radius.lg=8.0`、`border.width=1.0`、`glass.alpha=0.82`、`font.scale=1.0`、`spacing=4.0`；`glass=true`、`animation=true`。
- **解析**：`ThemeResolver.resolve(base, definition)` 以 `default` 为底，按定义覆盖；未知键忽略并记 `filledKeys`/`RTS-UI-005`（不落入 token）；缺失必含键从 `default` 补齐并记 `RTS-UI-005`；类型非法（颜色非整数、指标非有限数/NaN/Infinity）按缺失处理回退默认 + `RTS-UI-005`；指标范围：半径/线宽/间距 `>=0` 且 `<=64`、`glass.alpha∈[0,1]`、`font.scale∈[0.5,2.0]`，越界回退该键默认 + `RTS-UI-005`。
- **对比度**：`ThemeContrast.ratio(argb1,argb2)` 按 sRGB 相对亮度（线性化阈值 0.03928，系数 0.2126/0.7152/0.0722）计算 `(L1+0.05)/(L2+0.05)`，相等色=1.0、黑白=21.0；校验 `text`/`text.muted` 对 `bg.screen/bg.panel/bg.panelAlt` 全部 `>=4.5`，`accent/danger/ok/warn/focus` 对 `bg.panel/bg.screen` 全部 `>=3.0`（UI 组件/大文本阈值）；任一不达标 → 自定义主题整体拒绝、回退 `default`、记 `RTS-UI-005`（`contrastLow`），不部分采用；`default`/`light` 必须通过自身校验。
- **注册/切换**：`ThemeRegistry` 启动内置 `default`/`light`；`ThemeController` 初始 `default`、`revision=1`；`switchTo(id)` 未知/已拒绝 → 活动主题回退 `default`、`accepted=false`、`code=RTS-UI-005`；成功 → 返回新 `ThemeTokens` 与递增 `revision`；切到当前 id 幂等（revision 不变）；失败切换不改 active 为无效主题，调用方按返回 `tokens` 重建视图，不重算业务、不清页面/草稿（与 P104 状态解耦）。
- **玻璃**：`GlassSpec.enabled=ThemeTokens.glass`；`alpha = enabled ? glass.alpha : 1.0`（`glass.alpha` 已钳制）；`tintArgb=bg.panel`、`edgeArgb=border`、`borderWidth=border.width`、`cornerRadius=radius.md`；仅表达半透明合成 + 边框/圆角，**不承诺模糊/着色器**；`glass=false` 时完全不透明。
- **动效**：`MotionSpec.enabled=ThemeTokens.animation`；`fastTicks=2`、`normalTicks=4`、`slowTicks=8`（以 20 TPS tick 计，不读墙钟），`animation=false` 时三者全为 `0`；`Easing` 提供 `LINEAR`、`EASE_OUT`（`1-(1-t)^2`）、`EASE_IN_OUT`（`t<0.5 ? 2t² : 1-2(1-t)²`），输入 `t` 先钳制 `[0,1]`；`MotionSpec.of(tokens)` 不持有状态。
- **绘制样式**：`ThemeStyle.of(ThemeTokens)` 只读复制 colors/metrics，提供 `argb(key)`、`metric(key)`、`glass()`、`motion()`；token 缺键/非法时从 `DefaultThemes.defaultTokens()` 取默认值（不抛异常、不返回 0）；P106 控件只读 `ThemeStyle`，页面/业务不得硬编码颜色、线宽、玻璃参数或动画时长（C07 U8）。
- **背景/缩放/输入/NEI**：`font.scale` 仅作为文本缩放 token 交给 P106/P107，本包不直接缩放布局、不读 DPR；不参与输入路由；NEI/对话框沿用同一 `ThemeTokens`；切换主题不触发输入、不改变焦点与层栈；不写 `ui-state`。
- **错误**：仅 `RTS-UI-005`（token/主题缺失、未知键、非法值、对比度低）；诊断字段只放主题 id/键名/阈值/比值白名单，不放整份 token 表；缺键回退英文由 P011 处理。

## 6. 边界表（12 条；至少 1 个纯测试）

| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | `default`/`light` 解析 | 14 色 + 7 指标齐全、类型正确、对比度全过、`dark/glass/animation` 正确 | `UiThemeTokensTest` |
| 2 | 自定义仅覆盖 `accent`/`border.width` | 其余键保持默认；`filledKeys` 无未知键；tokens 不可变 | `UiThemeTokensTest` |
| 3 | 自定义缺必含键/未知键/颜色类型错 | 缺/非法补默认并 `RTS-UI-005`；未知键忽略且不进入 token；不崩溃 | `UiThemeTokensTest` |
| 4 | 自定义 `text` 与 `bg.panel` 对比度 <4.5 | 整体回退 `default`、`accepted=false`、`RTS-UI-005`（`contrastLow`）；不部分采用 | `UiThemeContrastTest` |
| 5 | 对比度边界/公式向量（同色 1.0、黑白 21.0、阈值 4.5/3.0） | 计算与判定精确，不被浮点边界误判 | `UiThemeContrastTest` |
| 6 | 指标越界（`glass.alpha=-0.1/1.5`、`font.scale=3`、NaN、半径负） | 逐键回退默认 + `RTS-UI-005`；有效键保留 | `UiThemeTokensTest` |
| 7 | 切换未知 id / 重复注册内置 id / 非法自定义 id | 未知回退 `default` + `RTS-UI-005`；内置不可覆盖/删除；重复注册保留原定义 | `UiThemeSwitchTest` |
| 8 | 成功切换 / 切到当前主题 / 再次切换 | 成功 `revision+1` 并返回新 tokens；同 id 幂等；失败不产生无效 active | `UiThemeSwitchTest` |
| 9 | 切换主题时页面/草稿/焦点状态 | 本包不回写页面态、不调用业务；P108 只替换 token 快照并重绘 | `UiThemeSwitchTest`（P104 接缝） |
| 10 | `glass=false`、`animation=false`、默认开启 | `GlassSpec.alpha=1.0`；`MotionSpec` 全 0；开启时 2/4/8 tick、alpha 0.82 | `UiThemeKitSpecTest` |
| 11 | `Easing` 输入 -0.2/0/0.25/0.5/0.75/1/1.5 | 钳制 `[0,1]`、端点精确 0/1、单调、无 NaN | `UiThemeKitSpecTest` |
| 12 | `ThemeStyle` 收到缺键/非法 token 的 `ThemeTokens` | 读取回退 `default` 默认值，不抛异常、不返回 0/透明；P106 可继续绘制 | `UiThemeKitSpecTest` |

## 7. 施工步骤

1. 先写 `ThemeKeys`/`DefaultThemes`/`ThemeContrast` 与向量测试（边界 #1/#5），确认默认/浅色全键与对比度通过；再写 `ThemeDefinition`/`ThemeResolution`/`ThemeResolver`（#2/#3/#4/#6）。
2. 写 `ThemeRegistry`/`ThemeController`/`ThemeSwitchResult`，覆盖未知/重复/幂等/修订（#7/#8/#9）。
3. 落 `rtsUiKit` 的 `GlassSpec`/`MotionSpec`/`Easing`/`ThemeStyle`，在 `UiThemeKitSpecTest` 覆盖 #10/#11/#12；不要引用 P106 类型。
4. 写 `ui.theme.lang` 双语键（`rts.ui.theme.*`），核对键名与默认主题 id 一致；全量跑 `rtsPureTest` 与 `r2Check`。
5. 接口未闭合（如 `ThemeTokens` 字段/键集合与 C07 不符、`DefaultThemes` 需要新键）→ 停工报 `CONTRACT-GAP`，不改 P007/C07/他人文件。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.core.theme.*" --tests "com.gtnhrts.rts.test.ui.kit.theme.*" --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：4 个测试类全绿；`r2Check` 在 P106/P107/P108 合入后通过；无 MC/Forge/Gson/旧代码 import。**实机：未做**（纯 token/样式参数层；观感、半透明合成与动画实际帧由 P107/P147 实机验证并记录）。

## 9. GitHub 交付

- 分支 `pkg/P105-ui-theme` 从最新 `rewrite-v2` 拉出；只含 §3 写集；提交 `feat(r2-ui): add semantic theme tokens, default/light themes and glass/motion specs`。
- PR 标题 `[P105] 主题 token 与视觉系统`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：9 + 4 源文件、4 测试、2 语言片段、C07 键清单对照、默认色板/对比度阈值、`RTS-UI-005` 回退语义、命令输出、未实机声明。

## 10. 红线与回执

- 只写 §3；不改 `ThemeTokens`/C07 冻结键、P007 API、P106/P104 文件、旧主题/旧源码、构建/CI/配置/语言总表；不新增颜色/指标键（需先改 C07）；不硬编码在页面/控件（P106 只读 `ThemeStyle`）；不引入 `sealed`/Gson 新 API/可变全局静态；不做模糊着色器承诺。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；测试命令与通过/失败数；实机未做；偏离（无/列表）；未解决（P106 对 `ThemeStyle` 的实际消费点、P108 偏好持久化键、P116 NEI 对齐）；给后继接口：`ThemeController.switchTo/active/revision`、`DefaultThemes.defaultTokens()`、`ThemeStyle.of`、`GlassSpec`、`MotionSpec`、`RTS-UI-005` 回退。
