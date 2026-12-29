package com.gtnhrts.building.maintenance;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 逐条判据映射（无头、纯逻辑；不需要 Minecraft）。 */
class MaintenanceRulesTest {
    private static final String T = "watch-1";
    private static final long NOW = 1_000_000L;

    private static MaintenanceObservation.Builder present() {
        return MaintenanceObservation.builder(T, NOW, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).multiblock(false);
    }

    private static MaintenanceObservation.Builder multi() {
        return MaintenanceObservation.builder(T, NOW, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).multiblock(true);
    }

    private static MaintenanceObservation.Builder healthyMulti() {
        return multi().controllerSynced(true).controllerErrors(0).powerSwitchOn(true);
    }

    // ------------------------------------------------------------------
    //  在场 / 身份 / 未知
    // ------------------------------------------------------------------

    @Test
    void presentSingleBlockWithoutIssuesIsHealthy() {
        MaintenanceObservation o = present().build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.OK), issues);
        assertEquals(WatchState.HEALTHY, MaintenanceRules.classify(o, issues));
        assertTrue(MaintenanceRules.isConfirmedHealthy(o));
    }

    @Test
    void unknownObservationHasNoIssuesAndIsUnknown() {
        assertTrue(MaintenanceRules.evaluate(null).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(null, null));
        assertFalse(MaintenanceRules.isConfirmedHealthy(null));
    }

    @Test
    void nullPresenceIsUnknown() {
        MaintenanceObservation o = MaintenanceObservation.builder(T, NOW, null).identityMatches(true).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
    }

    @Test
    void unloadedChunkIsUnknownAndNeverHealthy() {
        MaintenanceObservation o = MaintenanceObservation.unloaded(T, NOW);
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.CHUNK_UNLOADED), issues);
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, issues));
        assertFalse(MaintenanceRules.isConfirmedHealthy(o));
    }

    @Test
    void missingBlockIsMissing() {
        MaintenanceObservation o = MaintenanceObservation.builder(T, NOW, MaintenanceObservation.Presence.MISSING)
                .identityMatches(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.BLOCK_GONE), issues);
        assertEquals(WatchState.MISSING, MaintenanceRules.classify(o, issues));
        assertFalse(MaintenanceRules.isConfirmedHealthy(o));
    }

    @Test
    void replacedBlockIsChanged() {
        MaintenanceObservation o = MaintenanceObservation.builder(T, NOW, MaintenanceObservation.Presence.REPLACED)
                .build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.BLOCK_REPLACED), issues);
        assertEquals(WatchState.CHANGED, MaintenanceRules.classify(o, issues));
    }

    @Test
    void presentWithDifferentIdentityIsChangedNotMissing() {
        MaintenanceObservation o = present().identityMatches(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.BLOCK_REPLACED), issues);
        assertEquals(WatchState.CHANGED, MaintenanceRules.classify(o, issues));
    }

    @Test
    void presentWithUnknownIdentityIsUnknown() {
        MaintenanceObservation o = present().identityMatches(null).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
    }

    @Test
    void unknownMultiblockFlagMeansUnknown() {
        MaintenanceObservation o = MaintenanceObservation.builder(T, NOW, MaintenanceObservation.Presence.PRESENT)
                .identityMatches(true).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
    }

    // ------------------------------------------------------------------
    //  控制器读数：null / 未同步 / 0 / 幂等
    // ------------------------------------------------------------------

    @Test
    void syncedZeroErrorsAndPowerOnIsHealthy() {
        MaintenanceObservation o = healthyMulti().build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.OK), issues);
        assertEquals(WatchState.HEALTHY, MaintenanceRules.classify(o, issues));
    }

    @Test
    void unsyncedMultiblockIsUnknownNotHealthy() {
        MaintenanceObservation o = multi().controllerSynced(false).controllerErrors(0).powerSwitchOn(true).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
        assertFalse(MaintenanceRules.isConfirmedHealthy(o));
    }

    @Test
    void nullControllerErrorsIsUnknown() {
        MaintenanceObservation o = multi().controllerSynced(true).powerSwitchOn(true).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
    }

    @Test
    void controllerErrorsWithoutSyncedFlagIsUnknown() {
        MaintenanceObservation o = multi().controllerErrors(0).powerSwitchOn(true).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
    }

    @Test
    void zeroErrorsButUnknownPowerSwitchIsUnknown() {
        MaintenanceObservation o = multi().controllerSynced(true).controllerErrors(0).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
        assertFalse(MaintenanceRules.isConfirmedHealthy(o));
    }

    @Test
    void noDeepProbeOnMultiblockIsUnknown() {
        MaintenanceObservation o = multi().build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, null));
    }

    // ------------------------------------------------------------------
    //  维护错误位
    // ------------------------------------------------------------------

    @Test
    void confirmedMaintenanceWithToolboxIsMaintenanceRequired() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.MAINTENANCE_REQUIRED), issues);
        assertEquals(WatchState.NEED_MAINTENANCE, MaintenanceRules.classify(o, issues));
        assertFalse(issues.contains(WatchIssue.OK));
    }

    @Test
    void allMaintenanceBitsAreCovered() {
        for (int errors = 1; errors <= 63; errors++) {
            MaintenanceObservation o = healthyMulti().controllerErrors(errors)
                    .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                    .ductTapeInInventory(true).build();
            List<WatchIssue> issues = MaintenanceRules.evaluate(o);
            assertTrue(issues.contains(WatchIssue.MAINTENANCE_REQUIRED), "errors=" + errors);
            assertFalse(issues.contains(WatchIssue.REPAIR_TOOL_MISSING), "errors=" + errors);
            assertFalse(issues.contains(WatchIssue.OK), "errors=" + errors);
        }
    }

    @Test
    void maintenanceRequiredWithoutInventoryToolReportsToolMissing() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(false).ductTapeInInventory(false)
                .toolboxInStorage(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertTrue(issues.contains(WatchIssue.MAINTENANCE_REQUIRED));
        assertTrue(issues.contains(WatchIssue.REPAIR_TOOL_MISSING),
                "仓储里有工具也算“身上没有”：动作层再去取，但问题仍要标出");
        assertEquals(WatchState.NEED_MAINTENANCE, MaintenanceRules.classify(o, issues));
    }

    @Test
    void toolboxOrTapeSatisfiesToolRequirement() {
        MaintenanceObservation toolbox = healthyMulti().controllerErrors(1)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(true).build();
        assertFalse(MaintenanceRules.evaluate(toolbox).contains(WatchIssue.REPAIR_TOOL_MISSING));

        MaintenanceObservation tape = healthyMulti().controllerErrors(1)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .ductTapeInInventory(true).build();
        assertFalse(MaintenanceRules.evaluate(tape).contains(WatchIssue.REPAIR_TOOL_MISSING));
    }

    @Test
    void maintenanceBitsWithoutConfirmationAreHatchMissingNotRepair() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1)
                .maintenanceConfirmed(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.MAINTENANCE_HATCH_MISSING), issues);
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
    }

    @Test
    void confirmationTrueButHatchMissingIsHatchMissing() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1)
                .maintenanceConfirmed(true).hatchPresent(false).hatchPermitted(true)
                .toolboxInInventory(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.MAINTENANCE_HATCH_MISSING), issues);
        assertFalse(issues.contains(WatchIssue.MAINTENANCE_REQUIRED));
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
    }

    @Test
    void confirmationTrueButHatchNotPermittedIsHatchMissing() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(false)
                .toolboxInInventory(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.MAINTENANCE_HATCH_MISSING), issues);
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
    }

    @Test
    void unconfirmedMaintenanceWithUnknownHatchIsUnknownNotOk() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertTrue(issues.isEmpty(), "未确认时不能给维修类问题码，也不能给 OK");
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, issues));
    }

    @Test
    void explicitMissingHatchBeforeConfirmationIsHatchMissing() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1).hatchPresent(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.MAINTENANCE_HATCH_MISSING), issues);
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
    }

    // ------------------------------------------------------------------
    //  结构 / 其它错误位
    // ------------------------------------------------------------------

    @Test
    void structureErrorDoesNotYieldMaintenanceRequired() {
        MaintenanceObservation o = healthyMulti().controllerErrors(64 | 1)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertTrue(issues.contains(WatchIssue.STRUCTURE_BROKEN));
        assertFalse(issues.contains(WatchIssue.MAINTENANCE_REQUIRED), "结构坏了不能走维护仓维修动作");
        assertFalse(issues.contains(WatchIssue.REPAIR_TOOL_MISSING));
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
    }

    @Test
    void structureErrorAloneIsStructureBroken() {
        MaintenanceObservation o = healthyMulti().controllerErrors(64).build();
        assertEquals(List.of(WatchIssue.STRUCTURE_BROKEN), MaintenanceRules.evaluate(o));
    }

    @Test
    void structureErrorSuppressesPowerSwitchDisabledNoise() {
        MaintenanceObservation o = healthyMulti().controllerErrors(64).powerSwitchOn(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.STRUCTURE_BROKEN), issues);
    }

    @Test
    void otherControllerErrorBitsAreReportedWithoutInterpretation() {
        for (int errors : new int[]{128, 256, 1024, 1 << 20}) {
            MaintenanceObservation o = healthyMulti().controllerErrors(errors).build();
            List<WatchIssue> issues = MaintenanceRules.evaluate(o);
            assertTrue(issues.contains(WatchIssue.CONTROLLER_ERROR_OTHER), "errors=" + errors);
            assertFalse(issues.contains(WatchIssue.MAINTENANCE_REQUIRED), "errors=" + errors);
            assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
        }
    }

    @Test
    void errorsWithBothMaintenanceAndExtraBitsStillMaintenance() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1 | 128)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertTrue(issues.contains(WatchIssue.MAINTENANCE_REQUIRED));
        assertFalse(issues.contains(WatchIssue.CONTROLLER_ERROR_OTHER));
    }

    // ------------------------------------------------------------------
    //  关机 / 电力 / 堵塞 / 权限 / 目录
    // ------------------------------------------------------------------

    @Test
    void powerSwitchOffIsWorkDisabled() {
        MaintenanceObservation o = healthyMulti().powerSwitchOn(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.WORK_DISABLED), issues);
        assertEquals(WatchState.DISABLED, MaintenanceRules.classify(o, issues));
        assertFalse(issues.contains(WatchIssue.OK));
    }

    @Test
    void underpoweredIsUnpoweredAndOnlyReported() {
        MaintenanceObservation o = present().underpowered(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertTrue(issues.contains(WatchIssue.UNDERPOWERED));
        assertFalse(issues.contains(WatchIssue.OK));
        assertEquals(WatchState.UNPOWERED, MaintenanceRules.classify(o, issues));
        assertEquals(WatchIssue.Severity.ATTENTION, WatchIssue.UNDERPOWERED.severity());
    }

    @Test
    void zeroStoredEuWithInputsIsPowerSuspected() {
        MaintenanceObservation o = present().storedEu(0L).euCapacity(1000L).hasInputs(true).active(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.POWER_SUSPECTED), issues);
        assertEquals(WatchState.UNPOWERED, MaintenanceRules.classify(o, issues));
        assertFalse(issues.contains(WatchIssue.OK));
        assertEquals(WatchIssue.Severity.ATTENTION, WatchIssue.POWER_SUSPECTED.severity());
    }

    @Test
    void zeroStoredEuWithoutInputsIsNotPowerSuspect() {
        MaintenanceObservation o = present().storedEu(0L).euCapacity(1000L).hasInputs(false).active(false).build();
        assertEquals(List.of(WatchIssue.OK), MaintenanceRules.evaluate(o));
    }

    @Test
    void activeMachineWithZeroStoredEuIsNotPowerSuspect() {
        MaintenanceObservation o = present().storedEu(0L).euCapacity(1000L).hasInputs(true).active(true).build();
        assertEquals(List.of(WatchIssue.OK), MaintenanceRules.evaluate(o));
    }

    @Test
    void storedEuWithoutCapacityIsNotPowerSuspect() {
        MaintenanceObservation o = present().storedEu(0L).hasInputs(true).active(false).build();
        assertEquals(List.of(WatchIssue.OK), MaintenanceRules.evaluate(o));
    }

    @Test
    void explicitPowerSuspectFlagIsReported() {
        MaintenanceObservation o = present().powerSuspect(true).build();
        assertEquals(List.of(WatchIssue.POWER_SUSPECTED), MaintenanceRules.evaluate(o));
    }

    @Test
    void underpoweredTakesPrecedenceOverPowerSuspect() {
        MaintenanceObservation o = present().underpowered(true).powerSuspect(true)
                .storedEu(0L).euCapacity(1000L).hasInputs(true).active(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertTrue(issues.contains(WatchIssue.UNDERPOWERED));
        assertFalse(issues.contains(WatchIssue.POWER_SUSPECTED));
    }

    @Test
    void outputBlockedIsBlocked() {
        MaintenanceObservation o = present().outputBlocked(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.OUTPUT_BLOCKED), issues);
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
    }

    @Test
    void stationNotPermittedIsBlocked() {
        MaintenanceObservation o = present().stationPermitted(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.STATION_NOT_PERMITTED), issues);
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
        assertFalse(issues.contains(WatchIssue.OK));
    }

    @Test
    void deviceUnsupportedIsBlocked() {
        MaintenanceObservation o = present().deviceSupported(false).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertEquals(List.of(WatchIssue.DEVICE_UNSUPPORTED), issues);
        assertEquals(WatchState.BLOCKED, MaintenanceRules.classify(o, issues));
    }

    // ------------------------------------------------------------------
    //  聚合优先级
    // ------------------------------------------------------------------

    @Test
    void statePrecedencePrefersMissingOverEverythingElse() {
        MaintenanceObservation o = MaintenanceObservation.builder(T, NOW, MaintenanceObservation.Presence.MISSING)
                .build();
        assertEquals(WatchState.MISSING, MaintenanceRules.classify(o, null));
    }

    @Test
    void maintenanceBeatsWorkDisabledAndUnderpowered() {
        MaintenanceObservation o = healthyMulti().controllerErrors(1).powerSwitchOn(false)
                .maintenanceConfirmed(true).hatchPresent(true).hatchPermitted(true)
                .toolboxInInventory(true).underpowered(true).build();
        List<WatchIssue> issues = MaintenanceRules.evaluate(o);
        assertTrue(issues.contains(WatchIssue.MAINTENANCE_REQUIRED));
        assertTrue(issues.contains(WatchIssue.WORK_DISABLED));
        assertTrue(issues.contains(WatchIssue.UNDERPOWERED));
        assertEquals(WatchState.NEED_MAINTENANCE, MaintenanceRules.classify(o, issues));
    }

    @Test
    void noIssuesAndUnconfirmedMeansUnknown() {
        MaintenanceObservation o = multi().controllerSynced(true).controllerErrors(0).build();
        assertTrue(MaintenanceRules.evaluate(o).isEmpty());
        assertEquals(WatchState.UNKNOWN, MaintenanceRules.classify(o, List.of()));
    }
}
