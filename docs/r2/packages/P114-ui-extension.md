# P114 · 插件页宿主、贡献注册与 UI 后端兜底

| 字段 | 值 |
|---|---|
| 包 ID / 名称 | P114 · 扩展宿主（插件页/面板/覆盖层/命令贡献注册、权限与冲突、UI 后端选择与无 UI 核心兜底） |
| 模块 / 源集 | `ui` / `rtsUi`（`ui/ext`：零 MC/Forge/业务实现 import；页面经 P108 契约、覆盖层经 `Overlay`、命令只描述不执行） |
| 重要度 / 波次 / 并行组 | P1 / W5 / W5-E |
| 实现顺序 / 前置包 | 114 / P007、P104、P107（CSV）；消费 P108 `CommanderPage`/`CommanderPageRegistry`、P113 `Overlay`/`OverlayZOrder`、P104 `UiRuntime`、P107 `HostServices`/`HostCommandBridge`、P015 命令表、P008 `ExtensionRegistry`（实现）、P115 模块管理只读 |
| 写集 | 新增 `ui/ext/**`、3 个 r2Test 测试、1 个纯测试 `UiNoBackendFallbackTest`、`ui.ext.lang`；不写页面业务/外壳/宿主/覆盖层绘制/命令 handler/核心快捷键 |
| 完成后状态 | 模块页面/面板/覆盖层/命令贡献经扩展点注册、校验、启停与卸载隔离；扩展页可挂载到指挥台；后端唯一选择与不可用原因可验证；无 UI 时本包不拦不吞、核心 `P`/`Shift+P`/`/rts2 stop` 仍可用；不新增 API 类型/PageId/命令 handler |
| 引用不重定义 | `api.ui.UiBackend/UiState/UiHost/Overlay/OverlayKind/PageId/UiCommand/UiResult`、`api.ext.ExtensionPoint/Contribution/ExtensionRegistry`（C07/P007）、`api.module.ModuleId`、`api.nav.InputOwner`（C03/P003）、P108 `CommanderPage`/`CommanderPageRegistry`/`CommanderPageContext`、P113 `Overlay` 约定/`OverlayZOrder`、P107 `HostServices`/`HostCommandBridge`；不新建模块/权限/命令/页面/团队类型 |

## 1. 四层边界
- **做什么**：UI 扩展宿主：定义页面/面板/覆盖层/命令贡献点并桥接 `ExtensionRegistry`；校验 owner/命名空间/前缀/重复/冲突/优先级/模块状态与授权；把扩展页注册到 P108 页面容器、面板挂到页面容器/扩展页、覆盖层发布为 `Overlay`、命令贡献只登记 UI 描述（type/labelKey/参数白名单/危险与确认标记）；模块禁用/卸载时隐藏并撤销贡献、保留数据、不自动重开；UI 后端选择：单一 `UiBackend`（`ServiceLoader`）、`rts.ui.backend` 生效需重启、`available()==false`/缺失/多后端/初始化失败 → `RTS-UI-001` 与无 UI 兜底；扩展页不可用/失败隔离与占位。
- **不做什么**：不实现任何业务页面/面板内容（P109–P113/P115/P119/P127/P133）；不实现 `CommanderShell`/页面容器/输入/IME/渲染（P108/P107）；不绘制覆盖层（P113）；不注册/执行命令 handler（P015/业务模块）；不实现 core 的 `P`/`Shift+P`/`/rts2 stop`（P019/P044/P015）；不写 `TaskService`/`StoragePort`/`WorldQuery`/`InteractionPort`/业务 store；不改 `ExtensionRegistry`/`ServiceRegistry`/`CommandBus` 实现；不做团队/房间/邀请/服务端/网络/权限类型；不新增 `PageId`（扩展页只能 `rts.<module>.<page>`）。
- **以什么形式**：`com.gtnhrts.rts.ui.ext` 的 `UiExtensionPoints`（贡献点 ID/类型）、`UiExtensionHost`、`ExtensionRegistryAdapter`、`ContributionValidator`/`ContributionIndex`、`ModulePageHost`/`ModulePanelHost`/`ModuleOverlayHost`/`ModuleCommandHost`、`UiBackendRegistry`/`UiBackendSelection`/`NoUiFallback`、`UiExtensionViewState`；贡献均为 `Contribution<T>` 不可变值，`value` 不持 live 业务对象；无全局静态/单例缓存/ThreadLocal；回调边界 try/catch。
- **做到什么程度**：`r2Test` 的 `UiExtensionRegistryTest`/`UiExtensionConflictTest`/`UiExtensionLifecycleTest` 与 `rtsPureTest` 的 `UiNoBackendFallbackTest` 绿；`r2Check` 绿；扩展页/面板与 P108、覆盖层与 P113/P107、命令描述与 P015/P108 的联调由对应包与 P147 验收；真实模块/后端切换需重启的实机项交 P147，本包**未实机**。

