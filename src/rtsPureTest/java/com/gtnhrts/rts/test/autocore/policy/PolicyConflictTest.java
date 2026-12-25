package com.gtnhrts.rts.test.autocore.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyEvaluator.Action;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.PolicyVerdict;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PolicyConflictTest {

    @Test
    void dedicatedWhitelistAndAreaBlacklistYieldDenyAndRtsPol007WithBothIds() {
        PolicyRegion blacklist = PolicyPriorityTest.region("forbidden", RegionKind.AREA_LIST,
                TargetMask.STORAGE, ListMode.BLACKLIST, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyPriorityTest.rules(List.of(blacklist),
                List.of(new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.FULL)), List.of(), List.of()), 4L);
        PolicyVerdict verdict = PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.INSIDE, Action.FETCH);
        assertEquals(PolicyVerdict.Decision.DENY, verdict.decision());
        assertEquals(PolicyCodes.CONFLICT, verdict.code());
        assertEquals("conflict", verdict.reason());
        assertEquals(4L, verdict.policyRevision());
        assertFalse(verdict.allowed());
        assertEquals(java.util.Set.of("region:forbidden", "storage:chest:a@0"), verdict.conflictIds());
    }

    @Test
    void areaWhitelistAndDedicatedBlacklistAlsoConflictInsteadOfSilentlyPicking() {
        PolicyRegion whitelist = PolicyPriorityTest.region("open-area", RegionKind.AREA_LIST,
                TargetMask.STORAGE, ListMode.WHITELIST, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyPriorityTest.rules(List.of(whitelist),
                List.of(new StorageRule("chest:blocked", 0, ListMode.BLACKLIST, AccessMode.FULL)), List.of(), List.of()), 2L);
        PolicyVerdict verdict = PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:blocked",
                PolicyPriorityTest.INSIDE, Action.DEPOSIT);
        assertEquals(PolicyVerdict.Decision.DENY, verdict.decision());
        assertEquals(PolicyCodes.CONFLICT, verdict.code());
        assertEquals(2, verdict.conflictIds().size());
        assertTrue(verdict.conflictIds().contains("region:open-area"));
        assertTrue(verdict.conflictIds().contains("storage:chest:blocked@0"));
    }

    @Test
    void oneWayDirectionRestrictionIsStricterAndAWhitelistDirectionClashIs007() {
        PolicySnapshot depositOnly = PolicyPriorityTest.snapshot(PolicyPriorityTest.rules(List.of(),
                List.of(new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.DEPOSIT_ONLY)),
                List.of(), List.of()), 1L);
        assertTrue(PolicyPriorityTest.eval(depositOnly, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.INSIDE, Action.DEPOSIT).allowed());
        PolicyVerdict conflict = PolicyPriorityTest.eval(depositOnly, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.INSIDE, Action.FETCH);
        assertEquals(PolicyCodes.CONFLICT, conflict.code());
        assertEquals("rts.automation.policy.conflict", PolicyCodes.CONFLICT_MESSAGE_KEY);

        PolicySnapshot noneOnly = PolicyPriorityTest.snapshot(PolicyPriorityTest.rules(List.of(),
                List.of(new StorageRule("chest:a", 0, ListMode.NONE, AccessMode.FULL)),
                List.of(), List.of()), 1L);
        PolicyVerdict none = PolicyPriorityTest.eval(noneOnly, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.INSIDE, Action.FETCH);
        assertEquals(PolicyCodes.DENIED_BY_SCOPE, none.code());
        assertEquals("listNone", none.reason());
    }

    @Test
    void pureBlacklistWinsWithoutConflictAndNoGrantsAreReported() {
        PolicySnapshot blackEnabled = PolicyPriorityTest.snapshot(PolicyPriorityTest.rules(List.of(),
                List.of(new StorageRule("chest:a", 0, ListMode.BLACKLIST, AccessMode.FULL),
                        new StorageRule("chest:b", 0, ListMode.WHITELIST, AccessMode.FETCH_ONLY)),
                List.of(), List.of()), 1L);
        PolicyVerdict denied = PolicyPriorityTest.eval(blackEnabled, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.INSIDE, Action.FETCH);
        assertEquals("blacklisted", denied.reason());
        assertEquals(PolicyCodes.DENIED_BY_SCOPE, denied.code());
        assertTrue(denied.conflictIds().isEmpty());
        assertTrue(PolicyPriorityTest.eval(blackEnabled, TargetMask.STORAGE, "chest:b",
                PolicyPriorityTest.INSIDE, Action.FETCH).allowed());
        PolicyVerdict clash = PolicyPriorityTest.eval(blackEnabled, TargetMask.STORAGE, "chest:b",
                PolicyPriorityTest.INSIDE, Action.DEPOSIT);
        assertEquals(PolicyCodes.CONFLICT, clash.code(),
                "FETCH_ONLY still grants whitelist membership but conflicts with the deposit direction");
    }
}
