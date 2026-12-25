package com.gtnhrts.rts.test.autocore.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyEvaluator.Action;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.PolicyVerdict;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PolicyPassiveProtectionTest {

    @Test
    void passiveProtectionDeniesPlaceBreakConfigureInsideAndAllowsOutside() {
        PolicyRegion passive = PolicyPriorityTest.region("passive-home", RegionKind.PASSIVE_PROTECTION,
                TargetMask.BOTH, ListMode.NONE, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyRules.of(List.of(passive),
                List.of(), List.of(), List.of()), 5L);
        for (Action action : List.of(Action.PLACE, Action.BREAK, Action.CONFIGURE)) {
            PolicyVerdict inside = PolicyPriorityTest.eval(snapshot, TargetMask.MACHINE, "unknown",
                    PolicyPriorityTest.INSIDE, action);
            assertEquals(PolicyVerdict.Decision.DENY, inside.decision());
            assertEquals("passiveProtected", inside.reason());
            assertEquals(PolicyCodes.DENIED_BY_SCOPE, inside.code());
            assertEquals(5L, inside.policyRevision());
            assertFalse(inside.allowed());
        }
        assertTrue(PolicyPriorityTest.eval(snapshot, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.OUTSIDE, Action.PLACE).allowed());
    }

    @Test
    void passiveLineHasSameNeverAllowSemanticsAndDisabledIsIgnored() {
        PolicyRegion line = new PolicyRegion("line-one", RegionKind.PASSIVE_LINE, 0,
                PolicyPriorityTest.box(), TargetMask.MACHINE, ListMode.NONE, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyRules.of(List.of(line),
                List.of(), List.of(), List.of()), 2L);
        PolicyVerdict hit = PolicyPriorityTest.eval(snapshot, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.INSIDE, Action.CONFIGURE);
        assertEquals("passiveProtected", hit.reason());
        assertEquals(PolicyVerdict.Decision.DENY, hit.decision());
        PolicyRegion off = new PolicyRegion("line-off", RegionKind.PASSIVE_LINE, 0,
                PolicyPriorityTest.box(), TargetMask.BOTH, ListMode.NONE, false);
        PolicySnapshot disabled = PolicyPriorityTest.snapshot(PolicyRules.of(List.of(off),
                List.of(), List.of(), List.of()), 2L);
        assertTrue(PolicyPriorityTest.eval(disabled, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.INSIDE, Action.PLACE).allowed());
    }

    @Test
    void whitelistsAndWorkspaceCannotReleasePassiveRegion() {
        PolicyRegion workspace = PolicyPriorityTest.region("ws", RegionKind.WORKSPACE, TargetMask.BOTH,
                ListMode.NONE, true);
        PolicyRegion whitelist = PolicyPriorityTest.region("allow-all-contained", RegionKind.AREA_LIST,
                TargetMask.BOTH, ListMode.WHITELIST, true);
        PolicyRegion passive = PolicyPriorityTest.region("passive", RegionKind.PASSIVE_PROTECTION,
                TargetMask.BOTH, ListMode.NONE, true);
        PolicySnapshot snapshot = PolicyPriorityTest.snapshot(PolicyRules.of(
                List.of(workspace, whitelist, passive),
                List.of(new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.FULL)),
                List.of(), List.of()), 8L);
        PolicyVerdict verdict = PolicyPriorityTest.eval(snapshot, TargetMask.STORAGE, "chest:a",
                PolicyPriorityTest.INSIDE, Action.FETCH);
        assertEquals("passiveProtected", verdict.reason());
        assertFalse(verdict.allowed());
    }

    @Test
    void staleOrUnknownProtectionQueryFailsClosed() {
        PolicySnapshot empty = PolicyPriorityTest.snapshot(PolicyRules.empty(), 3L);
        PolicyVerdict stale = PolicyPriorityTest.eval(empty, 0, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.INSIDE, Action.PLACE, 2L, true, true);
        assertEquals(PolicyVerdict.Decision.UNKNOWN, stale.decision());
        assertEquals(PolicyCodes.UNKNOWN, stale.code());
        PolicyVerdict unloaded = PolicyPriorityTest.eval(empty, 0, TargetMask.MACHINE, "furnace:a",
                PolicyPriorityTest.INSIDE, Action.PLACE, 3L, false, true);
        assertEquals(PolicyVerdict.Decision.UNKNOWN, unloaded.decision());
        assertFalse(unloaded.allowed());
        // Out-of-range positions are never guessed into a protection region.
        PolicyRegion passive = PolicyPriorityTest.region("passive", RegionKind.PASSIVE_PROTECTION,
                TargetMask.BOTH, ListMode.NONE, true);
        PolicySnapshot guarded = PolicyPriorityTest.snapshot(PolicyRules.of(List.of(passive),
                List.of(), List.of(), List.of()), 3L);
        assertTrue(PolicyPriorityTest.eval(guarded, TargetMask.MACHINE, "furnace:a",
                new GridPos(1000, 64, 1000), Action.PLACE).allowed());
    }
}
