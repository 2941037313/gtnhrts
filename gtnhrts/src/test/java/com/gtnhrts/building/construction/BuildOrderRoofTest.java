package com.gtnhrts.building.construction;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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

/** S2 顶棚订单：kind 字段、状态机、存档往返与旧存档兼容。 */
class BuildOrderRoofTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);
    private final List<File> dirs = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (File d : dirs) delete(d);
        dirs.clear();
    }

    private static void delete(File f) {
        if (f == null || !f.exists()) return;
        File[] cs = f.listFiles();
        if (cs != null) for (File c : cs) delete(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private File tempDir() {
        File dir = new File(new File("build/tmp/build-order-roof-tests"), UUID.randomUUID().toString());
        if (!dir.mkdirs()) throw new IllegalStateException("Cannot create test temp dir " + dir.getAbsolutePath());
        dirs.add(dir);
        return dir;
    }

    @Test
    void createRoofSetsKindFieldsAndStage() {
        BuildOrder order = BuildOrder.createRoof("sp_test", 63, BOX, "基地", 68, "  minecraft:dirt ");
        assertEquals(BuildOrder.Kind.ROOF, order.kind);
        assertTrue(order.isRoof());
        assertFalse(order.isFlattenOnly());
        assertFalse(order.isDeviceBuild());
        assertEquals("", order.deviceId, "roof never needs a device");
        assertEquals(0, order.count);
        assertEquals(68, order.roofY);
        assertEquals("minecraft:dirt", order.roofItem);
        assertEquals(BuildOrder.NO_TARGET_Y, order.targetY);
        assertEquals(BuildOrder.AUTO_FILL_ITEM, order.fillItem);
        assertEquals(BatchSitePlanner.Layout.AUTO, order.layout);
        assertEquals(BuildOrder.Stage.ROOF, order.getStage());
        assertEquals(BuildOrder.State.QUEUED, order.getState());
        assertEquals(63, order.dim);
        assertNull(order.getStationPos());
        assertNull(order.getSite());
        assertFalse(order.isTerminal());
        assertTrue(order.id != null && !order.id.isEmpty());
        assertTrue(order.toString().contains("roof"));

        BuildOrder auto = BuildOrder.createRoof("sp_test", 63, BOX, "基地", 68, null);
        assertEquals(BuildOrder.AUTO_FILL_ITEM, auto.roofItem);
    }

    @Test
    void legacyConstructorsInferKindAndStayBackwardCompatible() {
        BuildOrder build = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, null, null);
        assertEquals(BuildOrder.Kind.BUILD, build.kind);
        assertTrue(build.isDeviceBuild());
        assertFalse(build.isRoof());
        assertFalse(build.isFlattenOnly());
        assertEquals(BuildOrder.NO_ROOF_Y, build.roofY);
        assertEquals(BuildOrder.AUTO_FILL_ITEM, build.roofItem);
        assertEquals(BuildOrder.Stage.FLATTEN, build.getStage());

        BuildOrder flat = BuildOrder.createFlattenOnly("sp_test", 0, BOX, "基地", null, null);
        assertEquals(BuildOrder.Kind.FLATTEN, flat.kind);
        assertTrue(flat.isFlattenOnly());
        assertFalse(flat.isRoof());

        // 老调用：deviceId 为空 = 只整平
        BuildOrder emptyDevice = BuildOrder.create("sp_test", 0, BOX, "基地", "", 0, null, null);
        assertEquals(BuildOrder.Kind.FLATTEN, emptyDevice.kind);

        // 完整构造：ROOF 强制 deviceId=""、count=0、layout=AUTO
        BuildOrder forced = new BuildOrder("id-roof", 1L, "sp_test", 0, "基地", BOX, "furnace", 5,
                BuildOrder.NO_TARGET_Y, "", BatchSitePlanner.Layout.GRID,
                BuildOrder.Kind.ROOF, 66, "minecraft:stone");
        assertTrue(forced.isRoof());
        assertEquals("", forced.deviceId);
        assertEquals(0, forced.count);
        assertEquals(BatchSitePlanner.Layout.AUTO, forced.layout);
        assertEquals(66, forced.roofY);
        assertEquals("minecraft:stone", forced.roofItem);
        assertEquals(BuildOrder.Stage.ROOF, forced.getStage());
    }

    @Test
    void roofStateMachineGoesQueuedRoofingDone() {
        BuildOrder order = BuildOrder.createRoof("sp_test", 0, BOX, "基地", 68, null);
        assertTrue(order.transition(BuildOrder.State.ROOFING, "顶棚：采样选区…"));
        assertEquals(BuildOrder.State.ROOFING, order.getState());
        assertFalse(order.isTerminal());
        assertFalse(order.getStateText().isEmpty());
        // 顶棚流程不允许跑到设备选址/验收状态
        assertFalse(order.transition(BuildOrder.State.SITE_SEARCH, "x"));
        assertFalse(order.transition(BuildOrder.State.PLACING, "x"));
        assertFalse(order.transition(BuildOrder.State.VERIFYING, "x"));
        assertEquals(BuildOrder.State.ROOFING, order.getState());
        // 可以重复进入 ROOFING（重登恢复时 startRuntime 会再次 transition）
        assertTrue(order.transition(BuildOrder.State.ROOFING, "恢复"));
        order.setProgress(3, 12);
        assertEquals(3, order.getProgressDone());
        assertEquals(12, order.getProgressTotal());
        assertTrue(order.markDone(null, "顶棚已铺好"));
        assertEquals(BuildOrder.State.DONE, order.getState());
        assertTrue(order.isTerminal());
        assertNull(order.getStationPos());
        assertEquals("顶棚已铺好", order.getDetail());
        assertFalse(order.cancel());
        assertFalse(order.markFailed("x"));
    }

    @Test
    void roofFailureCanBeRetriedAndCancelled() {
        BuildOrder order = BuildOrder.createRoof("sp_test", 0, BOX, "基地", 68, "minecraft:cobblestone");
        assertTrue(order.transition(BuildOrder.State.ROOFING, "铺设"));
        assertTrue(order.markFailed("顶棚材料不足"));
        assertEquals(BuildOrder.State.FAILED, order.getState());
        assertEquals("顶棚材料不足", order.getLastError());
        assertTrue(order.retry());
        assertEquals(BuildOrder.State.QUEUED, order.getState());
        assertEquals(1, order.getAttempts());
        assertEquals("", order.getLastError());
        // 重试后再次进入顶棚流程（ROOF 阶段不变）
        assertEquals(BuildOrder.Stage.ROOF, order.getStage());
        assertTrue(order.transition(BuildOrder.State.ROOFING, "重试"));
        assertTrue(order.cancel());
        assertEquals(BuildOrder.State.CANCELLED, order.getState());
        assertTrue(order.retry());
        assertEquals(BuildOrder.State.QUEUED, order.getState());
        assertEquals(2, order.getAttempts());
        // 顶棚字段在多次状态变化后保持不变
        assertEquals(68, order.roofY);
        assertEquals("minecraft:cobblestone", order.roofItem);
        assertEquals(BuildOrder.Kind.ROOF, order.kind);
    }

    @Test
    void roofGroupLabelsAreStableAndOrderScoped() {
        BuildOrder order = BuildOrder.createRoof("sp_test", 0, BOX, "基地", 68, null);
        String roof = BuildOrderManager.roofGroupLabel(order);
        assertNotNull(roof);
        assertTrue(roof.startsWith("建设顶棚:"), roof);
        assertTrue(roof.endsWith(order.id.substring(0, 8)));
        assertEquals(roof, BuildOrderManager.roofGroupLabel(order));
        assertFalse(roof.equals(BuildOrderManager.fillGroupLabel(order)));
        assertFalse(roof.equals(BuildOrderManager.deviceGroupLabel(order)));
        BuildOrder other = BuildOrder.createRoof("sp_test", 0, BOX, "基地", 68, null);
        assertFalse(roof.equals(BuildOrderManager.roofGroupLabel(other)));
    }

    @Test
    void roofOrderRoundTripsThroughStore() throws Exception {
        File dir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        BuildOrder order = BuildOrder.createRoof("sp_test", 0, BOX, "基地", 68, "minecraft:dirt");
        assertTrue(order.transition(BuildOrder.State.ROOFING, "顶棚：准备铺设"));
        order.setProgress(2, 12);
        order.setDetail("顶棚：铺设 2/12（放置中 2）");

        String json = store.serialize("sp_test", 0, List.of(order));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonObject o = root.getAsJsonArray("orders").get(0).getAsJsonObject();
        assertEquals("ROOF", o.get("kind").getAsString());
        assertEquals(68, o.get("roofY").getAsInt());
        assertEquals("minecraft:dirt", o.get("roofItem").getAsString());

        assertTrue(store.save("sp_test", 0, List.of(order)));
        List<BuildOrder> loaded = BuildOrderStore.forDirectory(dir).load("sp_test", 0);
        assertEquals(1, loaded.size());
        BuildOrder back = loaded.get(0);
        assertTrue(back.isRoof());
        assertEquals(BuildOrder.Kind.ROOF, back.kind);
        assertEquals(68, back.roofY);
        assertEquals("minecraft:dirt", back.roofItem);
        assertEquals(BuildOrder.Stage.ROOF, back.getStage());
        assertEquals(BuildOrder.State.ROOFING, back.getState());
        assertEquals(2, back.getProgressDone());
        assertEquals(12, back.getProgressTotal());
        assertEquals("顶棚：铺设 2/12（放置中 2）", back.getDetail());
        assertEquals("", back.deviceId);
        assertEquals(0, back.count);
        assertEquals(BuildOrder.NO_TARGET_Y, back.targetY);
        assertEquals("", back.fillItem);
        assertNull(back.getSite());
        assertNull(back.getStationPos());
    }

    @Test
    void legacySavedOrdersWithoutKindFieldsStillLoad() throws Exception {
        File dir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        BuildOrder build = BuildOrder.create("sp_legacy", 0, BOX, "基地", "furnace", 3, null, null);
        BuildOrder flat = BuildOrder.createFlattenOnly("sp_legacy", 0, BOX, "基地", 64, null);

        String json = store.serialize("sp_legacy", 0, List.of(build, flat));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        for (JsonElement el : root.getAsJsonArray("orders")) {
            JsonObject o = el.getAsJsonObject();
            assertTrue(o.has("kind"), "new saves always write kind");
            o.remove("kind");
            o.remove("roofY");
            o.remove("roofItem");
        }
        root.getAsJsonArray("orders").get(0).getAsJsonObject().addProperty("kind", "SOMETHING_ELSE");
        Files.write(new File(dir, "sp_legacy_d0.json").toPath(),
                root.toString().getBytes(StandardCharsets.UTF_8));

        List<BuildOrder> loaded = store.load("sp_legacy", 0);
        assertEquals(2, loaded.size());
        BuildOrder b = loaded.get(0);
        assertEquals(BuildOrder.Kind.BUILD, b.kind, "missing/unknown kind + deviceId -> BUILD");
        assertTrue(b.isDeviceBuild());
        assertEquals("furnace", b.deviceId);
        assertEquals(3, b.count);
        assertEquals(BuildOrder.NO_ROOF_Y, b.roofY);
        assertEquals(BuildOrder.AUTO_FILL_ITEM, b.roofItem);
        BuildOrder f = loaded.get(1);
        assertEquals(BuildOrder.Kind.FLATTEN, f.kind, "missing kind + empty deviceId -> FLATTEN");
        assertTrue(f.isFlattenOnly());
        assertFalse(f.isRoof());
        assertEquals(64, f.targetY);
        assertEquals(BuildOrder.NO_ROOF_Y, f.roofY);
    }
}
