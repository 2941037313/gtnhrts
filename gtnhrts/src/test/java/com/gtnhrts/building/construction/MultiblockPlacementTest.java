package com.gtnhrts.building.construction;

import com.gtnhrts.building.projection.MultiblockStructureExtractor.BlockSpec;
import com.gtnhrts.building.projection.MultiblockStructureExtractor.MultiblockBlueprint;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S3：多方块蓝图的旋转/锚点/包围盒纯逻辑。 */
class MultiblockPlacementTest {

    static BlockSpec spec(int dx, int dy, int dz, boolean controller) {
        return new BlockSpec(dx, dy, dz, "gregtech:gt.blockcasings", 1, "Casing", controller, false);
    }

    static BlockSpec optionalSpec(int dx, int dy, int dz) {
        return new BlockSpec(dx, dy, dz, "gregtech:gt.blockcasings", 1, "Casing", false, true);
    }

    /** 3×3×3 空心壳体，控制器在底层前侧中心 (0,0,0)。 */
    static MultiblockBlueprint cube() {
        List<BlockSpec> specs = new ArrayList<>();
        for (int y = 0; y <= 2; y++) {
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    boolean interior = x == 0 && z == 0 && y == 1;
                    if (interior) continue;
                    specs.add(spec(x, y, z, x == 0 && y == 0 && z == 0));
                }
            }
        }
        return new MultiblockBlueprint("gt5u:cube", "Cube", specs);
    }

    static BuildDevice device(ForgeDirection facings) {
        return device(BuildDevice.FacingPolicy.PLAYER, facings);
    }

    static BuildDevice device(BuildDevice.FacingPolicy policy, ForgeDirection facing) {
        return new BuildDevice("gt-multi-0", "Cube Controller",
                ItemKey.of("gregtech:gt.blockmachines", 1000),
                "gt.recipe.cube", StationType.GT_MULTIBLOCK.name(),
                1, 1, 1, false, policy, facing, true, "hint", 1, 0, true, true);
    }

    @Test
    void facingToRotationMappingIsNorthEastSouthWest() {
        assertEquals(0, MultiblockPlacement.rotationFor(ForgeDirection.NORTH));
        assertEquals(1, MultiblockPlacement.rotationFor(ForgeDirection.EAST));
        assertEquals(2, MultiblockPlacement.rotationFor(ForgeDirection.SOUTH));
        assertEquals(3, MultiblockPlacement.rotationFor(ForgeDirection.WEST));
        assertEquals(0, MultiblockPlacement.rotationFor(ForgeDirection.UNKNOWN), "UNKNOWN falls back to NORTH");
        assertEquals(0, MultiblockPlacement.rotationFor(null));

        assertEquals(ForgeDirection.NORTH, MultiblockPlacement.facingForRotation(0));
        assertEquals(ForgeDirection.EAST, MultiblockPlacement.facingForRotation(1));
        assertEquals(ForgeDirection.SOUTH, MultiblockPlacement.facingForRotation(2));
        assertEquals(ForgeDirection.WEST, MultiblockPlacement.facingForRotation(3));
        for (int r = 0; r < 4; r++) {
            ForgeDirection f = MultiblockPlacement.facingForRotation(r);
            assertEquals(r, MultiblockPlacement.rotationFor(f), "rotationFor(facingForRotation(r)) round-trip");
            assertTrue(MultiblockPlacement.isHorizontal(f));
        }
        assertFalse(MultiblockPlacement.isHorizontal(ForgeDirection.UP));
        assertFalse(MultiblockPlacement.isHorizontal(ForgeDirection.UNKNOWN));
    }

    @Test
    void rotationTurnsOffsetsClockwiseAndLeavesYUntouched() {
        BlockSpec s = spec(1, 2, 3, false);
        int[] r0 = MultiblockPlacement.rotatedOffset(s, 0);
        int[] r1 = MultiblockPlacement.rotatedOffset(s, 1);
        int[] r2 = MultiblockPlacement.rotatedOffset(s, 2);
        int[] r3 = MultiblockPlacement.rotatedOffset(s, 3);
        assertArrayEqualsInt(new int[]{1, 2, 3}, r0);
        assertArrayEqualsInt(new int[]{-3, 2, 1}, r1);   // (dx,dz) -> (-dz,dx)
        assertArrayEqualsInt(new int[]{-1, 2, -3}, r2);
        assertArrayEqualsInt(new int[]{3, 2, -1}, r3);
        // 4 rotations are identity again; negative steps normalise.
        assertArrayEqualsInt(r0, MultiblockPlacement.rotatedOffset(s, 4));
        assertArrayEqualsInt(r3, MultiblockPlacement.rotatedOffset(s, -1));

        BlockPos3 ctrl = new BlockPos3(10, 70, 20);
        BlockPos3 world = MultiblockPlacement.worldPos(ctrl, s, 1);
        assertEquals(new BlockPos3(7, 72, 21), world);
    }

    @Test
    void oddWidthBoundsSwapXAndZAfterQuarterTurn() {
        MultiblockBlueprint bp = cube(); // 3 wide, 3 deep: symmetric, but bounds move with rotation
        MultiblockPlacement.Bounds r0 = MultiblockPlacement.rotatedBounds(bp, 0);
        assertEquals(-1, r0.minDx);
        assertEquals(1, r0.maxDx);
        assertEquals(-1, r0.minDz);
        assertEquals(1, r0.maxDz);
        assertEquals(3, r0.sizeX());
        assertEquals(3, r0.sizeZ());
        MultiblockPlacement.Bounds r1 = MultiblockPlacement.rotatedBounds(bp, 1);
        assertEquals(3, r1.sizeX());
        assertEquals(3, r1.sizeZ());

        // Asymmetric L shape: 2 wide x 4 deep; after a quarter turn it is 4 wide x 2 deep.
        List<BlockSpec> specs = new ArrayList<>();
        specs.add(spec(0, 0, 0, true));
        specs.add(spec(1, 0, 0, false));
        specs.add(spec(1, 0, 1, false));
        specs.add(spec(1, 0, 2, false));
        specs.add(spec(1, 0, 3, false));
        MultiblockBlueprint l = new MultiblockBlueprint("gt5u:l", "L", specs);
        MultiblockPlacement.Bounds l0 = MultiblockPlacement.rotatedBounds(l, 0);
        assertEquals(0, l0.minDx);
        assertEquals(1, l0.maxDx);
        assertEquals(0, l0.minDz);
        assertEquals(3, l0.maxDz);
        MultiblockPlacement.Bounds l1 = MultiblockPlacement.rotatedBounds(l, 1);
        assertEquals(-3, l1.minDx);
        assertEquals(0, l1.maxDx);
        assertEquals(0, l1.minDz);
        assertEquals(1, l1.maxDz);
        assertEquals(4, l1.sizeX());
        assertEquals(2, l1.sizeZ());
    }

    @Test
    void negativeMinYAynchorKeepsLowestLayerOnFlattenedGround() {
        // Controller sits one block above the lowest layer (like built-in VacuumFreezer / EBF templates).
        List<BlockSpec> specs = new ArrayList<>();
        specs.add(spec(0, 0, 0, true));
        specs.add(spec(0, -1, 0, false));
        specs.add(spec(1, 0, 0, false));
        MultiblockBlueprint bp = new MultiblockBlueprint("gt5u:down", "Down", specs);
        assertEquals(-1, bp.minY);

        int y0 = 64;
        int controllerY = MultiblockPlacement.controllerY(y0, bp);
        assertEquals(y0 + 2, controllerY, "controller y = y0 + 1 - minY");
        AreaBox fp = MultiblockPlacement.footprint(new BlockPos3(5, controllerY, 7), bp, 0);
        assertEquals(y0 + 1, fp.minY, "lowest structure layer lands at y0+1");
        assertEquals(y0 + 2, fp.maxY);
        assertEquals(5, fp.minX);
        assertEquals(6, fp.maxX);
        assertEquals(7, fp.minZ);
        assertEquals(7, fp.maxZ);
    }

    @Test
    void footprintFollowsRotatedBoundsAndFacingHelperMatchesRotationFor() {
        MultiblockBlueprint bp = cube();
        BlockPos3 ctrl = new BlockPos3(4, 65, 6);
        for (int r = 0; r < 4; r++) {
            AreaBox fp = MultiblockPlacement.footprint(ctrl, bp, r);
            assertEquals(ctrl.y, fp.minY);
            assertEquals(ctrl.y + 2, fp.maxY);
            assertEquals(ctrl.x - 1, fp.minX);
            assertEquals(ctrl.x + 1, fp.maxX);
            assertEquals(ctrl.z - 1, fp.minZ);
            assertEquals(ctrl.z + 1, fp.maxZ);
            AreaBox viaFacing = MultiblockPlacement.footprintOf(ctrl, bp,
                    MultiblockPlacement.facingForRotation(r));
            assertEquals(fp, viaFacing);
        }
    }

    @Test
    void sizeProblemEnforcesBlockAndVolumeLimits() {
        assertNotNull(MultiblockPlacement.sizeProblem(null));
        MultiblockBlueprint empty = new MultiblockBlueprint("gt5u:empty", "Empty",
                new ArrayList<BlockSpec>());
        assertNotNull(MultiblockPlacement.sizeProblem(empty));
        assertNull(MultiblockPlacement.sizeProblem(cube()));

        List<BlockSpec> tooMany = new ArrayList<>();
        for (int i = 0; i <= MultiblockPlacement.MAX_BLOCKS; i++) {
            tooMany.add(spec(0, 0, 0, i == 0));
        }
        assertNotNull(MultiblockPlacement.sizeProblem(new MultiblockBlueprint("gt5u:many", "Many", tooMany)));

        // A deliberately sparse blueprint with a huge bounding box exceeds the volume limit.
        List<BlockSpec> sparse = new ArrayList<>();
        sparse.add(spec(0, 0, 0, true));
        sparse.add(spec(80, 80, 80, false));
        String problem = MultiblockPlacement.sizeProblem(new MultiblockBlueprint("gt5u:big", "Big", sparse));
        assertNotNull(problem);
        assertTrue(problem.contains("80") || problem.toLowerCase().contains("volume") || problem.contains("过大"),
                "size problem should explain the volume: " + problem);
    }

    @Test
    void structureIdIsStableAndOnlySetForMultiblocks() {
        BuildDevice multi = device(ForgeDirection.UNKNOWN);
        assertTrue(multi.multiblock);
        assertTrue(multi.tierFlexible, "multiblock devices are always tierFlexible");
        assertEquals(0, multi.tier);
        assertEquals("gt5u:" + multi.itemKey.canonicalKey(), multi.structureId());
        assertTrue(multi.structureId().startsWith("gt5u:gregtech:gt.blockmachines@1000"));

        BuildDevice single = new BuildDevice("gt-mte-1", "Macerator", ItemKey.of("gregtech:gt.blockmachines", 1),
                "gt.recipe.macerator", StationType.GT_SINGLEBLOCK.name(), 1, 1, 1, true,
                BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN, true, "hint", 1, 1);
        assertFalse(single.multiblock);
        assertFalse(single.tierFlexible);
        assertEquals("", single.structureId());
        assertTrue(single.isSingleBlock());
        // defaulted new full constructor
        BuildDevice explicit = new BuildDevice("gt-mte-2", "Compressor", ItemKey.of("gregtech:gt.blockmachines", 2),
                "gt.recipe.compressor", StationType.GT_SINGLEBLOCK.name(), 1, 1, 1, true,
                BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN, true, "hint", 1, 2, false, false);
        assertFalse(explicit.multiblock);
        assertFalse(explicit.tierFlexible);
    }

    private static void assertArrayEqualsInt(int[] expected, int[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i], actual[i], "index " + i);
    }
}
