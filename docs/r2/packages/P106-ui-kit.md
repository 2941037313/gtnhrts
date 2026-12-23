# P106 · UI 控件库：画布、文本度量、控件、布局、命中、动画与像素对齐

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P106 · UI 控件库（Canvas2D、字体/文本度量、按钮/输入/滚动/列表、布局、命中、动画、像素对齐） |
| 模块 / 源集 | `ui` / `rtsUiKit`（纯 Java；零 MC/Forge/GL/Gson/旧 `com.gtnhrts.*`） |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-B（前置 P104/P105；与 P107 同组，P107 依赖本包） |
| 实现顺序 / 前置包 | 106 / P007、P104、P105；不依赖 P107/P108/P109 |
| 写集 | 新增 `src/rtsUiKit/java/com/gtnhrts/rts/ui/kit/{canvas,text,layout,hit,widget,anim,pixel}/**`（不含 `kit/theme/**`，归 P105）；新增 `src/rtsPureTest/java/com/gtnhrts/rts/test/ui/kit/**`；无语言片段、无配置键 |
| 完成后状态 | 纯绘制命令列表、文本换行/省略、布局树、视口、命中、按钮/文本输入/列表/滚动条模型与绘制、tick 动画、像素对齐可无头验证；P107 只把 `DrawList` 转 MC 绘制；P108/P109 只组合控件；不碰 MC/OpenGL |
| 引用不重定义 | `api.ui.Rect`/`UiInputEvent`/`UiInputKind`（C07/P007）、`ThemeTokens`、`ui.core.runtime.ScrollState`（P104）、`ui.kit.theme.ThemeStyle`/`GlassSpec`/`MotionSpec`/`Easing`（P105）；不新增 `Rect`/`Canvas` API 类型、不改 P007 |

## 1. 四层边界

- **做什么**：纯 Java 的 2D 绘制命令记录器（`Canvas2D` → `DrawList`，展平虚拟像素）；`TextMeasurer` 端口、CJK/换行/省略/对齐的 `TextLayout`；`Viewport` 虚拟像素与屏幕坐标互转；行列/堆叠/网格布局与溢出报告；命中区域（裁剪/禁用/z 序）；按钮、文本输入（含 IME 预编辑显示）、列表、滚动条模型与绘制；tick 驱动的 `Animator`；物理像素对齐；全部只读 `ThemeStyle`/`GlassSpec`/`MotionSpec`。
- **不做什么**：不 import `net.minecraft.*`/LWJGL/OpenGL/Forge/旧 UI；不创建 `Minecraft` 屏幕/字体/纹理，不读字体文件（P107 提供 `TextMeasurer` 与 `DrawList` 渲染器）；不做输入归属/IME 状态机/路由（P104/P107）；不做页面业务/命令/世界读取（P108–P112）；不写主题色值/玻璃解析（P105）；不持久化（P104）；不实现 NEI（P116）；不新增 `UiBackend`/`UiHost`。
- **以什么形式**：`com.gtnhrts.rts.ui.kit` 下实现类/record/枚举；`Canvas2D` 记录相对/平移后的虚拟像素；`DrawList` 为不可变扁平命令列表；布局/命中/滚动只在虚拟像素计算；所有公开方法对非法输入 fail-closed（钳制/回退/返回码），不抛穿到帧回调；无可变静态缓存。
- **做到什么程度**：`rtsPureTest` 的 `ui.kit.*` 全绿，覆盖 480×270、1280×720、1920×1080 与 DPR 1/1.5/2、中文文本换行/省略、裁剪/命中同变换、动画零时长/取消、像素对齐；真实字体度量与像素观感由 P107/P147 实机项验证，本包**未实机**。

## 2. 上下文（只读）

