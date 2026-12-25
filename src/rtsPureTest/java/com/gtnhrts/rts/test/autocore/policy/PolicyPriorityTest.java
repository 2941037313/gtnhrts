package com.gtnhrts.rts.test.autocore.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.autocore.policy.AccessMode;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.MachineRule;
import com.gtnhrts.rts.autocore.policy.PolicyBox;
import com.gtnhrts.rts.autocore.policy.PolicyCodes;
import com.gtnhrts.rts.autocore.policy.PolicyEvaluator;
import com.gtnhrts.rts.autocore.policy.PolicyEvaluator.Action;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.PolicySettings;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.PolicyVerdict;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.StorageRule;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PolicyPriorityTest {
    static final GridPos INSIDE = new GridPos(8, 64, 8);
    static final GridPos OUTSIDE = new GridPos(90, 64, 90);

    static PolicyBox box(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new PolicyBox(x1, y1, z1, x2, y2, z2);
    }

    static PolicyBox box() {
        return box(0, 60, 0, 16, 80, 16);
    }

    static PolicyRegion region(String id, RegionKind kind, TargetMask mask, ListMode mode, boolean enabled) {
        return new PolicyRegion(id, kind, 0, box(), mask, mode, enabled);
    }

    static PolicyRules rules(List<PolicyRegion> regions, List<StorageRule> storage,
            List<MachineRule> machines, List<PolicySettings> settings) {
        return new PolicyRules(regions, storage, machines, settings);
    }

    static PolicySnapshot snapshot(PolicyRules rules, long revision) {
        return new PolicySnapshot(rules, revision, false, 100L);
    }

    static PolicyVerdict eval(PolicySnapshot snapshot, TargetMask kind, String key, GridPos pos, Action action) {
        return eval(snapshot, 0, kind, key, pos, action, snapshot == null ? 0L : snapshot.revision(), true, true);
    }

    static PolicyVerdict eval(PolicySnapshot snapshot, int dimension, TargetMask kind, String key, GridPos pos,
            Action action, long revision, boolean loaded, boolean known) {
        return new PolicyEvaluator().evaluate(snapshot, dimension, kind, key, pos, action, revision, loaded, known);
    }

    @Test
    void defaultWithoutRulesAllowsLocalFetchAndDeposit() {
        PolicySnapshot snap = snapshot(PolicyRules.empty(), 4L);
        PolicyVerdict fetch = eval(snap, TargetMask.STORAGE, "chest:a", INSIDE, Action.FETCH);
        assertTrue(fetch.allowed());
        assertEquals(PolicyVerdict.Decision.ALLOW, fetch.decision());
        assertEquals("defaultUnrestricted", fetch.reason());
        assertEquals(4L, fetch.policyRevision());
        assertTrue(fetch.code().isEmpty());
        assertTrue(eval(snap, TargetMask.MACHINE, "furnace:a", INSIDE, Action.CONFIGURE).allowed());
    }

    @Test
    void whitelistModeMissDeniesButMatchingDedicatedRuleAllows() {
        StorageRule allowed = new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.FULL);
        StorageRule other = new StorageRule("chest:b", 0, ListMode.WHITELIST, AccessMode.FETCH_ONLY);
        PolicySnapshot snap = snapshot(rules(List.of(), List.of(allowed, other), List.of(), List.of()), 2L);
        assertTrue(eval(snap, TargetMask.STORAGE, "chest:a", INSIDE, Action.FETCH).allowed());
        PolicyVerdict miss = eval(snap, TargetMask.MACHINE, "furnace:a", INSIDE, Action.CONFIGURE);
        assertEquals(PolicyVerdict.Decision.ALLOW, miss.decision(),
                "machine class has no whitelist rules; storage whitelist does not restrict machines");
        PolicyVerdict storageMiss = eval(snap, TargetMask.STORAGE, "chest:unlisted", INSIDE, Action.FETCH);
        assertEquals(PolicyVerdict.Decision.DENY, storageMiss.decision());
        assertEquals(PolicyCodes.DENIED_BY_SCOPE, storageMiss.code());
        assertEquals("whitelistMiss", storageMiss.reason());
    }

    @Test
    void targetDedicatedRuleTakesPrecedenceOverAreaListWhenNotConflicting() {
        PolicyRegion areaBlacklist = region("blocked-area", RegionKind.AREA_LIST, TargetMask.BOTH,
                ListMode.BLACKLIST, true);
        PolicySnapshot snap = snapshot(rules(List.of(areaBlacklist),
                List.of(new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.FULL)), List.of(), List.of()), 1L);
        // A restriction still wins; a pure dedicated allow without area grant is tested separately.
        PolicyVerdict conflict = eval(snap, TargetMask.STORAGE, "chest:a", INSIDE, Action.FETCH);
        assertEquals(PolicyVerdict.Decision.DENY, conflict.decision());
        assertEquals(PolicyCodes.CONFLICT, conflict.code());

        PolicyRegion areaWhitelist = region("allowed-area", RegionKind.AREA_LIST, TargetMask.BOTH,
                ListMode.WHITELIST, true);
        PolicySnapshot onlyArea = snapshot(rules(List.of(areaWhitelist), List.of(), List.of(), List.of()), 1L);
        assertTrue(eval(onlyArea, TargetMask.STORAGE, "chest:any", INSIDE, Action.DEPOSIT).allowed());
        PolicyVerdict outsideArea = eval(onlyArea, TargetMask.STORAGE, "chest:any", OUTSIDE, Action.DEPOSIT);
        assertEquals("whitelistMiss", outsideArea.reason());
    }

    @Test
    void passiveProtectionAndLineNeverUnlockedByWorkspaceOrWhitelist() {
        PolicyRegion workspace = region("ws", RegionKind.WORKSPACE, TargetMask.BOTH, ListMode.NONE, true);
        PolicyRegion areaWhitelist = region("allowed", RegionKind.AREA_LIST, TargetMask.BOTH, ListMode.WHITELIST, true);
        PolicyRegion passive = region("home-safe", RegionKind.PASSIVE_PROTECTION, TargetMask.BOTH,
                ListMode.NONE, true);
        PolicyRegion line = new PolicyRegion("line-a", RegionKind.PASSIVE_LINE, 0, box(), TargetMask.MACHINE,
                ListMode.NONE, true);
        PolicySnapshot snap = snapshot(rules(List.of(workspace, areaWhitelist, passive, line),
                List.of(new StorageRule("chest:a", 0, ListMode.WHITELIST, AccessMode.FULL)), List.of(), List.of()), 3L);
        for (Action action : List.of(Action.PLACE, Action.BREAK, Action.CONFIGURE)) {
            PolicyVerdict denied = eval(snap, TargetMask.MACHINE, "furnace:a", INSIDE, action);
            assertEquals(PolicyVerdict.Decision.DENY, denied.decision());
            assertEquals("passiveProtected", denied.reason());
            assertFalse(denied.allowed());
        }
        PolicyVerdict outside = eval(snap, TargetMask.MACHINE, "furnace:a", OUTSIDE, Action.PLACE);
        assertEquals("workspaceMiss", outside.reason(), "passive misses outside, workspace still restricts");
    }

    @Test
    void staleUnknownAndUnloadedInputsYieldRtsPol008NeverDefaultAllow() {
        PolicySnapshot snap = snapshot(PolicyRules.empty(), 7L);
        for (PolicyVerdict verdict : List.of(
                eval(snap, 0, TargetMask.STORAGE, "chest:a", INSIDE, Action.FETCH, 6L, true, true),
                eval(snap, 0, TargetMask.STORAGE, "chest:a", INSIDE, Action.FETCH, 7L, false, true),
                eval(snap, 0, TargetMask.STORAGE, "chest:a", INSIDE, Action.FETCH, 7L, true, false),
                eval(snap, TargetMask.STORAGE, " ", INSIDE, Action.FETCH),
                eval(snap, TargetMask.BOTH, "chest:a", INSIDE, Action.FETCH),
                eval(snap, TargetMask.STORAGE, "chest:a", null, Action.FETCH),
                eval(snap, TargetMask.STORAGE, "chest:a", INSIDE, null),
                eval(null, TargetMask.STORAGE, "chest:a", INSIDE, Action.FETCH))) {
            assertEquals(PolicyVerdict.Decision.UNKNOWN, verdict.decision());
            assertEquals(PolicyCodes.UNKNOWN, verdict.code());
            assertFalse(verdict.allowed());
        }
        assertEquals("staleRevision", eval(snap, 0, TargetMask.STORAGE, "chest:a", INSIDE,
                Action.FETCH, 6L, true, true).reason());
        assertEquals(99L, eval(snapshot(PolicyRules.empty(), 99L), 0, TargetMask.STORAGE, "chest:a",
                OUTSIDE, Action.FETCH, 1L, true, true).policyRevision());
    }

    @Test
    void ae2WirelessRequiresExplicitSwitchAndWhitelistWhileLpDefaultsOff() {
        PolicyRules defaults = PolicyRules.empty();
        PolicySnapshot defaultSnap = snapshot(defaults, 1L);
        PolicyVerdict ae2Default = eval(defaultSnap, TargetMask.STORAGE, "ae2.wireless.terminal", INSIDE, Action.FETCH);
        assertEquals("ae2WirelessDisabled", ae2Default.reason());
        PolicyVerdict lpDefault = eval(defaultSnap, TargetMask.STORAGE, "lp.request_table", INSIDE, Action.FETCH);
        assertEquals("lpRequestTableDisabled", lpDefault.reason());
        assertEquals(PolicyCodes.DENIED_BY_SCOPE, lpDefault.code());

        PolicySettings on = new PolicySettings(0, true, false, "LINKED");
        PolicySnapshot onNoWhitelist = snapshot(rules(List.of(), List.of(), List.of(), List.of(on)), 1L);
        assertEquals("whitelistRequired",
                eval(onNoWhitelist, TargetMask.STORAGE, "ae2.wireless.terminal", INSIDE, Action.FETCH).reason());
        PolicyRules whitelisted = rules(List.of(),
                List.of(new StorageRule("ae2.wireless.terminal", 0, ListMode.WHITELIST, AccessMode.FULL)),
                List.of(), List.of(on));
        assertTrue(eval(snapshot(whitelisted, 1L), TargetMask.STORAGE, "ae2.wireless.terminal", INSIDE, Action.FETCH).allowed());
        PolicyRules areaWhitelist = rules(List.of(region("allowed", RegionKind.AREA_LIST, TargetMask.STORAGE,
                ListMode.WHITELIST, true)), List.of(), List.of(), List.of(on));
        assertTrue(eval(snapshot(areaWhitelist, 1L), TargetMask.STORAGE, "ae2.wireless.terminal", INSIDE, Action.FETCH).allowed());
        PolicySettings lpOn = new PolicySettings(0, false, true, "LINKED");
        assertTrue(eval(snapshot(rules(List.of(), List.of(), List.of(), List.of(lpOn)), 1L),
                TargetMask.STORAGE, "lp.request_table", INSIDE, Action.FETCH).allowed());
        assertTrue(eval(snapshot(whitelisted, 1L), TargetMask.STORAGE, "ae2.wireless.terminal",
                OUTSIDE, Action.FETCH).allowed(), "dedicated whitelist applies regardless of area position");
        assertEquals("whitelistMiss", eval(snapshot(areaWhitelist, 1L), TargetMask.STORAGE,
                "ae2.wireless.terminal", OUTSIDE, Action.FETCH).reason());
    }

    @Test
    void machineWhitelistAndRuleUpdateTakeEffectAtNewRevisionImmediately() {
        PolicyRules oldRules = rules(List.of(), List.of(), List.of(new MachineRule("furnace:a", 0, ListMode.WHITELIST)),
                List.of());
        PolicySnapshot old = snapshot(oldRules, 2L);
        assertTrue(eval(old, TargetMask.MACHINE, "furnace:a", INSIDE, Action.CONFIGURE).allowed());
        PolicyRules replacement = rules(List.of(), List.of(),
                List.of(new MachineRule("furnace:a", 0, ListMode.BLACKLIST)), List.of());
        PolicySnapshot newer = snapshot(replacement, 3L);
        assertTrue(eval(old, TargetMask.MACHINE, "furnace:a", INSIDE, Action.CONFIGURE).allowed(), "old immutable snapshot unchanged");
        assertEquals("blacklisted", eval(newer, TargetMask.MACHINE, "furnace:a", INSIDE, Action.CONFIGURE).reason());
        assertEquals("staleRevision", eval(newer, 0, TargetMask.MACHINE, "furnace:a", INSIDE,
                Action.CONFIGURE, 2L, true, true).reason());
    }
}
