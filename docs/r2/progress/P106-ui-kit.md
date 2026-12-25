# P106 · UI 控件库 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `00990c2`**（最终clean分支 `pkg/P106-ui-kit @ 47bcb8d`，基adb86e1，提交 `0898801`/`332b10c`/`47bcb8d`；2026-12-25 10:38 总控复核合入；最新含P052/P033/P131/P051/P016 ArchUnit主线实际 `compileRtsUiKitJava r2Check --no-daemon` BUILD SUCCESSFUL 1m，**748 PASSED/0 FAILED** = 纯测试622（既有602 + P10620：Canvas2D2/TextLayout3/LayoutEngine4/UiLayoutHitTest4/WidgetModel3/UiAnimation2/PixelAlign2；149纯套件bad0，含P016 UiBoundaryArchTest/UI1/Language/Source/PureModule全绿）+ r2Test126（既有99+P05227；含P106后全部套件bad0）；与杏仁旧基线档案622+99=721一致无回归。写集严格31路径=23生产rtsUiKit（canvas3+text4+layout5+hit2+widget7+anim1+pixel1）+7纯测试+交接，不含kit/theme/语言/资源/API/构建。总控裁决已采纳：§3明确23生产路径，文字“24源文件”为笔误不私增；Direction嵌套LayoutSpec、ButtonVariant嵌套ButtonModel、DrawOpKind嵌套DrawOp（TextAlign为顶层enum）作为公开类型供P107/P108引用；实际TextMeasurer/DrawList GL渲染/字体图标/半透明/像素观感未实机，TextInputPainter多行/复杂脚本/双向光标为近似，父布局STACK无align/GRID等宽行高、O(1) VisibleRange、Animator单调等API口径详见原交接；未实机/未打包/无独立reviewer仅总控复核)
- 分支/worktree：`pkg/P106-ui-kit` @ `.agents/worktrees/P106-ui-kit`；基线 `rewrite-v2@adb86e1`（含P033合入/P104/P105/P016）
- 执行者：杏仁（dsh-l2nba）；最后更新：2026-12-25 10:35
- 提交：`0898801 feat(r2-ui): add pure canvas, text layout, widgets, layout, hit testing and animation kit`（23生产）+ `332b10c test(r2-ui): cover canvas, text, layout, hit, widgets, animation and pixels`（7测试）+ 本交接docs提交。
- 写集：新增 `src/rtsUiKit/java/com/gtnhrts/rts/ui/kit/{canvas,text,layout,hit,widget,anim,pixel}/**` 23文件；`src/rtsPureTest/java/com/gtnhrts/rts/test/ui/kit/` 7测试类；本交接。未写/改 `kit/theme/**`（P105已有）、`rtsUiCore/**`、API/构建/CI/旧UI/旧测试/语言/资源；零MC/Forge/GL/Gson/LWJGL/旧代码。

## 文件与公开接口（FQCN 前缀 `com.gtnhrts.rts.ui.kit`）