## 2. 上下文（只读）
- C07（U2/U7/U10/U12、M1–M4、`RTS-UI-001/002/003/005/007`、`RTS-MOD-010/011`）、C08（扩展模块最小权限/隔离/失败；不新增权限枚举/团队/服务端）、ADR-11/12（单后端、切换需重启、无 UI 核心兜底）、P007（`ExtensionPoint`/`Contribution`/`ExtensionRegistry`/`UiBackend`）、P104（层栈/页态/输入路由）、P107（`HostServices`/`HostCommandBridge`/覆盖层钩子/默认后端）、P108（`CommanderPage`/`CommanderPageRegistry`/命令栏）、P113（`Overlay`/`OverlayZOrder`）、P115（模块管理只读）、P008/P015（只读接缝）、P026（视图）、P142/P147；不读旧插件/扩展/后端源码。
| 接缝 | 本包提供/约束 | 对方职责 |
|---|---|---|
| P007/P008 `ExtensionRegistry` | 贡献点与 `Contribution` 注册/查询；owner 校验；冲突/越权拒绝并 `RTS-MOD-010` 语义 | 注册表实现、权限授予、模块使能/状态/数据保留；不复制 API 类型 |
| P108 页面容器 | `ModulePageHost` 把扩展页（`rts.<module>.<page>`）注册进 `CommanderPageRegistry`；页实现 `CommanderPage`，只用只读上下文 | 容器/页签/焦点/页态/确认弹层/命令输入；不 import 具体模块页 |
| P113/P107 覆盖层与宿主 | `ModuleOverlayHost` 只发布 `Overlay`（owner/kind/z 按 P113）；`HostServices`/`HostCommandBridge` 为唯一出口 | 统一绘制/输入捕获/命令幂等/执行；P114 不自绘、不执行 |
| P015/业务模块 | 命令贡献只登记 UI 描述（type/owner/labelKey/argKeys/dangerous/requiresConfirm），handler 由 owner 模块向 P015 注册；P114 不注册、不执行 | 命令注册/校验/权限/执行/幂等；命令 type 冲突/越权 `RTS-MOD-010` |
| P107/无 UI 兜底 | `UiBackendRegistry` 选唯一后端、`rts.ui.backend` 需重启生效；无 UI 时不拦不吞、只报原因 | `McUiBackend`（默认）实现；core `P`/`Shift+P`/`/rts2 stop`/错误提示/日志 |

