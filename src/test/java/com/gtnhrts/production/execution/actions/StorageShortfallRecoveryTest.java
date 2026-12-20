package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.execution.TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall;
import static com.gtnhrts.production.execution.actions.StorageFetchAction.ZeroProgressExhaustionPolicy.shouldRecheckEmptyChest;
import static org.junit.jupiter.api.Assertions.*;

class StorageShortfallRecoveryTest {
    @Test
    void barrelDoesNotPullAFullStackIntoInsufficientSpaceOrPastTheRequest() {
        assertTrue(StorageFetchAction.takeBarrelStack(64, 64, 200, 64));
        assertTrue(StorageFetchAction.takeBarrelStack(9, 9, 9, 64));
        assertFalse(StorageFetchAction.takeBarrelStack(63, 64, 200, 64));
        assertFalse(StorageFetchAction.takeBarrelStack(64, 63, 200, 64));
        assertFalse(StorageFetchAction.takeBarrelStack(64, 64, 0, 64));
    }

    @Test
    void contradictoryEmptyWindowIsRecheckedOnceBeforeChangingStock() {
        assertTrue(shouldRecheckEmptyChest(0, false, false, false, true));
        assertFalse(shouldRecheckEmptyChest(0, false, false, true, true));
        assertFalse(shouldRecheckEmptyChest(0, true, false, false, true));
        assertFalse(shouldRecheckEmptyChest(0, false, true, false, true));
        assertFalse(shouldRecheckEmptyChest(0, false, false, false, false));
        assertFalse(shouldRecheckEmptyChest(2, false, false, false, true));
    }

    @Test
    void firstStageNeedsFreshEvidenceOnEveryRetry() {
        assertTrue(shouldReplanInputStall(true, false, 0, true));
        assertFalse(shouldReplanInputStall(true, false, 1, false));
        assertTrue(shouldReplanInputStall(true, false, 1, true));
        assertFalse(shouldReplanInputStall(true, false, 0, false));
        assertFalse(shouldReplanInputStall(false, false, 0, true));
        assertTrue(shouldReplanInputStall(true, true, 1, true));
        assertFalse(shouldReplanInputStall(true, true, 12, true));
    }
}
