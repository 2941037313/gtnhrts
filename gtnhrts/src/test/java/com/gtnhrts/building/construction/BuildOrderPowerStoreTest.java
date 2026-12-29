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
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S4 P3：BuildOrderStore 读写供电字段 / 老 JSON 兼容（无需 Minecraft 运行时）。 */
class BuildOrderPowerStoreTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);
    private final List<File> createdDirs = new ArrayList<>();

    private File tempDir() {
        File dir = new File(new File("build/tmp/build-order-power-store-tests"), UUID.randomUUID().toString());
        if (!dir.mkdirs()) throw new IllegalStateException("Cannot create test temp dir " + dir.getAbsolutePath());
        createdDirs.add(dir);
        return dir;
    }

    @AfterEach
    void cleanup() {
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

    private static List<BuildOrder.Site> threeSites() {
        return new ArrayList<>(Arrays.asList(
                new BuildOrder.Site(new BlockPos3(12, 65, 22), ForgeDirection.NORTH),
                new BuildOrder.Site(new BlockPos3(14, 65, 22), ForgeDirection.NORTH),
                new BuildOrder.Site(new BlockPos3(16, 65, 22), ForgeDirection.EAST)));
    }

    /** 批量 3 台建成 → Stage.POWER / POWER_WIRING，关联一张共享供电工单。 */
    private static BuildOrder powerWiringOrder() {
        BuildOrder order = BuildOrder.create("sp_test", 0, BOX, "基地", "gt.machine.macerator.lv", 3, 64, null);
        order.transition(BuildOrder.State.FLATTENING, "整平");
        order.recordPlan(64, 0, 0, 0);
        order.enterBuildStage();
        order.transition(BuildOrder.State.SITE_SEARCH, "选址");
        List<BuildOrder.Site> sites = threeSites();
        order.setPendingSites(sites);
        order.transition(BuildOrder.State.PLACING, "放置");
        order.transition(BuildOrder.State.VERIFYING, "验证");
        for (BuildOrder.Site s : sites) {
            order.setSite(s);
            order.setStationPos(s.pos);
            order.markSiteBuilt(s);
        }
        assertTrue(order.beginPowerStage("进入供电"));
        order.setPowerTicketId("pw-roundtrip-1");
        assertTrue(order.syncPowerState(BuildOrder.State.POWER_WIRING, "布线中"));
        order.setPowerTicketState("PLACING");
        order.setPowerWarning("供电尚未完成");
        order.setSkipPower(true);
        return order;
    }

    @Test
    void roundTripPreservesPowerFieldsAndBuiltSites() {
        File dir = tempDir();
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        BuildOrder original = powerWiringOrder();
        assertTrue(store.save("sp_test", 0, List.of(original)));

        // JSON 里应显式带新字段（便于外部页面/排障）
        JsonObject root = new JsonParser().parse(store.serialize("sp_test", 0, List.of(original))).getAsJsonObject();
        JsonObject json = root.getAsJsonArray("orders").get(0).getAsJsonObject();
        assertEquals("POWER", json.get("stage").getAsString());
        assertEquals("POWER_WIRING", json.get("state").getAsString());
        assertEquals("pw-roundtrip-1", json.get("powerTicketId").getAsString());
        assertEquals("PLACING", json.get("powerTicketState").getAsString());
        assertEquals("供电尚未完成", json.get("powerWarning").getAsString());
        assertTrue(json.get("skipPower").getAsBoolean());
        assertEquals(3, json.getAsJsonArray("builtSites").size());
        assertEquals(0, json.getAsJsonArray("pendingSites").size());

        List<BuildOrder> loaded = BuildOrderStore.forDirectory(dir).load("sp_test", 0);
        assertEquals(1, loaded.size());
        BuildOrder l = loaded.get(0);
        assertEquals(original.id, l.id);
        assertEquals(BuildOrder.Stage.POWER, l.getStage());
        assertEquals(BuildOrder.State.POWER_WIRING, l.getState());
        assertEquals("pw-roundtrip-1", l.getPowerTicketId());
        assertEquals("PLACING", l.getPowerTicketState());
        assertEquals("供电尚未完成", l.getPowerWarning());
        assertTrue(l.isSkipPower());
        assertEquals(3, l.getSitesBuilt());
        assertEquals(3, l.getBuiltSites().size());
        assertEquals(threeSites(), l.getBuiltSites());
        assertEquals(new BlockPos3(14, 65, 22), l.getBuiltSites().get(1).pos);
        assertEquals(ForgeDirection.EAST, l.getBuiltSites().get(2).facing);
        assertEquals(new BlockPos3(16, 65, 22), l.getStationPos());
        assertEquals(original.getDetail(), l.getDetail());
        assertEquals(original.getLastError(), l.getLastError());
        assertEquals(original.getUpdatedAt(), l.getUpdatedAt());
        assertFalse(l.isTerminal());
    }

    @Test
    void skipPowerCompletedOrderRoundTrips() {
        File dir = tempDir();
        BuildOrder order = powerWiringOrder();
        order.syncPowerState(BuildOrder.State.POWER_BLOCKED, "缺电源");
        String warning = "未供电（用户跳过供电）：缺电源";
        assertTrue(order.skipPowerComplete("建设完成；" + warning, warning));
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        assertTrue(store.save("sp_skip", 0, List.of(order)));

        List<BuildOrder> loaded = store.load("sp_skip", 0);
        assertEquals(1, loaded.size());
        BuildOrder l = loaded.get(0);
        assertEquals(BuildOrder.Stage.POWER, l.getStage());
        assertEquals(BuildOrder.State.DONE, l.getState());
        assertTrue(l.isTerminal());
        assertTrue(l.isSkipPower());
        assertEquals(warning, l.getPowerWarning());
        assertEquals("SKIPPED", l.getPowerTicketState());
        assertEquals("pw-roundtrip-1", l.getPowerTicketId());
        assertTrue(l.getDetail().contains("缺电源"));
        assertEquals(3, l.getBuiltSites().size());
    }

    /** S1/S3 时代的老 JSON：没有 skipPower / powerTicketId / powerTicketState / powerWarning / builtSites。 */
    private static final String LEGACY_JSON = "{\n"
            + "  \"schema\": 1, \"worldKey\": \"sp_old\", \"dim\": 0, \"savedAt\": 1700000000000,\n"
            + "  \"orders\": [\n"
            + "    {\n"
            + "      \"id\": \"old-done-1\", \"createdAt\": 1700000000000, \"worldId\": \"sp_old\", \"dim\": 0,\n"
            + "      \"areaLabel\": \"旧基地\", \"min\": [10,60,20], \"max\": [15,70,25],\n"
            + "      \"deviceId\": \"furnace\", \"count\": 1, \"layout\": \"AUTO\", \"targetY\": null,\n"
            + "      \"fillItem\": \"\", \"kind\": \"BUILD\", \"roofY\": null, \"roofItem\": \"\",\n"
            + "      \"structure\": false, \"structureId\": \"\", \"requiredTier\": 0,\n"
            + "      \"structureMode\": \"AUTO\", \"structureFacing\": \"\",\n"
            + "      \"stage\": \"BUILD\", \"state\": \"DONE\", \"attempts\": 0,\n"
            + "      \"site\": {\"pos\": [12,65,22], \"facing\": \"WEST\"},\n"
            + "      \"stationPos\": [12,65,22], \"lastError\": \"\", \"detail\": \"旧存档已完成\",\n"
            + "      \"resolvedY\": 64, \"planCut\": 3, \"planFill\": 2, \"planSkip\": 0,\n"
            + "      \"progressDone\": 5, \"progressTotal\": 5, \"pendingSites\": [], \"sitesBuilt\": 1,\n"
            + "      \"updatedAt\": 1700000001000\n"
            + "    },\n"
            + "    {\n"
            + "      \"id\": \"old-done-no-station\", \"createdAt\": 1700000000000, \"worldId\": \"sp_old\", \"dim\": 0,\n"
            + "      \"areaLabel\": \"旧整平\", \"min\": [10,60,20], \"max\": [15,70,25],\n"
            + "      \"deviceId\": \"\", \"count\": 0, \"layout\": \"AUTO\", \"targetY\": null,\n"
            + "      \"fillItem\": \"\", \"kind\": \"FLATTEN\", \"roofY\": null, \"roofItem\": \"\",\n"
            + "      \"stage\": \"FLATTEN\", \"state\": \"DONE\", \"attempts\": 0, \"site\": null,\n"
            + "      \"stationPos\": null, \"lastError\": \"\", \"detail\": \"旧整平完成\",\n"
            + "      \"resolvedY\": 64, \"planCut\": 0, \"planFill\": 0, \"planSkip\": 0,\n"
            + "      \"progressDone\": 0, \"progressTotal\": 0, \"pendingSites\": [], \"sitesBuilt\": 0,\n"
            + "      \"updatedAt\": 1700000001000\n"
            + "    },\n"
            + "    {\n"
            + "      \"id\": \"old-queued\", \"createdAt\": 1700000000000, \"worldId\": \"sp_old\", \"dim\": 0,\n"
            + "      \"areaLabel\": \"旧排队\", \"min\": [10,60,20], \"max\": [15,70,25],\n"
            + "      \"deviceId\": \"gt.machine.macerator.lv\", \"count\": 1, \"layout\": \"AUTO\",\n"
            + "      \"kind\": \"BUILD\", \"stage\": \"FLATTEN\", \"state\": \"QUEUED\", \"attempts\": 0,\n"
            + "      \"site\": null, \"stationPos\": null, \"pendingSites\": [], \"sitesBuilt\": 0,\n"
            + "      \"updatedAt\": 1700000001000\n"
            + "    }\n"
            + "  ]\n"
            + "}";

    @Test
    void legacyJsonWithoutPowerFieldsLoadsWithOldSemantics() throws Exception {
        File dir = tempDir();
        Files.write(new File(dir, "sp_old_d0.json").toPath(), LEGACY_JSON.getBytes(StandardCharsets.UTF_8));
        List<BuildOrder> loaded = BuildOrderStore.forDirectory(dir).load("sp_old", 0);
        assertEquals(3, loaded.size());

        // 旧 DONE 订单原样 DONE（stage=BUILD），不会回溯供电
        BuildOrder done = loaded.get(0);
        assertEquals("old-done-1", done.id);
        assertEquals(BuildOrder.Stage.BUILD, done.getStage());
        assertEquals(BuildOrder.State.DONE, done.getState());
        assertTrue(done.isTerminal());
        assertFalse(done.isPowerStage());
        assertNull(done.getPowerTicketId());
        assertEquals("", done.getPowerTicketState());
        assertEquals("", done.getPowerWarning());
        assertFalse(done.isSkipPower());
        // builtSites 缺失 → 退化为仅有 stationPos（facing 取同址 site 的 facing）
        assertEquals(1, done.getBuiltSites().size());
        assertEquals(new BlockPos3(12, 65, 22), done.getBuiltSites().get(0).pos);
        assertEquals(ForgeDirection.WEST, done.getBuiltSites().get(0).facing);
        assertEquals("旧存档已完成", done.getDetail());

        BuildOrder flattenDone = loaded.get(1);
        assertEquals(BuildOrder.State.DONE, flattenDone.getState());
        assertEquals(BuildOrder.Stage.FLATTEN, flattenDone.getStage());
        assertTrue(flattenDone.isFlattenOnly());
        assertNull(flattenDone.getPowerTicketId());
        assertTrue(flattenDone.getBuiltSites().isEmpty(), "no stationPos → no builtSites");

        BuildOrder queued = loaded.get(2);
        assertEquals(BuildOrder.State.QUEUED, queued.getState());
        assertEquals(BuildOrder.Stage.FLATTEN, queued.getStage());
        assertNull(queued.getPowerTicketId());
        assertFalse(queued.isSkipPower());
        assertTrue(queued.getBuiltSites().isEmpty());
    }

    @Test
    void loadingLegacyJsonAndSavingAgainEmitsNewFieldsWithoutChangingState() throws Exception {
        File dir = tempDir();
        Files.write(new File(dir, "sp_old_d0.json").toPath(), LEGACY_JSON.getBytes(StandardCharsets.UTF_8));
        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        List<BuildOrder> loaded = store.load("sp_old", 0);
        assertTrue(store.save("sp_old", 0, loaded));
        // 升级后的文件再次读回：状态不变，新字段已在
        List<BuildOrder> again = store.load("sp_old", 0);
        assertEquals(3, again.size());
        assertEquals(BuildOrder.State.DONE, again.get(0).getState());
        assertEquals(BuildOrder.Stage.BUILD, again.get(0).getStage());
        assertNull(again.get(0).getPowerTicketId());
        assertEquals(1, again.get(0).getBuiltSites().size());
        // 之后再读新文件仍是 DONE
        JsonObject root = new JsonParser().parse(store.serialize("sp_old", 0, again)).getAsJsonObject();
        JsonObject first = root.getAsJsonArray("orders").get(0).getAsJsonObject();
        assertEquals("DONE", first.get("state").getAsString());
        assertEquals("BUILD", first.get("stage").getAsString());
        assertNotNull(first.get("builtSites"));
        assertTrue(first.has("skipPower"));
        // Gson 默认不写 null 成员：powerTicketId 缺失等价于 null（parseOrder 两边都接受）
        assertTrue(!first.has("powerTicketId") || first.get("powerTicketId").isJsonNull());
        assertNull(again.get(0).getPowerTicketId());
    }
}
