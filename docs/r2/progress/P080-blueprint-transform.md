# P080 · 旋转/镜像/阵列/第一角与控制器落点 — 交接

- 状态：**DONE_WITH_CAVEAT · 已合入本地 `rewrite-v2` @ `82c0f73`**（最终clean分支 `pkg/P080-blueprint-transform @ d3afcd0`，基5690a39，提交 `76af02e` feat / `bd9d483` test / `d3afcd0` docs；2026-12-25 12:52 总控复核合入；最新含P100/P038/P096/P054/P082/P077/P034/P121/P120/P053/P079/P125/P117/P047/P056/P106/P052/P033/P131/P016 ArchUnit主线实际 `compileRtsArchCoreJava r2Check --no-daemon` BUILD SUCCESSFUL 3m35s，**1214 PASSED/0 FAILED** = 纯测试797（既有778+P08019：TransformExhaustive4/AnchorFormula3/ArraySpec4/StateTransform2/BlueprintTransformer3/ControllerPlacement3；188纯套件bad0，P016 ArchUnit/语言/源规则全绿）+ r2Test417（既有）；与杏仁旧基线745+384+19=1148一致无回归。diff22路径=archcore.blueprint.transform15生产+6纯测试+交接，未改P079/P006/API/build/旧源/资源。**总控a153 192/48数学口径整改复核通过**：`TransformMath.allDescriptors()`明确只返192合法描述符；`uniqueTransforms()`按真实signed-axis permutation matrix返回48个canonical代表；`canonical(t)`按矩阵归一到唯一代表（proper mask0/improper mask1类）、`equivalent`按矩阵；`invert`/`compose(outer,inner)`返回48集内canonical，闭包/每T恰4描述符/192=48×4/恒等mask3==mask0反例均测试；`OrientationTable`仅24 proper方向查询，无把192当独立可应用变换的公共API；下游唯一/生成/导出/去重必须用canonical48。实现：T=R·F先镜后旋(mask1/2/4，越界位/同反轴002)、signed permutation long中间；TransformOptions为false default、BlueprintTransformer非法T002/multiblock mask非0未allowMirror003、size abs(T(size-1))+1、local/pivot/controller T、sourceLocals双向、BLOCKER valid=false清坐标、cancel抛CancellationException无半成品；StateTransform单面键/面集排序/conn改名/axis/half水平002/unknown props002、几何键变换而meta/roles/identity不改；FirstCornerMath调用P006 normalize；AnchorFormula C=W−T(P)/targetMinMax long每轴/controllerWorld=C+T(C)/溢出001不夹取；ArraySpecValidator/Expander/Layout/Placement/Overlap counts/零轴004/copies·placements007、含首份/负step、world boxes、同预期共享最低copy同结果不报issue、不同预期allow false→005BLOCKER/true→005WARNING、unique每world一条、overflow001清unique/cancel异常。Caveats接受并披露：StateTransform规范化geometry为大写Face/axis小写/half UP|DOWN，真实MC1.7.10 metadata/lowercase互转归P082/P093适配；BlueprintTransformer不重复完整P079 validator（输入按P079有效约定），invalid时coords可null须先valid；ArrayLayout.overlaps含同预期INFO；无材料表/放置/施工/MM/NBT/格式/实机，P081按unique计料不按copies乘；未实机/未打包/无独立reviewer仅总控复核)
- 分支/worktree：`pkg/P080-blueprint-transform` @ `.agents/worktrees/P080-blueprint-transform`；基于接单后本地最新 `rewrite-v2@5690a39`（含P079/P082/P054等）
- 执行者：杏仁（dsh-l2nba）；最后更新：2026-12-25 12:50
- 提交：`76af02e feat(r2-blueprint): add transform, array and controller placement math`（15生产）+ `bd9d483 test(r2-blueprint): cover 192 descriptors, canonical transforms, arrays and placement`（6纯测试）+ 本交接docs提交。
- 写集：仅新增 `src/rtsArchCore/java/com/gtnhrts/rts/archcore/blueprint/transform/`（15文件）+ `src/rtsPureTest/java/com/gtnhrts/rts/test/archcore/blueprint/` 六个新测试类 + 本交接。未改P079/P006/API/构建/CI/其它docs/资源；零MC/Forge/Gson/GT/旧代码/IO/时钟/线程；纯核心不跑r2Test但已额外跑整树。