- `C07 §3/§5`（`Rect`/`UiInputEvent`；U5 缩放/命中同变换、U8 主题只读 token、U10 层/覆盖层、U12 无全局静态）、`04 §3/§4`、`09 ADR-12/17`；`02 §10`；P007（`Rect`、`ThemeTokens`）、P104（`ScrollState`/`ScrollStore` 只读/更新、焦点/层栈由 P108 组合）、P105（`ThemeStyle`/`GlassSpec`/`MotionSpec`/`Easing`）。
- 不读旧 `src/uiKit/**`/`src/uiCore/**` 源码；旧 `UiCanvas2D`/`UiThemeTokens`/1.21 遗留命名与静态快照仅作反例，不沿用。

## 3. 精确写集（新增；其它路径一律禁止）

```text
src/rtsUiKit/java/com/gtnhrts/rts/ui/kit/
  canvas/Canvas2D.java canvas/DrawList.java canvas/DrawOp.java
  text/TextMeasurer.java TextStyle.java TextAlign.java TextLayout.java
  layout/Viewport.java Insets.java LayoutSpec.java LayoutEngine.java LayoutResult.java
  hit/HitRegion.java HitTester.java
  widget/ButtonModel.java ButtonPainter.java TextInputModel.java TextInputPainter.java
  widget/ListModel.java ListPainter.java Scrollbar.java
  anim/Animator.java
  pixel/PixelAlign.java
src/rtsPureTest/java/com/gtnhrts/rts/test/ui/kit/
  Canvas2DTest.java TextLayoutTest.java LayoutEngineTest.java UiLayoutHitTest.java
  WidgetModelTest.java UiAnimationTest.java PixelAlignTest.java
```

- 24 个源文件 + 7 个测试；不写 `kit/theme/**`（P105）、不写 `rtsUiCore/**`（P104/P105）、不写 `rtsUi/**`（P107–P116）；不写 `.lang`/配置/资源。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007/P104/P105 文件；新增依赖/第三方字体库/动画库；新增 `api.*` 公共类型。

## 4. 类型与契约

- 引用冻结类型：`Rect(double x,double y,double w,double h)`、`UiInputEvent`/`UiInputKind`（仅模型辅助，不解析 owner）；`ThemeTokens`（P105 已解析）；`ScrollState`（P104）。不复制/重命名。
- 本包实现类型（关键）：`Viewport(uiWidth, uiHeight, pixelsPerUiUnit, offsetX, offsetY, fallback)`；`DrawList(List<DrawOp> ops)`；`DrawOp(kind, rect, color, strokeWidth, radius, text, style, iconKey, secondary)`；`TextLayout.Line(text, x, y, width)`；`TextLayout.Result(lines, width, height, truncated)`；`LayoutSpec(id, direction, gap, padding, width, height, flex, columns, children, visible)`；`LayoutResult(boxes: Map<String,Rect>, overflowIds, valid, code, contentWidth, contentHeight)`；`HitRegion(id, bounds, clip, zOrder, enabled)`；`ButtonModel(id, labelKey, label, enabled, variant, hovered, pressed, focused)`；`TextInputModel(state)`；`ListModel(items, ...)`；`Animator`。
- 枚举：`Direction { ROW, COLUMN, STACK, GRID }`、`ButtonVariant { PRIMARY, SECONDARY, GHOST, DANGER }`、`DrawOpKind { FILL_RECT, STROKE_RECT, FILL_ROUND_RECT, STROKE_ROUND_RECT, LINE, TEXT, ICON, PUSH_CLIP, POP_CLIP }`；值以本包实现为准，不进 `rtsApi`。
- 语言/文案：控件只接受已解析的显示文本（`label`/`title`/`placeholder` 由 P108/P109 用 P011 `TextResolver` 解析）及 `*Key` 供诊断/无障碍；本包不读语言文件、不拼消息键，缺文本显示空串而不是键名。

## 5. 实现规格

