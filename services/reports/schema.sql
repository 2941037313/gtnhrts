CREATE TABLE IF NOT EXISTS reports (
    id INTEGER PRIMARY KEY,
    received_utc TEXT NOT NULL DEFAULT (datetime('now')),
    version TEXT NOT NULL,
    gregtech TEXT NOT NULL,
    type TEXT NOT NULL,
    reason TEXT NOT NULL,
    location TEXT NOT NULL,
    context TEXT NOT NULL,
    events TEXT NOT NULL,
    inventory TEXT NOT NULL,
    details TEXT NOT NULL,
    trace TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS reports_time ON reports(received_utc);

CREATE TABLE IF NOT EXISTS report_archives (
    report_id INTEGER PRIMARY KEY REFERENCES reports(id) ON DELETE CASCADE,
    received_utc TEXT NOT NULL DEFAULT (datetime('now')),
    byte_size INTEGER NOT NULL CHECK (byte_size BETWEEN 2 AND 524288),
    archive_gz BLOB NOT NULL CHECK (length(archive_gz) = byte_size)
);
CREATE INDEX IF NOT EXISTS report_archives_time ON report_archives(received_utc);

DROP VIEW IF EXISTS recent_reports;
CREATE VIEW recent_reports AS
    SELECT id AS 编号, datetime(received_utc, '+8 hours') AS 收到时间,
           version AS 模组版本, gregtech AS GT版本, type AS 类型, reason AS 原因,
           location AS 位置, context AS 任务,
           EXISTS (SELECT 1 FROM report_archives a WHERE a.report_id = reports.id) AS 含生产记录
    FROM reports ORDER BY id DESC;