## 关键裁决：192描述符 vs 48唯一变换（CONTRACT-GAP，已被总控a153接受）

包原文“24朝向×8镜像=192个唯一T”与 `T=R·F` signed-axis permutation 数学矛盾：192合法 `(forward,up,mirrorMask)` **描述符**中偶镜像(=两轴翻转)等价于某个旋转（例 identity SOUTH/UP mask3 X+Y翻转 = 绕Z旋转180 = forward SOUTH/up DOWN/mask0），实际不同矩阵仅 |O_h|=6轴排列×8符号=**48**，每个恰4个描述符等价（192=48×4）。总控a153裁决：**不伪造成192唯一T；保留192 descriptors合法，但唯一/可应用/枚举/导出语义按真实矩阵去重成48**。本实现：

- `TransformMath.validate(t)`：合法返回null，非法null/forward-up同/反轴/mask越界位→`RTS-BLD-002`；`isValid`；`identity()`=SOUTH/UP/0；`applyLong(t,x,y,z)`→long[3] 纯T=R(F(p))；`apply(t,GridPos)` int内安全否则ArithmeticException；`faceAfter`、`axisAfter(Axis)`/`axisAfter(String)`（x/y/z大小写入，lowercase出）；嵌套 `Axis{X,Y,Z}`。
- **`TransformMath.allDescriptors()`**：恰好192合法描述符（24正交朝向×mask0..7），显式“descriptors”名，不得当192独立几何变换。
- **`TransformMath.uniqueTransforms()`**：恰好**48**个唯一真实矩阵的canonical描述符（不可变缓存）；proper用mask0代表，improper用mask1代表；每类4个descriptors。仅此API用于生成/导出/枚举唯一变换。
- **`TransformMath.canonical(t)`**：按真实矩阵映射到48类中的唯一代表（小mask优先：proper→mask0、improper→mask1；若同mask多个orientation表示同矩阵取先序）；非法t抛IAE。`equivalent(a,b)` 按矩阵等价；`invert(t)` 返回48集内canonical逆元；`compose(outer,inner)`=先inner后outer，返回48集内canonical积；测试验证48×48组合闭合仍在48集。
- `OrientationTable`：24个合法proper `(forward,up)`，`all/size/identity/indexOf/orientation(int)/transform(int)`；identity `(SOUTH,UP)`；这是rotation查询表，不含8mirror；完整192描述符用`TransformMath.allDescriptors`。下游P082/P083/生成器/摘要若需要唯一T请用`uniqueTransforms()`/`canonical`，保真原始descriptor字段可保留但身份/去重必须矩阵canonical；不要因同矩阵不同descriptor产生重复或不同identity。
- 证据：TransformExhaustiveTest 192全valid/invertible/轴映射/往返；等价类48每类4；48集inverse/compose闭合；显式同T异descriptor例；非法002。

## 公开接口（FQCN `com.gtnhrts.rts.archcore.blueprint.transform`）

