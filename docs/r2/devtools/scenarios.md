# DevTools 回放/故障场景（P141 示例）

以下均为纯模型/测试示例，不触碰真实存档或网络。

## 1. 任务与迟到回执

`task` 事件入 PENDING → `receipt(status=SUCCEEDED)` 入 SUCCEEDED → 第二个 `receipt` 输出 `LATE_RECEIPT_DROPPED`，终态保持。记录字段只保留脱敏元数据/摘要。

## 2. 取消/急停

未提交 `instruction` 被 `cancel` 后为 CANCELLED，后续同目标 `instruction` 被 IGNORED_TERMINAL；不重新入队。`EMERGENCY_STOP` 故障在 EXECUTING 上为 UNCERTAIN，仅核对，不重放。

## 3. 文件/磁盘/窗口故障

`DISK_FULL`/`FILE_WRITE_FAILURE` 返回 ROLLED_BACK 并保留先前状态；`WRONG_WINDOW`/`WINDOW_REUSE`/`CURSOR_CHANGE` 返回 NEEDS_ATTENTION；`WINDOW_REJECT` 拒绝且不更改原状态；`CONTAINER_PARTIAL`/`UNCONFIRMED`/`NETWORK_TIMEOUT`/`NETWORK_DISCONNECT` 返回 UNCERTAIN，无假成功、不自动重试。

## 4. 确定性回归夹具

同一 `ReplayTrace + ReplayPlan` 的 `ReplayPlayer.Result.resultDigest` 固定；`ReplayClock` 起点/步进固定；`ReplayPlan.randomSequence` 用固定 seed；故障预算 `count` 耗尽后恢复普通路径，不依赖真实墙钟/调度线程。

## 5. 记录/导出检查

`DevtoolsModule` 默认关闭 → `enable` 后订阅真实 `InMemoryEventBus` → 记录 task/instruction 元数据与 diagnostic → 容量溢出丢最旧计数 → `export(...,confirmed=true)` 需确认且受 maxBytes 限制 → 输出无 token/address/坐标明文；`disable` 后退订，后续事件不增长。

## 6. 非实机声明

所有场景为无头单元/纯回放；未在客户端/服务端实机运行，未采真实玩家轨迹，未向磁盘/网络注入故障；导出字符串未接文件系统/上传。
