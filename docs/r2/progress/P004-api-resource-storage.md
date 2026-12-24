# P004 · API 资源、仓储与预留 — 交接

- 状态：**DONE · 已合入本地 `rewrite-v2` @ `4cbb21a`**（分支提交 `509dcb7`/`502e1dc`；总控 2026-12-24 16:31 复核 `r2Check` 通过并随远端快进推送）
- 分支 / worktree：`pkg/P004-api-resource-storage` @ `.agents/worktrees/rewrite-v2`
- 最后更新：2026-12-24 16:30（Asia/Hong_Kong）
- 前置与当前依赖是否已合入：P002、P003 已合入 `rewrite-v2`（基线 `bf16505`，含 P012）
- 执行者：桃酥（dsh-4）
- 实际写集：仅新增 `src/rtsApi/java/com/gtnhrts/rts/api/{resource,storage,ledger}/` 的 32 个 `.java`；另加本交接与进度总览。未改 C02/C01、P001–P003、P012、构建或旧代码。

## 交付内容

- `api.resource`（7）：`ResourceKind`、`Unit`、`ResourceKey`、`ItemKey`、`FluidKey`、`ResourceAmount`、`MatchMode`。
- `api.storage`（16）：`Source`、`Confidence`、`StorageId`、`StorageRef`、`SlotRef`、`StorageEntry`、`StorageSnapshot`、`StorageProvider`、`StorageService`、`TransferPolicy`、`TransferStep`、`TransferPlan`、`ReceiptState`、`TransferReceipt`、`TransferStatus`、`TransferResult`。
- `api.ledger`（9）：`ReservationId`、`ReservationKind`、`ReservationState`、`ReservationRequest`、`Reservation`、`ClaimState`、`SupplyClaim`、`ReservationDeniedException`、`ReservationLedger`。
- FQCN、record 组件顺序、枚举常量顺序、接口签名逐项照 **C02 §2**（`api.storage.Confidence{CONFIRMED,OBSERVED,ESTIMATED,UNKNOWN}` 独立于 `api.world.Confidence`；无 `StorageSource/StackSpec/AvailabilityQuery` 别名）。
- `ItemKey` 实现 `kind=ITEM/unit=COUNT/canonical="i:<len>:<itemId>:<meta>:<len>:<normalizedNbt>"`；`FluidKey` 实现 `kind=FLUID/unit=MB/canonical="f:<len>:<fluidName>:<len>:<normalizedNbt>"`，长度按 UTF-16 `String.length()`（与 P030 `ResourceKeyCanonical` 冻结编码一致；不做 NBT 规范化）。
- `ResourceAmount.items/fluid` 绑定 `COUNT/MB`；`TransferPolicy.exactDefault()` 返回 `EXACT, allowPartial=false, wholeStackOnly=false, wholeContainerOnly=false, maxSteps=64, timeoutTicks=200`；`Reservation.remaining() = reserved-confirmed-released-lost`（loaded 含于 remaining）。
- `ReservationDeniedException` 携带 `RTS-RES-NNN`、`messageKey`、不可变 `args`，提供单参/两参/带 args/带 cause 的公开构造（单参仅带错误码，`messageKey` 为空串）；`ReservationLedger` 声明 C02 全部 19 个方法签名（含 `noteInFlight/clearInFlight/createClaim/deliverClaim/consumeClaim/releaseClaim/loseClaim`）。
- 值对象防御：非空/非负/单位匹配/任意集合保序不可变；`Reservation` 校验 `confirmed+released+lost <= reserved`；`TransferReceipt` 校验 `confirmed+lost <= requested`；`SupplyClaim` 校验 `delivered+consumed <= amount`；`TransferResult` 校验任一 `UNCONFIRMED` 收据时 status 必为 `UNCERTAIN`；`ReservationRequest` 要求 `amount>0` 且 STOCK/TOOL 有具体 `sourceSlot(index>=0)`。

