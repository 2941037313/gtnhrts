# P105 · 主题 token 与视觉系统 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `f71d7cd`**（包分支 `d90a599`/`d494a25`/`348ae53`；2026-12-24 18:01 山楂自验后合入，整树 `r2Check --no-daemon` BUILD SUCCESSFUL 32s：**107 PASSED / 0 FAILED** = 纯测试 106（既有 91 + P105 15）+ `r2Test` 1）
- 分支 / worktree：`pkg/P105-ui-theme` @ `.agents/worktrees/P105-ui-theme`（从 `rewrite-v2` @ `57c0743` 独立拉出，不占共享 worktree）
- 最后更新：2026-12-24 18:00（Asia/Hong_Kong）
- 执行者：山楂（dsh）
- 前置：P007 已合入（`ThemeTokens`/C07 冻结）；P001 source set 已具备；不依赖 P104/P106/P107/P108。
- 实际写集：严格按 P105 §3，共 **19 个新文件**——9 个 `rtsUiCore/.../ui/core/theme/*.java`、4 个 `rtsUiKit/.../ui/kit/theme/*.java`、4 个纯测试类、2 个 `rtslang` 语言片段；未改构建/API/旧主题/他人文件/配置。

## 已完成

- **核心 token 层 `com.gtnhrts.rts.ui.core.theme`（9 类）**
  - `ThemeKeys`：冻结 C07 的 14 色键 + 7 指标键常量、只读 `COLOR_KEYS`/`METRIC_KEYS`/`REQUIRED_*`/`*_KEY_SET`；不新增键。
  - `DefaultThemes`：`defaultTokens()` 深色、`lightTokens()` 浅色，色值/指标精确按 P105 §5；`defaultDefinition()/lightDefinition()/isBuiltIn()`；两套均通过自身对比度校验。
  - `ThemeDefinition`：`id,nameKey,dark,colors,metrics,glass,animation`，色彩/指标可部分覆盖，保序不可变；对运行期错误值类型保留原值供解析器诊断而不在构造处崩溃。
  - `ThemeContrast`：`ratio(argb1,argb2)` sRGB 线性化（阈值 0.03928，系数 0.2126/0.7152/0.0722）；`passes/failures` 校验文本 6 对 `>=4.5`、组件 10 对 `>=3.0`；同色 1.0、黑白 21.0。
  - `ThemeResolver`：`resolve(base,definition)` 逐键应用覆盖；缺失/类型错/NaN/Infinity/越界指标（半径/线宽/间距 `[0,64]`、`glass.alpha [0,1]`、`font.scale [0.5,2.0]`）回退基线默认；未知键忽略不落入 token；有效键保留；低对比度整体拒绝并回退 `default`。`normalize(tokens)` 为供样式层复用的完整清洗入口。
  - `ThemeResolution`：`tokens,accepted,code,messageKey,filledKeys`（不可变）。**语义**：仅缺键/非法/未知但对比度通过 → `accepted=true`，`code="RTS-UI-005"`，`messageKey="rts.ui.theme.fallback"`，`filledKeys` 记录所有默认补齐键与被忽略的风险键（缺失必含键也纳入，正常部分覆盖也可从此审计）；完整合法定义 → `accepted=true, code="", messageKey="", filledKeys=[]`；低对比度 → `accepted=false, tokens=default, messageKey="rts.ui.theme.contrastLow"`。
  - `ThemeRegistry`：实例构造即内置 `default`,`light`；自定义 ID 正则 `[a-z0-9][a-z0-9._-]{0,63}` 且非内置；重复/非法/覆盖内置返回 false 并保留原定义；`unregister` 内置恒 false；`get` Optional、`ids()` 有序只读 List、`resolve(id)` 未知返回 `default`+`RTS-UI-005`。无静态可变缓存。
  - `ThemeController`：实例初始 active=`default`、`revision=1`；`switchTo(id)` 成功换到不同主题 `revision+1`，切当前主题幂等不增修订；未知/低对比度拒绝返回 `accepted=false,code="RTS-UI-005", tokens=default`，active 始终为合法主题；仅当活动快照实际改变时递增修订；不持久化偏好、不触碰页面/草稿/焦点/业务。
- **视觉样式层 `com.gtnhrts.rts.ui.kit.theme`（4 类）**
  - `GlassSpec(enabled,alpha,tintArgb,edgeArgb,borderWidth,cornerRadius)`：`of(tokens)`；`alpha=enabled?glass.alpha:1.0`，tint=`bg.panel`，edge=`border`，width=`border.width`，radius=`radius.md`；只表达半透明合成+边框/圆角，不承诺模糊/着色器。
  - `MotionSpec(enabled,fastTicks,normalTicks,slowTicks)`：`of(tokens)`；启用 `2/4/8`，`animation=false` 全 0；仅 tick，不读墙钟。
  - `Easing` 枚举顺序 `LINEAR, EASE_OUT, EASE_IN_OUT`；输入先钳制 `[0,1]`（NaN→0），公式 `t`、`1-(1-t)^2`、分段 EaseInOut；`apply(t)` 与别名 `ease(t)`。
  - `ThemeStyle.of(tokens)`：只读样式视图；`argb(key)`、`metric(key)`、`glass()`、`motion()`，另提供 `id/dark/colors/metrics`；对缺失/错误类型/越界 token 经 `normalize` 回退默认，不抛异常、不返回 0/透明；未知键返回不透明默认色/非零默认指标。无 MC/Canvas2D/页面类型依赖。
- **语言片段（2 文件）**：`en_US/ui.theme.lang`、`zh_CN/ui.theme.lang`，UTF-8 无 BOM，四键同集：`rts.ui.theme.default.name`、`rts.ui.theme.light.name`、`rts.ui.theme.fallback`、`rts.ui.theme.contrastLow`。未改 P011 `core.lang` 或其它模块文件。