## 3. 精确写集（新增；其它路径一律禁止）
```text
src/rtsUi/java/com/gtnhrts/rts/ui/ext/
  UiExtensionPoints.java UiExtensionHost.java ExtensionRegistryAdapter.java ContributionValidator.java
  ContributionIndex.java UiPageContribution.java UiPanelContribution.java UiOverlayContribution.java UiCommandContribution.java
  ModulePageHost.java ModulePanelHost.java ModuleOverlayHost.java ModuleCommandHost.java
  UiBackendRegistry.java UiBackendSelection.java NoUiFallback.java UiExtensionViewState.java
src/test/java/com/gtnhrts/rts/ui/ext/
  UiExtensionRegistryTest.java UiExtensionConflictTest.java UiExtensionLifecycleTest.java
src/rtsPureTest/java/com/gtnhrts/rts/test/ui/UiNoBackendFallbackTest.java
src/main/resources/assets/gtnhrts/rtslang/{en_US,zh_CN}/ui.ext.lang
```
- 语言键：`rts.ui.ext.title`、`page.unavailable`、`page.conflict`、`panel.empty`、`overlay.unsupported`、`command.unknown`、`command.denied`、`backend.unavailable`、`backend.selected`、`backend.none`、`backend.restartRequired`、`contribution.rejected`、`module.disabled`、`data.retained`、`state.unavailable`；双语言同键、UTF-8 无 BOM；不改其它 `ui.*.lang`/语言总表。
- 禁止：修改 `build.gradle.kts`/CI/旧 UI/旧测试/P007 API/P104–P113/P115 文件；新增依赖、配置键（`rts.ui.backend` 由 P008/P115 声明，本包只读）、`PageId`、命令 handler、`api.*` 类型、权限枚举、`RTS-*` 码；`ui.ext` import MC/Forge/业务实现；团队/服务端类型/协议。

## 4. 类型与契约
- 冻结引用：`UiBackend{id,available,state,attach,detach,onInput,tick}`、`UiHost`、`UiState`、`Overlay`/`OverlayKind`/`Rect`、`PageId`、`UiCommand`/`UiResult`、`ExtensionPoint<T>`/`Contribution<T>`/`ExtensionRegistry`、`ModuleId`；`InputOwner` 只取 `com.gtnhrts.rts.api.nav.InputOwner`（C03/P003）；不新增 `UiBackend` 别名（不建 `RtsUiBackend`）、不改 `PageId` 集合、不新增权限/模块/团队类型；扩展页 `rts.<module>.<page>` 符合 C07 `PageId` 规则（`[a-z0-9._-]`、≤64）。
- 贡献点（`UiExtensionPoints`，ID 冻结）：页面 `rts.ui.page`（`UiPageContribution`）、面板 `rts.ui.panel`（`UiPanelContribution`）、覆盖层 `rts.ui.overlay`（`UiOverlayContribution`）、命令 `rts.ui.command`（`UiCommandContribution`）；`ExtensionPoint.type()` 与贡献值类型一致；ID 全局唯一，按 `(point, owner, id)` 去重；不新增扩展点；AI 专属扩展点按 C08 由 P130+ 定义。
- `ContributionValidator`：owner 必须等于调用方 `RtsContext.moduleId()` 且模块 `ENABLED`；页面 ID 为 `rts.<module>.<page>` 且不撞内置 `home/tasks/recipe/storage/build/settings` 或他人页面；面板/覆盖层 ID 与命令 type 落在 `rts.<module>.` 命名空间且符合 P015 `<area>.<action>` 形状（以 P015 实际校验为准）；页面 `order` 稳定、`priority` 大者先；缺失/非法/冲突/越权/未授权 → 拒绝且**不改变已有实现**、`RTS-MOD-010` 语义 + 1 条诊断，不抛穿；`DISABLED`/`UNAVAILABLE`/`FAILED` 模块不实例化/不注册/不加载其贡献类；回调异常仅该模块熔断，其他模块/核心/帧继续，不自动无限重试。
- 贡献值（不可变 record）：`UiPageContribution(PageId page, ModuleId owner, String titleKey, int order, int priority, CommanderPageFactory factory)`、`UiPanelContribution(UiPanelId id, ModuleId owner, PageId hostPage, String titleKey, int order, int priority, UiPanelFactory factory)`（`UiPanelId` 为本包内部实现类型，不进 API）、`UiOverlayContribution(String id, ModuleId owner, OverlayKind kind, double zOrder, boolean passThrough, OverlayDataFactory factory)`、`UiCommandContribution(String type, ModuleId owner, String labelKey, List<String> argKeys, boolean dangerous, boolean requiresConfirm)`；factory 只在挂载时调用一次、不读业务实现；覆盖层只读静态数据、不含 token/坐标/聊天/异常文本；命令贡献不含 handler、`confirmToken`、参数值。
- `UiBackendRegistry`/`UiBackendSelection`：`ServiceLoader<UiBackend>` 发现；按 `rts.ui.backend`（默认 `default`，键由 P008/P115 声明，本包只读）选唯一后端；同一时刻仅 1 个；0 个/目标缺失/依赖不符/`available()==false`/初始化失败 → 不 `attach`/不开屏/不注册入口/NEI 监听/钩子/扩展，`RTS-UI-001` + 原因 + `NoUiFallback` 状态；>1 候选未配置/冲突 → 拒绝随机选择、`RTS-UI-001` 并保留无 UI 兜底；切换后端/启用需重启（ADR-11），运行期不切换；`available()` 可变只在启动完成前判定；后台/启动失败不影响 core。
- `UiExtensionViewState`：扩展页/面板的选中、折叠、页内返回层、过滤、草稿走 P104 `PageStateStore`/`DraftStore`（`ui-state`）；扩展页路由/返回栈由 P104 导航，P114 不新建路由；不存 token/敏感参数/坐标/业务对象；扩展卸载后其页态保留不删；重开/重进世界保留界面态、业务由新快照核对。
- `NoUiFallback`：只报告/记录无 UI 原因与状态（`RTS-UI-001`），不实现核心快捷键、不拦 `P`/`Shift+P`/`/rts2 stop`/错误提示/日志；无后端时不注册扩展、不加载扩展类、不创建钩子/consumer；`UiNoBackendFallbackTest` 在 `rtsPureTest` 以 core 既有纯入口（P015/P019/P044 落盘签名）与本地 fake `UiBackend` 验证无 UI 兜底，不依赖 `rtsUi` 类、不实现核心行为。

