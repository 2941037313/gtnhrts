# 自动报错接收端

玩家只需要提供反馈时显示的报告编号。在 Cloudflare 控制台打开 **存储和数据库 → D1 → gtnhrts-reports → Studio**，选择 `recent_reports` 看最近的记录。时间按 UTC+8 显示。点开 `reports` 表，按 `id` 筛选该编号即可查看详细操作。

也可以在数据库控制台执行下面的查询。将 `123` 换成实际编号。

```sql
SELECT * FROM recent_reports LIMIT 25;
SELECT * FROM reports WHERE id = 123;
SELECT report_id, received_utc, byte_size FROM report_archives WHERE report_id = 123;
```

排查卡住的工序时，先读 `reason`、`context` 和 `details`，再对照 `events` 最后的几条交易和 `inventory` 里的物品。背包的 `bag[0]` 到 `bag[8]` 是快捷栏，`cursor[0]` 是光标物品。物品后的括号标明单只容器的流体种类与升数。日志中的 `CLICK_PENDING` 是客户端发出的点击，只有服务端确认和实际物品变化才能证明成功。

`recent_reports` 的「含生产记录」为 1 时，可按同一编号查询 `report_archives.archive_gz`。这是 GZIP 压缩的 UTF-8 JSON，包含本次运行的计划、状态、预留和近期事件。`trimmed` 为 true 表示为满足体积限制裁掉了部分内容。记录器的内存队列本身也有限，不能据此断定更早的操作没有发生。

报告由公开客户端提交，可能有误。只把它当作排查线索，不要把坐标和背包原文贴到公开问题中。Worker 只提供 `POST /v1/reports` 和 `GET /health`。D1 的访问凭据只保存在 Cloudflare 侧。每天 UTC 03:13 清理两个表中超过 30 天的记录。主表保留最近 6,000 条报告，附表最多保留最近 500 份归档。删除旧归档不会删除报告，删除报告时关联归档一起清理。单个接收位置每分钟最多接收 30 次请求。

## 请求格式和限制

`POST /v1/reports` 接收 UTF-8 JSON。成功响应为 `201 {"id":123}`。两版都要求 `version`、`gregtech`、`type`、`reason`、`location`、`context`、`events`、`inventory`、`details` 和 `trace` 十个字符串，不接受额外字段。

- `schema: 1` 的请求体最多 48 KiB。
- `schema: 2` 允许增加 `archive`。省略或给空字符串时只写主表。其余情况使用标准 Base64，解码后最多 512 KiB，前两个字节必须为 `1f 8b`。原报告仍限 48 KiB，紧凑 JSON 请求体总计最多 748,217 字节。服务端只校验编码、大小和魔数，不解压。请限制解压输出大小，按不可信数据处理。

只使用 D1 存储。条数限制不能保证所有记录同时达到大小上限时都能写入。请在控制台监控[单库容量和配额](https://developers.cloudflare.com/d1/platform/limits/)。

## 自行部署

使用 Node.js 24 和 Wrangler 4。运行 `node --test services/reports/worker.test.mjs` 验证接收、限流、清理和错误处理。测试只用内存中的 SQLite。

1. 在 Cloudflare 登录 Wrangler，创建 D1 数据库 `gtnhrts-reports`。
2. 把 `wrangler.example.json` 复制到版本库外。将 `main` 指向本目录的 `worker.mjs` 绝对路径，将 `database_id` 换成自己的 D1 编号。
3. 用 `wrangler d1 execute gtnhrts-reports --remote --config <配置路径> --file services/reports/schema.sql` 初始化或升级数据库。已有部署只增加缺失的表和索引、刷新查询视图，先核对历史报告，再用 `wrangler deploy --config <配置路径>` 部署。
4. 用新地址的 `/health` 核对服务状态。自行分发前同步修改客户端 `FaultReports.ENDPOINT` 和玩家说明，写明接收者。留空地址可禁用远程发送。不要把管理凭据放进客户端或提交到版本库。