## 跨包裁决与偏离披露

1. **P011 键正则冲突（已通知 P011 owner 桃酥）**：P105 冻结键 `rts.ui.theme.contrastLow` 含 camelCase `contrastLow`，P011 包说明 §4 的旧键正则只允许小写后续段。P105 键名以本包专属冻结为准不改；P011 解析器需放宽后续段为允许大小写（并加该键测试向量）。不阻断 P105；P105 文件原样使用 `contrastLow`。
2. `ThemeResolver.resolve` 的 `accepted=true` + 诊断码用于“逐键回退后仍可用”部分主题；低对比度是整体拒绝。`filledKeys` 包含所有未采用/被忽略键；该口径为本包实现定义，已写交接供下游断言。
3. 数值边界按 P105 §5 冻结值；补充的 `ThemeResolver.normalize`、`DefaultThemes.*Definition()`、`ThemeStyle` 只读访问器/`colors()/metrics()`、`Easing.ease` 均为不改变冻结签名的新增辅助，不新增公共类型/键/错误码。
4. `ThemeDefinition` 为承载类型错诊断保留原始值；正常 typed Map 使用保序不可变拷贝，resolver 才执行类型/范围清洗，不在构造处 `ClassCastException`。

## 验证证据（无头纯测试）

> 实际执行：纯 ASCII 构建镜像（TEMP 独立副本，真实 ASCII `GRADLE_USER_HOME`），Gradle daemon JDK25、编译/测试工具链 JDK17，`--no-daemon`。未实机、未打正式包/安装、未改 `VERSION`。

| 验证 | 命令 | 结果 |
|---|---|---|
| P105 纯测试 | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.core.theme.*" --tests "com.gtnhrts.rts.test.ui.kit.theme.*" --console=plain --no-daemon` | `BUILD SUCCESSFUL in 26s`；**15/15 PASSED / 0 FAILED / 0 skipped**：`UiThemeTokensTest` 4、`UiThemeContrastTest` 4、`UiThemeSwitchTest` 3、`UiThemeKitSpecTest` 4 |
| 全量纯测试 + 无头 R2 门禁（P105 源码/测试工作快照） | `gradlew.bat r2Check --console=plain --no-daemon` | `BUILD SUCCESSFUL in 32s`；JUnit：`rtsPureTest` 纯测试 **106 passed / 0 failed/errors/skipped**（既有 91 = P005 38 + runtime 31 + control 21 + scaffold 1，新增 P105 15）；`r2Test` 1/1（ScaffoldMcTest）→ 合计 **107 PASSED / 0 FAILED** |
| 编译产出 | `compileRtsUiCoreJava compileRtsUiKitJava` | `rtsUiCore/.../core/theme` 9 个 `.class`（ThemeKeys, ThemeDefinition, DefaultThemes, ThemeResolution, ThemeResolver, ThemeContrast, ThemeRegistry, ThemeSwitchResult, ThemeController）；`rtsUiKit/.../kit/theme` 7 个 `.class`（4 顶层 + Easing 3 枚举常量体） |
| 覆盖矩阵 | 4 测试类 | 12 条边界逐项：默认/浅色全键色值指标(#1)、部分覆盖/不可变/未知忽略/类型错/缺键(#2/#3)、低对比整体拒绝(#4)、亮度比值向量(#5)、NaN/Infinity/范围越界逐键回退且有效键保留(#6)、自定义 ID/重复/内置保护/未知回退(#7)、切换修订/同 id 幂等/失败不激活无效主题(#8)、resolve 纯函数不改 controller 状态(#9)、glass/motion disabled(#10)、Easing 钳制/端点/单调/曲线向量(#11)、ThemeStyle 非法 token 回退不抛不透明非0(#12) |
| 静态边界 | 人工检查 import/写集 | 生产源码仅 JDK `java.util.*` + `com.gtnhrts.rts.api.ui.ThemeTokens` (+ kit→core theme)；零 MC/Forge/LWJGL/Gson/旧代码/IO/线程/日志；不引用 Canvas2D/P106；只新增 §3 路径 |
| 实机 | — | **未做**：纯 token/参数层，实际半透明合成/动画帧/观感由 P107/P147 按 `04 K10` 实机记录 |

## 回执

```text
P105 完成回执
- 结论：DONE_WITH_CAVEAT（实现/纯测/门禁通过，待总控合入；caveat 为 P011 键正则需放宽 camelCase，已通知 owner）
- 写集：9 源 + 4 源 + 4 测试 + 2 语言片段 = 19 个新增文件；另加交接与总览；无越界源码
- 测试：P105 15/15 PASSED；整树 r2Check 107 PASSED / 0 FAILED（纯测试106 + r2Test1）；BUILD SUCCESSFUL
- 实机：未做（纯值/参数层）
- 偏离：无冻结类型/键/错误码偏离；P011 解析器兼容事项见上；新增辅助方法见上
- 未解决：本分支待总控复核合入；P106/P107/P108/P116 对 ThemeStyle/GlassSpec/MotionSpec/Easing 的消费由后续包实现；P011 解析器 camelCase 已移交桃酥
- 给后继接口：DefaultThemes.defaultTokens()/lightTokens()；ThemeResolver.resolve/normalize；ThemeRegistry.register/unregister/get/ids/resolve；ThemeController(active/revision/resolve/switchTo)；ThemeStyle.of/argb/metric/glass/motion；GlassSpec.of；MotionSpec.of/fields；Easing.apply/ease；RTS-UI-005 + rts.ui.theme.fallback/contrastLow
```