## 5. 实现规格
- **扩展注册/发现与隔离**：`UiExtensionHost.attach(ExtensionRegistry)` 只查询/校验已贡献项，不在 `onLoad` 建线程/开监听；`ExtensionRegistryAdapter` 把 `Contribution<T>` 映射为内部索引；贡献到达顺序不影响最终排序（`priority` 降序、再按稳定贡献序/`order`、ID）；重复/冲突拒绝不替换先到者；`contributions` 返回不可变列表；不修改 P008 实现、不缓存跨会话、不把 `value` 当 live 对象；模块只能贡献自身命名空间且已启用/已授权，越权/未授权拒绝并 `RTS-MOD-010` 语义诊断；贡献/工厂/渲染/回调逐项 `try/catch` → 1 条诊断 + 占位/跳过，不拖垮帧/事件链/主线程、不无限重试；禁用后不写其配置/数据/页面贡献、数据保留（P008）。
- **页面贡献/挂载**：`ModulePageHost` 把 `rts.<module>.<page>` 注册到 P108 `CommanderPageRegistry`；页签排内置页之后按 `order` 稳定；扩展页实现 `CommanderPage`，只用 `CommanderPageContext`；P114 不 import 具体模块页；模块禁用/卸载撤销页签并隐藏，当前页即该扩展页→导航回 `home`（`RTS-UI-002` 语义）、释放捕获/悬停，不残留死页签；页工厂抛异常→1 条诊断+错误占位，不拖垮外壳；重进世界保留界面态、业务由新快照核对。
- **面板贡献**：`ModulePanelHost` 把面板挂到已注册页面/扩展页容器；面板 ID `rts.<module>.<panel>`，只读视图/页态/命令出口与页面相同；不新增页面、不占导航页签；渲染异常隔离为错误占位；关闭/卸载清悬停与捕获；不读业务实现/世界。
- **覆盖层贡献**：`ModuleOverlayHost` 只把贡献的 `Overlay`（kind/z/`passThrough`/owner/数据）经 P107 运行时/`UiHost` 发布到 P104 层栈，由 P113 统一绘制；P114 不自绘、不自建捕获；数据为只读快照，不含 token/坐标/聊天/异常文本；非法 kind/`modal+passThrough`/越界 → 拒绝并诊断；模块卸载/禁用清其 owner 覆盖层并释放悬停/捕获；本地化由发布者给键。
- **命令贡献**：`UiCommandContribution` 只登记 UI 描述，供 P108 命令栏/页面命令入口发现与确认判定；不注册 `CommandBus` handler、不执行、不代理、不校验业务参数；handler 由 owner 模块在 P015 注册（冲突/越权由 P015/P008 拒绝 → `RTS-MOD-010`）；未知命令/参数/越权/过期令牌 → `RTS-UI-003`；`requiresConfirm`/`dangerous` 必须走 P108 确认弹层；`confirmToken` 不进贡献描述/Overlay/文案；模块禁用后其命令描述隐藏、入口不可用，已提交命令不收废、不重放。
- **后端/无 UI 兜底**：启动解析 `rts.ui.backend`；恰好 1 个候选且 `available()==true` 才 `attach`；0 个/`available()==false`/加载失败/依赖不符 → `RTS-UI-001` + `NoUiFallback`，不实例化屏幕、不注册入口键/NEI 监听/渲染钩子/扩展类，不改变 core 的 `P` 暂停、`Shift+P` 急停、`/rts2 stop`、错误提示与日志；多后端未配置/冲突 → 拒绝随机选择并兜底；后端切换/启用需重启；`attach/detach` 幂等；无 UI 时扩展贡献保留数据但不加载，重启恢复后重新校验。
- **输入优先级/IME/NEI**：扩展页仅经 P108 `CommanderPageContext` 使用 P104 输入路由；优先级 `IME_COMPOSING > TEXT_FIELD > MODAL > POPUP > OVERLAY > NEI > PAGE > WORLD` 由 P104 判定，P114 不新增 owner/consumer/快捷键；扩展页文本输入按 IME 规则（`keyCode==0` 一次、组合态 `Enter` 只上屏）；NEI 拥有输入时扩展页/面板不抢键/焦点；零 NEI import/监听/刷物；无 NEI 时扩展页/面板/覆盖层/命令全可用；`AUTOMATION_GUARD` 不参与。
- **错误**：`RTS-UI-001` 后端缺失/不可用/加载失败（本包报告，不替换 core 兜底）；`RTS-UI-002` 扩展页未注册/已卸载或非法路由→回退 `home`（P104/P108）；`RTS-UI-003` 命令/贡献入口被拒（非法/越权/过期令牌由 P015 回填）；`RTS-MOD-010` 贡献冲突/越权；`RTS-MOD-011` 扩展页资源/图标缺失→占位+诊断（P011/P008）；`RTS-UI-004/005/007/008` 按 P104/P105/P107/P108 既有语义；不新增 `RTS-*` 码、不改 `RTS-MOD-*` 义；诊断字段仅 owner/贡献点/id/reason 白名单，不含 token/密钥/业务参数/坐标/聊天/异常文本；文案只取语言键，缺键回退英文（P011）。

