# P116 · NEI 集成、按钮、收藏、搜索回退

| 字段 | 值 |
|---|---|
| 包 ID | P116 |
| 名称 | NEI 集成、按钮、收藏、搜索回退 |
| 模块 | UI / 默认 `ui` + `main` 兼容 |
| 重要度 | P1 |
| 波次 / 并行组 | W5 / W5-F |
| 顺序 | 见 `03` |
| 前置包 | P029、P076、P110 |
| 后继影响 | P147（S02/S15）、P151 |
| 写集 | `src/rtsUi/java/com/gtnhrts/rts/ui/compat/nei/**`；`src/main/java/com/gtnhrts/forge/compat/nei/**`；`src/main/resources/mixins.gtnhrts.rts.nei.json`（仅如需）；`src/test/java/com/gtnhrts/rts/ui/compat/nei/**`；`src/minecraftTest/java/com/gtnhrts/rts/ui/compat/nei/**`；lang `ui.nei.lang` |
| 完成后仓库状态 | 有 NEI 时配方页/收藏联动可用；无 NEI 时 R2 搜索/收藏/下单/选方仍工作；不因 NEI 缺失/版本不符崩溃；不误触 NEI 输入/快捷键 |

## 1. 目的与四层边界

**做什么**：将 R2 配方/物品/流体搜索与 NEI 联动：NEI 配方页上的 `R`/选数入口（只对可验证配方）、R2 收藏与 NEI 收藏互读（仅当可读）、从 NEI 选中物品/流体发起到 R2 搜索/下单（经 P110 视图/命令）；无 NEI 时隐藏入口并让 R2 自有搜索可用；处理 NEI 布局让位、焦点/输入优先级、键冲突。

**不做什么**：不改 NEI 源码/配方数据；不做 NEI 插件/依赖必需；不写 NEI 收藏格式（只读/只通过 NEI API）；不自动下单/不绕过确认；不把 NEI 列表当库存；不实现所有 NEI 版本；不测团队/服务端；不引入外部库。

**以什么形式**：`NeiBridge`（可选探测/版本/入口）；`NeiRecipeActions`（页/按钮/回调）；`NeiFavorites`（只读/兼容）；`NeiLayout`（避让/缩放/焦点）；`main/forge/compat/nei` 只做事件/反射/可选 mixin（仅当 API 不足）；`mixins.gtnhrts.rts.nei.json` 只在确需注入时创建，并在 P001 动态 manifest 下；无 NEI 时全部入口 `available=false`。

**做到什么程度**：NEI 存在时可从配方页选配方/数量并进入 R2 树/收藏；NEI 不存在时 R2 搜索/收藏/选方/下单完全可用；NEI 版本不符/反射失败 → 诊断/降级，不崩溃；NEI 输入焦点/搜索框/文本输入时 R2 不抢键；布局在窄窗/缩放不重叠；所有入口只读/发命令，不直接开工/扣库存。

## 2. 上下文与接口

- `C07`（UI/输入/界面）、`C03`（输入所有权）、`C04`（配方/选择）、`C08`（不适用 AI API）、`C09`（收藏数据）；`P076` 搜索、`P077` 收藏、`P110` 配方页、`P107` 输入/宿主、`P029` 物品键、`P046` 交互（不直接）。
- 类型（UI 侧）：`NeiBridge`（`available()`, `version()`, `registerButton`, `readFavorites`, `selectedRecipe`）；`NeiEntry`（item/fluid/recipe/quantity）；`NeiActionResult`（opened/incompatible/error）；`NeiInputPolicy`（焦点/键盘/鼠标/IME）。
- 事件：NEI 配方页渲染/按键（如可用）→ R2 按钮/快捷；点击 → `UiCommand`（`rts.recipe.open`/`rts.favorite.toggle`/`rts.plan.select` 等，由 P110/P077 注册）；不直接执行任务。
- 收藏：R2 收藏是权威；NEI 收藏只读导入/显式导出（若 API 可写）；不依赖 NEI 存储；冲突不自动覆盖；不同版本字段缺失 → 跳过/报告。
- 输入：NEI 持有时不抢；R2 输入优先级按 C03/C07；NEI 搜索框/IME 组合时 Enter 不触发 R2；Esc 逐层；NEI 未打开/不可用不拦截。
- 布局：NEI 侧栏宽度/缩放通过 UI 布局避让；窄窗分页；不覆盖 NEI 控件；不因 NEI 隐藏而错位。
- 失败：NEI 缺失 → 入口隐藏；版本不符/反射异常 → 诊断；按钮动作失败 → 提示，不重试/不假成功；缺 API → 降级/不注册。
- 实机：NEI 版本/布局/输入法/收藏/配方页；记录 NEI 版本；未实机不宣称。
- Mixin：仅当 NEI 无公开入口且必须时使用，遵循 C10；配置只列该 area；无 NEI 时不得加载/报错；P016 检查。

## 3. 边界表

| # | 情况 | 期望 |
|---:|---|---|
| 1 | NEI 未安装 | 桥不可用；入口隐藏；R2 搜索/收藏/下单正常 |
| 2 | NEI 版本不符/反射失败 | 诊断；降级；不崩溃 |
| 3 | NEI 搜索框/IME 输入 | R2 不抢键；Enter 不误下单 |
| 4 | NEI 打开/焦点 | R2 输入让出；Esc 逐层；不抢指针 |
| 5 | 从 NEI 选配方 | 只进入 R2 树/预览；不直接开工/扣料 |
| 6 | 选数/数量非法 | 校验拒绝；不创建任务 |
| 7 | 收藏互读 | 只读/显式；冲突不覆盖；无 NEI 仍可用 |
| 8 | 布局重叠/缩放 | 避让/分页；命中与绘制一致；不遮 NEI |
| 9 | NEI 关闭/重开 | 页面/搜索状态保留；不残留按钮/监听 |
| 10 | 按钮动作失败 | 提示；不重试/不假成功 |
| 11 | 无 API/版本过新 | 降级/报告；不强行注入 |
| 12 | 团队/服务端 | 不涉及；无网络/团队功能 |

## 4. 验证与交付

- 纯/无 NEI 测试：桥不可用/隐藏入口/R2 搜索回退；布局/输入策略；收藏冲突。
- MC 测试：NEI 在/不在/版本 fail（用 fake/类加载）；实机：真实 NEI 配方页/收藏/输入法/窄窗；记录版本；未实机标注。
```powershell
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.compat.nei.*" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.compat.nei.*" --console=plain
```
- GitHub 交付：分支 `pkg/P116-ui-nei`；PR `[P116] NEI 集成与搜索回退`；标签 `r2` `wave-5` `priority-p1` `module-ui`；不改 NEI/旧代码/API/build/CI（除本包 mixin 资源/静态清单按 C10）；不新增依赖；不写团队/服务端；缺 API 写 BLOCKED。回执：NEI 版本/测试、无 NEI 回退、布局/输入证据、未实机项。
