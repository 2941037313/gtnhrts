package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.world.BlockPos3;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 工作排（Row）注册表 —— 简单 SQLite 存储。
 *
 * <p>排式布局算出来的一条「排」会登记到库里：排属于哪个工作区、朝向、机器 Y、档位、设备、每排机器/线/供能机格的坐标、
 * 状态（PLANNED / BUILDING / BUILT / CANCELLED）、对应订单号。这样「找空排」可以查库，不再是每次从区角重算。</p>
 *
 * <p>表：{@code work_rows}（一排一行）+ {@code work_row_cells}（每格一行，kind = MACHINE / LINE / SUPPLY）。</p>
 */
public final class RowRegistry implements AutoCloseable {
    public static final String STATUS_PLANNED = "PLANNED";
    public static final String STATUS_BUILDING = "BUILDING";
    public static final String STATUS_BUILT = "BUILT";
    public static final String STATUS_CANCELLED = "CANCELLED";

    /** 槽状态：空闲 / 被某工单预留 / 已建成机器。 */
    public static final String SLOT_FREE = "FREE";
    public static final String SLOT_RESERVED = "RESERVED";
    public static final String SLOT_BUILT = "BUILT";

    /** 一条排的查询结果（只读快照）。 */
    public static final class RowRecord {
        public String id;
        public String worldKey;
        public int dim;
        public String areaLabel;
        public int areaMinX, areaMinZ, areaMaxX, areaMaxZ;
        public String facing;
        public int machineY;
        public int tier;
        public String deviceId;
        /** 排式布局策略 id（例如 gt.singleblock）。 */
        public String policyId;
        /** 线方向（供能设备朝向 = 线缆方向）：EAST / SOUTH。 */
        public String lineDir;
        public int machineCount;
        public int[] supply;
        public String status;
        public String orderId;
        public long createdAt;
        public long updatedAt;
        public final List<int[]> machines = new ArrayList<>();
        public final List<int[]> lines = new ArrayList<>();
        public final List<Slot> slots = new ArrayList<>();
    }

    /** 槽（Slot）：一排里的一个机器位 = 背面线格 + 机器格（一一配对）。state: FREE / RESERVED … */
    public static final class Slot {
        public int index;
        public int[] line;
        public int[] machine;
        public String state;
        public String orderId;
        /** 这个槽给哪种设备（同排可混不同 device_id，但必须同族：同策略/同 tier/同供能种类）。 */
        public String deviceId;
    }

    private final Connection conn;

    public RowRegistry(File file) throws SQLException {
        this(file == null ? ":memory:" : file.getAbsolutePath());
    }

    public RowRegistry(String jdbcUrl) throws SQLException {
        this.conn = DriverManager.getConnection("jdbc:sqlite:" + jdbcUrl);
        ensureSchema();
    }

    /** 用统一 SQLite 库（{@code RtsDatabase}）的同一个连接 —— 和 work_orders 等表在同一个 gtnhrts.db 里。 */
    public RowRegistry(Connection shared) throws SQLException {
        this.conn = shared;
        ensureSchema();
    }

    /** 游戏内：走 RtsDatabase.get() 的连接。库不可用时返回 null。 */
    public static RowRegistry forGame() {
        try {
            com.rtsforeman.legacy.storage.RtsDatabase db = com.rtsforeman.legacy.storage.RtsDatabase.get();
            return db == null ? null : new RowRegistry(db.connection());
        } catch (SQLException e) {
            return null;
        }
    }

    private void ensureSchema() throws SQLException {
        try (Statement st = conn.createStatement()) {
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
            st.executeUpdate("CREATE TABLE IF NOT EXISTS work_row_slots ("
                    + "row_id TEXT NOT NULL, slot_index INTEGER NOT NULL,"
                    + "line_x INTEGER NOT NULL, line_y INTEGER NOT NULL, line_z INTEGER NOT NULL,"
                    + "machine_x INTEGER NOT NULL, machine_y INTEGER NOT NULL, machine_z INTEGER NOT NULL,"
                    + "state TEXT NOT NULL, order_id TEXT, device_id TEXT,"
                    + "PRIMARY KEY (row_id, slot_index))");
        }
        ensureColumn("work_rows", "policy_id", "TEXT");
        ensureColumn("work_rows", "line_dir", "TEXT");
        ensureColumn("work_row_slots", "device_id", "TEXT");
    }

