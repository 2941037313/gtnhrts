# S02 仓储取放守恒（取7/放3、半栈、满包、光标） — NOT_RUN（实机）

- **状态：** NOT_RUN（实机）；无头预验 PASS_L（仅逻辑证据，不构成 PASS_R）
- **候选提交：** `1ea287882c334ae4cff16c487214ae6a4c48f34b`
- **候选 JAR：** 未打包、未安装（仅构建开发 jar `gtnhrts-0.2.0.5-dev.jar` 用于 manifest/refmap 校验，未安装）
- **环境：** 未启动 GTNH 客户端；未获打包/安装/实机授权；无隔离实例副本
- **执行者 / 日期：** 未执行 / 2026-12-29 UTC
- **复核者：** w8-reviewer（只读代码与无头复核；实机未执行）
- **无头预验证据：** Step1StorageTransferTest、OrderFetchStockSyncTest、Step1StorageRecoveryTest — 真实 WindowExecutor+StorageFlowWiring/TransferExecutor/ledger（fake bridge）：64→取7→放3 守恒、半栈、满包/满箱、光标占用、拒绝/超时/丢窗；真实点击/光标未实机。
- **阻塞原因：** 需要用户明确授权打包/安装，并在隔离 GTNH 实例执行本场景；本步按“未获授权不打包/不安装/不写实机通过”处理。
- **结论：** 实机门禁 NOT_RUN，不宣称通过/支持；补跑条件满足后须在真实客户端重新执行并回填本目录。
