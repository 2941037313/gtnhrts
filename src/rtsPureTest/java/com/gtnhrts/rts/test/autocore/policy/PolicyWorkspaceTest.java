package com.gtnhrts.rts.test.autocore.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.autocore.policy.PolicyBox;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyEvaluator.Action;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.PolicyVerdict;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PolicyWorkspaceTest {

    @Test
    void noWorkspaceImposesNoScopeRestriction() {
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyRules.empty(), 1L);
        assertTrue(PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.OUTSIDE, Action.FETCH).allowed());
        assertTrue(PolicyPriorityTest.eval(snapshot, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.OUTSIDE, Action.CONFIGURE).allowed());
    }

    @Test
    void anyEnabledApplicableWorkspaceRequiresTargetToLieInsideAtLeastOne() {
        PolicyRegion workspace = PolicyPriorityTest.region("base", RegionKind.WORKSPACE, TargetMask.BOTH,
                com.gtnhrts.rts.autocore.policy.ListMode.NONE, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyRules.of(List.of(workspace),
                List.of(), List.of(), List.of()), 2L);
        assertTrue(PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.INSIDE, Action.FETCH).allowed());
        PolicyVerdict miss = PolicyPriorityTest.eval(snapshot, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.OUTSIDE, Action.CONFIGURE);
        assertEquals(PolicyVerdict.Decision.DENY, miss.decision());
        assertEquals(PolicyCodes.DENIED_BY_SCOPE, miss.code());
        assertEquals("workspaceMiss", miss.reason());
        assertFalse(miss.allowed());
    }

    @Test
    void overlappingWorkspacesActAsUnionWithoutDoubleCounting() {
        PolicyRegion first = new PolicyRegion("west", RegionKind.WORKSPACE, 0,
                PolicyPriorityTest.box(-10, 60, -10, 5, 80, 10), TargetMask.STORAGE,
                com.gtnhrts.rts.autocore.policy.ListMode.NONE, true);
        PolicyRegion second = new PolicyRegion("east", RegionKind.WORKSPACE, 0,
                PolicyPriorityTest.box(0, 60, 0, 30, 80, 30), TargetMask.STORAGE,
                com.gtnhrts.rts.autocore.policy.ListMode.NONE, true);
        PolicyRules rules = PolicyRules.of(List.of(first, second), List.of(), List.of(), List.of());
        PolicySnapshot snapshot = new PolicySnapshot(rules, 1L, false, 10L);
        for (GridPos pos : List.of(new GridPos(-5, 64, 0), new GridPos(4, 64, 4), new GridPos(20, 64, 20))) {
            assertTrue(PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:a", pos, Action.DEPOSIT).allowed(),
                    pos.toString());
        }
        PolicyVerdict outside = PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:a",
                new GridPos(40, 64, 40), Action.DEPOSIT);
        assertEquals("workspaceMiss", outside.reason());
        assertTrue(outside.conflictIds().isEmpty());
    }

    @Test
    void disabledAndOtherDimensionOrMaskWorkspacesDoNotRestrictTarget() {
        PolicyRegion disabled = new PolicyRegion("off", RegionKind.WORKSPACE, 0,
                PolicyPriorityTest.box(), TargetMask.BOTH, com.gtnhrts.rts.autocore.policy.ListMode.NONE, false);
        PolicyRegion storageOnly = PolicyPriorityTest.region("storage", RegionKind.WORKSPACE, TargetMask.STORAGE,
                com.gtnhrts.rts.autocore.policy.ListMode.NONE, true);
        PolicyRegion nether = new PolicyRegion("nether", RegionKind.WORKSPACE, -1,
                PolicyPriorityTest.box(), TargetMask.BOTH, com.gtnhrts.rts.autocore.policy.ListMode.NONE, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyRules.of(
                List.of(disabled, storageOnly, nether), List.of(), List.of(), List.of()), 1L);
        PolicySnapshot onlyDisabled = PolicyPriorityTest.snapshot(PolicyRules.of(List.of(disabled),
                List.of(), List.of(), List.of()), 1L);
        assertTrue(PolicyPriorityTest.eval(onlyDisabled, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.OUTSIDE, Action.FETCH).allowed(), "disabled workspace ignored");
        // storageOnly restricts STORAGE at dimension 0.
        assertEquals("workspaceMiss", PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.OUTSIDE, Action.FETCH).reason());
        // It does not restrict MACHINE; nether workspace is isolated to dimension -1.
        assertTrue(PolicyPriorityTest.eval(snapshot, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.OUTSIDE, Action.CONFIGURE).allowed());
    }

    @Test
    void workspaceIsScopeOnlyAndNeverBecomesProtectionOrSharedServerData() {
        PolicyRegion workspace = PolicyPriorityTest.region("workspace", RegionKind.WORKSPACE, TargetMask.BOTH,
                com.gtnhrts.rts.autocore.policy.ListMode.NONE, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyRules.of(List.of(workspace),
                List.of(), List.of(), List.of()), 1L);
        PolicyVerdict inside = PolicyPriorityTest.eval(snapshot, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.INSIDE, Action.PLACE);
        assertTrue(inside.allowed(), "workspace grants no protection by itself");
        PolicyRegion local = PolicyPriorityTest.region("local-dim0", RegionKind.WORKSPACE, TargetMask.BOTH,
                com.gtnhrts.rts.autocore.policy.ListMode.NONE, true);
        // PolicyRegion rejects upper-case ids, so shared/team style identifiers cannot silently enter.
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new PolicyRegion("Team:Alpha", RegionKind.WORKSPACE, 0,
                        PolicyPriorityTest.box(), TargetMask.BOTH,
                        com.gtnhrts.rts.autocore.policy.ListMode.NONE, true));
        assertEquals("local-dim0", local.id());
    }
}
