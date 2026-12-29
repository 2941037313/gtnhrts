package com.gtnhrts.building.construction;

import com.gtnhrts.building.power.PowerTicket;
import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S4 P3：BuildOrder 供电阶段（纯 Java，无需 Minecraft 运行时）。
 * 覆盖：新状态迁移表、工单状态 → 订单状态映射、镜像补齐、skipPower、供电重试、builtSites 累计。
 */
class BuildOrderPowerStageTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);

    private static BuildOrder newDeviceOrder() {
        return BuildOrder.create("sp_test", 0, BOX, "基地", "gt.machine.macerator.lv", 1, null, null);
    }

    /** 走到「设备已放置并验证」的普通设备订单（state=VERIFYING, stage=BUILD）。 */
    private static BuildOrder verifyingOrder() {
        BuildOrder o = newDeviceOrder();
        assertTrue(o.transition(BuildOrder.State.FLATTENING, "整平"));
        o.enterBuildStage();
        assertTrue(o.transition(BuildOrder.State.SITE_SEARCH, "选址"));
        BuildOrder.Site site = new BuildOrder.Site(new BlockPos3(12, 65, 22), ForgeDirection.NORTH);
        o.setSite(site);
        assertTrue(o.transition(BuildOrder.State.PLACING, "放置"));
        assertTrue(o.transition(BuildOrder.State.VERIFYING, "验证"));
        return o;
    }

    /** 设备全部建成并进入供电阶段（stage=POWER, state=POWER_PLANNING）。 */
    private static BuildOrder orderAtPower() {
        BuildOrder o = verifyingOrder();
        o.setStationPos(o.getSite().pos);
        o.markSiteBuilt(o.getSite());
        assertTrue(o.beginPowerStage("进入供电"));
        return o;
    }

    private static boolean set(BuildOrder.State to, BuildOrder.State... allowed) {
        return EnumSet.copyOf(Arrays.asList(allowed)).contains(to);
    }

    private static boolean expected(BuildOrder.State from, BuildOrder.State to) {
        if (from == to) return true;
        switch (from) {
            case DONE:
                return false;
            case CANCELLED:
                return set(to, BuildOrder.State.QUEUED, BuildOrder.State.POWER_PLANNING);
            case FAILED:
                return set(to, BuildOrder.State.QUEUED, BuildOrder.State.CANCELLED,
                        BuildOrder.State.POWER_PLANNING);
            case VERIFYING:
                return to != BuildOrder.State.QUEUED;
            case PLACING:
                return to != BuildOrder.State.QUEUED && to != BuildOrder.State.DONE;
            case ROOFING:
                return set(to, BuildOrder.State.DONE, BuildOrder.State.FAILED, BuildOrder.State.CANCELLED);
            case CONSTRUCTING:
                return set(to, BuildOrder.State.VERIFYING, BuildOrder.State.PLACING,
                        BuildOrder.State.FAILED, BuildOrder.State.CANCELLED);
            case POWER_PLANNING:
                return set(to, BuildOrder.State.POWER_WIRING, BuildOrder.State.POWER_BLOCKED,
                        BuildOrder.State.FAILED, BuildOrder.State.CANCELLED);
            case POWER_WIRING:
                return set(to, BuildOrder.State.VERIFYING, BuildOrder.State.POWER_PLANNING,
                        BuildOrder.State.POWER_BLOCKED, BuildOrder.State.FAILED, BuildOrder.State.CANCELLED);
            case POWER_BLOCKED:
                return set(to, BuildOrder.State.POWER_PLANNING, BuildOrder.State.FAILED,
                        BuildOrder.State.CANCELLED);
            case QUEUED:
            case FLATTENING:
            case SITE_SEARCH:
            default:
                if (to == BuildOrder.State.QUEUED) return false;
                if (to == BuildOrder.State.DONE) return from != BuildOrder.State.SITE_SEARCH;
                return true;
        }
    }

    @Test
    void transitionTableIsExactIncludingPowerStates() {
        BuildOrder.State[] all = BuildOrder.State.values();
        for (BuildOrder.State from : all) {
            for (BuildOrder.State to : all) {
                boolean exp = expected(from, to);
                assertEquals(exp, BuildOrder.isLegalTransition(from, to),
                        from + " -> " + to + " (expected " + exp + ")");
            }
        }
    }

    @Test
    void powerStatesNeverTransitionDirectlyToDone() {
        for (BuildOrder.State from : new BuildOrder.State[]{BuildOrder.State.POWER_PLANNING,
                BuildOrder.State.POWER_WIRING, BuildOrder.State.POWER_BLOCKED}) {
            assertFalse(BuildOrder.isLegalTransition(from, BuildOrder.State.DONE), from + " must not reach DONE");
        }
        // 正常供电完成路径：POWER_PLANNING → POWER_WIRING → VERIFYING → DONE
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.VERIFYING, BuildOrder.State.POWER_PLANNING));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.POWER_PLANNING, BuildOrder.State.POWER_WIRING));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.POWER_WIRING, BuildOrder.State.VERIFYING));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.VERIFYING, BuildOrder.State.DONE));
        // 重试路径：供电失败/取消/受阻 → POWER_PLANNING
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.FAILED, BuildOrder.State.POWER_PLANNING));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.CANCELLED, BuildOrder.State.POWER_PLANNING));
        assertTrue(BuildOrder.isLegalTransition(BuildOrder.State.POWER_BLOCKED, BuildOrder.State.POWER_PLANNING));
    }

    @Test
    void ticketStatesMapOntoOrderStates() {
        assertEquals(BuildOrder.State.POWER_PLANNING, BuildOrder.powerStateFor(PowerTicket.State.PLANNING));
        assertEquals(BuildOrder.State.POWER_WIRING, BuildOrder.powerStateFor(PowerTicket.State.PLACING));
        assertEquals(BuildOrder.State.POWER_WIRING, BuildOrder.powerStateFor(PowerTicket.State.CONNECTING));
        assertEquals(BuildOrder.State.VERIFYING, BuildOrder.powerStateFor(PowerTicket.State.VERIFYING));
        assertEquals(BuildOrder.State.POWER_BLOCKED, BuildOrder.powerStateFor(PowerTicket.State.BLOCKED));
        assertEquals(BuildOrder.State.FAILED, BuildOrder.powerStateFor(PowerTicket.State.FAILED));
        assertEquals(BuildOrder.State.CANCELLED, BuildOrder.powerStateFor(PowerTicket.State.CANCELLED));
        assertEquals(BuildOrder.State.DONE, BuildOrder.powerStateFor(PowerTicket.State.DONE));
        assertNull(BuildOrder.powerStateFor(null));
        for (PowerTicket.State ts : PowerTicket.State.values()) {
            assertNotNull(BuildOrder.powerStateFor(ts), "unmapped ticket state " + ts);
        }
    }

    @Test
    void beginPowerStageOnlyForDeviceOrdersInVerifying() {
        BuildOrder early = newDeviceOrder();
        assertFalse(early.beginPowerStage("太早"));
        assertEquals(BuildOrder.Stage.FLATTEN, early.getStage());
        assertEquals(BuildOrder.State.QUEUED, early.getState());

        BuildOrder order = verifyingOrder();
        assertTrue(order.beginPowerStage("进入供电"));
        assertEquals(BuildOrder.Stage.POWER, order.getStage());
        assertEquals(BuildOrder.State.POWER_PLANNING, order.getState());
        assertTrue(order.isPowerStage());
        assertFalse(order.isTerminal());
        assertFalse(order.beginPowerStage("重复进入"), "POWER 阶段不能再次 beginPowerStage");

        BuildOrder flatten = BuildOrder.createFlattenOnly("sp_test", 0, BOX, "基地", null, null);
        assertFalse(flatten.beginPowerStage("整平单不需要供电"));
        BuildOrder roof = BuildOrder.createRoof("sp_test", 0, BOX, "基地", 65, "");
        assertFalse(roof.beginPowerStage("顶棚单不需要供电"));
    }

    @Test
    void syncPowerStateFollowsTicketAndBridgesIntermediateStates() {
        // POWER_PLANNING → (桥) POWER_WIRING → VERIFYING → DONE
        BuildOrder order = orderAtPower();
        assertTrue(order.syncPowerState(BuildOrder.State.VERIFYING, "供电验证中"));
        assertEquals(BuildOrder.State.VERIFYING, order.getState());
        assertEquals("供电验证中", order.getDetail());
        assertTrue(order.syncPowerState(BuildOrder.State.DONE, "供电验证通过"));
        assertEquals(BuildOrder.State.DONE, order.getState());
        assertEquals("供电验证通过", order.getDetail());
        assertTrue(order.isTerminal());

        // 工单回退重规划：POWER_WIRING → POWER_PLANNING 合法；VERIFYING → POWER_WIRING 经 POWER_PLANNING 补齐
        BuildOrder back = orderAtPower();
        assertTrue(back.syncPowerState(BuildOrder.State.POWER_WIRING, "wiring"));
        assertTrue(back.syncPowerState(BuildOrder.State.POWER_PLANNING, "replanning"));
        assertEquals(BuildOrder.State.POWER_PLANNING, back.getState());
        assertTrue(back.syncPowerState(BuildOrder.State.VERIFYING, "verify"));
        assertTrue(back.syncPowerState(BuildOrder.State.POWER_WIRING, "rewire"));
        assertEquals(BuildOrder.State.POWER_WIRING, back.getState());

        // 阻塞后自动重规划：POWER_WIRING → POWER_BLOCKED → POWER_PLANNING
        BuildOrder blocked = orderAtPower();
        assertTrue(blocked.syncPowerState(BuildOrder.State.POWER_WIRING, "wiring"));
        assertTrue(blocked.syncPowerState(BuildOrder.State.POWER_BLOCKED, "缺电源"));
        assertTrue(blocked.syncPowerState(BuildOrder.State.POWER_PLANNING, "定时重试"));
        assertEquals(BuildOrder.State.POWER_PLANNING, blocked.getState());

        // 阻塞后工单已 DONE（存档滞后）也能补齐到 DONE；detail 为空不覆盖原 detail
        BuildOrder late = orderAtPower();
        assertTrue(late.syncPowerState(BuildOrder.State.POWER_BLOCKED, "受阻"));
        assertTrue(late.syncPowerState(BuildOrder.State.DONE, ""));
        assertEquals(BuildOrder.State.DONE, late.getState());
        assertEquals("受阻", late.getDetail());

        assertFalse(order.syncPowerState(null, "x"));
    }

    @Test
    void ticketFailedBlocksAndRetryPowerDoesNotConsumeBuildAttempts() {
        for (BuildOrder.State bad : new BuildOrder.State[]{BuildOrder.State.POWER_BLOCKED,
                BuildOrder.State.FAILED, BuildOrder.State.CANCELLED}) {
            BuildOrder order = orderAtPower();
            assertTrue(order.syncPowerState(bad, "供电失败"), "mirror to " + bad);
            assertEquals(bad, order.getState());
            int buildAttemptsBefore = order.getAttempts();
            assertTrue(order.retryPower(), "retryPower from " + bad);
            assertEquals(BuildOrder.State.POWER_PLANNING, order.getState());
            assertEquals("", order.getLastError());
            assertEquals(buildAttemptsBefore, order.getAttempts(), "power retry must not consume build attempts");
            assertFalse(order.retryPower(), "already retrying");
        }
        // POWER_WIRING / VERIFYING 不是「可重试」的阻塞态（正在推进）
        BuildOrder wiring = orderAtPower();
        assertTrue(wiring.syncPowerState(BuildOrder.State.POWER_WIRING, "w"));
        assertFalse(wiring.retryPower());
        BuildOrder verifying = orderAtPower();
        assertTrue(verifying.syncPowerState(BuildOrder.State.VERIFYING, "v"));
        assertFalse(verifying.retryPower());
        // 普通建设失败的单不能走 retryPower
        BuildOrder buildFailed = newDeviceOrder();
        buildFailed.markFailed("缺料");
        assertFalse(buildFailed.retryPower());
    }

    @Test
    void skipPowerCompleteOnlyFromPowerStageAndRecordsWarning() {
        BuildOrder order = orderAtPower();
        assertTrue(order.syncPowerState(BuildOrder.State.POWER_BLOCKED, "没找到电源"));
        assertFalse(order.transition(BuildOrder.State.DONE, "普通迁移禁止 POWER_* → DONE"));
        String warning = "未供电（用户跳过供电）：没找到电源";
        assertTrue(order.skipPowerComplete("建设完成；" + warning, warning));
        assertEquals(BuildOrder.State.DONE, order.getState());
        assertTrue(order.isSkipPower());
        assertEquals(warning, order.getPowerWarning());
        assertTrue(order.getDetail().contains("没找到电源"));
        assertEquals("SKIPPED", order.getPowerTicketState());
        assertTrue(order.isTerminal());
        // DONE 之后不能再 skip
        assertFalse(order.skipPowerComplete("x", "y"));

        // 非供电阶段（BUILD/VERIFYING）不能 skipPowerComplete
        BuildOrder verifying = verifyingOrder();
        assertFalse(verifying.skipPowerComplete("x", "y"));
        assertEquals(BuildOrder.State.VERIFYING, verifying.getState());
        assertFalse(verifying.isSkipPower());

        // 供电中（未阻塞）也允许用户显式跳过
        BuildOrder planning = orderAtPower();
        assertTrue(planning.skipPowerComplete("完成", "未供电"));
        assertEquals(BuildOrder.State.DONE, planning.getState());
    }

    @Test
    void builtSitesAccumulateForBatchAndDrivePowerStage() {
        BuildOrder order = newDeviceOrder();
        order.setPendingSites(new ArrayList<>(Arrays.asList(
                new BuildOrder.Site(new BlockPos3(12, 65, 22), ForgeDirection.NORTH),
                new BuildOrder.Site(new BlockPos3(14, 65, 22), ForgeDirection.NORTH),
                new BuildOrder.Site(new BlockPos3(16, 65, 22), ForgeDirection.NORTH))));
        order.transition(BuildOrder.State.FLATTENING, "整平");
        order.enterBuildStage();
        order.transition(BuildOrder.State.SITE_SEARCH, "选址");
        order.transition(BuildOrder.State.PLACING, "放置");
        order.transition(BuildOrder.State.VERIFYING, "验证");
        for (BuildOrder.Site s : new ArrayList<>(order.getPendingSites())) {
            order.setSite(s);
            order.setStationPos(s.pos);
            order.markSiteBuilt(s);
        }
        assertEquals(3, order.getSitesBuilt());
        assertEquals(3, order.getBuiltSites().size());
        assertTrue(order.getBuiltSites().contains(new BuildOrder.Site(
                new BlockPos3(14, 65, 22), ForgeDirection.NORTH)));
        // 重复登记同一站点不会重复加入 builtSites（但 sitesBuilt 由调用方控制）
        order.markSiteBuilt(new BuildOrder.Site(new BlockPos3(12, 65, 22), ForgeDirection.NORTH));
        assertEquals(3, order.getBuiltSites().size());
        // 批量订单全部建成后才进入供电（此时 state=VERIFYING）
        assertTrue(order.beginPowerStage("3 台建成，统一供电"));
        assertEquals(BuildOrder.Stage.POWER, order.getStage());
        assertEquals(BuildOrder.State.POWER_PLANNING, order.getState());
    }

    @Test
    void restorePowerRoundTripInMemory() {
        List<BuildOrder.Site> built = new ArrayList<>(Arrays.asList(
                new BuildOrder.Site(new BlockPos3(1, 2, 3), ForgeDirection.EAST),
                new BuildOrder.Site(new BlockPos3(4, 5, 6), ForgeDirection.UNKNOWN)));
        BuildOrder order = newDeviceOrder();
        order.restorePower("pw-abc", built, true, "PLACING", "警告");
        assertEquals("pw-abc", order.getPowerTicketId());
        assertEquals(built, order.getBuiltSites());
        assertTrue(order.isSkipPower());
        assertEquals("PLACING", order.getPowerTicketState());
        assertEquals("警告", order.getPowerWarning());
        // setter 规范化/去重
        order.setPowerTicketId("  pw-abc  ");
        assertEquals("pw-abc", order.getPowerTicketId());
        order.setPowerTicketId("  ");
        assertNull(order.getPowerTicketId());
        order.restorePower("", null, false, null, null);
        assertNull(order.getPowerTicketId());
        assertTrue(order.getBuiltSites().isEmpty());
        assertEquals("", order.getPowerTicketState());
        assertEquals("", order.getPowerWarning());
        // builtSites 是只读快照
        BuildOrder snapshot = newDeviceOrder();
        snapshot.restorePower(null, built, false, "", "");
        List<BuildOrder.Site> view = snapshot.getBuiltSites();
        try {
            view.add(new BuildOrder.Site(new BlockPos3(9, 9, 9), ForgeDirection.UP));
            throw new AssertionError("builtSites snapshot must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
        assertEquals(2, snapshot.getBuiltSites().size());
    }

    @Test
    void powerStateTextsAreLocalizedAndNonEmpty() {
        for (BuildOrder.State state : new BuildOrder.State[]{BuildOrder.State.POWER_PLANNING,
                BuildOrder.State.POWER_WIRING, BuildOrder.State.POWER_BLOCKED}) {
            BuildOrder order = newDeviceOrder();
            order.restoreState(BuildOrder.Stage.POWER, state, 0, null, null, "", "", BuildOrder.NO_TARGET_Y,
                    0, 0, 0, 0, 0, 0L);
            String text = order.getStateText();
            assertNotNull(text);
            assertFalse(text.isEmpty());
            assertTrue(text.contains("供电") || text.toLowerCase().contains("power"), state + " text=" + text);
        }
        BuildOrder v = newDeviceOrder();
        v.restoreState(BuildOrder.Stage.POWER, BuildOrder.State.VERIFYING, 0, null, null, "", "", BuildOrder.NO_TARGET_Y,
                0, 0, 0, 0, 0, 0L);
        assertTrue(v.getStateText().contains("供电"), "POWER + VERIFYING should read as power verification");
        BuildOrder b = newDeviceOrder();
        b.restoreState(BuildOrder.Stage.BUILD, BuildOrder.State.VERIFYING, 0, null, null, "", "", BuildOrder.NO_TARGET_Y,
                0, 0, 0, 0, 0, 0L);
        assertTrue(b.getStateText().contains("站点"), "BUILD + VERIFYING keeps the old station-verifying text");
    }
}