    /** 老库升级：缺列就 ALTER TABLE 加上（SQLite 没有 ADD COLUMN IF NOT EXISTS）。 */
    private void ensureColumn(String table, String column, String ddlType) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) return;
            }
        }
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + ddlType);
        }
    }

    public String register(String worldKey, int dim, String areaLabel,
                           int areaMinX, int areaMinZ, int areaMaxX, int areaMaxZ,
                           String facing, int machineY, int tier, String deviceId,
                           RowLayoutPlanner.Row row, String orderId) throws SQLException {
        return register(worldKey, dim, areaLabel, areaMinX, areaMinZ, areaMaxX, areaMaxZ,
                facing, machineY, tier, deviceId, "", "", row, orderId);
    }

    /** 登记一条排，返回新的 row id。 */
    public String register(String worldKey, int dim, String areaLabel,
                           int areaMinX, int areaMinZ, int areaMaxX, int areaMaxZ,
                           String facing, int machineY, int tier, String deviceId,
                           String policyId, String lineDir,
                           RowLayoutPlanner.Row row, String orderId) throws SQLException {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        conn.setAutoCommit(false);
        try {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO work_rows (id, world_key, dim, area_label, area_min_x, area_min_z, area_max_x, area_max_z,"
                            + "facing, machine_y, tier, device_id, machine_count, supply_x, supply_y, supply_z,"
                            + "status, order_id, created_at, updated_at, policy_id, line_dir)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, id);
                ps.setString(2, worldKey == null ? "" : worldKey);
                ps.setInt(3, dim);
                ps.setString(4, areaLabel == null ? "" : areaLabel);
                ps.setInt(5, areaMinX);
                ps.setInt(6, areaMinZ);
                ps.setInt(7, areaMaxX);
                ps.setInt(8, areaMaxZ);
                ps.setString(9, facing == null ? "" : facing);
                ps.setInt(10, machineY);
                ps.setInt(11, tier);
                ps.setString(12, deviceId == null ? "" : deviceId);
                ps.setInt(13, row.machines.size());
                BlockPos3 sp = row.supply;
                if (sp == null) {
                    ps.setNull(14, java.sql.Types.INTEGER);
                    ps.setNull(15, java.sql.Types.INTEGER);
                    ps.setNull(16, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(14, sp.x);
                    ps.setInt(15, sp.y);
                    ps.setInt(16, sp.z);
                }
                ps.setString(17, STATUS_PLANNED);
                ps.setString(18, orderId == null ? "" : orderId);
                ps.setLong(19, now);
                ps.setLong(20, now);
                ps.setString(21, policyId == null ? "" : policyId);
                ps.setString(22, lineDir == null ? "" : lineDir);
                ps.executeUpdate();
            }
            insertSlots(id, row);
            insertCells(id, "MACHINE", row.machines);
            insertCells(id, "LINE", row.lines);
            if (row.supply != null) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO work_row_cells (row_id, kind, idx, x, y, z) VALUES (?,?,?,?,?,?)")) {
                    ps.setString(1, id);
                    ps.setString(2, "SUPPLY");
                    ps.setInt(3, 0);
                    ps.setInt(4, row.supply.x);
                    ps.setInt(5, row.supply.y);
                    ps.setInt(6, row.supply.z);
                    ps.executeUpdate();
                }
            }
            conn.commit();
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(true);
        }
        return id;
    }

    private void insertCells(String rowId, String kind, List<BlockPos3> cells) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO work_row_cells (row_id, kind, idx, x, y, z) VALUES (?,?,?,?,?,?)")) {
            for (int i = 0; i < cells.size(); i++) {
                BlockPos3 p = cells.get(i);
                ps.setString(1, rowId);
                ps.setString(2, kind);
                ps.setInt(3, i);
                ps.setInt(4, p.x);
                ps.setInt(5, p.y);
                ps.setInt(6, p.z);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** 列出某世界/维度的已登记排（含格子），按创建时间升序。 */
    public List<RowRecord> list(String worldKey, int dim) throws SQLException {
        List<RowRecord> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM work_rows WHERE world_key = ? AND dim = ? ORDER BY created_at ASC")) {
            ps.setString(1, worldKey == null ? "" : worldKey);
            ps.setInt(2, dim);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(read(rs));
            }
        }
        for (RowRecord r : out) { readCells(r); readSlots(r); }
        return out;
    }

    public RowRecord get(String id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM work_rows WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                RowRecord r = read(rs);
                readCells(r);
                readSlots(r);
                return r;
            }
        }
    }

    public boolean updateStatus(String id, String status) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE work_rows SET status = ?, updated_at = ? WHERE id = ?")) {
            ps.setString(1, status);
            ps.setLong(2, System.currentTimeMillis());
            ps.setString(3, id);
            return ps.executeUpdate() > 0;
        }
    }

    private RowRecord read(ResultSet rs) throws SQLException {
        RowRecord r = new RowRecord();
        r.id = rs.getString("id");
        r.worldKey = rs.getString("world_key");
        r.dim = rs.getInt("dim");
        r.areaLabel = rs.getString("area_label");
        r.areaMinX = rs.getInt("area_min_x");
        r.areaMinZ = rs.getInt("area_min_z");
        r.areaMaxX = rs.getInt("area_max_x");
        r.areaMaxZ = rs.getInt("area_max_z");
        r.facing = rs.getString("facing");
        r.machineY = rs.getInt("machine_y");
        r.tier = rs.getInt("tier");
        r.deviceId = rs.getString("device_id");
        r.policyId = rs.getString("policy_id");
        r.lineDir = rs.getString("line_dir");
        r.machineCount = rs.getInt("machine_count");
        int sx = rs.getInt("supply_x");
        if (!rs.wasNull()) r.supply = new int[]{sx, rs.getInt("supply_y"), rs.getInt("supply_z")};
        r.status = rs.getString("status");
        r.orderId = rs.getString("order_id");
        r.createdAt = rs.getLong("created_at");
        r.updatedAt = rs.getLong("updated_at");
        return r;
    }

    private void readCells(RowRecord r) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT kind, x, y, z FROM work_row_cells WHERE row_id = ? ORDER BY kind, idx")) {
            ps.setString(1, r.id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String kind = rs.getString(1);
                    int[] p = {rs.getInt(2), rs.getInt(3), rs.getInt(4)};
                    if ("MACHINE".equals(kind)) r.machines.add(p);
                    else if ("LINE".equals(kind)) r.lines.add(p);
                }
            }
        }
    }

    private void insertSlots(String rowId, RowLayoutPlanner.Row row) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO work_row_slots (row_id, slot_index, line_x, line_y, line_z, machine_x, machine_y, machine_z, state, order_id, device_id)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
            for (int i = 0; i < row.machines.size(); i++) {
                BlockPos3 m = row.machines.get(i);
                BlockPos3 l = i < row.lines.size() ? row.lines.get(i) : m;
                ps.setString(1, rowId); ps.setInt(2, i);
                ps.setInt(3, l.x); ps.setInt(4, l.y); ps.setInt(5, l.z);
                ps.setInt(6, m.x); ps.setInt(7, m.y); ps.setInt(8, m.z);
                ps.setString(9, "FREE"); ps.setNull(10, java.sql.Types.VARCHAR);
                ps.setNull(11, java.sql.Types.VARCHAR);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void readSlots(RowRecord r) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT slot_index, line_x, line_y, line_z, machine_x, machine_y, machine_z, state, order_id, device_id FROM work_row_slots WHERE row_id = ? ORDER BY slot_index")) {
            ps.setString(1, r.id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Slot s = new Slot();
                    s.index = rs.getInt(1);
                    s.line = new int[]{rs.getInt(2), rs.getInt(3), rs.getInt(4)};
                    s.machine = new int[]{rs.getInt(5), rs.getInt(6), rs.getInt(7)};
                    s.state = rs.getString(8);
                    s.orderId = rs.getString(9);
                    s.deviceId = rs.getString(10);
                    r.slots.add(s);
                }
            }
        }
    }

    /** 找一条还能续位的排：未取消/未建完、同 machineY、同朝向、同设备、同区，且有 FREE 槽。 */
    public RowRecord findReusableRow(String worldKey, int dim, String areaLabel, String facing, int machineY, String deviceId) throws SQLException {
        for (RowRecord r : list(worldKey, dim)) {
            if (STATUS_CANCELLED.equals(r.status) || STATUS_BUILT.equals(r.status)) continue;
            if (r.machineY != machineY) continue;
            if (facing != null && !facing.equals(r.facing)) continue;
            if (deviceId != null && !deviceId.equals(r.deviceId)) continue;
            if (areaLabel != null && r.areaLabel != null && !areaLabel.equals(r.areaLabel)) continue;
            if (freeSlots(r).isEmpty()) continue;
            return r;
        }
        return null;
    }

    public static List<Slot> freeSlots(RowRecord r) {
        List<Slot> out = new ArrayList<>();
        if (r == null) return out;
        for (Slot s : r.slots) if ("FREE".equals(s.state)) out.add(s);
        return out;
    }

    /** 把一个排的空槽预留给某工单（从前往后），返回被占的槽。 */
    public List<Slot> reserveSlots(String rowId, String orderId, int n) throws SQLException {
        return reserveSlots(rowId, orderId, n, null);
    }

    /** 同 {@link #reserveSlots(String, String, int)}，并把每个槽记下它要放的设备。 */
    public List<Slot> reserveSlots(String rowId, String orderId, int n, String deviceId) throws SQLException {
        List<Slot> out = new ArrayList<>();
        RowRecord r = get(rowId);
        if (r == null) return out;
        for (Slot s : r.slots) {
            if (out.size() >= n) break;
            if (!"FREE".equals(s.state)) continue;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE work_row_slots SET state = 'RESERVED', order_id = ?, device_id = ? WHERE row_id = ? AND slot_index = ?")) {
                ps.setString(1, orderId); ps.setString(2, deviceId); ps.setString(3, rowId); ps.setInt(4, s.index);
                ps.executeUpdate();
            }
            out.add(s);
        }
        return out;
    }

    /** 预留指定的一个空槽（FREE → RESERVED + order_id）。 */
    public boolean reserveSlot(String rowId, int slotIndex, String orderId) throws SQLException {
        return reserveSlot(rowId, slotIndex, orderId, null);
    }

    /** 预留指定的一个空槽（FREE → RESERVED + order_id + device_id）。 */
    public boolean reserveSlot(String rowId, int slotIndex, String orderId, String deviceId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE work_row_slots SET state = 'RESERVED', order_id = ?, device_id = ? WHERE row_id = ? AND slot_index = ? AND state = 'FREE'")) {
            ps.setString(1, orderId);
            ps.setString(2, deviceId);
            ps.setString(3, rowId);
            ps.setInt(4, slotIndex);
            return ps.executeUpdate() > 0;
        }
    }

    /** 把某工单仍处于 RESERVED 的槽退回 FREE（工单失败/取消后释放；已建成的槽不动）。 */
    public int releaseSlotsForOrder(String orderId) throws SQLException {
        if (orderId == null || orderId.isEmpty()) return 0;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE work_row_slots SET state = 'FREE', order_id = NULL, device_id = NULL WHERE order_id = ? AND state = 'RESERVED'")) {
            ps.setString(1, orderId);
            return ps.executeUpdate();
        }
    }

    /** 槽状态回写（FREE / RESERVED / BUILT）。 */
    public boolean setSlotState(String rowId, int slotIndex, String state) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE work_row_slots SET state = ? WHERE row_id = ? AND slot_index = ?")) {
            ps.setString(1, state);
            ps.setString(2, rowId);
            ps.setInt(3, slotIndex);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * 清空一个失效槽位的记录：状态回 FREE、order_id/device_id 置 NULL。
     * 槽的几何（machine / line 坐标）保留，之后仍按原来的位置复用。
     */
    public boolean clearSlot(String rowId, int slotIndex) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE work_row_slots SET state = 'FREE', order_id = NULL, device_id = NULL WHERE row_id = ? AND slot_index = ?")) {
            ps.setString(1, rowId);
            ps.setInt(2, slotIndex);
            return ps.executeUpdate() > 0;
        }
    }

    @Override
    public void close() throws SQLException {
        conn.close();
    }
}
