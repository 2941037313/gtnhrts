package com.gtnhrts.rts.automation.storage.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.autocore.policy.ListMode;
import com.gtnhrts.rts.autocore.policy.PolicyBox;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicyRules;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import com.gtnhrts.rts.autocore.policy.TargetMask;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PassiveProtectionPolicyTest {
    private static final GridPos INSIDE = new GridPos(4, 64, 4);
    private static final GridPos OUTSIDE = new GridPos(40, 64, 40);

    private static PassiveProtectionPolicy loaded(PolicyRules rules) {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(10L);
        if (!rules.equals(PolicyRules.empty())) {
            PolicyRepository.SaveOutcome saved = rig.repository.save(rules, 1L, 11L);
            if (!saved.accepted()) throw new AssertionError(saved.code());
        }
        return new PassiveProtectionPolicy(rig.repository, "world-policy-tests", 0);
    }

    private static PolicyRules regions(PolicyRegion... regions) {
        return new PolicyRules(List.of(regions), List.of(), List.of(), List.of());
    }

    private static PolicyRegion passive(String id, RegionKind kind, boolean enabled) {
        return new PolicyRegion(id, kind, 0, new PolicyBox(0, 60, 0, 8, 80, 8), TargetMask.BOTH,
                ListMode.NONE, enabled);
    }

    @Test
    void missingPolicyDefaultsToNoRestrictionAndOutsideRegionAllows() {
        PassiveProtectionPolicy policy = loaded(PolicyRules.empty());
        ProtectionVerdict empty = policy.check(INSIDE, "PLACE", 1L);
        assertEquals(ProtectionDecision.ALLOW, empty.decision());
        assertEquals(ProtectionSource.PASSIVE, empty.source());
        ProtectionVerdict later = policy.check(INSIDE, "place", 1L);
        assertEquals(empty, later, "read-only idempotent check");
        assertEquals("world-policy-tests", policy.worldScope());
        assertEquals(0, policy.dimension());
    }

    @Test
    void passiveAndPassiveLineRegionsDenyKnownActionsWithPassiveSources() {
        PassiveProtectionPolicy policy = loaded(regions(
                passive("passive", RegionKind.PASSIVE_PROTECTION, true)));
        for (String action : List.of("PLACE", "BREAK", "CONFIGURE", "place")) {
            ProtectionVerdict denied = policy.check(INSIDE, action, 2L);
            assertEquals(ProtectionDecision.DENY, denied.decision());
            assertEquals(ProtectionSource.PASSIVE, denied.source(), "first matching region determines source");
            assertEquals("passiveProtected", denied.reason());
        }
        ProtectionVerdict outside = policy.check(OUTSIDE, "PLACE", 2L);
        assertEquals(ProtectionDecision.ALLOW, outside.decision());
        assertEquals(ProtectionSource.PASSIVE, outside.source());
        assertEquals("outsidePassive", outside.reason());
    }

    @Test
    void passiveLineCoordinatesReportLineSourceAndOtherDimensionIsIsolated() {
        PassiveProtectionPolicy policy = loaded(regions(passive("line", RegionKind.PASSIVE_LINE, true)));
        ProtectionVerdict hit = policy.check(INSIDE, "CONFIGURE", 2L);
        assertEquals(ProtectionDecision.DENY, hit.decision());
        assertEquals(ProtectionSource.PASSIVE_LINE, hit.source());
        // Correctly share one repository while selecting another dimension.
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(10L);
        rig.repository.save(regions(passive("line", RegionKind.PASSIVE_LINE, true)), 1L, 11L);
        PassiveProtectionPolicy otherDimension = new PassiveProtectionPolicy(rig.repository, "world-policy-tests", -1);
        assertEquals(ProtectionDecision.ALLOW, otherDimension.check(INSIDE, "PLACE", 2L).decision());
        assertEquals(2L, rig.repository.snapshot().orElseThrow().revision());
    }

    @Test
    void unknownActionBadPositionStaleRevisionAndReadOnlyPolicyFailClosedUnknown() {
        PassiveProtectionPolicy policy = loaded(regions(passive("passive", RegionKind.PASSIVE_PROTECTION, true)));
        for (ProtectionVerdict verdict : List.of(
                policy.check(INSIDE, "", 2L), policy.check(INSIDE, null, 2L),
                policy.check(INSIDE, "USE_ITEM", 2L), policy.check(null, "PLACE", 2L),
                policy.check(INSIDE, "PLACE", 1L), policy.check(INSIDE, "PLACE", -1L))) {
            assertEquals(ProtectionDecision.UNKNOWN, verdict.decision());
            assertEquals(ProtectionSource.PASSIVE, verdict.source());
        }
        assertEquals("unknownAction", policy.check(OUTSIDE, "DROP", 2L).reason());
        assertEquals("staleRevision", policy.check(OUTSIDE, "PLACE", 1L).reason());

        PolicyStoreQuarantineTest.Rig corrupt = PolicyStoreQuarantineTest.rig();
        corrupt.mainHandle.loadFailure = new com.gtnhrts.rts.api.data.DataStoreException(
                "RTS-DATA-002", "corrupt");
        corrupt.repository.load(1L);
        PassiveProtectionPolicy readOnly = new PassiveProtectionPolicy(corrupt.repository, "world", 0);
        assertEquals(ProtectionDecision.UNKNOWN, readOnly.check(OUTSIDE, "PLACE", 1L).decision());
        assertEquals("policyUnavailable", readOnly.check(OUTSIDE, "PLACE", 1L).reason());
    }

    @Test
    void disablingRegionOnNewRevisionRemovesHitButOldRevisionIsRejected() {
        PolicyStoreQuarantineTest.Rig rig = PolicyStoreQuarantineTest.rig();
        rig.repository.load(1L);
        PolicyRules active = regions(passive("toggle", RegionKind.PASSIVE_PROTECTION, true));
        if (!rig.repository.save(active, 1L, 2L).accepted()) throw new AssertionError();
        PassiveProtectionPolicy policy = new PassiveProtectionPolicy(rig.repository, "world", 0);
        assertEquals(ProtectionDecision.DENY, policy.check(INSIDE, "BREAK", 2L).decision());
        PolicyRules disabled = regions(passive("toggle", RegionKind.PASSIVE_PROTECTION, false));
        if (!rig.repository.save(disabled, 2L, 3L).accepted()) throw new AssertionError();
        assertEquals(ProtectionDecision.ALLOW, policy.check(INSIDE, "BREAK", 3L).decision());
        assertEquals(ProtectionDecision.UNKNOWN, policy.check(INSIDE, "BREAK", 2L).decision());
    }
}
