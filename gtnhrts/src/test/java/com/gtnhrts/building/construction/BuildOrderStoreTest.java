package com.gtnhrts.building.construction;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildOrderStoreTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);

    private final List<File> createdDirs = new ArrayList<>();

    /** 不用 JUnit @TempDir：部分运行环境无法在系统临时目录创建目录；改用工程 build/ 下的独立子目录。 */
    private File tempDir() {
        File dir = new File(new File("build/tmp/build-order-store-tests"), UUID.randomUUID().toString());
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

    private static BuildOrder finishedOrder() {
        BuildOrder order = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, null, null);
        order.transition(BuildOrder.State.FLATTENING, "整平");
        order.recordPlan(64, 12, 3, 2);
        order.enterBuildStage();
        order.transition(BuildOrder.State.SITE_SEARCH, "选址");
        order.setSite(new BuildOrder.Site(new BlockPos3(13, 65, 22), ForgeDirection.WEST));
        order.transition(BuildOrder.State.PLACING, "放置");
        order.transition(BuildOrder.State.VERIFYING, "确认");
        order.setStationPos(new BlockPos3(13, 65, 22));
        order.setProgress(15, 15);
        order.markDone(new BlockPos3(13, 65, 22), "已建成");
        return order;
    }

    private static BuildOrder failedOrder() {
        BuildOrder order = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, 63, "minecraft:dirt");
        order.transition(BuildOrder.State.FLATTENING, "整平");
        order.markFailed("填充材料不足：需要 3 个泥土，当前可用 0 个");
        order.restoreState(BuildOrder.Stage.FLATTEN, BuildOrder.State.FAILED, 2, null, null,
                order.getLastError(), order.getDetail(), 63, 5, 3, 1, 2, 8, 1700000001234L);
        return order;
    }

    @Test
    void roundTripPreservesEveryField() {
        File tmpDir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(tmpDir);
        BuildOrder done = finishedOrder();
        BuildOrder failed = failedOrder();
        BuildOrder queued = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, null, null);
        List<BuildOrder> original = new ArrayList<>(List.of(done, failed, queued));

        assertTrue(store.save("sp_test", 0, original));
        File file = new File(tmpDir, "sp_test_d0.json");
        assertTrue(file.isFile());
        assertFalse(new File(tmpDir, "sp_test_d0.json.tmp").exists(), "原子写完成后不应残留 .tmp");

        List<BuildOrder> loaded = BuildOrderStore.forDirectory(tmpDir).load("sp_test", 0);
        assertEquals(3, loaded.size());

        BuildOrder l0 = loaded.get(0);
        assertEquals(done.id, l0.id);
        assertEquals(done.createdAt, l0.createdAt);
        assertEquals("sp_test", l0.worldId);
        assertEquals(0, l0.dim);
        assertEquals("基地", l0.areaLabel);
        assertEquals(BOX, l0.box);
        assertEquals("furnace", l0.deviceId);
        assertEquals(1, l0.count);
        assertEquals(BuildOrder.NO_TARGET_Y, l0.targetY);
        assertEquals("", l0.fillItem);
        assertEquals(BuildOrder.Stage.BUILD, l0.getStage());
        assertEquals(BuildOrder.State.DONE, l0.getState());
        assertEquals(0, l0.getAttempts());
        assertNotNull(l0.getSite());
        assertEquals(new BlockPos3(13, 65, 22), l0.getSite().pos);
        assertEquals(ForgeDirection.WEST, l0.getSite().facing);
        assertEquals(new BlockPos3(13, 65, 22), l0.getStationPos());
        assertEquals("已建成", l0.getDetail());
        assertEquals("", l0.getLastError());
        assertEquals(64, l0.getResolvedY());
        assertEquals(12, l0.getPlanCut());
        assertEquals(3, l0.getPlanFill());
        assertEquals(2, l0.getPlanSkip());
        assertEquals(15, l0.getProgressDone());
        assertEquals(15, l0.getProgressTotal());
        assertEquals(done.getUpdatedAt(), l0.getUpdatedAt());

        BuildOrder l1 = loaded.get(1);
        assertEquals(failed.id, l1.id);
        assertEquals(63, l1.targetY);
        assertEquals("minecraft:dirt", l1.fillItem);
        assertEquals(BuildOrder.State.FAILED, l1.getState());
        assertEquals(2, l1.getAttempts());
        assertEquals(failed.getLastError(), l1.getLastError());
        assertEquals(63, l1.getResolvedY());
        assertEquals(5, l1.getPlanCut());
        assertEquals(3, l1.getPlanFill());
        assertEquals(1, l1.getPlanSkip());
        assertEquals(2, l1.getProgressDone());
        assertEquals(8, l1.getProgressTotal());
        assertEquals(1700000001234L, l1.getUpdatedAt());
        assertNull(l1.getSite());
        assertNull(l1.getStationPos());

        BuildOrder l2 = loaded.get(2);
        assertEquals(queued.id, l2.id);
        assertEquals(BuildOrder.Stage.FLATTEN, l2.getStage());
        assertEquals(BuildOrder.State.QUEUED, l2.getState());
        assertEquals(BuildOrder.NO_TARGET_Y, l2.getResolvedY());
        assertNull(l2.getSite());
    }

    @Test
    void worldsAndDimensionsAreIsolated() {
        File tmpDir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(tmpDir);
        BuildOrder a = BuildOrder.create("sp_a", 0, BOX, "A", "furnace", 1, null, null);
        BuildOrder b = BuildOrder.create("sp_a", -1, BOX, "A-nether", "furnace", 1, null, null);
        BuildOrder c = BuildOrder.create("sp_b", 0, BOX, "B", "furnace", 1, null, null);

        assertTrue(store.save("sp_a", 0, List.of(a)));
        assertTrue(store.save("sp_a", -1, List.of(b)));
        assertTrue(store.save("sp_b", 0, List.of(c)));
        assertTrue(new File(tmpDir, "sp_a_d0.json").isFile());
        assertTrue(new File(tmpDir, "sp_a_d-1.json").isFile());
        assertTrue(new File(tmpDir, "sp_b_d0.json").isFile());

        assertEquals(List.of(a.id), ids(store.load("sp_a", 0)));
        assertEquals(List.of(b.id), ids(store.load("sp_a", -1)));
        assertEquals(List.of(c.id), ids(store.load("sp_b", 0)));
        assertTrue(store.load("sp_missing", 0).isEmpty());
        assertTrue(store.load("sp_a", 7).isEmpty());

        // 覆盖保存：旧内容不残留
        BuildOrder a2 = BuildOrder.create("sp_a", 0, BOX, "A2", "furnace", 1, null, null);
        assertTrue(store.save("sp_a", 0, List.of(a2)));
        assertEquals(List.of(a2.id), ids(store.load("sp_a", 0)));
        assertEquals(List.of(b.id), ids(store.load("sp_a", -1)), "覆盖一个维度不应影响其它维度");
    }

    @Test
    void corruptOrPartialFilesDoNotThrowAndSkipBadEntries() throws Exception {
        File tmpDir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(tmpDir);
        Files.write(new File(tmpDir, "sp_garbage_d0.json").toPath(), "{not valid json".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_garbage", 0).isEmpty());

        Files.write(new File(tmpDir, "sp_array_d0.json").toPath(), "[]".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_array", 0).isEmpty());

        Files.write(new File(tmpDir, "sp_noorders_d0.json").toPath(),
                "{\"schema\":1,\"orders\":\"oops\"}".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load("sp_noorders", 0).isEmpty());

        Files.write(new File(tmpDir, "sp_empty_d0.json").toPath(), new byte[0]);
        assertTrue(store.load("sp_empty", 0).isEmpty());

        BuildOrder good = BuildOrder.create("sp_partial", 0, BOX, "基地", "furnace", 1, null, null);
        String json = store.serialize("sp_partial", 0, List.of(good));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        root.getAsJsonArray("orders").add(new com.google.gson.JsonPrimitive("junk"));
        root.getAsJsonArray("orders").add(new JsonParser().parse("{\"id\":\"only-id\"}").getAsJsonObject());
        root.getAsJsonArray("orders").add(new JsonParser().parse("{\"id\":\"dup\",\"min\":[0,0,0],\"max\":[1,1,1]}").getAsJsonObject());
        root.getAsJsonArray("orders").add(new JsonParser().parse("{\"id\":\"dup\",\"min\":[0,0,0],\"max\":[1,1,1]}").getAsJsonObject());
        Files.write(new File(tmpDir, "sp_partial_d0.json").toPath(), root.toString().getBytes(StandardCharsets.UTF_8));

        List<BuildOrder> loaded = store.load("sp_partial", 0);
        assertEquals(2, loaded.size(), "坏条目被跳过；重复 id 只保留第一条");
        assertEquals(good.id, loaded.get(0).id);
        assertEquals("dup", loaded.get(1).id);
        assertEquals("sp_partial", loaded.get(1).worldId);
        assertEquals(0, loaded.get(1).dim);
    }

    @Test
    void unsafeWorldKeysNeverEscapeDirectory() {
        File tmpDir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(tmpDir);
        assertEquals(tmpDir, store.resolveFile("../evil", 0).getParentFile());
        assertFalse(store.resolveFile("../evil", 0).getName().contains("/"));
        assertFalse(store.resolveFile("..\\evil", 0).getName().contains("\\"));
        assertFalse(store.resolveFile("a/b:c", 0).getName().contains("/"));
        assertFalse(store.resolveFile("a/b:c", 0).getName().contains(":"));
        assertEquals("unknown_d0.json", store.resolveFile("", 0).getName());
        assertEquals("unknown_d-1.json", store.resolveFile(null, -1).getName());
    }

    @Test
    void saveCreatesMissingDirectories() {
        File tmpDir = tempDir();
        File nested = new File(tmpDir, "deep/build");
        BuildOrderStore store = BuildOrderStore.forDirectory(nested);
        BuildOrder order = BuildOrder.create("sp_x", 0, BOX, "", "furnace", 1, null, null);
        assertTrue(store.save("sp_x", 0, List.of(order)));
        assertTrue(new File(nested, "sp_x_d0.json").isFile());
        assertFalse(new File(nested, "sp_x_d0.json.tmp").exists());
    }

    private static List<String> ids(List<BuildOrder> orders) {
        List<String> out = new ArrayList<>();
        for (BuildOrder order : orders) out.add(order.id);
        return out;
    }
}
