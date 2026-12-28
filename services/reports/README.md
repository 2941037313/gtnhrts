# 自动报错接收端

玩家只需要提供反馈时显示的报告编号。在 Cloudflare 控制台打开 **存储和数据库 → D1 → gtnhrts-reports → Studio**，选择 `recent_reports` 看最近的记录。时间按 UTC+8 显示。点开 `reports` 表，按 `id` 筛选该编号即可查看详细操作。

也可以在数据库控制台执行下面的查询。将 `123` 换成实际编号。

```sql
SELECT * FROM recent_reports LIMIT 25;
SELECT * FROM reports WHERE id = 123;
```

排查卡住的工序时，先读 `reason`、`context` 和 `details`，再对照 `events` 最后的几条交易和 `inventory` 里的物品。背包的 `bag[0]` 到 `bag[8]` 是快捷栏，`cursor[0]` 是光标物品。物品后的括号标明单只容器的流体种类与升数。日志中的 `CLICK_PENDING` 是客户端发出的点击，只有服务端确认和实际物品变化才能证明成功。

报告由公开客户端提交，可能有误。只把它当作排查线索，不要把坐标和背包原文贴到公开问题中。Worker 只提供 `POST /v1/reports` 和 `GET /health`。D1 的访问凭据只保存在 Cloudflare 侧。每天 UTC 03:13 清理超过 30 天的报告，另按编号保留最近 6,000 条。单个接收位置每分钟最多接收 30 次请求。

## 自行部署

使用 Node.js 24 和 Wrangler 4。运行 `node --test services/reports/worker.test.mjs` 验证接收、限流、清理和错误处理。测试只用内存中的 SQLite。

1. 在 Cloudflare 登录 Wrangler，创建 D1 数据库 `gtnhrts-reports`。
2. 把 `wrangler.example.json` 复制到版本库外。将 `main` 指向本目录的 `worker.mjs` 绝对路径，将 `database_id` 换成自己的 D1 编号。
3. 用 `wrangler d1 execute gtnhrts-reports --remote --config <配置路径> --file services/reports/schema.sql` 初始化数据库，然后用 `wrangler deploy --config <配置路径>` 部署。
4. 用新地址的 `/health` 核对服务状态。自行分发前同步修改客户端 `FaultReports.ENDPOINT` 和玩家说明，写明接收者。留空地址可禁用远程发送。不要把管理凭据放进客户端或提交到版本库。