- **`TransformOptions(boolean mirrorAllowed)`**：`defaults()`=false、`allowMirror()`=true。**`TransformedBlueprint(source,transform,size,cells,sourceLocals,anchor,valid,issues)`**：sourceLocals是 `newLocal→originalLocal`；`sourceLocalOf/transformedLocalOf` 双向查询；valid=false强制cells/sourceLocals为空；集合不可变。**`BlueprintTransformer`**：`transform(Blueprint,Transform)`/`(…,TransformOptions)`/`(…,TransformOptions,CancelToken)`。校验T→002；multiblock(BlueprintRoles.isMultiblock)且mask!=0且!mirrorAllowed→003；size非正→006；local'=T(p)、size'=每轴abs(T(size−1))+1、pivot'=T(P)、controller'=T(c)（Optional）；每cell经StateTransform，任何blocker→`valid=false,cells/sourceLocals空`并保留完整issues；long中间量，T(P)/T(c)/T(local)/size超int→001；不夹取/不丢格/不改source/不改meta；token每cell及入口检查，取消抛CancellationException不产出半成品。identity转换返回原cells（不改大小写）且无blocker；不执行完整P079 validator（输入应已P079有效）。
- **`StateTransform.transform(BlueprintCell,Transform)`→`Result(cell,issues){valid()}`**：非法T→002；props表外key→002；单面 `facing/frontfacing/upwards_facing/cover_face/ae_facing/output_face` 按T映射；`cover_faces/connections`按逗号拆分、去重、映射后按Face枚举序（DOWN,UP,NORTH,SOUTH,WEST,EAST）输出大写逗号串；`conn_<FACE>`重命名`conn_<T(FACE)>`且值为boolean（true/false）；`axis` x/y/z按R无符号轴重映射输出小写；`half` UP/DOWN（入参接受UP/DOWN/TOP/BOTTOM）按局部面映射，若结果非UP/DOWN→002，输出UP/DOWN；非几何 `BlueprintKeys.NON_GEOMETRIC` props原样保留；config/beFields仅几何键变换，非几何原样；beFields几何值要求typed string，变换后重新规范编码，否则002；只返回issues无值泄露；任何blocker保留原cell（BlueprintTransformer会丢弃全部cells不给半成品）；identity且无blocker原样返回cell。**规范输出大写face**为P080内部canonical，P082/093真实MC metadata/lowercase还原由它们适配（见caveat）。
- **`FirstCornerMath`**：`normalize/ origin/ isReverse/ toLocal/ toWorld`；归一调用P006已实现 `FirstCorner.normalize()`（A=min，size=B−A+1，保留first、不丢最低层）；isReverse=first任一轴>second；toLocal=world−A、toWorld=A+local，int溢出抛ArithmeticException；极端框normalize由P006 IAE。**
- **`PositionResult(origin,world,Optional<GridPos> controllerWorld,Bounds targetBounds,List<BlueprintIssue> issues){valid(),targetMin(),targetMax()}`**：origin=C(target origin)，world=W(anchorCell)；invalid(001/002/006)时origin/targetBounds可null，必须先判valid；controllerWorld为空=无controller。**
- **`AnchorFormula`**：`position(Blueprint,Transform,GridPos W)` / `position(TransformedBlueprint,GridPos)`（invalid透传issues）；`controllerWorld(Blueprint,T,W)`→Optional；`controllerWorldAt(Blueprint,T,W,ArraySpec,kx,ky,kz)`→Optional；`fitsInt`。`C=W−T(P)`以long计算，检查T(P)、C、T(size−1)、C+T(size−1)、controller世界均int内否则001（不夹取）；`targetBounds`逐轴min/max of C and C+T(size−1)→Bounds，负轴时C可非min（测试）；controllerWorld=C+T(c)存在时，不把W当controller；identity默认pivot0 =>C=W。**
- **`ArraySpecValidator`**：`Validation(copies,issues){valid()}`；`validate(spec,sourceCellCount)`：count各轴<1→`RTS-BLD-004`（不是006/007）；>256→007；count>1且step轴0→004；copies>4096→007；copies×max(0,cells)>1048576→007；负step合法；count1忽略step；`copies(spec)`安全积；`single()`=(1,1,1,step0,false)。数组输入描述符本身未折叠。**
- **`ArrayPlacement(copyIndex,kx,ky,kz,sourceLocal,local,world)`**（local=transformed局部；sourceLocal=原局部）。**`OverlapDecision(worldPos,copyIndices,sameExpected,allowed,representativeCopyIndex,code,severity,detail)`**。**`ArrayLayout(transformed,anchorCell,targetOrigin,targetMin,targetMax,array,copies,placements,uniquePlacements,overlaps,controllerWorlds,issues,valid){arraySpanX/Y/Z}`**，构造强制invalid⇒uniquePlacements空；invalid时targetOrigin/targetMin/targetMax可null；valid时controllerWorlds长度=copies，每copy Optional controller world（无controller则全empty）；placements每copy×cell按(kz,ky,kx)展开；unique每world恰一个。**
- **`ArrayExpander.expand(TransformedBlueprint,GridPos,ArraySpec[,CancelToken])`**：transformed invalid/ArraySpec blocker/anchor invalid→invalid空placements；有效时遍历kz/ky/kx（copyIndex=kx+countX*(ky+countY*kz)），`world=C+local'+T(d(k))`；d(k)=k*step（count=1 d=0供一般式，但本实现count1直接走同式d=0）；负step合法；所有T(d)/base/end/controller/world int越界→001 invalid、unique空、placements可诊断保留；targetMin/Max聚合所有copy的`C+T(d(k))`与`+T(size−1)`（目标盒，允许空洞；边界盒而非仅已落格；尺寸/负轴精确，测试）；同预期=blockId+meta+props+config+beFields全等（roles不参与）→共享一次、代表最低copy、无005 issue、OverlapDecision sameExpected allowed INFO；不同预期且allowOverlap=false→005 BLOCKER invalid、unique空、placements保留；allowOverlap=true→005 WARNING、valid、代表最高copy、每world仍一条unique、OverlapDecision allowed WARNING；不变更源蓝图；无材料计数（P081按unique/最终动作计，不双扣）。token每copy/cell检查，取消抛CancellationException。**