## 6. 边界表（10 条；每条至少 1 个无头测试）
| # | 输入/触发 | 必须结果 | 测试 |
|---:|---|---|---|
| 1 | 模块贡献页面/面板/覆盖层/命令：owner 不匹配、命名空间越界、页面 ID 撞内置/他人、命令 type 冲突 | 拒绝且不改已有实现；`RTS-MOD-010` 语义+1 条诊断；不抛穿、不随机覆盖先到者 | `UiExtensionConflictTest` |
| 2 | 重复贡献同 `(point, owner, id)`、贡献顺序变化、`priority` 相同 | 先到者不变或按契约拒绝；最终排序确定（priority 降序+稳定序）；`contributions` 不可变、无重复 | `UiExtensionRegistryTest` |
| 3 | 模块 `DISABLED`/`UNAVAILABLE`/`FAILED` 或未启用就贡献 | 不实例化/不注册/不加载其页面/面板/覆盖层/命令；无页签/入口；不写其数据；核心/其他模块正常 | `UiExtensionLifecycleTest`、`UiExtensionRegistryTest` |
| 4 | 模块运行期禁用/卸载/重新启用；当前页正被展示 | 页签/面板/覆盖层/命令入口撤销、当前页回 `home`（`RTS-UI-002`）、释放捕获/悬停；数据保留；重启用后重新校验、不自动执行旧动作、无残留监听 | `UiExtensionLifecycleTest` |
| 5 | 扩展页/面板/覆盖层/命令工厂或渲染回调抛异常 | 仅 1 条诊断、该模块/该页错误占位或跳过；外壳/其他页/帧/主线程继续；不无限重试 | `UiExtensionConflictTest`、`UiExtensionLifecycleTest` |
| 6 | 扩展页输入：IME 组合态 `Enter`、`keyCode==0`、B/P/K、NEI 聚焦、`Esc` | 组合态 `Enter` 只上屏、下一次非组合 `Enter` 才动作；字符一次；NEI/TEXT_FIELD 优先、扩展页不抢键；`Esc` 逐层退出 | `UiExtensionLifecycleTest`、`ImeHostBridgeTest`（P107）、`NeiRoutingTest`（P116） |
| 7 | 命令贡献：未知/越权/过期令牌、`requiresConfirm`、禁用模块的命令、`confirmToken` 展示 | 只登记描述、不执行；确认经 P108 弹层；`RTS-UI-003`/`RTS-MOD-010`；禁用后入口隐藏、已提交不放废/不重放；令牌不进描述/Overlay/文案 | `UiExtensionRegistryTest`、`CommandInputTest`（P108） |
| 8 | 后端：0 个/`available()==false`/加载失败/依赖不符/多后端冲突/UI 禁用 | 不 `attach`/不开屏/不注册入口/监听/钩子/扩展；`RTS-UI-001`+原因；无 UI 时 `P`/`Shift+P`/`/rts2 stop`/错误提示/日志仍可用；不随机选后端 | `UiNoBackendFallbackTest`、`UiHostInputTest`（P107） |
| 9 | 切换后端/启用/禁用运行期生效、`attach/detach` 重复 | 运行期不切换/不重载；需重启（ADR-11）；`attach/detach` 幂等；不残留屏/监听/线程；数据保留 | `UiExtensionLifecycleTest` |
| 10 | 扩展页/面板试图直读业务/世界/`CommandBus`/MC，或发未贡献命令；无 UI；团队/服务端类型尝试加入 | 无访问权；只读快照+`UiCommand`、经 `HostServices` 出口；ArchUnit/编译阻止；无团队/服务端类型/协议；无 UI 不加载、核心兜底 | `UiExtensionConflictTest`、`UiBoundaryArchTest`（P107）、`UiNoBackendFallbackTest` |