- **canvas（3）** `DrawOp(kind,rect,color,strokeWidth,radius,text,style,iconKey,secondary)`；嵌套 `DrawOp.DrawOpKind {FILL_RECT,STROKE_RECT,FILL_ROUND_RECT,STROKE_ROUND_RECT,LINE,TEXT,ICON,PUSH_CLIP,POP_CLIP}`；`secondary` 为 `Rect`，仅 LINE 存平移后的终点坐标 `(x2,y2,0,0)`，其余null。`DrawList(List<DrawOp>)`不可变，`bounds()`并为内容包络（POP_CLIP/零高TEXT不影响正向范围）。`Canvas2D()`/`Canvas2D(width,height)`：`clear(argb)`用构造宽高；`fillRect/strokeRect/fillRoundRect/strokeRoundRect/drawLine(x1,y1,x2,y2,argb,sw)/drawText(TextLayout.Result,TextStyle)/drawText(String,Rect,TextStyle)/drawIcon(iconKey,Rect,tint)/pushClip/popClip/pushTranslate/pop`；`finish()`/`ops()`/`currentClip()`/`clipDepth()`/`invalidOps()`。pushTranslate在记录期累加展平；pushClip记录与当前裁剪求交后的有效裁剪（嵌套可查询）；非法矩形忽略并记invalidOps，负/NaN线宽或半径钳0并记，pop空记invalidOps不抛；TEXT按行输出线框(height0)+style，P107据字体度量渲染；`clear`未设宽高则忽略记invalid。无GL/纹理/字体加载。
- **text（4+枚举）** `TextMeasurer {double width(String,double fontScale); double lineHeight(double); double charWidth(int codepoint,double);}`由P107实现；`TextStyle(fontScale,colorArgb,shadow,align)`规范化非正/NaN fontScale→1，align null→LEFT；`TextAlign {LEFT,CENTER,RIGHT}`；`TextLayout.layout(measurer,text,fontScale,maxWidth,maxLines,align)`→嵌套 `Line(text,x,y,width)` / `Result(lines,width,height,truncated)`。`\n`强制换行、段落内空白折叠成单空格、首尾去空白；CJK/全角逐字素断行，拉丁按空格贪心，超长token按grapheme硬断，不拆代理对/组合簇；`maxLines`超限用U+2026截断末行并减字素确保宽<=maxWidth，`truncated=true`；空/非有限/<=0 maxWidth返回空Result(0,0)；`Result.width`为最宽行实际宽（不是maxWidth），height=行数*lineHeight；对齐x为相对maxWidth的LEFT0/CENTER居中/RIGHT靠右。P107实现measurer抛异常不吞（本包不catch）。
- **layout（5+枚举）** `Insets(top,right,bottom,left)`非有限/负→0；`Viewport(uiWidth,uiHeight,pixelsPerUiUnit,offsetX,offsetY,fallback)`+嵌套 `Point`，`Viewport.of(fw,fh,guiScale,dpr)`正常ppu=scale*dpr、ui=fw/ppu、offset0；任一非有限/<=0或ui<480或<270→fallback：有效fw/fh时ppu=min(fw/480,fh/270)（否则1），ui=fw/ppu,fh/ppu，offset=(fw-480*ppu)/2,(fh-270*ppu)/2；`code()` fallback→`RTS-UI-007`；`screenToUi/uiToScreen`→Point，`uiRectToScreen`→Rect；严格互逆。`LayoutSpec(id,direction,gap,padding,width,height,flex,columns,children,visible)`+嵌套 `Direction {ROW,COLUMN,STACK,GRID}`；width/height<=0/非有限=auto；`leaf/row/column/withVisible`便利。`LayoutResult(boxes Map,immutable,overflowIds,valid,code,contentWidth,contentHeight)`。`LayoutEngine.layout(root,available)`：非法available(非有限/非正/null)→回退Rect(0,0,480,270)、valid=false、code RTS-UI-007；root 固定尺寸>avail或子盒越父盒加入overflowIds且valid=false/code007（不抛，保留盒子）；ROOT auto=可用尺寸；ROW/COLUMN按可见子固定数/ flex分摊剩余（gap/padding后>=0），固定子超出仍报overflow；STACK同content区叠放、可固定宽高、忽略gap；GRID columns>0否则按1，等宽列、行高=该行子固定高最大值或内容区均分默认；visible=false不生成box不占位；contentWidth/Height=max(root尺寸,子右/下相对avail.x/y)。STACK子对齐/滚动由调用方嵌套处理，窄窗分页不由本包硬编码。
- **hit（2）** `HitRegion(id,bounds,clip,zOrder,enabled)`虚拟像素；`HitTester()`/`HitTester(List)`/`add`/`regions()`/`hit(uiX,uiY)→Optional<HitRegion>`：仅enabled、点在bounds与clip内（半开区间 `[x,x+w),[y,y+h)`，有限正尺寸）、zOrder最高，同z后加入者胜；非有限/越界/禁用/裁剪外empty。`hover/pressed`清理属P104/P108。绘制/命中共用Viewport/布局输出。
- **widget（7）** `ButtonModel(id,labelKey,label,enabled,variant,hovered,pressed,focused)`+嵌套 `ButtonVariant {PRIMARY,SECONDARY,GHOST,DANGER}`；不可变wither `withHovered/withPressed/withFocused/withEnabled`；disabled记录pressed强制false；label null→空串。`ButtonPainter.paint(canvas,model,bounds,style,measurer)`用ThemeStyle属性键（无硬编码色值，0=ghost透明）：PRIMARY accent、DANGER danger、SECONDARY bg.panelAlt+border、GHOST透明；disabled背景panelAlt/文字text.muted/无按压；hover/pressed/focused用focus边框（pressed激活时边框加粗），focused另画内收1px focus环；radius.md/border.width/spacing/font.scale只读metric；文字CENTER经TextLayout；无快捷键提示文案。`TextInputModel`可变：构造 `(maxLength,multiline,placeholder)` / `(initial,maxLength,multiline,placeholder)`；`text/caret/selectionAnchor/preedit/composing/maxLength/multiline/placeholder/codePointLength/hasSelection/selectionStart/selectionEnd/selectedText`；`setText/insert/backspace/deleteForward/deleteSelection/moveCaret(int codePoints)/select(anchor,focus)/selectAll/setComposing/setPreedit/commitPreedit/cancelPreedit`。caret/selection为UTF-16 offset且保持码点边界；maxLength按码点且插入截断；非multiline把CR/LF规整空格；insert替换选区分码点；backspace/deleteForward按码点；`setPreedit`只存显示串，`commitPreedit()`返回并清预编辑不写提交text，`cancelPreedit()`清预编辑及composing；外部负责setComposing/insert真正候选；预编辑不计长度。`TextInputPainter.paint(canvas,model,bounds,style,measurer,focused)`画底/边/文本/选区/占位/预编辑下划线/仅focused光标，不解析按键/IME所有权。`ListModel(items,selectedId,hoveredId,rowHeight,overscan)`不可变+嵌套 `Item(id,label,enabled)`/`VisibleRange(startIndex,endExclusive){count,isEmpty,contains}`；`visibleRange(scroll,viewportH)`按ScrollState.offset与rowHeight+overscan O(1)只给索引区间，不遍历全部items；`visibleItems/withSelected/withHovered`。`ListPainter.paint(canvas,model,scroll,bounds,style,measurer,emptyText)`pushClip，仅可见范围绘制行/选中panelAlt+focus边/悬停border/禁用text.muted/空态文本muted，不绘制全量。`Scrollbar(ThemeStyle)` `minThumb()`=max(spacing*2,1)；静态`maxOffset/clampOffset`；`thumbRect(track,content,viewport,offset)`垂直、minThumb钳制、offset钳[0,max]、内容<=视口或<=0时thumb占满；`offsetForDrag(pointer,track,content,viewport)→double`中心拖动fraction钳0..1；`scrollByWheel(offset,delta,content,viewport)`钳[0,max]；与P104 ScrollState的int[0,max]口径一致（几何为double，接线时取整）。`ListPainter`/Scrollbar不修改模型或ScrollState。
- **anim（1）** `Animator()`/`Animator(MotionSpec)`；`start(id,from,to,durationTicks,Easing)`、`tick(long now)`、`value(id)→double`（未知NaN）、`current(id)→OptionalDouble`、`isActive(id)`、`cancel(id)→boolean`、`remove(id)`、`ids()`、`enabled()`。内部单调 `now=max(now,tickNow)`；duration<=0或MotionSpec.enabled=false立即终值；重复start从该id当前采样值起（即使传入不同from也不跳变），替换动画；tick按Easing.apply(elapsed/duration)插值并在到/过终值时clamp到to并停用；cancel采样当前值并保留（不跳变），之后value仍返回保留值；完成保留终值；不读墙钟/不建线程。
- **pixel（1）** `PixelAlign.snap(v,ppu)=rint(v*ppu)/ppu`（v/ppu非有限或<=0时fail-closed：v有限原样，否则0）；`snapRect(rect,ppu)`对左/上/右(原x+w)/下(原y+h)各自snap再求宽高（>=0，无1px缝）；`hairline(ppu)=1/ppu`非法→1；只对几何对齐。

