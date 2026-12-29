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

/** S3：多方块订单字段 / 状态机 / 持久化往返 / 旧存档默认值。 */
class BuildOrderMultiblockTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);
    private final List<File> dirs = new ArrayList<>();

    @AfterEach
    void cleanup() {
        StructureBuildCoordinator.resetForTest();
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
        File dir = new File(new File("build/tmp/build-order-multiblock-tests"), UUID.randomUUID().toString());
        if (!dir.mkdirs()) throw new IllegalStateException("Cannot create test temp dir " + dir.getAbsolutePath());
        dirs.add(dir);
        return dir;
    }

    @Test
    void createStructureSetsFieldsAndForcesSingleController() {
        BuildOrder order = BuildOrder.createStructure("sp_test", 0, BOX, "基地", "gt-multi-7", 63, "minecraft:dirt",
                "gt5u:gregtech:gt.blockmachines@1000", 3, "native");
        assertTrue(order.isStructure());
        assertTrue(order.isDeviceBuild());
        assertFalse(order.isRoof());
        assertFalse(order.isFlattenOnly());
        assertEquals(BuildOrder.Kind.BUILD, order.kind);
        assertEquals(1, order.count, "S3 v1: exactly one controller per order");
        assertEquals(BatchSitePlanner.Layout.AUTO, order.layout);
        assertEquals("gt5u:gregtech:gt.blockmachines@1000", order.structureId);
        assertEquals(3, order.requiredTier);
        assertEquals("NATIVE", order.structureMode);
        assertEquals(63, order.targetY);
        assertEquals("minecraft:dirt", order.fillItem);
        assertEquals(BuildOrder.State.QUEUED, order.getState());
        assertNotNull(order.id);
        assertTrue(order.toString().contains("multiblock"));

        BuildOrder auto = BuildOrder.createStructure("sp_test", 0, BOX, "基地", "gt-multi-7", null, null,
                "", 0, "something-unknown");
        assertEquals("AUTO", auto.structureMode, "unknown mode falls back to AUTO");
        assertEquals(BuildOrder.NO_TARGET_Y, auto.targetY);
        assertEquals("", auto.structureId);
        assertEquals("", auto.structureFacing, "no facing = auto (controller faces the player)");

        BuildOrder facing = BuildOrder.createStructure("sp_test", 0, BOX, "基地", "gt-multi-7", null, null,
                "gt5u:x", 0, "AUTO", "east");
        assertEquals("EAST", facing.structureFacing, "explicit facing is normalised");
        assertEquals("", BuildOrder.normalizeStructureFacing("UNKNOWN"));
        assertEquals("", BuildOrder.normalizeStructureFacing("up"));
        assertEquals("", BuildOrder.normalizeStructureFacing(null));
        assertEquals("NORTH", BuildOrder.normalizeStructureFacing(" north "));
    }

    @Test
    void fullConstructorNormalisesStructureOrdersAndKeepsLegacyDefaults() {
        BuildOrder forced = new BuildOrder("id-multi", 1L, "sp_test", 0, "基地", BOX, "gt-multi-7", 5,
                BuildOrder.NO_TARGET_Y, "", BatchSitePlanner.Layout.GRID, BuildOrder.Kind.BUILD,
                BuildOrder.NO_ROOF_Y, "", true, "gt5u:x", 2, "GHOST");
        assertTrue(forced.isStructure());
        assertEquals(1, forced.count, "structure orders force count=1");
        assertEquals(BatchSitePlanner.Layout.AUTO, forced.layout, "structure orders force layout=AUTO");
        assertEquals("GHOST", forced.structureMode);
        assertEquals("gt5u:x", forced.structureId);
        assertEquals(2, forced.requiredTier);

        // Legacy S2 constructor: structure defaults are off / empty / 0 / AUTO.
        BuildOrder legacy = new BuildOrder("id-legacy", 1L, "sp_test", 0, "基地", BOX, "furnace", 3,
                BuildOrder.NO_TARGET_Y, "", BatchSitePlanner.Layout.GRID, BuildOrder.Kind.BUILD,
                BuildOrder.NO_ROOF_Y, "");
        assertFalse(legacy.isStructure());
        assertEquals(3, legacy.count);
        assertEquals(BatchSitePlanner.Layout.GRID, legacy.layout);
        assertEquals("", legacy.structureId);
        assertEquals(0, legacy.requiredTier);
        assertEquals("AUTO", legacy.structureMode);

        // structure=true on a ROOF order is ignored (roof keeps its semantics).
        BuildOrder roof = new BuildOrder("id-roof", 1L, "sp_test", 0, "基地", BOX, "gt-multi-7", 5,
                BuildOrder.NO_TARGET_Y, "", BatchSitePlanner.Layout.AUTO, BuildOrder.Kind.ROOF, 66, "minecraft:stone",
                true, "gt5u:x", 2, "NATIVE");
        assertTrue(roof.isRoof());
        assertFalse(roof.isStructure());
        assertEquals(0, roof.count);
        assertEquals("", roof.structureId);
        assertEquals(0, roof.requiredTier);
    }

    @Test
    void constructingStateMachineOnlyReachesDoneThroughVerifying() {
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.PLACING, BuildOrder.State.CONSTRUCTING));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.CONSTRUCTING, BuildOrder.State.VERIFYING));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.CONSTRUCTING, BuildOrder.State.PLACING));
        assertFalse(BuildOrder.isLegalTransition(BuildOrder.State.CONSTRUCTING, BuildOrder.State.DONE),
                "must verify station registration first");
        assertFalse(BuildOrder.isLegalTransition(BuildOrder.State.CONSTRUCTING, BuildOrder.State.QUEUED));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.VERIFYING, BuildOrder.State.DONE));

        BuildOrder order = BuildOrder.createStructure("sp_test", 0, BOX, "基地", "gt-multi-7", null, null,
                "", 0, "AUTO");
        assertTrue(order.transition(BuildOrder.State.FLATTENING, "整平"));
        order.enterBuildStage();
        assertTrue(order.transition(BuildOrder.State.SITE_SEARCH, "选址"));
        assertTrue(order.transition(BuildOrder.State.PLACING, "放置控制器"));
        assertTrue(order.transition(BuildOrder.State.CONSTRUCTING, "结构搭建中"));
        assertEquals(BuildOrder.State.CONSTRUCTING, order.getState());
        assertFalse(order.getStateText().isEmpty());
        assertFalse(order.isTerminal());
        assertFalse(order.transition(BuildOrder.State.DONE, "跳过验收"), "no direct CONSTRUCTING -> DONE");
        assertEquals(BuildOrder.State.CONSTRUCTING, order.getState());
        assertFalse(order.markDone(new BlockPos3(1, 2, 3), "x"), "markDone also refuses to skip VERIFYING");
        assertTrue(order.transition(BuildOrder.State.VERIFYING, "验收"));
        assertTrue(order.markDone(new BlockPos3(13, 65, 22), "已建成"));
        assertEquals(BuildOrder.State.DONE, order.getState());
        assertTrue(order.isTerminal());
    }

    @Test
    void constructingCanFailAndBeRetriedWithoutLosingFields() {
        BuildOrder order = BuildOrder.createStructure("sp_test", 0, BOX, "基地", "gt-multi-7", null, null,
                "gt5u:x", 2, "NATIVE");
        order.transition(BuildOrder.State.PLACING, "放置");
        order.transition(BuildOrder.State.CONSTRUCTING, "结构搭建中");
        order.setSite(new BuildOrder.Site(new BlockPos3(12, 64, 22), ForgeDirection.NORTH));
        assertTrue(order.markFailed("缺少全息投影仪"));
        assertEquals(BuildOrder.State.FAILED, order.getState());
        assertTrue(order.retry());
        assertEquals(BuildOrder.State.QUEUED, order.getState());
        assertEquals(1, order.getAttempts());
        assertEquals(1, order.count);
        assertEquals("gt5u:x", order.structureId);
        assertEquals("NATIVE", order.structureMode);
        assertEquals(2, order.requiredTier);
        assertNotNull(order.getSite());
    }

    @Test
    void constructingOrderRoundTripsThroughStore() throws Exception {
        File dir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        BuildOrder order = BuildOrder.createStructure("sp_test", 0, BOX, "基地", "gt-multi-7", 63, "minecraft:dirt",
                "gt5u:gregtech:gt.blockmachines@1000", 2, "NATIVE", "WEST");
        order.transition(BuildOrder.State.FLATTENING, "整平");
        order.enterBuildStage();
        order.transition(BuildOrder.State.SITE_SEARCH, "选址");
        order.transition(BuildOrder.State.PLACING, "放置");
        order.setSite(new BuildOrder.Site(new BlockPos3(13, 64, 22), ForgeDirection.NORTH));
        order.transition(BuildOrder.State.CONSTRUCTING, "结构搭建中");
        order.setProgress(3, 26);
        order.setDetail("多方块搭建中（第 2 轮）");

        String json = store.serialize("sp_test", 0, List.of(order));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonObject o = root.getAsJsonArray("orders").get(0).getAsJsonObject();
        assertTrue(o.get("structure").getAsBoolean());
        assertEquals("gt5u:gregtech:gt.blockmachines@1000", o.get("structureId").getAsString());
        assertEquals(2, o.get("requiredTier").getAsInt());
        assertEquals("NATIVE", o.get("structureMode").getAsString());
        assertEquals("WEST", o.get("structureFacing").getAsString());
        assertEquals("CONSTRUCTING", o.get("state").getAsString());
        assertEquals("BUILD", o.get("kind").getAsString());

        assertTrue(store.save("sp_test", 0, List.of(order)));
        List<BuildOrder> loaded = BuildOrderStore.forDirectory(dir).load("sp_test", 0);
        assertEquals(1, loaded.size());
        BuildOrder back = loaded.get(0);
        assertTrue(back.isStructure());
        assertEquals("gt5u:gregtech:gt.blockmachines@1000", back.structureId);
        assertEquals(2, back.requiredTier);
        assertEquals("NATIVE", back.structureMode);
        assertEquals("WEST", back.structureFacing);
        assertEquals(BuildOrder.State.CONSTRUCTING, back.getState());
        assertEquals(BuildOrder.Stage.BUILD, back.getStage());
        assertEquals(1, back.count);
        assertEquals(BatchSitePlanner.Layout.AUTO, back.layout);
        assertEquals(63, back.targetY);
        assertEquals("minecraft:dirt", back.fillItem);
        assertEquals(new BlockPos3(13, 64, 22), back.getSite().pos);
        assertEquals(ForgeDirection.NORTH, back.getSite().facing);
        assertEquals(3, back.getProgressDone());
        assertEquals(26, back.getProgressTotal());
        assertEquals("多方块搭建中（第 2 轮）", back.getDetail());
    }

    @Test
    void legacySavedOrdersWithoutStructureFieldsStillLoad() throws Exception {
        File dir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        BuildOrder build = BuildOrder.create("sp_legacy", 0, BOX, "基地", "furnace", 3, null, null);
        String json = store.serialize("sp_legacy", 0, List.of(build));
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        JsonObject o = root.getAsJsonArray("orders").get(0).getAsJsonObject();
        o.remove("structure");
        o.remove("structureId");
        o.remove("requiredTier");
        o.remove("structureMode");
        o.remove("structureFacing");
        Files.write(new File(dir, "sp_legacy_d0.json").toPath(),
                root.toString().getBytes(StandardCharsets.UTF_8));

        List<BuildOrder> loaded = store.load("sp_legacy", 0);
        assertEquals(1, loaded.size());
        BuildOrder b = loaded.get(0);
        assertFalse(b.isStructure());
        assertEquals("", b.structureId);
        assertEquals(0, b.requiredTier);
        assertEquals("AUTO", b.structureMode);
        assertEquals("", b.structureFacing);
        assertEquals("furnace", b.deviceId);
        assertEquals(3, b.count);
    }

    @Test
    void malformedStructureModeAndNegativeTierAreSanitised() {
        BuildOrder order = new BuildOrder("id-x", 1L, "sp_test", 0, "基地", BOX, "gt-multi-7", 1,
                BuildOrder.NO_TARGET_Y, "", BatchSitePlanner.Layout.AUTO, BuildOrder.Kind.BUILD,
                BuildOrder.NO_ROOF_Y, "", true, "  gt5u:x  ", -5, "bogus");
        assertEquals("gt5u:x", order.structureId);
        assertEquals(0, order.requiredTier, "negative tiers clamp to 0 (unknown)");
        assertEquals("AUTO", order.structureMode);
        assertEquals("AUTO", BuildOrder.normalizeStructureMode(null));
        assertEquals("GHOST", BuildOrder.normalizeStructureMode(" ghost "));
        assertEquals("NATIVE", BuildOrder.normalizeStructureMode("Native"));
    }
}
