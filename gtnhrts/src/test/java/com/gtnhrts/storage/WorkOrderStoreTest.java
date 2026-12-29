package com.gtnhrts.storage;

import com.gtnhrts.task.Task;
import com.gtnhrts.task.TaskHub;
import com.gtnhrts.task.TaskKind;
import com.gtnhrts.task.TaskState;
import com.gtnhrts.task.WorkOrder;
import com.gtnhrts.task.WorkOrderState;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SQLite 工单存储：当前表 / 历史归档表分离、状态流转事件、消失即归档。 */
class WorkOrderStoreTest {

    private static WorkOrder wo(String id, WorkOrderState state, TaskState taskState) {
        WorkOrder w = new WorkOrder(id, "工单 " + id, "build", "test.src", true);
        w.state = state;
        w.goal = "目标 " + id;
        w.createdAt = 1000L;
        w.updatedAt = 2000L;
        Task t = new Task(id + ":t", id, TaskKind.BUILD, "任务 " + id);
        t.state = taskState;
        w.addTask(t);
        return w;
    }

    private static TaskHub.Snapshot snap(WorkOrder... orders) {
        return new TaskHub.Snapshot(System.currentTimeMillis(), List.of(orders), Collections.emptyMap());
    }

    @Test
    void activeGoesToCurrentTablesAndTerminalIsArchived() throws Exception {
        File dbFile = File.createTempFile("gtnhrts-wo", ".db");
        assertTrue(dbFile.delete() || dbFile.length() == 0);
        try (RtsDatabase db = RtsDatabase.open(dbFile)) {
            assertEquals(RtsDatabase.SCHEMA_VERSION, db.schemaVersion());
            WorkOrderStore store = new WorkOrderStore(db);
            store.sync(snap(wo("A", WorkOrderState.ACTIVE, TaskState.RUNNING),
                    wo("B", WorkOrderState.DONE, TaskState.DONE)));

            List<WorkOrder> active = store.listActive();
            assertEquals(1, active.size());
            assertEquals("A", active.get(0).id);
            assertEquals(1, active.get(0).tasks.size());
            assertEquals(TaskState.RUNNING, active.get(0).tasks.get(0).state);

            List<WorkOrderStore.HistoryRow> hist = store.listHistory(0);
            assertEquals(1, hist.size());
            assertEquals("B", hist.get(0).id);
            assertEquals("DONE", hist.get(0).state);

            // A 完成（再次同步）
            store.sync(snap(wo("A", WorkOrderState.DONE, TaskState.DONE),
                    wo("B", WorkOrderState.DONE, TaskState.DONE)));
            assertEquals(0, store.listActive().size());
            assertEquals(2, store.listHistory(0).size());

            // 终态重复同步不重复归档
            store.sync(snap(wo("A", WorkOrderState.DONE, TaskState.DONE),
                    wo("B", WorkOrderState.DONE, TaskState.DONE)));
            assertEquals(2, store.listHistory(0).size());
        }

        // 重新打开同一个库：数据还在（schema 迁移幂等）
        try (RtsDatabase db2 = RtsDatabase.open(dbFile)) {
            WorkOrderStore store2 = new WorkOrderStore(db2);
            assertEquals(2, store2.listHistory(0).size());
            try (Statement st = db2.connection().createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM work_order_events WHERE work_order_id='A'")) {
                rs.next();
                assertTrue(rs.getInt(1) >= 2, "A 至少有 首次同步 + 终态 两条事件");
            }
        }
        dbFile.delete();
    }

    @Test
    void disappearedActiveOrderIsArchivedAsStopped() throws Exception {
        File dbFile = File.createTempFile("gtnhrts-wo2", ".db");
        assertTrue(dbFile.delete() || dbFile.length() == 0);
        try (RtsDatabase db = RtsDatabase.open(dbFile)) {
            WorkOrderStore store = new WorkOrderStore(db);
            store.sync(snap(wo("C", WorkOrderState.ACTIVE, TaskState.QUEUED)));
            assertEquals(1, store.listActive().size());
            store.sync(snap());
            assertEquals(0, store.listActive().size());
            List<WorkOrderStore.HistoryRow> hist = store.listHistory(0);
            assertEquals(1, hist.size());
            assertEquals("STOPPED", hist.get(0).state);
            assertTrue(hist.get(0).failureReason.contains("消失"), hist.get(0).failureReason);
        }
        dbFile.delete();
    }

    @Test
    void txnRollsBackOnError() throws Exception {
        File dbFile = File.createTempFile("gtnhrts-wo3", ".db");
        assertTrue(dbFile.delete() || dbFile.length() == 0);
        try (RtsDatabase db = RtsDatabase.open(dbFile)) {
            boolean threw = false;
            try {
                db.tx(c -> {
                    try (Statement st = c.createStatement()) {
                        st.executeUpdate("INSERT INTO work_orders (id,title,template,source,goal,state,created_at,updated_at)"
                                + " VALUES ('X','t','t','s','g','ACTIVE',1,1)");
                    }
                    throw new java.sql.SQLException("boom");
                });
            } catch (java.sql.SQLException e) {
                threw = true;
            }
            assertTrue(threw);
            try (Statement st = db.connection().createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM work_orders")) {
                rs.next();
                assertEquals(0, rs.getInt(1));
            }
        }
        dbFile.delete();
    }
}