- **Viewport（U5）**：`Viewport.of(framebufferW, framebufferH, double guiScale, double dpr)`；`pixelsPerUiUnit = guiScale*dpr`（`guiScale>0`、`dpr>0`）；`uiWidth = fw/ppu`、`uiHeight = fh/ppu`；若 `uiWidth<480` 或 `uiHeight<270` 或任一输入非有限/`<=0` → `fallback=true`，以 `ppu=min(fw/480, fh/270)`（非法时 `1.0`）适配 480×270 并为 `(fw-480*ppu)/2,(fh-270*ppu)/2` 居中偏移；`screenToUi(sx,sy)`/`uiToScreen(ux,uy)`/`uiRectToScreen` 严格互逆（浮点容差）；命中与绘制都先转到虚拟像素；禁止按物理像素缓存布局/命中。
- **Canvas2D**：`clear(argb)`、`fillRect`、`strokeRect`、`fillRoundRect`、`strokeRoundRect`、`drawLine`、`drawText`（按 `TextLayout` 行）、`drawIcon(iconKey, Rect, tint)`、`pushClip(Rect)/popClip()`；`pushTranslate(dx,dy)/pop` 在记录期展平到虚拟坐标；`DrawList` 不可变、带内容边界；裁剪栈可嵌套、可查询；非法矩形/负线宽钳制或忽略并记入 `invalidOps`（不抛穿渲染）；不进行 GL/纹理调用，`iconKey` 仅字符串键由 P107 解析（缺失图标由 P107 画占位并诊断）。
- **文本（`TextMeasurer` 由 P107 实现 MC 字体）**：`width(text, fontScale)`、`lineHeight(fontScale)`、`charWidth(codepoint, fontScale)`；`TextLayout.layout(measurer, text, fontScale, maxWidth, maxLines, TextAlign)`：`\n` 强制换行；CJK/全角逐字符可断行；拉丁按空格断行，超长 token 按字符硬断；行首尾空白折叠；`maxLines` 超限以 `…`（U+2026）截断并 `truncated=true`；空串/`maxWidth<=0` 返回空行；不拆代理对/组合序列的可视字形；`TextStyle(fontScale, colorArgb, shadow, align)` 只含主题派生值。
- **布局**：`LayoutEngine.layout(root, available)` 支持 `ROW`（主轴横向、`flex` 分配剩余、`gap`、最小 0）、`COLUMN`、`STACK`（叠放，子项 `align` 由调用方以嵌套实现）、`GRID`（`columns>0`，等宽列）；`padding` 四边；固定/自适应尺寸；`visible=false` 不占位；输出虚拟像素 `boxes`、`contentWidth/Height`、`overflowIds`；`available` 非法（非有限、`w<=0`、`h<=0`）→ 回退 `(0,0,480,270)`、`valid=false`、`code=RTS-UI-007`；布局不读焦点/输入，不修改模型；窄窗分页由 P108 依据 `available.w` 决定，本包不硬编码断点。
- **命中**：`HitTester` 持有 `List<HitRegion>`（构建自布局盒/控件）；`hit(uiX,uiY)` 仅返回位于 `clip` 与 `bounds` 内、`enabled=true`、`zOrder` 最高者（同 z 取后加入者，调用方按页面上层到下层添加）；裁剪外/禁用/越界返回空；`hover` 与 `pressed` 的清理由 P104/P108 状态机负责；命中与绘制共用 `Viewport`/布局输出，不允许另一套物理坐标。
- **按钮**：`ButtonModel` 不可变状态（hovered/pressed/focused/enabled/variant）；`ButtonPainter.paint(canvas, model, bounds, style, measurer)` 只读 `style.argb(...)`/`metric(...)`；`PRIMARY=accent`、`SECONDARY=panelAlt+border`、`GHOST=透明`、`DANGER=danger`；禁用 `text.muted` + 无按压态；`focused` 画 `focus` 1px 内/外框；圆角 `radius.md`、`border.width`；不画快捷键/文案（由 P108/P109 用 `TextLayout` 传入 label）。
- **文本输入**：`TextInputModel` 持 `text/caret/selectionAnchor/preedit/composing/maxLength/multiline/placeholder`；编辑方法按码点边界移动/删除，`insert`/`backspace`/`deleteSelection`/`moveCaret`；`setPreedit(String)`/`commitPreedit()`/`cancelPreedit()` 只影响显示，不写提交值；`maxLength` 按码点计；`TextInputPainter` 画底色/边框/文本/选区/光标（聚焦才显示）/预编辑下划线/占位符（`text.muted`）；不处理按键/IME 所有权（P104 `InputRouter` 与 P108 文本 consumer 决定），不调用 `UiCommand`。
- **列表/滚动**：`ListModel` 持 `items`、`selectedId`、`hoveredId`、行高/overscan；`visibleRange(scroll, viewportH)` 只生成可见项布局，不遍历全部绘制；`ListPainter` 用 `style` 画行、选中（`panelAlt`+`focus` 边）、禁用（`text.muted`）、空态（由调用方给文本）；`Scrollbar` 只做几何/拖拽映射：`thumbRect(track, content, viewport, offset)`、`offsetForDrag(pointer, track, content, viewport)`、`scrollByWheel(offset, delta, content, viewport)`，与 P104 `ScrollState` 的 `[0,max]` 钳制一致；滚动条 `minThumb` 不小于 `spacing*2`；宽/高见 `metric`。
- **动画**：`Animator` 以 `long tick` 驱动；`start(id, from, to, durationTicks, Easing)`；`value(id)` 在 `tick(now)` 后返回当前值；`durationTicks<=0` 或 `MotionSpec.enabled=false` 时立即到 `to`；再次 `start` 替换该 id；`cancel(id)` 保留当前值（不跳变）；不读墙钟、不建线程；`Easing` 来自 P105；完成后移除或保留终值由 `value` 一致返回。
- **像素对齐**：`PixelAlign.snap(v, ppu)` 把 UI 坐标对齐到最近物理像素边界（`round(v*ppu)/ppu`）；`snapRect(rect, ppu)` 对齐左/上/右/下边界（右/下用 `snap(x+w)` 再求宽，避免 1px 缝）；`hairline(ppu)` 返回 `1/ppu`；在 `ppu=scale*dpr` 下 1px 边框不糊、不抖；只对齐几何，不改变布局语义。
- **错误/边界**：`RTS-UI-007` 由 `Viewport.fallback`/`LayoutResult.code` 表达，由 P107/P108 发诊断；非法参数钳制/回退，不抛异常到帧回调；缺 token → `ThemeStyle` 回退默认（P105）；不读取/输出世界数据、玩家文本、诊断；文本测量失败（P107 实现抛异常）由 P107 边界捕获，P106 不吞异常。