## 偏离 / caveat

1. **文件数口径**：包说明§3/§10称“24个源文件”，但§3精确清单及所有命名仅23个（canvas3+text4+layout5+hit2+widget7+anim1+pixel1=23）。我严格按清单23新增、不私加第24路径；`Direction`嵌套于`LayoutSpec`、`ButtonVariant`嵌套于`ButtonModel`、`DrawOpKind`嵌套于`DrawOp`（无顶层枚举文件），TextAlign为顶层enum。已早报总控。
2. API细节为包内自定并在上披露：DrawOp.secondary为Rect仅LINE终点；Canvas2D宽高构造/clear行为；TextLayout.Result.width为最宽行实际宽、高度按行数*行高、空maxLines等；Scrollbar为double几何、垂直单轴；ListModel.Item为嵌套record；TextInputModel为可变类。未新增rtsApi类型；如P107/P108期望不同签名，按上述适配，不改API/本包外文件。
3. `TextMeasurer`无生产默认实现、无字体文件读取；`DrawList`无GL渲染；所有真实字体度量/图标纹理/半透明/像素观感/分辨率/实机须P107/P147实现验证；本包**未实机、未打包**，无第三方依赖。
4. 文本空白仅按字符`isWhitespace`折叠为空格并逐段处理；组合字素用`BreakIterator`字符实例，避免拆代理对/组合序列；单个grapheme本身宽于maxWidth时无法在物理上不越界，会独占一行（最小溢出）属边界解释。P107真实字体返回异常不吞。
5. `TextInputPainter`按单行垂直居中/多行文本仍用度量高度近似光标（光标x按committed caret前缀宽）；真实双向/复杂脚本/多行换行光标由P108/P107以后按需要增强；预编辑只显示不写值，真正commit由外部insert。
6. `LayoutEngine`将任意overflow置valid=false+RTS-UI-007（除正常无溢出）；STACK不做子align/交叉轴拉伸策略（固定或填满content）；GRID行高默认均分内容区，若固定高超出可能overflow报告；`contentWidth/Height`含root尺寸与子相对外延（并非仅子内容包围）。不硬编码窄窗断点。
7. ButtonPainter只读ThemeStyle令牌；0为透明ghost/无背景。Hover/pressed区别采用focus边框/加粗而非硬编码混色，真实视觉调优P107/P147可验证。ListPainter只绘可见区间，60fps性能无实机benchmark。
8. 未改README（P106§3禁止本包外docs），仅本交接。