## 偏离 / caveat / 接缝

1. **192/48**：如上，属包原文数学矛盾，总控a153已采纳实际矩阵48；所有唯一/枚举/逆/组合用canonical48，descriptor192只作合法描述符表。`allDescriptors()`与`uniqueTransforms()`命名明确；未提供把192当唯一的API。下游必须使用48集做生成/身份/去重；若需保留用户原descriptor可按原值显示/存储，但等价key需canonical矩阵。
2. **StateTransform值规范化**：与P082/P093的MC 1.7.10 metadata/lowercase属性互转不在P080；本包把geometry规范成Face枚举名大写（single/set/half=UP/DOWN），axis小写。`conn_*`按BlueprintKeys frozen只接受合法几何键（P079 `isGeometric`大写FACE后缀）；unknown props严格002不猜；config/beFields非几何原样不清洗（P079 validator负责其白名单/隐私）；identity转换不改写原props大小写。真实MC兼容由P082/P093适配；如后续需要lowercase输出，应另裁在适配层，不改本包frozen输出语义。
3. **P006 FirstCorner.normalize存在且调用**；极端int corner归一span溢出由P006抛IAE，非P080返回码（包明确001用于C/T/array与anchor公式溢出；测试覆盖该001与toLocal溢出异常）。FirstCornerMath不做世界/局部换算以外公式。
4. `BlueprintTransformer`不调用完整P079校验器（输入按P079约定已验证）；若输入外部非法meta/roles等，本包只按T/StateTransform/mirror规则判断，不重复P079职责。StateTransform blocker输出保留原cell但BlueprintTransformer级valid=false必清空cells/sourceLocals，ArrayLayout invalid必清空unique。
5. `AnchorFormula`/`ArrayLayout` invalid时坐标字段可null，下游P081必须看valid；`controllerWorlds` valid时长度=copies，早期invalid为空list。`PositionResult.targetBounds`是单copy目标盒；整个array的目标盒在ArrayLayout。
6. `ArraySpecValidator` count<1和zero-axis为004、copy/count/placement limits为007；`ArrayLayout.overlaps`也记录同预期共享（INFO，无issue）供证据，不仅冲突；P081/材料只读uniquePlacements，不应将同预期共享当冲突。allowOverlap警告005为WARNING，仍valid，由上层显式决定是否展示。
7. 未做任何MC/NBT/格式/方向metadata/差异/材料表/放置计划/占用/保护/结构成型/施工/布线/MM/实机；不声称施工/放置/实机通过。无实机/未打包。真实P081/P093/P101集成未做。**
8. 未改README/其它docs（本包§3禁其它docs）；仅本交接。基线5690a39高于派工时通知5a12c6e（接单时本地最新），已包含P079合入及之后文档/包，仍需总控合入复核。