## 7. 施工步骤
1. 落 `UiExtensionPoints`/贡献 record/`ContributionValidator`/`ContributionIndex`/`ExtensionRegistryAdapter` 与 `UiExtensionHost` 骨架；用 fake `ExtensionRegistry` 写 `UiExtensionRegistryTest`（#2）与 `UiExtensionConflictTest`（#1/#5）；再落 `ModulePageHost`/`ModulePanelHost`/`ModuleOverlayHost`/`ModuleCommandHost`，接 P108 注册/上下文、P113 `Overlay`、P107 命令出口，写 `UiExtensionLifecycleTest`（#3/#4/#6/#9）与命令描述用例（#7）。
2. 落 `UiBackendRegistry`/`UiBackendSelection`/`NoUiFallback` 与 `ui.ext.lang` 双语键；写 `UiNoBackendFallbackTest`（#8）与后端冲突/重启用例；跑 `r2Test`/`rtsPureTest`/`r2Check`；P108 注册/命令栏、P113 覆盖层、P107 后端/钩子、P015 命令表任一未落盘/不匹配→停回报 `CONTRACT-GAP`/`BLOCKED`，不改对方。

## 8. 验证命令（仓库根；在项目根执行（若工作目录含非 ASCII 字符导致 Gradle worker/argfile 失败，改用纯 ASCII 工作副本或 ASCII 映射路径；不要把个人路径写入脚本/文档））
```powershell
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.ext.*" --console=plain
.\gradlew.bat rtsPureTest --tests "com.gtnhrts.rts.test.ui.UiNoBackendFallbackTest" --console=plain
.\gradlew.bat r2Test --tests "com.gtnhrts.rts.ui.*" --console=plain
.\gradlew.bat r2Check --console=plain
```
- 期望：3 个 ext 测试与 1 个纯测试绿；`r2Test` 全量在 P107–P113 合入后通过；`r2Check` 绿；`ui.ext` 零 MC/Forge/业务实现 import、零团队/服务端类型；**实机未做**（真实模块扩展页/面板、后端切换需重启、无 UI 启动由 P147 记录）。