## 6. 边界表（12 条；至少 1 个纯测试）

| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 480×270、1280×720、1920×1080 × DPR 1/1.5/2 的 `Viewport` | 屏幕↔虚拟互逆；绘制矩形与命中坐标同结果；无 1 帧错位 | `UiLayoutHitTest` |
| 2 | 尺寸/缩放非正、NaN、过小（<480×270） | `fallback=true`、回退 480×270 + 居中偏移、`RTS-UI-007`；越界命中失效 | `UiLayoutHitTest` |
| 3 | 中文/英文/超长 token/空文本/多行/`maxLines` | 按规则换行、行首尾空白折叠、省略号截断、宽度/高度与测量一致，不越界 | `TextLayoutTest` |
| 4 | 嵌套 ROW/COLUMN/GRID、`flex`、`gap`、`padding`、不可见项 | 盒子不重叠越界（除溢出报告）；`boxes` 与 `content` 一致；不可见不占位 | `LayoutEngineTest` |
| 5 | 非法可用区域/负宽高/超大溢出 | 回退 480×270、`valid=false`、`RTS-UI-007`/`overflowIds`；不抛异常 | `LayoutEngineTest` |
| 6 | 重叠命中、裁剪外、禁用区域、同 z 顺序 | 仅最高 z 且可见且在裁剪内的启用区域返回；禁用/裁剪外不命中 | `UiLayoutHitTest` |
| 7 | 按钮三态 + 禁用 + 焦点 | 画法只取 `ThemeStyle` 键；禁用无按压；焦点环可见；未硬编码 ARGB | `Canvas2DTest`、`UiLayoutHitTest` |
| 8 | 文本输入 CJK/代理对/选区/删除/`maxLength`/预编辑 | 码点边界安全；预编辑不写入提交值/长度；光标与选区绘制正确；`composing` 由外部模型置位 | `WidgetModelTest` |
| 9 | 列表 1000 项、滚动到中部、容量变化 | 仅可见项参与布局/绘制；选中/悬停/禁用一致；滚动条 thumb 钳制在轨道内 | `WidgetModelTest` |
| 10 | 滚动条拖到越界、滚轮跨内容、内容小于视口 | 偏移钳制 `[0,max]`；内容小于视口时 `max=0`、thumb 占满；不产生负值 | `WidgetModelTest` |
| 11 | 动画 0 tick、动画关闭、重复 start、cancel、tick 跳变 | 0/关闭立即终值；重复 start 从当前值起；cancel 不跳变；tick 跳变到终值不越界 | `UiAnimationTest` |
| 12 | 缩放 1/2/3、DPR 1/1.5/2 下 1px 边框与 rect snap | 左右/上下边界落在物理像素上、无 1px 缝/半像素；`hairline` 正确 | `PixelAlignTest` |

