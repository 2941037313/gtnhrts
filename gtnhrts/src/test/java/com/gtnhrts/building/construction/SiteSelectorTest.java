package com.gtnhrts.building.construction;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SiteSelectorTest {
    private static final AreaBox BOX = new AreaBox(0, 60, 0, 4, 70, 4);
    private static final BuildDevice FURNACE = BuildDeviceCatalog.get().byId("furnace");
    private static final BlockPos3 ORIGIN = new BlockPos3(10, 65, 0);
    private static final int PLACE_Y = 65;

    private static TestBuildWorld flat() {
        return new TestBuildWorld().floor(0, 4, 0, 4, 64);
    }

    private static SiteSelector.Selection select(TestBuildWorld world, BlockPos3 origin, List<BlockPos3> obstacles) {
        return SiteSelector.select(BOX, PLACE_Y, FURNACE, origin, world, obstacles);
    }

    @Test
    void picksNearestValidCellAndFacesPlayer() {
        SiteSelector.Selection sel = select(flat(), ORIGIN, List.of());
        assertTrue(sel.success());
        assertNotNull(sel.site);
        assertEquals(new BlockPos3(4, 65, 0), sel.site.pos);
        assertEquals(ForgeDirection.EAST, sel.site.facing);
        assertEquals(1, sel.candidatesChecked);
        assertTrue(sel.rejectCounts.isEmpty());
        assertEquals("", sel.failureReason);

        SiteSelector.Selection west = select(flat(), new BlockPos3(-10, 65, 0), List.of());
        assertEquals(new BlockPos3(0, 65, 0), west.site.pos);
        assertEquals(ForgeDirection.WEST, west.site.facing);

        SiteSelector.Selection south = select(flat(), new BlockPos3(0, 65, 5), List.of());
        assertEquals(new BlockPos3(0, 65, 4), south.site.pos);
        assertEquals(ForgeDirection.SOUTH, south.site.facing);

        SiteSelector.Selection north = select(flat(), new BlockPos3(0, 65, -10), List.of());
        assertEquals(new BlockPos3(0, 65, 0), north.site.pos);
        assertEquals(ForgeDirection.NORTH, north.site.facing);
    }

    @Test
    void facingTowardPlayerUsesDominantHorizontalAxis() {
        BlockPos3 site = new BlockPos3(0, 65, 0);
        assertEquals(ForgeDirection.EAST, SiteSelector.facingTowardPlayer(site, new BlockPos3(5, 65, 0)));
        assertEquals(ForgeDirection.WEST, SiteSelector.facingTowardPlayer(site, new BlockPos3(-5, 65, 0)));
        assertEquals(ForgeDirection.SOUTH, SiteSelector.facingTowardPlayer(site, new BlockPos3(0, 65, 5)));
        assertEquals(ForgeDirection.NORTH, SiteSelector.facingTowardPlayer(site, new BlockPos3(0, 65, -5)));
        assertEquals(ForgeDirection.NORTH, SiteSelector.facingTowardPlayer(site, new BlockPos3(0, 70, 0)));
        assertEquals(ForgeDirection.NORTH, SiteSelector.facingTowardPlayer(site, null));
        // 斜向以主方向为准
        assertEquals(ForgeDirection.EAST, SiteSelector.facingTowardPlayer(site, new BlockPos3(3, 65, 2)));
        assertEquals(ForgeDirection.SOUTH, SiteSelector.facingTowardPlayer(site, new BlockPos3(2, 65, 3)));
    }

    @Test
    void nullOriginUsesAreaCenter() {
        SiteSelector.Selection sel = SiteSelector.select(BOX, PLACE_Y, FURNACE, null, flat(), List.of());
        assertTrue(sel.success());
        assertEquals(new BlockPos3(2, 65, 2), sel.site.pos, "原点为空时以选区中心最近格优先");
        assertEquals(ForgeDirection.NORTH, sel.site.facing);
    }

    @Test
    void spacingRejectsAdjacentObstacleButAllowsGapOfOne() {
        // 最近格 (4,0) 及相邻的 (4,1)/(3,0)/(3,1) 都被障碍物 (4,65,0) 的 1 格间距排除。
        SiteSelector.Selection sel = select(flat(), ORIGIN, List.of(new BlockPos3(4, 65, 0)));
        assertTrue(sel.success());
        assertEquals(new BlockPos3(4, 65, 2), sel.site.pos);
        assertTrue(sel.rejectCounts.get(SiteSelector.RejectReason.SPACING) >= 1);

        // spacing=0 只拒绝同格
        SiteSelector.Selection zero = SiteSelector.select(BOX, PLACE_Y, FURNACE, ORIGIN, flat(),
                List.of(new BlockPos3(4, 65, 0)), 0, SiteSelector.DEFAULT_MAX_CANDIDATES);
        assertTrue(zero.success());
        assertEquals(new BlockPos3(4, 65, 1), zero.site.pos);
        assertEquals(1, zero.rejectCounts.get(SiteSelector.RejectReason.SPACING));
    }

    @Test
    void rejectsNoSupportOccupiedProtectedAndPlayerCells() {
        TestBuildWorld noSupport = flat().remove(4, 64, 0);
        SiteSelector.Selection s1 = select(noSupport, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s1.site.pos);
        assertEquals(1, s1.rejectCounts.get(SiteSelector.RejectReason.NO_SUPPORT));

        TestBuildWorld occupied = flat().solid(4, 65, 0);
        SiteSelector.Selection s2 = select(occupied, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s2.site.pos);
        assertEquals(1, s2.rejectCounts.get(SiteSelector.RejectReason.NOT_REPLACEABLE));

        TestBuildWorld protectedCell = flat().protectedAt(4, 65, 0);
        SiteSelector.Selection s3 = select(protectedCell, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s3.site.pos);
        assertEquals(1, s3.rejectCounts.get(SiteSelector.RejectReason.PROTECTED));

        TestBuildWorld protectedSupport = flat().protectedAt(4, 64, 0);
        SiteSelector.Selection s4 = select(protectedSupport, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s4.site.pos);
        assertEquals(1, s4.rejectCounts.get(SiteSelector.RejectReason.PROTECTED));

        TestBuildWorld playerAt = flat().player(4, 65, 0);
        SiteSelector.Selection s5 = select(playerAt, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s5.site.pos);
        assertEquals(1, s5.rejectCounts.get(SiteSelector.RejectReason.PLAYER));

        // 玩家站在候选格上方（跳跃/阶梯）也不能放
        TestBuildWorld playerAbove = flat().player(4, 66, 0);
        SiteSelector.Selection s6 = select(playerAbove, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s6.site.pos);
        assertEquals(1, s6.rejectCounts.get(SiteSelector.RejectReason.PLAYER));

        TestBuildWorld liquidCell = flat().liquid(4, 65, 0);
        SiteSelector.Selection s7 = select(liquidCell, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s7.site.pos);
        assertEquals(1, s7.rejectCounts.get(SiteSelector.RejectReason.NOT_REPLACEABLE));

        TestBuildWorld liquidSupport = flat().liquid(4, 64, 0);
        SiteSelector.Selection s8 = select(liquidSupport, ORIGIN, List.of());
        assertEquals(new BlockPos3(4, 65, 1), s8.site.pos);
        assertEquals(1, s8.rejectCounts.get(SiteSelector.RejectReason.NO_SUPPORT));
    }

    @Test
    void reportsFailureWithCountsWhenNoCandidateWorks() {
        AreaBox single = new AreaBox(0, 60, 0, 0, 70, 0);
        TestBuildWorld world = new TestBuildWorld().solid(0, 64, 0).player(0, 65, 0);
        SiteSelector.Selection sel = SiteSelector.select(single, 65, FURNACE, new BlockPos3(0, 65, 0), world, List.of());
        assertFalse(sel.success());
        assertNull(sel.site);
        assertEquals(1, sel.candidatesChecked);
        assertEquals(1, sel.rejectCounts.get(SiteSelector.RejectReason.PLAYER));
        assertTrue(sel.failureReason.contains("没有可用空位"), sel.failureReason);
        assertTrue(sel.failureReason.contains("压玩家"), sel.failureReason);
        assertTrue(sel.failureReason.contains("已检查 1"), sel.failureReason);
    }

    @Test
    void placeYOutsideAreaFailsBeforeScanning() {
        AreaBox low = new AreaBox(0, 60, 0, 4, 64, 4);
        SiteSelector.Selection sel = SiteSelector.select(low, 65, FURNACE, ORIGIN, flat(), List.of());
        assertFalse(sel.success());
        assertEquals(0, sel.candidatesChecked);
        assertTrue(sel.failureReason.contains("不在选区内"), sel.failureReason);
    }

    @Test
    void maxCandidatesLimitsHowFarItLooks() {
        TestBuildWorld blockedNearest = flat().solid(4, 65, 0);
        SiteSelector.Selection limited = SiteSelector.select(BOX, PLACE_Y, FURNACE, ORIGIN, blockedNearest,
                List.of(), 1, 1);
        assertFalse(limited.success(), "只检查最近的 1 个候选时应失败");
        assertEquals(1, limited.candidatesChecked);
        assertEquals(1, limited.rejectCounts.get(SiteSelector.RejectReason.NOT_REPLACEABLE));

        SiteSelector.Selection enough = SiteSelector.select(BOX, PLACE_Y, FURNACE, ORIGIN, blockedNearest,
                List.of(), 1, 2);
        assertTrue(enough.success());
        assertEquals(new BlockPos3(4, 65, 1), enough.site.pos);
        assertEquals(2, enough.candidatesChecked);
    }

    @Test
    void fixedFacingDeviceUsesConfiguredDirection() {
        BuildDevice fixed = new BuildDevice("fixed", "Fixed", ItemKey.of("minecraft:furnace", 0),
                "vanilla:furnace", "VANILLA_FURNACE", 1, 1, 1, true,
                BuildDevice.FacingPolicy.FIXED, ForgeDirection.SOUTH, true, "", 1);
        SiteSelector.Selection sel = SiteSelector.select(BOX, PLACE_Y, fixed, ORIGIN, flat(), List.of());
        assertTrue(sel.success());
        assertEquals(new BlockPos3(4, 65, 0), sel.site.pos);
        assertEquals(ForgeDirection.SOUTH, sel.site.facing);

        BuildDevice noFacing = new BuildDevice("nofacing", "NoFacing", ItemKey.of("minecraft:furnace", 0),
                "vanilla:furnace", "VANILLA_FURNACE", 1, 1, 1, false,
                BuildDevice.FacingPolicy.NONE, null, true, "", 1);
        assertEquals(ForgeDirection.UNKNOWN, SiteSelector.facingFor(noFacing, new BlockPos3(0, 65, 0), ORIGIN));
        assertFalse(noFacing.requiresFacing());
    }

    @Test
    void missingArgumentsFailGracefully() {
        SiteSelector.Selection sel = SiteSelector.select(null, PLACE_Y, FURNACE, ORIGIN, flat(), List.of());
        assertFalse(sel.success());
        assertFalse(sel.failureReason.isEmpty());
        assertFalse(SiteSelector.select(BOX, PLACE_Y, null, ORIGIN, flat(), List.of()).success());
        assertFalse(SiteSelector.select(BOX, PLACE_Y, FURNACE, ORIGIN, null, List.of()).success());
    }
}
