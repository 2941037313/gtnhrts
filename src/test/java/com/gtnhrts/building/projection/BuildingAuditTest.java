package com.gtnhrts.building.projection;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BuildingAuditTest {
    private static final ItemKey MACHINE = ItemKey.of("gregtech:gt.blockmachines", 1000, "Controller");
    private static final ItemKey CASING = ItemKey.of("test:casing", 11, "Casing");
    private static final ItemKey COIL = ItemKey.of("test:coil", 0, "Coil");
    private static final ItemKey MUFFLER = ItemKey.of("gregtech:gt.blockmachines", 1500, "Muffler");

    @Test void machineIdentityIncludesBothPhysicalMetaAndGtId() {
        var original = new DemolitionManager.BlockIdentity(10, 1, 42);
        assertEquals(original, new DemolitionManager.BlockIdentity(10, 1, 42));
        assertNotEquals(original, new DemolitionManager.BlockIdentity(10, 1, 43));
        assertNotEquals(original, new DemolitionManager.BlockIdentity(10, 0, 42));
        assertNotEquals(original, new DemolitionManager.BlockIdentity(11, 1, 42));
    }

    @Test void onlyOrdinaryDirtMayGrowIntoVanillaGrassDuringDemolition() {
        int dirt = 37, grass = 61;
        var plain = new DemolitionManager.BlockIdentity(dirt, 0, -1);
        var grown = new DemolitionManager.BlockIdentity(grass, 0, -1);
        assertTrue(plain.grewGrass(grown, dirt, grass));
        assertNotEquals(plain, grown, "Selection and deduplication still distinguish dirt and grass");
        assertFalse(grown.grewGrass(plain, dirt, grass));
        assertFalse(plain.grewGrass(null, dirt, grass));
        assertFalse(plain.grewGrass(new DemolitionManager.BlockIdentity(72, 0, -1), dirt, grass));
        assertFalse(plain.grewGrass(new DemolitionManager.BlockIdentity(grass, 1, -1), dirt, grass));
        assertFalse(plain.grewGrass(new DemolitionManager.BlockIdentity(grass, 0, 42), dirt, grass));
        assertFalse(new DemolitionManager.BlockIdentity(dirt, 0, 42).grewGrass(grown, dirt, grass));
        for (int meta : new int[]{1, 2}) {
            assertFalse(new DemolitionManager.BlockIdentity(dirt, meta, -1).grewGrass(grown, dirt, grass));
        }
    }

    @Test void oldUndoCannotDeleteNewTargetAtSameCoordinates() {
        var dm = DemolitionManager.get();
        var pos = new BlockPos3(1, 70, 3);
        dm.resetForWorldUnload();
        try {
            dm.addTargetInDimension(0, pos, "A", false);
            dm.removeTarget(0, pos);
            var newer = new DemolitionManager.DemolitionTarget(pos, "B", 0);
            dm.addTargetDirect(newer);
            assertFalse(dm.undoLastAction());
            assertSame(newer, dm.getTarget(0, pos));
        } finally {
            dm.resetForWorldUnload();
        }
    }

    @Test void blastUsesTwoHollowCoilRingsAndOneExhaustInsteadOfGuessingFromFrequency() {
        var bp = MultiblockStructureExtractor.BuiltInTemplates.gtShell(MACHINE, CASING, COIL, MUFFLER);
        assertEquals(34, bp.blocks.size());
        assertEquals(16, bp.blocks.stream().filter(b -> b.registryId.equals(COIL.registryId)).count());
        assertEquals(16, bp.blocks.stream().filter(b -> b.isOptionalHatch).count());
        assertEquals(1, bp.blocks.stream().filter(b -> b.facesUp && b.dx == 0 && b.dy == 3 && b.dz == 1).count());
        assertEquals(0, bp.recommendedLiftY());
        assertNull(MultiblockStructureExtractor.BuiltInTemplates.gtShell(MACHINE, CASING, COIL, null));
        checkRotations(bp);
    }

    @Test void freezerIsHollowAndAnchoredAtFrontMiddle() {
        var bp = MultiblockStructureExtractor.BuiltInTemplates.gtShell(MACHINE, CASING, null, null);
        assertEquals(26, bp.blocks.size());
        assertEquals(25, bp.blocks.stream().filter(b -> b.isOptionalHatch).count());
        assertEquals(1, bp.recommendedLiftY());
        assertFalse(bp.blocks.stream().anyMatch(b -> b.dx == 0 && b.dy == 0 && b.dz == 1));
        checkRotations(bp);
    }

    private static void checkRotations(MultiblockStructureExtractor.MultiblockBlueprint bp) {
        for (int rotation = 0; rotation < 4; rotation++) {
            var occupied = new HashSet<List<Integer>>();
            for (var block : bp.blocks) {
                var offset = MultiblockStructureExtractor.PureMath.rotateOffset(block.dx, block.dy, block.dz, rotation);
                assertTrue(occupied.add(List.of(offset[0], offset[1], offset[2])));
                if (block.isController) assertArrayEquals(new int[]{0, 0, 0}, offset);
            }
        }
    }

    @Test void batchCannotOverwriteAnActiveProjection() {
        var pm = ProjectionManager.get();
        pm.resetForWorldUnload();
        try {
            var pos = new BlockPos3(0, 64, 0);
            var original = new GhostProjection(pos, MACHINE, "A", 0);
            pm.addProjectionDirect(original);
            for (var state : List.of(GhostProjection.Status.FETCHING, GhostProjection.Status.CRAFTING, GhostProjection.Status.PLACING)) {
                original.setStatus(state, "");
                assertEquals(0, pm.addProjectionsBatch(null, List.of(new GhostProjection(pos, CASING, "B", 0)), "B"));
                assertSame(original, pm.getProjection(0, pos));
            }
        } finally {
            pm.resetForWorldUnload();
        }
    }
}