## 验证证据（命令 + 结果）

> 无头，在 TEMP 纯 ASCII 构建镜像（真实 ASCII 目录副本 + ASCII `GRADLE_USER_HOME`）运行；实际任务 `gradlew.bat ... --console=plain`。

| 验证 | 命令/方式 | 结果 |
|---|---|---|
| 纯 API 编译 | `gradlew.bat compileRtsApiJava --console=plain` | `> Task :compileRtsApiJava`；`BUILD SUCCESSFUL in 18s`；新增 3 包输出 32 个顶层 `.class` |
| 公共签名清点 | JDK `javap -classpath build/classes/java/rtsApi -p` 对 3 包 32 类型 | 32 顶层 public 类型 = 17 record + 10 enum + 4 interface + 1 exception class（9 ledger 含 1 class）；字段/访问器/方法签名与 C02 §2 一致，含 `ReservationLedger` 19 方法 |
| 依赖边界 | 扫描 3 包全部 `import` | 仅 `java.util.*` + `com.gtnhrts.rts.api.{core,resource,storage}.*`；无 MC/Forge/LWJGL/Gson/JUnit/旧代码依赖 |
| 值对象临时探针 | TEMP 中临时 `P004Smoke.java`（JDK 25，针对 `build/classes/java/rtsApi`，未入库） | `P004_SMOKE_OK types=[i:20:minecraft:iron_ingot:0:0:, f:5:water:0:, 10, 4]`：Item/Fluid canonical/kind/unit、ResourceAmount 工厂/单位不匹配、枚举顺序、SlotRef -1 合法/-2 拒绝、Snapshot/Step/Plan 复制与索引、Receipt 上界、UNCERTAIN 聚合、ReservationId 小写 canonical、Reservation.remaining 部分确认、SupplyClaim 上界、异常单参/带 args 构造与不可变 |
| 静态卫生 | `git diff --check`、逐文件 UTF-8/BOM/ASCII/forbidden import 扫描 | 无空白错误、无 BOM、源码纯 ASCII、越界 import 0 |
| 实机 | — | **未实机**（纯 API 契约，无观察/转移/预留运行时；归 P017/P030–P038/P041–P049，按 `04 K10` 记录） |

## 偏离与回执

```text
P004 完成回执
- 结论：DONE_WITH_CAVEAT
- 写集：32 个 api/{resource,storage,ledger} API 文件 + 进度交接文档；无越界源码
- 验证：compileRtsApiJava BUILD SUCCESSFUL（18s）；32 顶层类型 javap 核对；TEMP 值对象探针 P004_SMOKE_OK；无头测试未写入（C02 冻结测试归实现包）
- 实机：未实机（纯契约，无观察/转移/账本行为）
- 偏离：
  1) C02/P004 §5 明确冻结 ItemKey/FluidKey.kind/unit/canonical 与 Reservation.remaining 公式、工厂方法，按契约实现这些成员方法体（§1“无方法体”仅理解为不含业务执行逻辑）。
  2) C02 只限定 TransferPolicy.exactDefault() 的 maxSteps>0/timeoutTicks>0，未给这两个正整数默认值；本包取 64/200，flags=EXACT,false,false,false。
  3) 为值对象增加基本构造校验/防御性拷贝；为 ReservationDeniedException 增加便利公开构造（C02 仅冻结访问方法）。
- 未解决：无契约缺口；远端 GitHub 推送仍受凭据/网络限制，待有权限环境推送本地 rewrite-v2。
```

## 未完成 / 下一步

- 待总控合入 `rewrite-v2`；之后 P005/P017/P030/P032/P038/P042/P049 等按 C02 实现并自行补冻结测试。
- 给后继：`api.resource.*`、`api.storage.*`、`api.ledger.*`；canonical 编码由 P030 交叉校验；`api.storage.Confidence` 与 `api.world.Confidence` 不互换。