## 验证证据

> TEMP ASCII镜像 `p106-build-ascii` + 当前会话离线完整 `GRADLE_USER_HOME`；JDK25 daemon/JDK17 工具链。

| 验证 | 命令 | 结果 |
|---|---|---|
| P106 定向纯测（最终源码） | `gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.kit.*" --console=plain` | `BUILD SUCCESSFUL in 31s`；本包7类 **20 tests /0 failures/0 errors/0 skipped**：Canvas2DTest2、TextLayoutTest3、LayoutEngineTest4、UiLayoutHitTest4、WidgetModelTest3、UiAnimationTest2、PixelAlignTest2。pattern另命中既有P105 `theme.UiThemeKitSpecTest`4，共24 PASSED，不是本包新增。覆盖§6全部12边界：3分辨率×3 DPR互逆/绘制命中同变换；非法/过小viewport居中fallback RTS-UI-007；CJK/拉丁/超长token/grapheme/空白折叠/maxLines省略/对齐；ROW/COLUMN嵌套/flex/gap/padding/invisible/grid；非法available及溢出valid=false+code+ids；重叠命中/裁剪外/禁用/同z后加入；按钮Style键/禁用/焦点环/只主题色；TextInput码点/代理对/选区/删除/maxLength/预编辑不写值；1000项只算可见范围+选中/悬停/禁用/空态绘制；滚动条thumb钳制/拖拽/wheel/内容小于视口；动画0/关闭/重复start/cancel/tick跳变；所有ppu下rect/物理边界/hairline。 |
| 全树门禁（最终提交树） | `gradlew.bat compileRtsUiKitJava r2Check --console=plain` | **BUILD SUCCESSFUL in 1m 47s**；JUnit XML `rtsPureTest` **149 classes /622 tests /0 failures /0 errors /0 skipped**（主线602 + P106 20；含P016 ArchUnit/UI1/Language/边界守卫全绿），`r2Test` **30 classes /99 tests /0 failures/0 errors/0 skipped**；合计 **721 PASSED/0 FAILED**。 |
| 静态/越界 | `git diff --cached --check`、文件清单/import搜索 | 新增23生产+7测试+1交接；rtsUiKit新源码零 MC/Forge/GL/Gson/LWJGL/旧 `com.gtnhrts.*`/`core.store|task|sched|ledger|action|functional`/automation；无静态可变态/时钟/线程/IO；测试仅纯值/fake TextMeasurer；未改theme/P104/P105/API/构建/CI/旧代码。 |
| 实机 | — | **未实机**（纯命令列表/布局/命中/模型；真实字体度量、图标、GPU/半透明/像素观感由P107/P147验收）。 |

## 回执 / 给后继

```text
P106 回执
- 结论：DONE_WITH_CAVEAT（自验/整树全绿，待总控复核；未实机）
- 写集：23生产 +7纯测试 +本交接；无构建/API/旧文件修改；未改kit/theme
- 测试：P106 7类20/20；整树 rtsPureTest 622/0（149类）、r2Test99/0（30类），合计721/0
- 偏离：§3文字24 vs明确路径23→按23路径，枚举嵌套归属；API细节见上；未实机
- 给后继：P107 实现 TextMeasurer + 消费 DrawList/DrawOp（TEXT op style/fontScale/align，LINE secondary终点，PUSH/POP_CLIP，ICON iconKey由宿主解析）；P108/P109 组合 LayoutSpec/Viewport/LayoutEngine→HitRegion/HitTester/ButtonModel/TextInputModel/ListModel/Scrollbar/Animator；P104 ScrollState仅只读用于List/Scrollbar；真实输入仍走P104 InputRouter/P107，本包无host/IME状态机。
```

## 下一步

- 待总控复核合入；若有签名/契约调整以总控裁决为准，可在本包写集内追加修正提交，不改其它包。
