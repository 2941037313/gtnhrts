package com.gtnhrts.building.power;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S4 P2：PowerTicketStore 的 JSON 往返、容错解析、按 world+dim 分片与原子写入。 */
class PowerTicketStoreTest {
    private static final BlockPos3 SOURCE = new BlockPos3(0, 0, 0);
    private static final BlockPos3 SINK = new BlockPos3(4, 0, 0);

    private final List<File> createdDirs = new ArrayList<>();

    /** 不用 JUnit @TempDir：沿用工程 build/ 下的独立子目录（同 BuildOrderStoreTest）。 */
    private File tempDir() {
        File dir = new File(new File("build/tmp/power-ticket-store-tests"), UUID.randomUUID().toString());
        if (!dir.mkdirs()) throw new IllegalStateException("Cannot create test temp dir " + dir.getAbsolutePath());
        createdDirs.add(dir);
        return dir;
    }

    @AfterEach
    void cleanupTempDirs() {
        for (File dir : createdDirs) deleteRecursively(dir);
        createdDirs.clear();
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static PowerPlan simplePlan() {
        PowerGrid grid = PowerTestSupport.openBox(-2, -2, -2, 6, 2, 2)
                .set(SOURCE, PowerGrid.SOURCE).set(SINK, PowerGrid.SINK).build();
        PowerPlan plan = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(
                        PowerDemand.ofEut(SINK, "machine", 1, 26L, "test"))),
                grid, Collections.singletonList(PowerTestSupport.source(SOURCE, 32, 4)),
                PowerTestSupport.tinOnly());
        assertTrue(plan.feasible(), plan.toString());
        assertEquals(3, plan.cellAmps.size());
        return plan;
    }

    private static PowerTicket doneTicket() {
        PowerTicket t = new PowerTicket("pw-store-1", "sp_World", 0, "order-7",
                Collections.singletonList(PowerDemand.ofEut(SINK, "smelter", 1, 26L, "recipe:test")),
                SINK, 5000L);
        t.setHints("ore:tin", 1, 40L);
        t.incrementAttempts(5001L);
        t.setPlan(simplePlan(), 5002L);
        assertTrue(t.transition(PowerTicket.State.PLACING, "placing 3 cables", 5003L));
        assertTrue(t.addPlacedCable(new BlockPos3(1, 0, 0), 5004L));
        assertTrue(t.addPlacedCable(new BlockPos3(2, 0, 0), 5004L));
        assertTrue(t.transition(PowerTicket.State.VERIFYING, "verifying", 5005L));
        t.setVerification(new PowerVerification(PowerVerification.Verdict.STRUCTURAL_OK, 29L, 3,
                6000L, 5006L, "verified detail"), 5006L);
        assertTrue(t.markDone("done detail", 5007L));
        return t;
    }

    private static void assertRouteEquals(PowerRoute a, PowerRoute b) {
        assertEquals(a.sourcePos, b.sourcePos);
        assertEquals(a.sourceSide, b.sourceSide);
        assertEquals(a.sinkPos, b.sinkPos);
        assertEquals(a.sinkSide, b.sinkSide);
        assertEquals(a.cells, b.cells);
        assertEquals(a.faceMask.length, b.faceMask.length);
        for (int i = 0; i < a.faceMask.length; i++) assertEquals(a.faceMask[i], b.faceMask[i], "faceMask[" + i + "]");
        assertEquals(a.cableId, b.cableId);
        assertEquals(a.amps, b.amps);
        assertEquals(a.hops, b.hops);
        assertEquals(a.deliveredEuT, b.deliveredEuT);
        assertEquals(a.sharesTrunk, b.sharesTrunk);
        assertEquals(a.euPerTick, b.euPerTick);
        assertEquals(a.voltage, b.voltage);
    }

    @Test
    void doneTicketWithPlanRoundtripsExactly() {
        File dir = tempDir();
        PowerTicketStore store = PowerTicketStore.forDirectory(dir);
        PowerTicket t = doneTicket();

        assertTrue(store.save("sp_World", 0, Collections.singletonList(t)));
        File file = store.resolveFile("sp_World", 0);
        assertTrue(file.isFile());
        assertFalse(new File(dir, file.getName() + ".tmp").exists(), "原子写入后不应留下 .tmp");
        // 文件名/分片布局
        assertEquals("sp_World_d0.json", file.getName());
        assertEquals(dir.getAbsoluteFile(), file.getParentFile().getAbsoluteFile());

        List<PowerTicket> loaded = PowerTicketStore.forDirectory(dir).load("sp_World", 0);
        assertEquals(1, loaded.size());
        PowerTicket r = loaded.get(0);
        assertEquals(t.id(), r.id());
        assertEquals("sp_World", r.worldKey());
        assertEquals(0, r.dim());
        assertEquals("order-7", r.ownerOrderId());
        assertEquals(t.sinks(), r.sinks());
        assertEquals(SINK, r.stationPos());
        assertEquals(5000L, r.createdAt());
        assertEquals(5007L, r.updatedAt());
        assertEquals(PowerTicket.State.DONE, r.state());
        assertEquals(1, r.attempts());
        assertEquals("done detail", r.detail());
        assertEquals("", r.lastError());
        assertEquals("ore:tin", r.recipeHint());
        assertEquals(1, r.recipeMinTier());
        assertEquals(40L, r.recipeEut());
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList(
                new BlockPos3(1, 0, 0), new BlockPos3(2, 0, 0))), r.placedCables());

        PowerVerification v = r.verification();
        assertNotNull(v);
        assertEquals(PowerVerification.Verdict.STRUCTURAL_OK, v.verdict);
        assertEquals(29L, v.deliveredEuT);
        assertEquals(3, v.maxHops);
        assertEquals(6000L, v.sourceActiveAt);
        assertEquals(5006L, v.checkedAt);
        assertEquals("verified detail", v.detail);

        PowerPlan a = t.plan();
        PowerPlan b = r.plan();
        assertNotNull(b);
        assertTrue(b.feasible());
        assertEquals(a.routes.size(), b.routes.size());
        for (int i = 0; i < a.routes.size(); i++) assertRouteEquals(a.routes.get(i), b.routes.get(i));
        assertEquals(a.itemNeeds, b.itemNeeds);
        assertEquals(a.ampReservations, b.ampReservations);
        assertEquals(a.cellAmps, b.cellAmps);
        assertEquals(a.cellCableIds, b.cellCableIds);
        assertEquals(a.demandEuT, b.demandEuT);
        assertEquals(a.reservedEuT, b.reservedEuT);
        assertEquals(a.maxTier, b.maxTier);
        assertEquals(a.shortages, b.shortages);
    }

    @Test
    void blockedTicketWithFailedPlanAndShortagesRoundtrips() {
        File dir = tempDir();
        PowerTicketStore store = PowerTicketStore.forDirectory(dir);
        PowerGrid grid = PowerTestSupport.openBox(-2, -2, -2, 6, 2, 2)
                .set(SOURCE, PowerGrid.SOURCE).set(SINK, PowerGrid.SINK).build();
        PowerDemand d = PowerDemand.ofEut(SINK, "machine", 1, 26L, "test");
        PowerPlan failed = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Collections.<SourceCandidate>emptyList(), PowerTestSupport.tinOnly());
        assertFalse(failed.feasible());
        Shortage primary = failed.primaryShortage();
        assertNotNull(primary);
        assertEquals(Shortage.Code.NO_SOURCE, primary.code);

        PowerTicket t = new PowerTicket("pw-blocked", "sp_World", -1, null,
                Collections.singletonList(d), SINK, 7000L);
        t.incrementAttempts(7001L);
        t.setPlan(failed, 7002L);
        assertTrue(t.block("NO_SOURCE", primary.summary(), 8000L, 7003L));

        assertTrue(store.save("sp_World", -1, Collections.singletonList(t)));
        List<PowerTicket> loaded = store.load("sp_World", -1);
        assertEquals(1, loaded.size());
        PowerTicket r = loaded.get(0);
        assertEquals(PowerTicket.State.BLOCKED, r.state());
        assertFalse(r.isTerminal());
        assertEquals(1, r.attempts());
        assertEquals(8000L, r.nextRetryAt());
        assertEquals("NO_SOURCE", r.lastError());
        assertEquals(primary.summary(), r.detail());
        assertNotNull(r.plan());
        assertFalse(r.plan().feasible());
        assertTrue(r.plan().routes.isEmpty());
        assertTrue(r.plan().cellAmps.isEmpty());
        assertEquals(1, r.plan().shortages.size());
        Shortage rs = r.plan().shortages.get(0);
        assertEquals(primary.code, rs.code);
        assertEquals(primary.sinkPos, rs.sinkPos);
        assertEquals(primary.sourcePos, rs.sourcePos);
        assertEquals(primary.needed, rs.needed);
        assertEquals(primary.have, rs.have);
        assertEquals(primary.detail, rs.detail);
        assertNull(r.verification());
        assertEquals(-1, r.dim());
    }

    @Test
    void malformedEntriesAreSkippedWhileGoodEntriesSurvive() throws Exception {
        File dir = tempDir();
        PowerTicketStore store = PowerTicketStore.forDirectory(dir);
        PowerTicket good = doneTicket();
        String json = store.serialize("sp_t", 2, Collections.singletonList(good));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonArray arr = root.getAsJsonArray("tickets");
        JsonObject noId = new JsonObject();
        noId.addProperty("id", "");
        arr.add(noId);
        JsonObject noSinks = new JsonObject();
        noSinks.addProperty("id", "bad-no-sinks");
        noSinks.addProperty("state", "NOPE");
        arr.add(noSinks);
        arr.add(new com.google.gson.JsonPrimitive(123));
        JsonObject missingState = new JsonObject();
        missingState.addProperty("id", "legacy-minimal");
        JsonArray sinks = new JsonArray();
        JsonObject sink = new JsonObject();
        JsonArray pos = new JsonArray();
        pos.add(new JsonPrimitive(1));
        pos.add(new JsonPrimitive(2));
        pos.add(new JsonPrimitive(3));
        sink.add("sinkPos", pos);
        sink.addProperty("tier", 1);
        sinks.add(sink);
        missingState.add("sinks", sinks);
        arr.add(missingState);
        root.add("tickets", arr);
        File file = store.resolveFile("sp_t", 2);
        assertTrue(file.getParentFile().isDirectory() || file.getParentFile().mkdirs());
        Files.write(file.toPath(), root.toString().getBytes(StandardCharsets.UTF_8));

        List<PowerTicket> loaded = store.load("sp_t", 2);
        assertEquals(2, loaded.size(), "两个合法条目（good + legacy-minimal）应保留，坏条目被跳过");
        assertEquals("pw-store-1", loaded.get(0).id());
        PowerTicket legacy = loaded.get(1);
        assertEquals("legacy-minimal", legacy.id());
        assertEquals(PowerTicket.State.PLANNING, legacy.state());
        assertEquals(0, legacy.attempts());
        assertEquals(0L, legacy.nextRetryAt());
        assertEquals("", legacy.detail());
        assertNull(legacy.plan());
        assertNull(legacy.verification());
        assertNull(legacy.stationPos());
        assertTrue(legacy.placedCables().isEmpty());
        assertEquals("sp_t", legacy.worldKey());
        assertEquals(2, legacy.dim());
        assertEquals("", legacy.recipeHint());
        assertEquals(0, legacy.recipeMinTier());
        assertEquals(-1L, legacy.recipeEut());
        assertEquals(1, legacy.sinks().size());
        assertEquals(new BlockPos3(1, 2, 3), legacy.sinks().get(0).sinkPos);
        assertEquals(32, legacy.sinks().get(0).effectiveVoltage());
        assertEquals(1, legacy.sinks().get(0).requiredAmps());
    }

    @Test
    void garbageOrWrongRootFilesReturnEmptyWithoutThrowing() throws Exception {
        File dir = tempDir();
        PowerTicketStore store = PowerTicketStore.forDirectory(dir);
        assertTrue(store.load("missing_world", 0).isEmpty());
        File garbage = store.resolveFile("sp_garbage", 0);
        assertTrue(garbage.getParentFile().isDirectory() || garbage.getParentFile().mkdirs());
        Files.write(garbage.toPath(), "{not valid json".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_garbage", 0).isEmpty());
        File array = store.resolveFile("sp_array", 0);
        Files.write(array.toPath(), "[]".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_array", 0).isEmpty());
        File noArray = store.resolveFile("sp_noarray", 0);
        Files.write(noArray.toPath(), "{\"schema\":1}".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_noarray", 0).isEmpty());
    }

    @Test
    void savesAreShardedByWorldAndDimension() {
        File dir = tempDir();
        PowerTicketStore store = PowerTicketStore.forDirectory(dir);
        PowerTicket a = doneTicket();
        PowerTicket b = new PowerTicket("pw-other-dim", "sp_World", 1, null,
                Collections.singletonList(PowerDemand.fallback(SINK, "machine", 1)), SINK, 9000L);
        PowerTicket c = new PowerTicket("pw-other-world", "sp_Other", 0, null,
                Collections.singletonList(PowerDemand.fallback(SINK, "machine", 1)), SINK, 9100L);
        assertTrue(store.save("sp_World", 0, Collections.singletonList(a)));
        assertTrue(store.save("sp_World", 1, Collections.singletonList(b)));
        assertTrue(store.save("sp_Other", 0, Collections.singletonList(c)));

        assertEquals(1, store.load("sp_World", 0).size());
        assertEquals("pw-store-1", store.load("sp_World", 0).get(0).id());
        assertEquals("pw-other-dim", store.load("sp_World", 1).get(0).id());
        assertEquals("pw-other-world", store.load("sp_Other", 0).get(0).id());
        assertTrue(store.load("sp_Other", 1).isEmpty());
        assertTrue(store.load("sp_World", 2).isEmpty());
        // 文件名清洗非法字符（不让 worldKey 逃出目录）
        assertEquals("a_b_c_d0.json", store.resolveFile("a/b:c", 0).getName());
        assertEquals(dir.getAbsoluteFile(), store.resolveFile("../..", 0).getParentFile().getAbsoluteFile());
        assertFalse(store.resolveFile("../..", 0).getName().contains("/"));
    }
}