## 7. 施工步骤

1. 先落 `Viewport`/`Rect` 几何与 `PixelAlign`，写 `UiLayoutHitTest` 基础向量（#1/#2/#12 部分）；再落 `DrawOp`/`DrawList`/`Canvas2D`。
2. 落 `TextMeasurer`/`TextStyle`/`TextAlign`/`TextLayout` 与 `TextLayoutTest`（#3）；测试用固定度量 stub（放在测试包内，不写生产默认字体）。
3. 落 `Insets`/`LayoutSpec`/`LayoutEngine`/`LayoutResult` 与 `LayoutEngineTest`（#4/#5）；再落 `HitRegion`/`HitTester` 与 `UiLayoutHitTest` #6。
4. 落按钮/文本输入/列表/滚动条模型与 painter（#7–#10）；只读 `ThemeStyle`/`GlassSpec`/`MotionSpec`（P105），不直接取 `ThemeTokens` 硬编码；落 `Animator`（#11）。
5. 全量 `rtsPureTest`（含 P104/P105 依赖）与 `r2Check`；若 `ThemeStyle`/`ScrollState` 签名不匹配，按 P104/P105 落盘签名适配并在回执记录，不改对方文件；缺 API 停工报 `CONTRACT-GAP`。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））

```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.kit.*" --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```

- 期望：7 个测试类全绿；`rtsUiKit` 编译 classpath 无 MC/Forge/GL/旧代码（ArchUnit/CI 复核）；`r2Check` 在 P107 合入后通过。**实机：未做**（纯绘制命令/布局/命中；字体度量、图标、半透明与像素观感由 P107/P147 实机验证）。

## 9. GitHub 交付

- 分支 `pkg/P106-ui-kit` 从最新 `rewrite-v2` 拉出；只含 §3 写集；提交 `feat(r2-ui): add pure canvas, text layout, widgets, layout, hit testing and animation kit`。
- PR 标题 `[P106] UI 控件库：画布、文本度量、控件、布局、命中、动画与像素对齐`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：24 源文件 + 7 测试、C07 U5/U8 映射、Viewport 公式/断点、主题只读证据、命令输出、未实机声明、与 P107 的 `DrawList`/`TextMeasurer` 接缝。

## 10. 红线与回执

- 只写 §3；不碰 `kit/theme/**`（P105）、P104/P105/P107/P108 文件、P007 API、构建/CI/旧 UI/旧测试/语言/资源；不引入 MC/Forge/GL/第三方字体/动画库；不做输入归属/IME 状态机（P104/P107）；不读世界/任务/仓储/语言文件。
- 回执（`04 §5.4`）：`DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件；测试命令与通过/失败数；实机未做；偏离（无/列表）；未解决（P107 的 `TextMeasurer`/`DrawList` 渲染实现、真实字体度量、P108 控件组合）；给后继接口：`Viewport`、`Canvas2D`/`DrawList`、`TextLayout`、`LayoutEngine`、`HitTester`、`ButtonModel`/`TextInputModel`/`ListModel`、`Animator`、`PixelAlign`。
