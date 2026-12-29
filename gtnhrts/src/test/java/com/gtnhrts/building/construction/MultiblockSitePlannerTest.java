package com.gtnhrts.building.construction;

import com.gtnhrts.building.projection.MultiblockStructureExtractor.BlockSpec;
import com.gtnhrts.building.projection.MultiblockStructureExtractor.MultiblockBlueprint;
import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S3：多方块整机选址 / 整机校验（TestBuildWorld 手搭蓝图）。 */
class MultiblockSitePlannerTest {
    private static final int Y0 = 64;
    private static final AreaBox EXACT = new AreaBox(0, 65, 0, 2, 67, 2);

    private static BuildDevice dev() {
        return MultiblockPlacementTest.device(ForgeDirection.UNKNOWN);
    }

    private static MultiblockBlueprint cube() {
        return MultiblockPlacementTest.cube();
    }

    private static MultiblockSitePlanner.Selection plan(AreaBox box, MultiblockBlueprint bp, BuildDevice device,
                                                        BlockPos3 origin, BuildWorldView view,
                                                        List<BlockPos3> obstacles, List<AreaBox> reserved,
                                                        int spacing, boolean ghostReady) {
        return MultiblockSitePlanner.plan(box, Y0, bp, device, origin, view, obstacles, reserved,
                spacing, ghostReady);
    }

    /** 2 宽 × 4 深 的 L 形（旋转 90° 后变 4 宽 × 2 深）。 */
    private static MultiblockBlueprint lShape() {
        List<BlockSpec> specs = new ArrayList<>();
        specs.add(MultiblockPlacementTest.spec(0, 0, 0, true));
        specs.add(MultiblockPlacementTest.spec(1, 0, 0, false));
        specs.add(MultiblockPlacementTest.spec(1, 0, 1, false));
        specs.add(MultiblockPlacementTest.spec(1, 0, 2, false));
        specs.add(MultiblockPlacementTest.spec(1, 0, 3, false));
        return new MultiblockBlueprint("gt5u:l", "L", specs);
    }

    @Test
    void picksNearestValidControllerPositionAndWholeStructureFootprint() {
        AreaBox box = new AreaBox(0, Y0, 0, 9, Y0 + 6, 9);
        MultiblockSitePlanner.Selection sel = plan(box, cube(), dev(), new BlockPos3(2, 65, 2),
                new TestBuildWorld(), null, null, 1, false);
        assertTrue(sel.success(), sel.failureReason);
        assertEquals(new BlockPos3(2, 65, 2), sel.site.pos);
        assertEquals(ForgeDirection.NORTH, sel.site.facing, "controller faces the player (north at zero delta)");
        assertEquals(SiteSelector.facingTowardPlayer(sel.site.pos, new BlockPos3(2, 65, 2)), sel.site.facing,
                "default facing is the per-candidate direction toward the player");
        assertEquals(new AreaBox(1, 65, 1, 3, 67, 3), sel.footprint);
        assertTrue(sel.failureReason.isEmpty());
        assertEquals(1, sel.candidatesChecked);
    }

    @Test
    void interiorBlockRejectsCandidateAndPlannerMovesOn() {
        AreaBox box = new AreaBox(0, Y0, 0, 9, Y0 + 6, 9);
        TestBuildWorld view = new TestBuildWorld().solid(2, 66, 2); // interior cavity cell of (2,65,2)
        MultiblockSitePlanner.Selection sel = plan(box, cube(), dev(), new BlockPos3(2, 65, 2), view,
                null, null, 1, false);
        assertTrue(sel.success(), sel.failureReason);
        assertFalse(sel.footprint.contains(new BlockPos3(2, 66, 2)),
                "chosen whole-structure footprint must stay clear of the interior obstacle");
        assertTrue(sel.rejectCounts.containsKey(MultiblockSitePlanner.Reject.INTERIOR_BLOCKED)
                        || sel.rejectCounts.containsKey(MultiblockSitePlanner.Reject.OCCUPIED),
                "the nearest candidate should have been rejected: " + sel.rejectCounts);
    }