## 9. GitHub 交付
- 分支 `pkg/P114-ui-extension` 从最新 `rewrite-v2` 拉出，只含 §3 写集；提交 `feat(r2-ui): add extension host, contribution registry and UI backend fallback`；PR 标题 `[P114] 插件页宿主、贡献注册与 UI 后端兜底`；标签 `r2` `wave-5` `priority-p1` `module-ui`；里程碑 `R2 W5`；正文按 `04 §5.2`：17 源 + 3 无头测试 + 1 纯测试 + 2 语言片段、C07 U2/U7/U10/U12 与 M1–M4 映射、贡献点/命名空间/权限/冲突、单后端与无 UI 兜底、与 P007/P008/P015/P104/P107/P108/P113/P115/P119/P133 接缝、命令输出、未实机声明；不合并、不 force push；不修改 P007/P008/P015/P104/P107/P108/P113/P115、`rtsApi`、构建、CI、旧 UI/旧测试或他人语言片段；发现缺口→`CONTRACT-GAP`/`BLOCKED`。

## 10. 红线与回执
- 红线：只写 §3；不写业务页面/面板/命令 handler/覆盖层绘制/外壳/宿主/核心快捷键；不 import 业务实现/世界/MC（`ui.ext` 仅经 P108/P107/P113 契约）；不注册 `CommandBus` handler、不执行、不代理命令；不绕过扩展点直接注册页面/命令/覆盖层；不新增 `PageId`/`api.*` 类型/权限枚举/`RTS-*` 码/配置键；不建团队/房间/邀请/服务端/网络/权限类型；不随机选后端、不运行期切换、不伪造 `available()`；无全局静态/单例/ThreadLocal；不自动重试、不删模块数据；不改冻结 API、构建、CI、旧 UI/旧测试。
- 回执（`04 §5.4`）：结论 `DONE`/`DONE_WITH_CAVEAT`/`BLOCKED`；实际文件与 §3 对照；`r2Test`/`rtsPureTest`/`r2Check` 命令与通过/失败数；实机“未做（交 P147）”；偏离（无/列表）；未解决（P108 页面注册/命令栏消费接口、P113 覆盖层入口/z 档位、P107 后端发现/钩子、P015 命令 type/area 归属、P008 `ExtensionRegistry` 实际签名、`rts.ui.backend` 键归属）；给后继接口：`UiExtensionPoints` 贡献点与 record、`ModulePageHost`/`ModulePanelHost`/`ModuleOverlayHost`/`ModuleCommandHost`、`UiBackendRegistry`/`NoUiFallback`、`ui.ext.lang` 键。