## 验证证据

> 当前会话TEMP ASCII镜像 `p080-build-ascii` + 离线完整 `GRADLE_USER_HOME`；JDK25 daemon/JDK17工具链。

| 验证 | 命令 | 结果 |
|---|---|---|
| P080六类定向（最终源码） | `gradlew.bat rtsPureTest --tests "…TransformExhaustiveTest" --tests "…AnchorFormulaTest" --tests "…ArraySpecTest" --tests "…StateTransformTest" --tests "…BlueprintTransformerTest" --tests "…ControllerPlacementTest" --console=plain` | `BUILD SUCCESSFUL in 47s`；JUnit XML **6类19 tests/0fail/0err/0skip**：TransformExhaustive4、AnchorFormula3、ArraySpec4、StateTransform2、BlueprintTransformer3、ControllerPlacement3。覆盖§7全部12边界：192合法descriptor+48 canonical等价类4/逆组合闭合/非法002/同T异descriptor例/镜像先于旋转；第一角正反向跨轴归一/toLocal溢出；C=W−T(P)例/负轴targetBounds/controller通则/溢出001；阵列含首份/负step/零轴004/限额007/同预期共享最低copy/冲突005BLOCKER/allow005WARNING最高copy代表/只落一次/overflow001/cancel；几何全部键+conn+axis+half水平002+unknown002+meta/roles不变+config/BE几何；identity/rotation Blueprint级size/local/anchor/双向sourceLocals+multiblock默认003/allowMirror/无效002/溢出001/cancel无半成品；EBF/Railcraft/general pivot controller、controllerWorlds长度/rotated/negative extent/controllerWorldAt。 |
| 全树门禁（最终提交树） | `gradlew.bat compileRtsArchCoreJava r2Check --console=plain` | **BUILD SUCCESSFUL in 2m 5s**；JUnit XML `rtsPureTest` **181 classes /764 tests /0 failures/0 errors/0 skipped**（基线745+P08019；181套件bad0，P016 ArchUnit/Language/Source全绿），`r2Test` **85 classes /384 tests /0 failures/0 errors/0 skipped**；合计 **1148 PASSED/0 FAILED**。 |
| 静态/越界 | 文件计数/import/git diff --cached --check | 15生产（含package-info）+6测试+本交接；rtsArchCore transform只依赖api.blueprint/api.core.CancelToken/P079 model/JDK；零MC/Forge/GT/Gson/旧代码/自动化/UI/core.store/IO/时钟/线程；无新增RTS-BLD码/WARN；未改P079/P006/API/build/CI/其它docs。 |
| 实机 | — | **未实机**（纯数学/模型变换；无世界/发包/放置/施工/MM/捕获/真实MC）。 |

## 回执 / 给后继

```text
P080 回执
- 结论：DONE_WITH_CAVEAT（数学口径经总控a153裁决；自验/整树全绿待复核；未实机）
- 文件：15生产 archcore.blueprint.transform +6纯测试+本交接；只写本包
- 测试：P080 6类19/19；整树 rtsPureTest764/0（181类）、r2Test384/0（85类）合计1148/0
- 关键裁决：192合法descriptor≠192唯一T；实际48 canonical矩阵类、每类4；uniqueTransforms/canonical/invert/compose按48，allDescriptors按192查询；下游生成/导出/去重必须用canonical48。
- 实机：未做；范围外NBT/格式/meta方向/差异/材料/计划/占用/保护/施工/MM不作
- 给后继：P081 用 TransformedBlueprint（valid才消费；transform canonical身份）、ArrayLayout.valid/uniquePlacements/placements/overlaps/copies/targetMin/Max/controllerWorlds；材料按unique/最终actions计一次，不按copies乘；P101用A/C/transform/T(size)/arraySpan count−1(负step保符号)/controllerWorlds；P093/P082按canonical几何输出边界适配MC。
```

## 下一步

- 待总控复核合入；如要求调整public签名/48API可本包内追加修正，不改API/P079/其它包。未自行合并/push。
