package com.gtnhrts.building.maintenance;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S5 P2：自动维修 / 取工具的纯逻辑准入（空闲门本身由 TaskManager 在 MC 侧检查）。 */
class MaintenanceActionGateTest {

    private static StationWatch watch() {
        StationWatch w = StationWatch.create("sp_test", 0, new BlockPos3(10, 64, 20),
                "GT_MULTIBLOCK", "gt.recipe.blastfurnace", "工业高炉",
                WatchSource.BUILT_BY_ORDER, "order-1", 0L);
        w.state = WatchState.NEED_MAINTENANCE;
        return w;
    }

    private static MaintenanceObservation.Builder maintenanceBase(StationWatch w, long now) {
        return MaintenanceObservation.builder(w.id, now, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).multiblock(true)
                .controllerSynced(true).controllerErrors(1).powerSwitchOn(true)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true);
    }

    private static MaintenanceObservation withTool(StationWatch w, long now) {
        return maintenanceBase(w, now).toolboxInInventory(true).build();
    }

    private static MaintenanceObservation withoutTool(long now, StationWatch w, boolean storage) {
        return maintenanceBase(w, now).toolboxInInventory(false).ductTapeInInventory(false)
                .toolboxInStorage(storage).ductTapeInStorage(false).build();
    }

    @Test
    void repairAllowedOnlyWhenConfirmedWithToolAndAvailable() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        long now = 100_000L;
        MaintenanceObservation o = withTool(w, now);
        assertTrue(MaintenanceRules.canAutoRepair(w, o, p, now));
        assertFalse(MaintenanceRules.needsToolFetch(w, o, p, now), "手上有工具就不该取工具");

        w.state = WatchState.HEALTHY;
        assertFalse(MaintenanceRules.canAutoRepair(w, o, p, now), "非 NEED_MAINTENANCE 不修");
        w.state = WatchState.NEED_MAINTENANCE;

        w.repairAttempts = 1;
        w.abandoned = true;
        assertFalse(MaintenanceRules.canAutoRepair(w, o, p, now), "已放弃不修");
        w.abandoned = false;

        w.cooldownUntil = now + 1L;
        assertFalse(MaintenanceRules.canAutoRepair(w, o, p, now), "冷却期不修");
        w.cooldownUntil = 0L;

        w.autoMaintenance = false;
        assertFalse(MaintenanceRules.canAutoRepair(w, o, p, now), "目标关闭自动维护不修");
        w.autoMaintenance = true;

        MaintenancePolicy off = MaintenancePolicy.defaults();
        off.autoRepair = false;
        assertFalse(MaintenanceRules.canAutoRepair(w, o, off, now), "全局 autoRepair 关闭不修");
    }

    @Test
    void missingToolBecomesFetchOnlyWhenStorageHasOne() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        long now = 200_000L;

        MaintenanceObservation withStorage = withoutTool(now, w, true);
        assertFalse(MaintenanceRules.canAutoRepair(w, withStorage, p, now));
        assertTrue(MaintenanceRules.needsToolFetch(w, withStorage, p, now));

        MaintenanceObservation noStorage = withoutTool(now, w, false);
        assertFalse(MaintenanceRules.canAutoRepair(w, noStorage, p, now));
        assertFalse(MaintenanceRules.needsToolFetch(w, noStorage, p, now), "仓储也没有 → 只报告");
    }

    @Test
    void structureErrorBlocksRepairAndFetchEvenWithBitsSet() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        long now = 300_000L;
        MaintenanceObservation broken = MaintenanceObservation.builder(w.id, now, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).multiblock(true)
                .controllerSynced(true).controllerErrors(1 | 64).powerSwitchOn(true)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(false).toolboxInStorage(true).build();
        // 结构位非 0 时不产生“可自动维修”的 MAINTENANCE_REQUIRED（规则层既有口径）。
        assertFalse(MaintenanceRules.evaluate(broken).contains(WatchIssue.MAINTENANCE_REQUIRED));
        assertFalse(MaintenanceRules.canAutoRepair(w, broken, p, now));
        assertFalse(MaintenanceRules.needsToolFetch(w, broken, p, now));
    }

    @Test
    void probeThenBeginFinishRepairKeepsAttemptAccounting() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        long now = 400_000L;
        MaintenanceObservation o = withTool(w, now);
        assertTrue(MaintenanceRules.canAutoRepair(w, o, p, now));

        MaintenanceRules.beginRepair(w, now, p);
        assertEquals(WatchState.REPAIRING, w.state);
        assertEquals(1, w.repairAttempts);
        assertFalse(MaintenanceRules.canAutoRepair(w, o, p, now), "修复中不能重复发起");

        MaintenanceRules.finishRepair(w, false, "维修后仍有错误", now + 100L, p);
        assertEquals(WatchState.NEED_MAINTENANCE, w.state);
        assertEquals(1, w.consecutiveFailures);
        assertTrue(w.cooldownUntil > now + 100L);
        assertFalse(MaintenanceRules.canAutoRepair(w, o, p, now + 100L), "失败后冷却期不重试");
        long afterCooldown = w.cooldownUntil + 1L;
        assertTrue(MaintenanceRules.canAutoRepair(w, o, p, afterCooldown));

        MaintenanceRules.beginRepair(w, afterCooldown, p);
        MaintenanceRules.finishRepair(w, true, "errorID 已清零", afterCooldown + 100L, p);
        assertEquals(WatchState.HEALTHY, w.state);
        assertEquals(0, w.consecutiveFailures);
        assertEquals(0, w.repairAttempts);
        assertFalse(w.abandoned);
        assertEquals(afterCooldown + 100L + p.repairSuccessCooldownMs, w.cooldownUntil);
    }
}
