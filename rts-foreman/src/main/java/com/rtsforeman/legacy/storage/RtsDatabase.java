package com.rtsforeman.legacy.storage;

import net.minecraft.client.Minecraft;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 统一 SQLite 数据库：{@code <mcDataDir>/config/gtnhrts/gtnhrts.db}。
 *
 * <p>所有持久化数据（工作区/工单/任务/工作排/建设订单/供电/维护/生产队列…）都进这一个库，按域分表。
 * 用 {@code schema_version} 表做逐版迁移；每个 DAO 拿 {@link #connection()}（或 {@link #tx} 事务助手），
 * 不再各写 JSON / properties。</p>
 *
 * <p>驱动 sqlite-jdbc 3.46.1.3 已内嵌在模组 jar 里。</p>
 */
public final class RtsDatabase implements AutoCloseable {
    /** 当前 schema 版本；每加一版在这里加 DDL。 */
    public static final int SCHEMA_VERSION = 9;

    private static RtsDatabase instance;
    private static volatile String lastError = "";

    private final Connection conn;
    private final File file;

    private RtsDatabase(File file) throws SQLException {
        this.file = file;
        if (file != null && file.getParentFile() != null) file.getParentFile().mkdirs();
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (Throwable ignored) {
        }
        this.conn = DriverManager.getConnection("jdbc:sqlite:"
                + (file == null ? ":memory:" : file.getAbsolutePath()));
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout=5000");
            st.execute("PRAGMA foreign_keys=ON");
        }
        migrate();
    }

    /** 测试 / 显式路径用。 */
    public static RtsDatabase open(File file) throws SQLException {
        return new RtsDatabase(file);
    }

    /** 游戏内默认库（懒加载单例）。mc 不可用 / 打不开时返回 null。 */
    public static synchronized RtsDatabase get() {
        if (instance != null) return instance;
        try {
            File f = defaultFile();
            if (f == null) return null;
            instance = new RtsDatabase(f);
            return instance;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            return null;
        }
    }

    /** 上次 {@link #get()} 失败的原因（空 = 没失败）。 */
    public static String lastError() {
        return lastError;
    }

    /** 默认库文件位置。 */
    public static File defaultFile() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.mcDataDir == null) return null;
            return new File(new File(mc.mcDataDir, "config/gtnhrts"), "gtnhrts.db");
        } catch (Throwable t) {
            return null;
        }
    }

    public Connection connection() {
        return conn;
    }

    public File file() {
        return file;
    }

    public static final class Tx implements AutoCloseable {
        private final Connection c;
        Tx(Connection c) { this.c = c; }
        public Connection connection() { return c; }
        @Override public void close() throws SQLException { /* caller commits in run() */ }
    }

    public interface TxBody<T> {
        T run(Connection c) throws SQLException;
    }

    /** 在一个事务里跑 body：成功 commit，抛异常 rollback。 */
    public synchronized <T> T tx(TxBody<T> body) throws SQLException {
        if (!conn.getAutoCommit()) return body.run(conn);
        conn.setAutoCommit(false);
        boolean ok = false;
        try {
            T r = body.run(conn);
            conn.commit();
            ok = true;
            return r;
        } finally {
            try {
                if (!ok) conn.rollback();
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    // ---------------------------------------------------------------- schema

    private void migrate() throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS schema_migrations (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)");
        }
        int current = 0;
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_migrations")) {
            if (rs.next()) current = rs.getInt(1);
        }
        for (int v = current + 1; v <= SCHEMA_VERSION; v++) {
            final int version = v;
            tx(c -> {
                applyVersion(c, version);
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("INSERT INTO schema_migrations (version, applied_at) VALUES (" + version + ", " + System.currentTimeMillis() + ")");
                }
                return null;
            });
        }
    }

    private static void applyVersion(Connection c, int version) throws SQLException {
        try (Statement st = c.createStatement()) {
            if (version == 1) {
                // ---- 当前工单 / 任务（可变，只放非终态） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS work_orders ("
                        + "id TEXT PRIMARY KEY, title TEXT, template TEXT, source TEXT, goal TEXT,"
                        + "state TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
                st.executeUpdate("CREATE TABLE IF NOT EXISTS work_tasks ("
                        + "id TEXT PRIMARY KEY, work_order_id TEXT NOT NULL, kind TEXT, title TEXT,"
                        + "state TEXT NOT NULL, phase TEXT, priority INTEGER NOT NULL DEFAULT 0,"
                        + "progress_done INTEGER NOT NULL DEFAULT 0, progress_total INTEGER NOT NULL DEFAULT 0,"
                        + "progress_unit TEXT, blocked_code TEXT, blocked_text TEXT, blocked_shortages TEXT,"
                        + "depends_on TEXT, parent_task_id TEXT, emitted_by TEXT, ref_id TEXT, detail TEXT,"
                        + "attempts INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
                st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_work_tasks_order ON work_tasks(work_order_id)");
                // ---- 历史工单 / 任务（终态归档，只插不改） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS work_order_history ("
                        + "id TEXT PRIMARY KEY, title TEXT, template TEXT, source TEXT, goal TEXT,"
                        + "state TEXT NOT NULL, failure_reason TEXT,"
                        + "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, finished_at INTEGER NOT NULL)");
                st.executeUpdate("CREATE TABLE IF NOT EXISTS work_task_history ("
                        + "id TEXT NOT NULL, work_order_id TEXT NOT NULL, kind TEXT, title TEXT,"
                        + "state TEXT NOT NULL, phase TEXT, detail TEXT, attempts INTEGER NOT NULL DEFAULT 0,"
                        + "finished_at INTEGER NOT NULL, PRIMARY KEY (work_order_id, id))");
                st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_work_history_finished ON work_order_history(finished_at DESC)");
                // ---- 状态流转事件（append-only，MES 追踪用） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS work_order_events ("
                        + "id INTEGER PRIMARY KEY AUTOINCREMENT, work_order_id TEXT NOT NULL,"
                        + "at INTEGER NOT NULL, from_state TEXT, to_state TEXT, reason TEXT)");
                st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_work_events_order ON work_order_events(work_order_id, at)");
                // ---- 工作排注册表 ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS work_rows ("
                        + "id TEXT PRIMARY KEY, world_key TEXT NOT NULL, dim INTEGER NOT NULL,"
                        + "area_label TEXT, area_min_x INTEGER, area_min_z INTEGER, area_max_x INTEGER, area_max_z INTEGER,"
                        + "facing TEXT, machine_y INTEGER, tier INTEGER, device_id TEXT, machine_count INTEGER,"
                        + "supply_x INTEGER, supply_y INTEGER, supply_z INTEGER,"
                        + "status TEXT NOT NULL, order_id TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
                st.executeUpdate("CREATE TABLE IF NOT EXISTS work_row_cells ("
                        + "row_id TEXT NOT NULL, kind TEXT NOT NULL, idx INTEGER NOT NULL,"
                        + "x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,"
                        + "PRIMARY KEY (row_id, kind, idx))");
            }
            if (version == 2) {
                // ---- 建设订单（BuildOrderStore 的 SQLite 权威存储；整条订单 JSON 放 json 列） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS build_orders ("
                        + "id TEXT NOT NULL, world_key TEXT NOT NULL, dim INTEGER NOT NULL, seq INTEGER NOT NULL,"
                        + "json TEXT NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY (world_key, dim, id))");
                st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_build_orders_world ON build_orders(world_key, dim, seq)");
            }
            if (version == 3) {
                // ---- 供电工单（PowerTicketStore 的 SQLite 权威存储） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS power_tickets ("
                        + "id TEXT NOT NULL, world_key TEXT NOT NULL, dim INTEGER NOT NULL, seq INTEGER NOT NULL,"
                        + "json TEXT NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY (world_key, dim, id))");
                st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_power_tickets_world ON power_tickets(world_key, dim, seq)");
            }
            if (version == 4) {
                // ---- 维护监视目标（StationWatchStore 的 SQLite 权威存储） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS station_watches ("
                        + "id TEXT NOT NULL, world_key TEXT NOT NULL, dim INTEGER NOT NULL, seq INTEGER NOT NULL,"
                        + "json TEXT NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY (world_key, dim, id))");
                st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_station_watches_world ON station_watches(world_key, dim, seq)");
            }
            if (version == 5) {
                // ---- 仓储/工作区配置（StorageAccessConfig 的 properties → key/value 表，SQLite 权威） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS storage_kv ("
                        + "world_key TEXT NOT NULL, dim INTEGER NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL,"
                        + "PRIMARY KEY (world_key, dim, key))");
            }
            if (version == 6) {
                // ---- 生产队列快照（ProductionQueue 的队列 JSON → SQLite 权威镜像） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS production_queue ("
                        + "world_key TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL)");
            }
            if (version == 7) {
                // ---- 生产域里经 SuccessfulRecipeRoutes.writeJson 写出的文件（样板/收藏 pin/禁用/成功路线）→ SQLite 镜像 ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS production_blobs ("
                        + "name TEXT PRIMARY KEY, json TEXT NOT NULL, updated_at INTEGER NOT NULL)");
            }
            if (version == 8) {
                // ---- 工作流型工单（v1：燃煤锅炉补煤）。完整记录（参数 + 节点运行态 + 最近任务）放 json 列。 ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS workflow_orders ("
                        + "id TEXT PRIMARY KEY, world_key TEXT NOT NULL, dim INTEGER NOT NULL,"
                        + "state TEXT NOT NULL, updated_at INTEGER NOT NULL, json TEXT NOT NULL)");
                st.executeUpdate("CREATE INDEX IF NOT EXISTS ix_workflow_orders_world"
                        + " ON workflow_orders(world_key, dim)");
            }
            if (version == 9) {
                // ---- 工作流配置：工单定义（模板 + 参数）与规则（注册事件 → 开启哪条定义） ----
                st.executeUpdate("CREATE TABLE IF NOT EXISTS workflow_definitions ("
                        + "id TEXT PRIMARY KEY, name TEXT NOT NULL, template TEXT NOT NULL,"
                        + "enabled INTEGER NOT NULL, params_json TEXT NOT NULL, updated_at INTEGER NOT NULL)");
                st.executeUpdate("CREATE TABLE IF NOT EXISTS workflow_rules ("
                        + "id TEXT PRIMARY KEY, name TEXT NOT NULL, enabled INTEGER NOT NULL,"
                        + "trigger_kind TEXT NOT NULL, target_kind TEXT NOT NULL,"
                        + "workflow_definition_id TEXT NOT NULL, updated_at INTEGER NOT NULL)");
            }
        }
    }

    public synchronized int schemaVersion() {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_migrations")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            return -1;
        }
    }

    @Override
    public synchronized void close() {
        try {
            conn.close();
        } catch (SQLException ignored) {
        }
    }
}
