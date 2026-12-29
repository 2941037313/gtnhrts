package com.gtnhrts.building.maintenance;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 观测结算 / 动作结果 / 退避 / 暂停 的状态机测试（纯逻辑）。 */
class MaintenanceTransitionsTest {

    private static StationWatch watch() {
        return StationWatch.create("sp_test", 0, new BlockPos3(10, 64, 20),
                "GT_MULTIBLOCK", "gt.recipe.blastfurnace", "工业高炉",
                WatchSource.BUILT_BY_ORDER, "order-1", 0L);
    }

    private static MaintenanceObservation healthy(StationWatch w, long now) {
        return MaintenanceObservation.builder(w.id, now, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).multiblock(false).build();
    }

    private static MaintenanceObservation broken(StationWatch w, long now) {
        return MaintenanceObservation.builder(w.id, now, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).multiblock(true)
                .controllerSynced(true).controllerErrors(1).powerSwitchOn(true)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(true).build();
    }

    private static MaintenanceObservation unprobed(StationWatch w, long now) {
        return MaintenanceObservation.builder(w.id, now, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).multiblock(true).build();
    }

    // ------------------------------------------------------------------
    //  observe
    // ------------------------------------------------------------------

    @Test
    void healthyObservationFromUnknownBecomesHealthy() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        long now = 500_000L;
        WatchEvaluation ev = MaintenanceRules.observe(w, healthy(w, now), p);
        assertEquals(WatchState.HEALTHY, ev.state);
        assertEquals(WatchState.UNKNOWN, ev.previousState);
        assertTrue(ev.healthy);
        assertFalse(ev.unknown);
        assertTrue(ev.stateChanged);
        assertFalse(ev.alertRecommended);
        assertEquals(now + p.shallowIntervalMs, ev.nextCheckAt);
        assertEquals(now, w.lastCheckedAt);
        assertEquals(now, w.stateSince);
        assertEquals(WatchState.HEALTHY, w.lastHealth);
        assertEquals("OK", w.lastIssueCode);
        assertEquals(List.of(WatchIssue.OK), ev.issues);
    }

    @Test
    void unloadedKeepsLastHealthAndCountersButStateIsUnknown() {
        StationWatch w = watch();
        w.state = WatchState.HEALTHY;
        w.lastHealth = WatchState.HEALTHY;
        w.consecutiveFailures = 2;
        w.repairAttempts = 2;
        w.cooldownUntil = 123L;
        w.lastCheckedAt = 10L;
        long now = 50_000L;
        WatchEvaluation ev = MaintenanceRules.observe(w, MaintenanceObservation.unloaded(w.id, now), null);
        assertEquals(WatchState.UNKNOWN, ev.state);
        assertEquals(WatchState.HEALTHY, ev.previousState);
        assertTrue(ev.unknown);
        assertFalse(ev.healthy);
        assertFalse(ev.alertRecommended, "未加载不能告警");
        assertTrue(ev.stateChanged);
        assertEquals(now + MaintenancePolicy.defaults().unknownRetryMs, ev.nextCheckAt);
        assertEquals(2, ev.consecutiveFailures);
        assertEquals(2, w.repairAttempts);
        assertEquals(123L, ev.cooldownUntil);
        assertEquals(WatchState.HEALTHY, w.lastHealth, "lastHealth 保留健康记忆");
        assertEquals(WatchState.UNKNOWN, w.state);
        assertEquals(now, w.lastCheckedAt);
        assertEquals(List.of(WatchIssue.CHUNK_UNLOADED), ev.issues);
    }

    @Test
    void unloadedFromUnknownStaysUnknown() {
        StationWatch w = watch();
        long now = 1234L;
        WatchEvaluation ev = MaintenanceRules.observe(w, MaintenanceObservation.unloaded(w.id, now), null);
        assertEquals(WatchState.UNKNOWN, ev.state);
        assertTrue(ev.unknown);
        assertEquals(WatchState.UNKNOWN, w.lastHealth);
        assertFalse(ev.alertRecommended);
        assertEquals(now + 30_000L, ev.nextCheckAt);
        assertFalse(w.detail.isEmpty());
    }

    @Test
    void unprobedMultiblockIsUnknownNotHealthy() {
        StationWatch w = watch();
        long now = 777L;
        WatchEvaluation ev = MaintenanceRules.observe(w, unprobed(w, now), null);
        assertEquals(WatchState.UNKNOWN, ev.state);
        assertTrue(ev.unknown);
        assertFalse(ev.healthy);
        assertTrue(ev.issues.isEmpty());
        assertFalse(ev.alertRecommended);
    }

    @Test
    void missingThenChangedAreReportedAndAlertable() {
        StationWatch w = watch();
        long now = 1000L;
        MaintenanceRules.observe(w, healthy(w, now), null);
        WatchEvaluation missing = MaintenanceRules.observe(w,
                MaintenanceObservation.builder(w.id, now + 10, MaintenanceObservation.Presence.MISSING).build(), null);
        assertEquals(WatchState.MISSING, missing.state);
        assertTrue(missing.alertRecommended);
        assertEquals("BLOCK_GONE", w.lastIssueCode);
        assertEquals(WatchState.MISSING, w.lastHealth);
        assertTrue(w.detail.contains(WatchIssue.BLOCK_GONE.label()));

        WatchEvaluation changed = MaintenanceRules.observe(w,
                MaintenanceObservation.builder(w.id, now + 20, MaintenanceObservation.Presence.REPLACED).build(), null);
        assertEquals(WatchState.CHANGED, changed.state);
        assertEquals(WatchState.MISSING, changed.previousState);
        assertEquals("BLOCK_REPLACED", w.lastIssueCode);
        assertEquals(now + 20, w.stateSince);
    }

    @Test
    void confirmedHealthyResetsCountersAndAbandoned() {
        StationWatch w = watch();
        w.state = WatchState.NEED_MAINTENANCE;
        w.consecutiveFailures = 2;
        w.repairAttempts = 2;
        w.abandoned = true;
        w.cooldownUntil = 99_999_999L;
        w.lastHealth = WatchState.NEED_MAINTENANCE;
        long now = 1_000_000L;
        WatchEvaluation ev = MaintenanceRules.observe(w, healthy(w, now), null);
        assertEquals(WatchState.HEALTHY, ev.state);
        assertTrue(ev.healthy);
        assertEquals(0, ev.consecutiveFailures);
        assertEquals(0L, ev.cooldownUntil);
        assertFalse(ev.abandoned);
        assertEquals(0, w.repairAttempts);
        assertEquals(WatchState.HEALTHY, w.lastHealth);
        assertEquals(now + MaintenancePolicy.defaults().shallowIntervalMs, ev.nextCheckAt);
    }

    @Test
    void problemObservationRespectsExistingCooldownWithoutCountingFailures() {
        StationWatch w = watch();
        w.state = WatchState.NEED_MAINTENANCE;
        w.consecutiveFailures = 1;
        long now = 100_000L;
        w.cooldownUntil = now + 500_000L;
        WatchEvaluation ev = MaintenanceRules.observe(w, broken(w, now), null);
        assertEquals(WatchState.NEED_MAINTENANCE, ev.state);
        assertEquals(now + 500_000L, ev.nextCheckAt);
        assertEquals(1, ev.consecutiveFailures, "仅观测不会把失败计数越加越多");
        assertEquals(1, w.consecutiveFailures);
    }

    @Test
    void abandonedNeedMaintenanceIsShownAsRepairFailed() {
        StationWatch w = watch();
        w.state = WatchState.NEED_MAINTENANCE;
        w.abandoned = true;
        w.consecutiveFailures = 3;
        long now = 100_000L;
        WatchEvaluation ev = MaintenanceRules.observe(w, broken(w, now), null);
        assertEquals(WatchState.REPAIR_FAILED, ev.state);
        assertTrue(ev.abandoned);
        assertEquals(3, ev.consecutiveFailures);
        assertEquals(WatchState.REPAIR_FAILED, w.lastHealth);

        WatchEvaluation healed = MaintenanceRules.observe(w, healthy(w, now + 1), null);
        assertEquals(WatchState.HEALTHY, healed.state);
        assertFalse(w.abandoned);
        assertEquals(0, w.consecutiveFailures);
    }

    @Test
    void failuresAtLimitWithObservedProblemBecomeRepairFailedEvenWithoutFlag() {
        StationWatch w = watch();
        w.state = WatchState.NEED_MAINTENANCE;
        w.consecutiveFailures = 3;
        w.abandoned = false;
        WatchEvaluation ev = MaintenanceRules.observe(w, broken(w, 10_000L), null);
        assertEquals(WatchState.REPAIR_FAILED, ev.state);
        assertTrue(ev.abandoned, "达到上限后应标记 abandoned 防止继续重试");
    }

    @Test
    void pausedWatchIsNotEvaluated() {
        StationWatch w = watch();
        w.enabled = false;
        w.nextCheckAt = 42L;
        long now = 10_000L;
        WatchEvaluation ev = MaintenanceRules.observe(w, healthy(w, now), null);
        assertEquals(WatchState.PAUSED, ev.state);
        assertFalse(ev.healthy);
        assertFalse(ev.unknown);
        assertEquals(42L, ev.nextCheckAt);
        assertEquals(0L, w.lastCheckedAt);
        assertEquals(42L, w.nextCheckAt);
        assertFalse(w.isDue(now));

        WatchEvaluation again = MaintenanceRules.observe(w, healthy(w, now + 1), null);
        assertEquals(WatchState.PAUSED, again.state);
        assertFalse(again.stateChanged);
    }

    @Test
    void observeWhileRepairingOnlyAcceptsConfirmedHealthy() {
        StationWatch w = watch();
        w.state = WatchState.REPAIRING;
        w.consecutiveFailures = 1;
        long now = 100_000L;
        WatchEvaluation busy = MaintenanceRules.observe(w, broken(w, now), null);
        assertEquals(WatchState.REPAIRING, busy.state);
        assertEquals(1, busy.consecutiveFailures);
        assertFalse(busy.stateChanged);
        assertFalse(busy.healthy);
        assertFalse(busy.alertRecommended);
        assertEquals(now + MaintenancePolicy.defaults().shallowIntervalMs, w.nextCheckAt);

        WatchEvaluation healed = MaintenanceRules.observe(w, healthy(w, now + 10), null);
        assertEquals(WatchState.HEALTHY, healed.state);
        assertTrue(healed.healthy);
        assertEquals(0, w.consecutiveFailures);
    }

    // ------------------------------------------------------------------
    //  beginRepair
    // ------------------------------------------------------------------

    @Test
    void beginRepairOnlyFromNeedMaintenance() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        WatchEvaluation deniedUnknown = MaintenanceRules.beginRepair(w, 100L, p);
        assertEquals(WatchState.UNKNOWN, deniedUnknown.state);
        assertEquals(0, w.repairAttempts);
        assertEquals(0L, w.lastAttemptAt);
        assertFalse(deniedUnknown.stateChanged);

        w.state = WatchState.HEALTHY;
        MaintenanceRules.beginRepair(w, 100L, p);
        assertEquals(WatchState.HEALTHY, w.state);
        assertEquals(0, w.repairAttempts);

        w.state = WatchState.NEED_MAINTENANCE;
        WatchEvaluation ok = MaintenanceRules.beginRepair(w, 200L, p);
        assertEquals(WatchState.REPAIRING, ok.state);
        assertTrue(ok.stateChanged);
        assertEquals(1, w.repairAttempts);
        assertEquals(200L, w.lastAttemptAt);
        assertEquals(200L, w.stateSince);

        WatchEvaluation again = MaintenanceRules.beginRepair(w, 300L, p);
        assertEquals(WatchState.REPAIRING, again.state);
        assertEquals(1, w.repairAttempts, "动作中不能重复开始");
        assertEquals(200L, w.lastAttemptAt);
    }

    @Test
    void beginRepairRequiresSwitches() {
        StationWatch w = watch();
        w.state = WatchState.NEED_MAINTENANCE;
        MaintenancePolicy p = MaintenancePolicy.defaults();

        p.autoRepair = false;
        MaintenanceRules.beginRepair(w, 10L, p);
        assertEquals(WatchState.NEED_MAINTENANCE, w.state);
        assertEquals(0, w.repairAttempts);
        p.autoRepair = true;

        w.autoMaintenance = false;
        MaintenanceRules.beginRepair(w, 10L, p);
        assertEquals(WatchState.NEED_MAINTENANCE, w.state);
        w.autoMaintenance = true;

        w.enabled = false;
        MaintenanceRules.beginRepair(w, 10L, p);
        assertEquals(WatchState.NEED_MAINTENANCE, w.state);
        w.enabled = true;

        w.abandoned = true;
        MaintenanceRules.beginRepair(w, 10L, p);
        assertEquals(WatchState.NEED_MAINTENANCE, w.state);
        w.abandoned = false;

        MaintenanceRules.beginRepair(w, 10L, p);
        assertEquals(WatchState.REPAIRING, w.state);
        assertEquals(1, w.repairAttempts);
    }

    // ------------------------------------------------------------------
    //  finishRepair
    // ------------------------------------------------------------------

    @Test
    void repeatedFailureBacksOffThenAbandons() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        w.state = WatchState.NEED_MAINTENANCE;

        long t1 = 1_000_000L;
        MaintenanceRules.beginRepair(w, t1, p);
        WatchEvaluation f1 = MaintenanceRules.finishRepair(w, false, "first", t1 + 500L, p);
        assertEquals(WatchState.NEED_MAINTENANCE, f1.state);
        assertEquals(1, f1.consecutiveFailures);
        assertEquals(t1 + 500L + 60_000L, f1.cooldownUntil);
        assertEquals(f1.cooldownUntil, f1.nextCheckAt);
        assertFalse(f1.abandoned);
        assertTrue(f1.alertRecommended);
        assertEquals(1, w.repairAttempts);
        assertEquals("first", w.detail);

        long t2 = f1.cooldownUntil;
        WatchEvaluation still = MaintenanceRules.observe(w, broken(w, t2), p);
        assertEquals(WatchState.NEED_MAINTENANCE, still.state);
        assertEquals(1, still.consecutiveFailures, "到冷却后再观测不应累加失败");
        assertEquals(t2 + p.shallowIntervalMs, still.nextCheckAt);

        MaintenanceRules.beginRepair(w, t2, p);
        assertEquals(2, w.repairAttempts);
        long t3 = t2 + 500L;
        WatchEvaluation f2 = MaintenanceRules.finishRepair(w, false, "second", t3, p);
        assertEquals(WatchState.NEED_MAINTENANCE, f2.state);
        assertEquals(2, f2.consecutiveFailures);
        assertEquals(t3 + 120_000L, f2.cooldownUntil);
        assertEquals(f2.cooldownUntil, f2.nextCheckAt);
        assertFalse(f2.abandoned);

        long t4 = f2.cooldownUntil;
        MaintenanceRules.beginRepair(w, t4, p);
        assertEquals(3, w.repairAttempts);
        long t5 = t4 + 500L;
        WatchEvaluation f3 = MaintenanceRules.finishRepair(w, false, "third", t5, p);
        assertEquals(WatchState.REPAIR_FAILED, f3.state);
        assertEquals(3, f3.consecutiveFailures);
        assertTrue(f3.abandoned);
        assertTrue(w.abandoned);
        assertEquals(t5 + 240_000L, f3.cooldownUntil);
        assertEquals(f3.cooldownUntil, f3.nextCheckAt);
        assertTrue(f3.alertRecommended);

        // 放弃后不能再开始；再观测到问题也保持 REPAIR_FAILED
        MaintenanceRules.beginRepair(w, f3.cooldownUntil, p);
        assertEquals(WatchState.REPAIR_FAILED, w.state);
        assertEquals(3, w.repairAttempts);
        WatchEvaluation after = MaintenanceRules.observe(w, broken(w, f3.cooldownUntil), p);
        assertEquals(WatchState.REPAIR_FAILED, after.state);
        assertTrue(after.abandoned);
        assertEquals(3, after.consecutiveFailures);

        // 确认健康后全部清零
        WatchEvaluation healed = MaintenanceRules.observe(w, healthy(w, f3.cooldownUntil + 1), p);
        assertEquals(WatchState.HEALTHY, healed.state);
        assertFalse(w.abandoned);
        assertEquals(0, w.consecutiveFailures);
        assertEquals(0, w.repairAttempts);
    }

    @Test
    void successfulRepairResetsAndCoolsDown() {
        StationWatch w = watch();
        MaintenancePolicy p = MaintenancePolicy.defaults();
        w.state = WatchState.NEED_MAINTENANCE;
        w.consecutiveFailures = 2;
        w.repairAttempts = 2;
        w.abandoned = false;

        MaintenanceRules.beginRepair(w, 1000L, p);
        WatchEvaluation ev = MaintenanceRules.finishRepair(w, true, "维护仓已修好", 2000L, p);
        assertEquals(WatchState.HEALTHY, ev.state);
        assertTrue(ev.healthy);
        assertTrue(ev.stateChanged);
        assertEquals(0, ev.consecutiveFailures);
        assertEquals(0, w.repairAttempts);
        assertFalse(w.abandoned);
        assertEquals(2000L + p.repairSuccessCooldownMs, ev.cooldownUntil);
        assertEquals(ev.cooldownUntil, ev.nextCheckAt);
        assertEquals(WatchState.HEALTHY, w.lastHealth);
        assertEquals("OK", w.lastIssueCode);
        assertEquals(List.of(WatchIssue.OK), ev.issues);
        assertEquals(2000L, w.stateSince);
        assertEquals("维护仓已修好", w.detail);
    }

    @Test
    void finishRepairOutsideRepairingIsNoOp() {
        StationWatch w = watch();
        w.state = WatchState.HEALTHY;
        WatchEvaluation ev = MaintenanceRules.finishRepair(w, false, "x", 1000L, null);
        assertEquals(WatchState.HEALTHY, ev.state);
        assertFalse(ev.stateChanged);
        assertEquals(0, w.consecutiveFailures);
        assertEquals(0L, w.cooldownUntil);
        assertEquals(0, w.repairAttempts);
        assertEquals(0L, w.lastAttemptAt);
    }

    // ------------------------------------------------------------------
    //  Policy / 枚举容错 / 暂停恢复 / 历史
    // ------------------------------------------------------------------

    @Test
    void backoffDoublesAndIsCapped() {
        MaintenancePolicy p = MaintenancePolicy.defaults();
        assertEquals(0L, p.cooldownFor(0));
        assertEquals(0L, p.cooldownFor(-3));
        assertEquals(60_000L, p.cooldownFor(1));
        assertEquals(120_000L, p.cooldownFor(2));
        assertEquals(240_000L, p.cooldownFor(3));
        assertEquals(480_000L, p.cooldownFor(4));
        assertEquals(960_000L, p.cooldownFor(5));
        assertEquals(1_800_000L, p.cooldownFor(6), "超过 30min 上限");
        assertEquals(1_800_000L, p.cooldownFor(30));
        assertEquals(1_800_000L, p.cooldownFor(Integer.MAX_VALUE));
    }

    @Test
    void nextCheckHelpersFollowPolicy() {
        MaintenancePolicy p = MaintenancePolicy.defaults();
        assertEquals(6_000L, p.nextCheckAfterHealthy(1000L));
        assertEquals(31_000L, p.nextCheckAfterUnknown(1000L));
        assertEquals(6_000L, p.nextCheckAfterProblem(1000L, 0L));
        assertEquals(20_000L, p.nextCheckAfterProblem(1000L, 20_000L));
        p.shallowIntervalMs = 0L;
        assertEquals(1000L, p.nextCheckAfterHealthy(1000L));
    }

    @Test
    void enumParsingIsTolerantAndDefaultsToUnknown() {
        assertEquals(WatchState.HEALTHY, WatchState.parse(" healthy "));
        assertEquals(WatchState.UNKNOWN, WatchState.parse("SUPER_GREEN"));
        assertEquals(WatchState.PAUSED, WatchState.parse(null, WatchState.PAUSED));
        assertEquals(WatchState.UNKNOWN, WatchState.parse(""));
        assertEquals(WatchSource.BUILT_BY_ORDER, WatchSource.parse("built_by_order", WatchSource.MANUAL));
        assertEquals(WatchSource.MANUAL, WatchSource.parse("nope", WatchSource.MANUAL));
        assertEquals(WatchSource.MANUAL, WatchSource.parse(null, WatchSource.MANUAL));
        assertTrue(WatchState.BLOCKED.isProblem());
        assertFalse(WatchState.UNKNOWN.isProblem());
        assertFalse(WatchState.HEALTHY.isProblem());
        assertFalse(WatchState.PAUSED.isProblem());
        assertFalse(WatchState.REPAIRING.isProblem());
        assertTrue(WatchState.REPAIR_FAILED.isProblem());
    }

    @Test
    void pauseResumeResetSemantics() {
        StationWatch w = watch();
        w.state = WatchState.HEALTHY;
        w.pause();
        assertFalse(w.enabled);
        assertEquals(WatchState.PAUSED, w.state);
        assertFalse(w.isDue(Long.MAX_VALUE));

        w.resume(5000L);
        assertTrue(w.enabled);
        assertEquals(WatchState.UNKNOWN, w.state, "恢复监视不能直接当作 HEALTHY");
        assertEquals(5000L, w.nextCheckAt);
        assertEquals(5000L, w.stateSince);

        w.state = WatchState.REPAIR_FAILED;
        w.consecutiveFailures = 3;
        w.repairAttempts = 3;
        w.abandoned = true;
        w.cooldownUntil = 999_999L;
        w.resetAttempts(6000L);
        assertEquals(WatchState.UNKNOWN, w.state);
        assertEquals(0, w.consecutiveFailures);
        assertEquals(0, w.repairAttempts);
        assertFalse(w.abandoned);
        assertEquals(0L, w.cooldownUntil);
        assertEquals(6000L, w.nextCheckAt);
        assertTrue(w.isDue(6000L));
    }

    @Test
    void historyKeepsOnlyTheNewestRecords() {
        StationWatch w = watch();
        for (int i = 0; i < 40; i++) {
            w.addHistory(new MaintenanceRecord(i, "ISSUE", "REPAIR", "FAIL", "detail-" + i), 32);
        }
        w.addHistory(null, 32);
        assertEquals(32, w.history.size());
        assertEquals(8L, w.history.get(0).time);
        assertEquals(39L, w.history.get(w.history.size() - 1).time);
        assertNotNull(w.lastRecord());
        assertEquals("detail-39", w.lastRecord().detail);
        assertEquals(new MaintenanceRecord(39, "ISSUE", "REPAIR", "FAIL", "detail-39"), w.lastRecord());

        StationWatch empty = watch();
        assertNull(empty.lastRecord(), "空历史 lastRecord 为 null");
    }
}
