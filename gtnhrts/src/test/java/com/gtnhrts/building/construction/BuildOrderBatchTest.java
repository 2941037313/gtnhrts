package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S1 批量建设订单：待建选址的消耗、已建台数、以及存档往返。 */
class BuildOrderBatchTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);
    private final List<File> dirs = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (File d : dirs) delete(d);
    }

    private static void delete(File f) {
        if (f == null || !f.exists()) return;
        File[] cs = f.listFiles();
        if (cs != null) for (File c : cs) delete(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static BuildOrder.Site site(int x, int z) {
        return new BuildOrder.Site(new BlockPos3(x, 65, z), ForgeDirection.NORTH);
    }

    @Test
    void pendingSitesAreConsumedOneAtATimeUntilTheCountIsBuilt() {
        BuildOrder order = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 3, null, null,
                BatchSitePlanner.Layout.ROW);
        assertEquals(BatchSitePlanner.Layout.ROW, order.layout);
        assertEquals(3, order.count);
        assertEquals(0, order.getSitesBuilt());
        assertTrue(order.getPendingSites().isEmpty());

        List<BuildOrder.Site> plan = List.of(site(10, 20), site(12, 20), site(14, 20));
        order.setPendingSites(plan);
        order.setSite(plan.get(0));
        order.markSiteBuilt(plan.get(0));
        assertEquals(1, order.getSitesBuilt());
        assertEquals(2, order.getPendingSites().size());
        assertEquals(plan.get(1), order.getPendingSites().get(0), "first pending is the next device to build");
        order.setSite(order.getPendingSites().get(0));

        order.markSiteBuilt(plan.get(1));
        assertEquals(2, order.getSitesBuilt());
        assertEquals(1, order.getPendingSites().size());
        order.setSite(order.getPendingSites().get(0));
        order.markSiteBuilt(plan.get(2));
        assertEquals(3, order.getSitesBuilt(), "all three built");
        assertTrue(order.getPendingSites().isEmpty());
    }

    @Test
    void legacySingleOrderWithEmptyPendingListStillCountsAsBuilt() {
        BuildOrder legacy = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, null, null);
        legacy.setSite(site(10, 20));
        legacy.markSiteBuilt(site(10, 20));
        assertEquals(1, legacy.getSitesBuilt());
        assertTrue(legacy.getSitesBuilt() >= legacy.count, "legacy S0 order completes after its single station verifies");
        assertEquals(BatchSitePlanner.Layout.AUTO, legacy.layout);
    }

    @Test
    void roundTripPreservesLayoutPendingSitesAndSitesBuilt() throws Exception {
        File dir = new File(new File("build/tmp/build-order-batch-tests"), UUID.randomUUID().toString());
        assertTrue(dir.mkdirs());
        dirs.add(dir);
        BuildOrder order = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 4, null, null,
                BatchSitePlanner.Layout.GRID);
        List<BuildOrder.Site> plan = List.of(site(10, 20), site(12, 20), site(10, 22), site(12, 22));
        order.setPendingSites(plan);
        order.setSite(plan.get(0));
        order.markSiteBuilt(plan.get(0));
        order.setSite(order.getPendingSites().get(0));

        BuildOrderStore store = BuildOrderStore.forDirectory(dir);
        assertTrue(store.save("sp_test", 0, List.of(order)));
        List<BuildOrder> loaded = BuildOrderStore.forDirectory(dir).load("sp_test", 0);
        assertEquals(1, loaded.size());
        BuildOrder back = loaded.get(0);
        assertEquals(4, back.count);
        assertEquals(BatchSitePlanner.Layout.GRID, back.layout);
        assertEquals(1, back.getSitesBuilt());
        assertEquals(3, back.getPendingSites().size());
        assertEquals(plan.get(1), back.getPendingSites().get(0));
        assertEquals(plan.get(1), back.getSite());
        assertFalse(back.getPendingSites().contains(plan.get(0)), "built sites are not pending again");
    }
}