    @Test
    void fullFootprintValidationCountsEachRejectReason() {
        MultiblockSitePlanner.Selection ok = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld(), null, null, 1, false);
        assertTrue(ok.success(), ok.failureReason);
        assertEquals(new BlockPos3(1, 65, 1), ok.site.pos);
        assertEquals(4, ok.candidatesChecked, "3 nearer positions don't fit in that facing, the 4th does");
        assertNotNull(ok.rejectCounts.get(MultiblockSitePlanner.Reject.OUT_OF_BOUNDS));

        MultiblockSitePlanner.Selection player = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld().player(1, 66, 1), null, null, 1, false);
        assertFalse(player.success());
        assertNotNull(player.rejectCounts.get(MultiblockSitePlanner.Reject.PLAYER));
        assertEquals(9, player.candidatesChecked,
                "every controller XZ in the area is tried; only the fitting-facing one reaches the PLAYER check");
        assertFalse(player.failureReason.isEmpty());

        MultiblockSitePlanner.Selection prot = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld().protect(2, 67, 0), null, null, 1, false);
        assertFalse(prot.success());
        assertNotNull(prot.rejectCounts.get(MultiblockSitePlanner.Reject.PROTECTED));

        MultiblockSitePlanner.Selection occupied = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld().solid(1, 65, 1), null, null, 1, false);
        assertFalse(occupied.success());
        assertNotNull(occupied.rejectCounts.get(MultiblockSitePlanner.Reject.OCCUPIED));

        MultiblockSitePlanner.Selection interior = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld().solid(1, 66, 1), null, null, 1, false);
        assertFalse(interior.success());
        assertNotNull(interior.rejectCounts.get(MultiblockSitePlanner.Reject.INTERIOR_BLOCKED));

        MultiblockSitePlanner.Selection liquid = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld().liquid(1, 66, 1), null, null, 1, false);
        assertFalse(liquid.success());
        assertNotNull(liquid.rejectCounts.get(MultiblockSitePlanner.Reject.INTERIOR_BLOCKED));

        MultiblockSitePlanner.Selection unloaded = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld().loaded(false), null, null, 1, false);
        assertFalse(unloaded.success());
        assertNotNull(unloaded.rejectCounts.get(MultiblockSitePlanner.Reject.UNLOADED));
    }

    @Test
    void areaTooShortExplainsHeightRequirement() {
        AreaBox shortBox = new AreaBox(0, 65, 0, 2, 66, 2);
        MultiblockSitePlanner.Selection sel = plan(shortBox, cube(), dev(), new BlockPos3(5, 65, 5),
                new TestBuildWorld(), null, null, 1, false);
        assertFalse(sel.success());
        assertTrue(sel.failureReason.contains("高度") || sel.failureReason.contains("tall")
                        || sel.failureReason.contains("maxY"),
                "height failure should be explicit: " + sel.failureReason);
        assertEquals(0, sel.candidatesChecked);
    }

    @Test
    void rotatesStructureWhenOnlyAQuarterTurnFitsTheArea() {
        // 6 wide × 2 deep: the 2×4 L shape only fits rotated (4 wide × 2 deep).
        AreaBox narrow = new AreaBox(0, Y0, 0, 5, Y0 + 3, 1);
        MultiblockSitePlanner.Selection sel = plan(narrow, lShape(), dev(), new BlockPos3(0, 65, 0),
                new TestBuildWorld(), null, null, 0, false);
        assertTrue(sel.success(), sel.failureReason);
        assertEquals(4, sel.footprint.width(), "rotated footprint is 4 wide");
        assertEquals(2, sel.footprint.depth(), "rotated footprint is 2 deep");
        assertTrue(sel.site.facing == ForgeDirection.EAST || sel.site.facing == ForgeDirection.WEST,
                "quarter-turn facing: " + sel.site.facing);
        assertTrue(sel.rejectCounts.containsKey(MultiblockSitePlanner.Reject.OUT_OF_BOUNDS),
                "nearer positions whose facing does not fit must be rejected and counted: " + sel.rejectCounts);
        assertEquals(65, sel.footprint.minY);
    }

    @Test
    void acceptsMatchedBlocksAndPrePlacedOptionalHatchesOnlyWhenGhostReady() {
        BuildOrder.Site site = new BuildOrder.Site(new BlockPos3(1, 65, 1), ForgeDirection.NORTH);
        AreaBox box = new AreaBox(1, 65, 1, 2, 66, 2);
        BuildDevice north = MultiblockPlacementTest.device(BuildDevice.FacingPolicy.FIXED, ForgeDirection.NORTH);
        MultiblockSitePlanner.BlockMatcher matchCasing = new MultiblockSitePlanner.BlockMatcher() {
            @Override
            public boolean matches(int x, int y, int z, BlockSpec spec) {
                return !spec.isController;
            }
        };

        TestBuildWorld matchedWorld = new TestBuildWorld().solid(2, 65, 2);
        MultiblockSitePlanner.Selection matched = MultiblockSitePlanner.plan(box, Y0, smallShell(), north,
                new BlockPos3(5, 65, 5), matchedWorld, null, null, 1, false, matchCasing, 64);
        assertTrue(matched.success(), matched.failureReason);
        assertNull(MultiblockSitePlanner.siteProblem(box, Y0, smallShell(), north, matched.site, matchedWorld,
                null, null, 1, false, matchCasing));

        TestBuildWorld plain = new TestBuildWorld().solid(2, 65, 2);
        MultiblockSitePlanner.Selection noMatch = MultiblockSitePlanner.plan(box, Y0, smallShell(), north,
                new BlockPos3(5, 65, 5), plain, null, null, 1, false, MultiblockSitePlanner.BlockMatcher.NONE, 64);
        assertFalse(noMatch.success(), "an unknown solid block in a required casing slot must be rejected");
        assertNotNull(noMatch.rejectCounts.get(MultiblockSitePlanner.Reject.OCCUPIED));

        // (1,65,2) is the optional hatch slot of smallShell at controller (1,65,1), facing NORTH.
        final TestBuildWorld hatchWorld = new TestBuildWorld().solid(1, 65, 2);
        MultiblockSitePlanner.BlockMatcher gtMachine = new MultiblockSitePlanner.BlockMatcher() {
            @Override
            public boolean matches(int x, int y, int z, BlockSpec spec) {
                return false;
            }

            @Override
            public boolean isGtMachine(int x, int y, int z) {
                return x == 1 && y == 65 && z == 2;
            }
        };
        MultiblockSitePlanner.Selection notReady = MultiblockSitePlanner.plan(box, Y0, smallShell(), north,
                new BlockPos3(5, 65, 5), hatchWorld, null, null, 1, false, gtMachine, 64);
        assertFalse(notReady.success(), "fresh planning must not accept an arbitrary pre-placed hatch");
        assertNotNull(notReady.rejectCounts.get(MultiblockSitePlanner.Reject.OCCUPIED));
        MultiblockSitePlanner.Selection ghostReady = MultiblockSitePlanner.plan(box, Y0, smallShell(), north,
                new BlockPos3(5, 65, 5), hatchWorld, null, null, 1, true, gtMachine, 64);
        assertTrue(ghostReady.success(), ghostReady.failureReason);

        // A non-optional slot containing that machine is still rejected even with ghostReady.
        final TestBuildWorld nonOptional = new TestBuildWorld().solid(2, 65, 2);
        MultiblockSitePlanner.BlockMatcher anyGtMachine = new MultiblockSitePlanner.BlockMatcher() {
            @Override
            public boolean matches(int x, int y, int z, BlockSpec spec) {
                return false;
            }

            @Override
            public boolean isGtMachine(int x, int y, int z) {
                return true;
            }
        };
        assertFalse(MultiblockSitePlanner.plan(box, Y0, smallShell(), north, new BlockPos3(5, 65, 5),
                nonOptional, null, null, 1, true, anyGtMachine, 64).success());
        assertTrue(site.pos.y == 65);
    }

    @Test
    void explicitFacingIsHonouredExactlyAndNeverFallsBackToAnotherRotation() {
        // 6 wide × 2 deep: only an EAST/WEST quarter turn fits the 2×4 L shape.
        AreaBox narrow = new AreaBox(0, Y0, 0, 5, Y0 + 3, 1);
        BlockPos3 origin = new BlockPos3(0, 65, 0);
        MultiblockSitePlanner.Selection north = MultiblockSitePlanner.plan(narrow, Y0, lShape(), dev(), origin,
                new TestBuildWorld(), null, null, 0, false, MultiblockSitePlanner.BlockMatcher.NONE, 64,
                ForgeDirection.NORTH);
        assertFalse(north.success(), "an explicitly requested NORTH must not silently become EAST/WEST");
        assertTrue(north.failureReason.contains("放不下") || north.failureReason.contains("fit"),
                "facing failure should say the structure does not fit in that direction: " + north.failureReason);

        MultiblockSitePlanner.Selection west = MultiblockSitePlanner.plan(narrow, Y0, lShape(), dev(), origin,
                new TestBuildWorld(), null, null, 0, false, MultiblockSitePlanner.BlockMatcher.NONE, 64,
                ForgeDirection.WEST);
        assertTrue(west.success(), west.failureReason);
        assertEquals(ForgeDirection.WEST, west.site.facing, "explicit facing is used verbatim");
        assertEquals(4, west.footprint.width());
        assertEquals(2, west.footprint.depth());

        // An explicit facing also overrides a PLAYER-policy default: origin on the west side but facing NORTH.
        AreaBox square = new AreaBox(0, Y0, 0, 5, Y0 + 5, 5);
        MultiblockSitePlanner.Selection forced = MultiblockSitePlanner.plan(square, Y0, cube(), dev(),
                new BlockPos3(0, 65, 2), new TestBuildWorld(), null, null, 1, false,
                MultiblockSitePlanner.BlockMatcher.NONE, 64, ForgeDirection.NORTH);
        assertTrue(forced.success(), forced.failureReason);
        assertEquals(ForgeDirection.NORTH, forced.site.facing);

        // Invalid vertical facing is rejected instead of falling back.
        MultiblockSitePlanner.Selection up = MultiblockSitePlanner.plan(square, Y0, cube(), dev(), origin,
                new TestBuildWorld(), null, null, 1, false, MultiblockSitePlanner.BlockMatcher.NONE, 64,
                ForgeDirection.UP);
        assertFalse(up.success());
    }

    @Test
    void defaultFacingIsTowardThePlayerForEveryCandidateNotTheNearestRotation() {
        AreaBox square = new AreaBox(0, Y0, 0, 7, Y0 + 6, 7);
        BlockPos3 origin = new BlockPos3(1, 65, 6);
        MultiblockSitePlanner.Selection sel = MultiblockSitePlanner.plan(square, Y0, cube(), dev(), origin,
                new TestBuildWorld(), null, null, 1, false, MultiblockSitePlanner.BlockMatcher.NONE, 64,
                null);
        assertTrue(sel.success(), sel.failureReason);
        assertEquals(SiteSelector.facingTowardPlayer(sel.site.pos, origin), sel.site.facing,
                "unspecified facing = controller front faces the player at the chosen controller position");
        // The controller position itself is still the nearest feasible one to the player.
        assertEquals(new BlockPos3(1, 65, 6), sel.site.pos);
    }

    /** 控制器 (0,0,0)、普通外壳 (1,0,0)/(0,1,0)/(1,0,1)、可选仓格 (0,0,1)。 */
    private static MultiblockBlueprint smallShell() {
        List<BlockSpec> specs = new ArrayList<>();
        specs.add(MultiblockPlacementTest.spec(0, 0, 0, true));
        specs.add(MultiblockPlacementTest.spec(1, 0, 0, false));
        specs.add(MultiblockPlacementTest.spec(0, 1, 0, false));
        specs.add(MultiblockPlacementTest.spec(1, 0, 1, false));
        specs.add(MultiblockPlacementTest.optionalSpec(0, 0, 1));
        return new MultiblockBlueprint("gt5u:small", "Small", specs);
    }

    @Test
    void spacingReservedBoxesAndFixedFacingAreEnforced() {
        BlockPos3 origin = new BlockPos3(5, 65, 5);
        TestBuildWorld empty = new TestBuildWorld();
        // Obstacle outside the footprint but inside the 1-block XZ/Y expansion.
        List<BlockPos3> obstacles = Collections.singletonList(new BlockPos3(3, 66, 1));
        MultiblockSitePlanner.Selection spacing = plan(EXACT, cube(), dev(), origin, empty, obstacles,
                null, 1, false);
        assertFalse(spacing.success());
        assertNotNull(spacing.rejectCounts.get(MultiblockSitePlanner.Reject.SPACING));
        MultiblockSitePlanner.Selection tight = plan(EXACT, cube(), dev(), origin, empty, obstacles,
                null, 0, false);
        assertTrue(tight.success(), "spacing=0 allows the obstacle right next to the footprint");

        List<AreaBox> reserved = Collections.singletonList(new AreaBox(2, 65, 2, 4, 67, 4));
        MultiblockSitePlanner.Selection overlapping = plan(EXACT, cube(), dev(), origin, empty, null,
                reserved, 1, false);
        assertFalse(overlapping.success());
        assertNotNull(overlapping.rejectCounts.get(MultiblockSitePlanner.Reject.RESERVED));

        BuildDevice fixedEast = MultiblockPlacementTest.device(BuildDevice.FacingPolicy.FIXED, ForgeDirection.EAST);
        MultiblockSitePlanner.Selection fixedSel = plan(EXACT, cube(), fixedEast, origin, empty, null, null, 1, false);
        assertTrue(fixedSel.success(), fixedSel.failureReason);
        assertEquals(ForgeDirection.EAST, fixedSel.site.facing);

        BuildDevice fixedUp = MultiblockPlacementTest.device(BuildDevice.FacingPolicy.FIXED, ForgeDirection.UP);
        MultiblockSitePlanner.Selection upSel = plan(EXACT, cube(), fixedUp, origin, empty, null, null, 1, false);
        assertFalse(upSel.success(), "a vertical fixed facing is not a valid multiblock rotation");
    }

    @Test
    void negativeMinYControllerSitsAboveTheFlattenedGround() {
        List<BlockSpec> specs = new ArrayList<>();
        specs.add(MultiblockPlacementTest.spec(0, 0, 0, true));
        specs.add(MultiblockPlacementTest.spec(0, -1, 0, false));
        MultiblockBlueprint bp = new MultiblockBlueprint("gt5u:down", "Down", specs);
        AreaBox box = new AreaBox(0, Y0, 0, 4, Y0 + 6, 4);
        MultiblockSitePlanner.Selection sel = plan(box, bp, dev(), new BlockPos3(0, 65, 0),
                new TestBuildWorld(), null, null, 1, false);
        assertTrue(sel.success(), sel.failureReason);
        assertEquals(Y0 + 2, sel.site.pos.y, "controller y = y0 + 1 - minY = y0 + 2");
        assertEquals(Y0 + 1, sel.footprint.minY, "lowest structure layer lands on y0+1");
        assertEquals(sel.site.pos.y, sel.footprint.maxY);
    }

    @Test
    void isUsableRecheckRejectsNewObstacleInsideFootprint() {
        TestBuildWorld view = new TestBuildWorld();
        MultiblockSitePlanner.Selection sel = plan(EXACT, cube(), dev(), new BlockPos3(5, 65, 5),
                view, null, null, 1, false);
        assertTrue(sel.success(), sel.failureReason);
        assertTrue(MultiblockSitePlanner.isUsable(EXACT, Y0, cube(), dev(), sel.site, view, null, null,
                1, false, MultiblockSitePlanner.BlockMatcher.NONE));
        view.solid(1, 66, 1); // block the interior cavity
        assertFalse(MultiblockSitePlanner.isUsable(EXACT, Y0, cube(), dev(), sel.site, view, null, null,
                1, false, MultiblockSitePlanner.BlockMatcher.NONE));
        assertNotNull(MultiblockSitePlanner.siteProblem(EXACT, Y0, cube(), dev(), sel.site, view, null, null,
                1, false, MultiblockSitePlanner.BlockMatcher.NONE));
    }

}
