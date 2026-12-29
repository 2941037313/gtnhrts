package com.gtnhrts.building.maintenance;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StationWatchStoreTest {
    private final List<File> createdDirs = new ArrayList<>();

    /** 与 BuildOrderStoreTest 相同：用工程 build/ 下的独立子目录，避免系统临时目录不可用。 */
    private File tempDir() {
        File dir = new File(new File("build/tmp/maintenance-watch-store-tests"), UUID.randomUUID().toString());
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
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static StationWatch fullWatch() {
        StationWatch w = new StationWatch("watch-1", "sp_test", 0, new BlockPos3(10, 64, -3),
                "GT_MULTIBLOCK", "gt.recipe.blastfurnace", "工业高炉",
                WatchSource.BUILT_BY_ORDER, "order-42");
        w.metaTileId = 170;
        w.tier = 5;
        w.enabled = true;
        w.autoMaintenance = true;
        w.autoRebuild = true;
        w.createdAt = 1_000L;
        w.lastCheckedAt = 2_000L;
        w.nextCheckAt = 3_000L;
        w.stateSince = 2_500L;
        w.state = WatchState.NEED_MAINTENANCE;
        w.lastHealth = WatchState.NEED_MAINTENANCE;
        w.lastIssueCode = "MAINTENANCE_REQUIRED";
        w.detail = "需要维护（维护仓可修）";
        w.consecutiveFailures = 2;
        w.cooldownUntil = 400_000L;
        w.abandoned = false;
        w.lastAttemptAt = 2_100L;
        w.repairAttempts = 2;
        w.lastAlertAt = 1_500L;
        w.lastAlertedCode = "MAINTENANCE_REQUIRED";
        w.history.add(new MaintenanceRecord(1_500L, "MAINTENANCE_REQUIRED", "REPAIR", "FAIL", "第一次失败"));
        w.history.add(new MaintenanceRecord(2_100L, "MAINTENANCE_REQUIRED", "REPAIR", "FAIL", "第二次失败"));
        return w;
    }

    private static StationWatch minimal(String id, int x, int y, int z) {
        StationWatch w = new StationWatch(id, "sp_cap", 0, new BlockPos3(x, y, z),
                "GT_SINGLEBLOCK", "gt.machine.furnace", "熔炉", WatchSource.MANUAL, "");
        return w;
    }

    @Test
    void roundTripPreservesEveryFieldAndHistory() {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        StationWatch original = fullWatch();

        assertTrue(store.save("sp_test", 0, List.of(original)));
        File file = new File(tmpDir, "sp_test_d0.json");
        assertTrue(file.isFile());
        assertFalse(new File(tmpDir, "sp_test_d0.json.tmp").exists(), "原子写完成后不应残留 .tmp");

        List<StationWatch> loaded = StationWatchStore.forDirectory(tmpDir).load("sp_test", 0);
        assertEquals(1, loaded.size());
        StationWatch l = loaded.get(0);
        assertEquals(original.id, l.id);
        assertEquals("sp_test", l.worldKey);
        assertEquals(0, l.dimensionId);
        assertEquals(new BlockPos3(10, 64, -3), l.controllerPos);
        assertEquals("GT_MULTIBLOCK", l.stationType);
        assertEquals("gt.recipe.blastfurnace", l.machineId);
        assertEquals("工业高炉", l.displayName);
        assertEquals(170, l.metaTileId);
        assertEquals(5, l.tier);
        assertEquals(WatchSource.BUILT_BY_ORDER, l.source);
        assertEquals("order-42", l.sourceRef);
        assertTrue(l.enabled);
        assertTrue(l.autoMaintenance);
        assertTrue(l.autoRebuild);
        assertEquals(1_000L, l.createdAt);
        assertEquals(2_000L, l.lastCheckedAt);
        assertEquals(3_000L, l.nextCheckAt);
        assertEquals(2_500L, l.stateSince);
        assertEquals(WatchState.NEED_MAINTENANCE, l.state);
        assertEquals(WatchState.NEED_MAINTENANCE, l.lastHealth);
        assertEquals("MAINTENANCE_REQUIRED", l.lastIssueCode);
        assertEquals("需要维护（维护仓可修）", l.detail);
        assertEquals(2, l.consecutiveFailures);
        assertEquals(400_000L, l.cooldownUntil);
        assertFalse(l.abandoned);
        assertEquals(2_100L, l.lastAttemptAt);
        assertEquals(2, l.repairAttempts);
        assertEquals(1_500L, l.lastAlertAt);
        assertEquals("MAINTENANCE_REQUIRED", l.lastAlertedCode);
        assertEquals(2, l.history.size());
        assertEquals(original.history.get(0), l.history.get(0));
        assertEquals(original.history.get(1), l.history.get(1));
    }

    @Test
    void allWatchStatesRoundTrip() {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        List<StationWatch> watches = new ArrayList<>();
        int i = 0;
        for (WatchState state : WatchState.values()) {
            StationWatch w = minimal("state-" + state, i, 64, i);
            w.state = state;
            w.lastHealth = state;
            watches.add(w);
            i++;
        }
        assertTrue(store.save("sp_states", 0, watches));
        List<StationWatch> loaded = store.load("sp_states", 0);
        assertEquals(WatchState.values().length, loaded.size());
        for (int k = 0; k < loaded.size(); k++) {
            assertEquals(WatchState.values()[k], loaded.get(k).state);
        }
    }

    @Test
    void pausedAndDisabledRoundTrip() {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        StationWatch paused = fullWatch();
        paused.id = "paused";
        paused.enabled = false;
        paused.state = WatchState.PAUSED;
        assertTrue(store.save("sp_paused", 0, List.of(paused)));
        StationWatch l = store.load("sp_paused", 0).get(0);
        assertFalse(l.enabled);
        assertEquals(WatchState.PAUSED, l.state);
        assertFalse(l.isDue(Long.MAX_VALUE));
        assertEquals("paused", l.id);
    }

    @Test
    void sparseLegacyEntryGetsSafeDefaults() throws Exception {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        String json = "{\"schema\":0,\"watches\":["
                + "{\"id\":\"legacy\",\"pos\":[1,2,3],\"state\":\"SOMETHING_NEW\"},"
                + "{\"id\":\"legacy-paused\",\"pos\":[4,5,6],\"enabled\":false},"
                + "{\"id\":\"legacy-types\",\"pos\":[7,8,9],\"metaTileId\":\"abc\",\"tier\":true,"
                + "\"consecutiveFailures\":-5,\"repairAttempts\":\"oops\",\"history\":[1,\"x\",{}]}"
                + "]}";
        Files.write(new File(tmpDir, "sp_legacy_d0.json").toPath(), json.getBytes(StandardCharsets.UTF_8));

        List<StationWatch> loaded = store.load("sp_legacy", 0);
        assertEquals(3, loaded.size());
        StationWatch w = loaded.get(0);
        assertEquals("legacy", w.id);
        assertEquals("sp_legacy", w.worldKey);
        assertEquals(0, w.dimensionId);
        assertEquals(new BlockPos3(1, 2, 3), w.controllerPos);
        assertEquals(WatchState.UNKNOWN, w.state, "损坏/未知的状态字符串必须回落到 UNKNOWN，绝不是 HEALTHY");
        assertEquals(WatchState.UNKNOWN, w.lastHealth);
        assertEquals(WatchSource.MANUAL, w.source);
        assertTrue(w.enabled);
        assertTrue(w.autoMaintenance);
        assertFalse(w.autoRebuild);
        assertEquals("", w.stationType);
        assertEquals("", w.machineId);
        assertEquals("", w.displayName);
        assertEquals("", w.sourceRef);
        assertEquals(-1, w.metaTileId);
        assertEquals(-1, w.tier);
        assertEquals(0L, w.nextCheckAt, "缺 nextCheckAt 视为立刻到期");
        assertEquals(0, w.consecutiveFailures);
        assertEquals(0, w.repairAttempts);
        assertFalse(w.abandoned);
        assertTrue(w.history.isEmpty());

        StationWatch paused = loaded.get(1);
        assertFalse(paused.enabled);
        assertEquals(WatchState.PAUSED, paused.state);

        StationWatch types = loaded.get(2);
        assertEquals(-1, types.metaTileId);
        assertEquals(-1, types.tier);
        assertEquals(0, types.consecutiveFailures);
        assertEquals(0, types.repairAttempts);
        assertTrue(types.history.isEmpty(), "非对象/缺字段的历史条目被跳过");
        assertEquals(WatchState.UNKNOWN, types.state);
    }

    @Test
    void worldsAndDimensionsAreIsolated() {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        StationWatch a = minimal("a", 1, 2, 3);
        StationWatch b = minimal("b", 4, 5, 6);
        StationWatch c = minimal("c", 7, 8, 9);

        assertTrue(store.save("sp_a", 0, List.of(a)));
        assertTrue(store.save("sp_a", -1, List.of(b)));
        assertTrue(store.save("sp_b", 0, List.of(c)));
        assertTrue(new File(tmpDir, "sp_a_d0.json").isFile());
        assertTrue(new File(tmpDir, "sp_a_d-1.json").isFile());
        assertTrue(new File(tmpDir, "sp_b_d0.json").isFile());

        assertEquals(List.of("a"), ids(store.load("sp_a", 0)));
        assertEquals(List.of("b"), ids(store.load("sp_a", -1)));
        assertEquals(List.of("c"), ids(store.load("sp_b", 0)));
        assertTrue(store.load("sp_missing", 0).isEmpty());
        assertTrue(store.load("sp_a", 7).isEmpty());

        // 覆盖保存：旧内容不残留，且不影响其它维度
        StationWatch a2 = minimal("a2", 1, 2, 3);
        assertTrue(store.save("sp_a", 0, List.of(a2)));
        assertEquals(List.of("a2"), ids(store.load("sp_a", 0)));
        assertEquals(List.of("b"), ids(store.load("sp_a", -1)), "覆盖一个维度不应影响其它维度");
    }

    @Test
    void corruptOrPartialFilesDoNotThrowAndSkipBadEntries() throws Exception {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        Files.write(new File(tmpDir, "sp_garbage_d0.json").toPath(), "{not valid json".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_garbage", 0).isEmpty());

        Files.write(new File(tmpDir, "sp_array_d0.json").toPath(), "[]".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_array", 0).isEmpty());

        Files.write(new File(tmpDir, "sp_nowatches_d0.json").toPath(),
                "{\"schema\":1,\"watches\":\"oops\"}".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_nowatches", 0).isEmpty());

        Files.write(new File(tmpDir, "sp_empty_d0.json").toPath(), new byte[0]);
        assertTrue(store.load("sp_empty", 0).isEmpty());

        StationWatch good = minimal("good", 1, 2, 3);
        String json = store.serialize("sp_partial", 0, List.of(good));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonArray arr = root.getAsJsonArray("watches");
        arr.add(new com.google.gson.JsonPrimitive("junk"));
        arr.add(new JsonParser().parse("{\"id\":\"only-id\"}").getAsJsonObject());
        arr.add(new JsonParser().parse("{\"id\":\"dup\",\"pos\":[0,0,0]}").getAsJsonObject());
        arr.add(new JsonParser().parse("{\"id\":\"dup\",\"pos\":[9,9,9]}").getAsJsonObject());
        arr.add(new JsonParser().parse("{\"id\":\"second\",\"pos\":[4,5,6],\"state\":\"WAT\"}").getAsJsonObject());
        Files.write(new File(tmpDir, "sp_partial_d0.json").toPath(), root.toString().getBytes(StandardCharsets.UTF_8));

        List<StationWatch> loaded = store.load("sp_partial", 0);
        assertEquals(3, loaded.size(), "坏条目被跳过；重复 id 只保留第一条");
        assertEquals("good", loaded.get(0).id);
        assertEquals("dup", loaded.get(1).id);
        assertEquals(new BlockPos3(0, 0, 0), loaded.get(1).controllerPos, "重复 id 保留先出现的那条");
        assertEquals("second", loaded.get(2).id);
        assertEquals(WatchState.UNKNOWN, loaded.get(2).state);
    }

    @Test
    void historyIsTruncatedToNewestOnSaveAndLoad() throws Exception {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        StationWatch w = minimal("hist", 1, 2, 3);
        for (int i = 0; i < 40; i++) {
            w.history.add(new MaintenanceRecord(i, "ISSUE_" + i, "REPAIR", "FAIL", "detail-" + i));
        }
        assertTrue(store.save("sp_hist", 0, List.of(w)));
        String json = new String(Files.readAllBytes(new File(tmpDir, "sp_hist_d0.json").toPath()), StandardCharsets.UTF_8);
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonArray hist = root.getAsJsonArray("watches").get(0).getAsJsonObject().getAsJsonArray("history");
        assertEquals(StationWatchStore.MAX_HISTORY_PER_WATCH, hist.size());
        assertEquals(8L, hist.get(0).getAsJsonObject().get("time").getAsLong(), "保留最新 32 条");

        List<StationWatch> loaded = store.load("sp_hist", 0);
        assertEquals(StationWatchStore.MAX_HISTORY_PER_WATCH, loaded.get(0).history.size());
        assertEquals(8L, loaded.get(0).history.get(0).time);
        assertEquals(39L, loaded.get(0).lastRecord().time);

        // 手工写 45 条历史：load 也只要最新 32 条
        JsonObject watchObj = new JsonParser().parse(
                store.serialize("sp_hist2", 0, List.of(minimal("h2", 1, 2, 3)))).getAsJsonObject()
                .getAsJsonArray("watches").get(0).getAsJsonObject();
        JsonArray big = new JsonArray();
        for (int i = 0; i < 45; i++) {
            JsonObject r = new JsonObject();
            r.addProperty("time", i);
            r.addProperty("issueCode", "X");
            big.add(r);
        }
        watchObj.add("history", big);
        JsonObject root2 = new JsonObject();
        JsonArray arr = new JsonArray();
        arr.add(watchObj);
        root2.add("watches", arr);
        Files.write(new File(tmpDir, "sp_hist2_d0.json").toPath(), root2.toString().getBytes(StandardCharsets.UTF_8));
        List<StationWatch> loaded2 = store.load("sp_hist2", 0);
        assertEquals(32, loaded2.get(0).history.size());
        assertEquals(13L, loaded2.get(0).history.get(0).time);
        assertEquals(44L, loaded2.get(0).history.get(31).time);
    }

    @Test
    void watchesAreCappedAtMaxPerFile() throws Exception {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        List<StationWatch> many = new ArrayList<>();
        for (int i = 0; i < StationWatchStore.MAX_WATCHES_PER_FILE + 5; i++) {
            many.add(minimal("w-" + i, i, 64, i));
        }
        assertTrue(store.save("sp_cap", 0, many));
        List<StationWatch> loaded = store.load("sp_cap", 0);
        assertEquals(StationWatchStore.MAX_WATCHES_PER_FILE, loaded.size());
        assertEquals("w-0", loaded.get(0).id);

        // 文件里手工塞 205 条：load 也只取前 200 条
        JsonObject root = new JsonParser().parse(store.serialize("sp_cap2", 0, new ArrayList<>())).getAsJsonObject();
        JsonArray arr = root.getAsJsonArray("watches");
        for (int i = 0; i < 205; i++) {
            JsonObject o = new JsonObject();
            o.addProperty("id", "cap-" + i);
            JsonArray pos = new JsonArray();
            pos.add(new com.google.gson.JsonPrimitive(i));
            pos.add(new com.google.gson.JsonPrimitive(64));
            pos.add(new com.google.gson.JsonPrimitive(i));
            o.add("pos", pos);
            arr.add(o);
        }
        Files.write(new File(tmpDir, "sp_cap2_d0.json").toPath(), root.toString().getBytes(StandardCharsets.UTF_8));
        List<StationWatch> loaded2 = store.load("sp_cap2", 0);
        assertEquals(200, loaded2.size());
        assertEquals("cap-0", loaded2.get(0).id);
        assertEquals("cap-199", loaded2.get(199).id);
    }

    @Test
    void unsafeWorldKeysNeverEscapeDirectory() {
        File tmpDir = tempDir();
        StationWatchStore store = StationWatchStore.forDirectory(tmpDir);
        assertEquals(tmpDir, store.resolveFile("../evil", 0).getParentFile());
        assertFalse(store.resolveFile("../evil", 0).getName().contains("/"));
        assertFalse(store.resolveFile("..\\evil", 0).getName().contains("\\"));
        assertFalse(store.resolveFile("a/b:c", 0).getName().contains("/"));
        assertFalse(store.resolveFile("a/b:c", 0).getName().contains(":"));
        assertEquals("unknown_d0.json", store.resolveFile("", 0).getName());
        assertEquals("unknown_d-1.json", store.resolveFile(null, -1).getName());
        assertFalse(store.resolveFile("..", 0).getName().startsWith(".."));
        assertFalse(store.resolveFile(".", 0).getName().startsWith("."));
    }

    @Test
    void saveCreatesMissingDirectoriesAndEmptyListRoundTrips() {
        File tmpDir = tempDir();
        File nested = new File(tmpDir, "deep/maintenance");
        StationWatchStore store = StationWatchStore.forDirectory(nested);
        assertTrue(store.save("sp_x", 0, new ArrayList<>()));
        assertTrue(new File(nested, "sp_x_d0.json").isFile());
        assertFalse(new File(nested, "sp_x_d0.json.tmp").exists());
        assertTrue(store.load("sp_x", 0).isEmpty());

        assertTrue(store.save("sp_x", 0, List.of(minimal("x", 1, 2, 3))));
        assertFalse(new File(nested, "sp_x_d0.json.tmp").exists());
        assertNotNull(store.load("sp_x", 0));
        assertEquals(1, store.load("sp_x", 0).size());

        assertTrue(store.save("sp_x", 0, null));
        assertTrue(store.load("sp_x", 0).isEmpty());

        StationWatchStore missingDirStore = StationWatchStore.forDirectory(new File(tmpDir, "never/created"));
        assertTrue(missingDirStore.load("nope", 0).isEmpty());
        File other = new File(new File("build/tmp/maintenance-watch-store-tests"), "none-" + UUID.randomUUID());
        assertTrue(StationWatchStore.forDirectory(other).load("w", 0).isEmpty(),
                "目录不存在时 load 返回空且不抛异常");
    }

    @Test
    void serializeRoundTripsWithoutTouchingDisk() {
        StationWatchStore store = StationWatchStore.forDirectory(new File("build/tmp/does-not-exist-maintenance"));
        StationWatch w = fullWatch();
        String json = store.serialize("sp_mem", 3, java.util.Arrays.asList(w, null, new StationWatch()));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        assertEquals(StationWatchStore.SCHEMA_VERSION, root.get("schema").getAsInt());
        assertEquals("sp_mem", root.get("worldKey").getAsString());
        assertEquals(3, root.get("dim").getAsInt());
        assertEquals(1, root.getAsJsonArray("watches").size(), "null / 无 id / 无坐标的条目不会被写出");
        JsonObject o = root.getAsJsonArray("watches").get(0).getAsJsonObject();
        assertEquals("watch-1", o.get("id").getAsString());
        assertEquals(170, o.get("metaTileId").getAsInt());
        assertTrue(o.has("history"));
        assertEquals(2, o.getAsJsonArray("history").size());
    }

    private static List<String> ids(List<StationWatch> watches) {
        List<String> out = new ArrayList<>();
        for (StationWatch w : watches) out.add(w.id);
        return out;
    }
}
