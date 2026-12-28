# P103 FormationVerifier copyIndex 多副本验收集成 hotfix

- 状态：**已合入本地 rewrite-v2 @5dcffc08（非编号 hotfix；审计#4）**。分支 `pkg/P103-copyindex-hotfix`，HEAD `e65263de`（修复 `f125af58` + 测试 `e65263de`）；基 `b2898d41`（代码 `1ff6abf7`）。
- 根因：`src/rtsArchitect/java/com/gtnhrts/rts/architect/build/diag/BuildAcceptanceVerifier.java` 每 StructureSpec 只调用 `formationVerifier.verify(spec,site,0,world)`，多副本（ArraySpec copies>1）只看 copyIndex0，其余副本未成型仍可能给 FORM/ACCEPTED。
- 修复：`BuildAcceptanceVerifier` 按 Plan/ArraySpec 计算 copies；每个 StructureSpec 对 `copyIndex=0..copies-1` 全部调用注入的真实 FormationVerifier；任一返回 INCOMPLETE/UNKNOWN/异常或非 FORM 则聚合非 FORM，不 accepted、不缓存成功；copy 计数非法(<=0)按 UNKNOWN RTS-BLD-014 failclosed；未改 P085/P090/FormationVerifier 本身或任何 API。
- 测试：`src/test/java/com/gtnhrts/rts/architect/build/diag/BuildAcceptanceMultiCopyTest.java` 5测，覆盖多副本全FORM才FORM、第二副本INCOMPLETE/UNKNOWN不accepted、表单副本原绿、异常/非FORM等。
- 总控独立复核：`compileRtsArchitectJava r2Check --offline --no-daemon` BUILD SUCCESSFUL in3m30s：**2941 PASSED/0 FAILED = 纯1419 + r2Test1522**（334纯/326 r2套件bad0；BuildAcceptanceMultiCopyTest5全绿；P016/语言/源规则全绿）；相对合一前基线2936新增5测。
- Caveats：仅修复副本遍历语义；真实MC/世界/投影/WouldVerifier实机未验证；未新增API/未打包；无独立reviewer仅总控复核。