package com.gtnhrts.rts.test.autocore.production.collect;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.OutputDisposition;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.TailingsDisposition;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.collect.TailingsDecision;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P067 pure tailings/catalyst disposition decisions; no world action or dropped residual. */
final class TailingsResolutionTest {
    private static OutputPolicy policy(TailingsDisposition tailings) {
        return new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_OBSERVED, tailings, true, 8, 10);
    }

    @Test
    void noObservedTailingsOrCatalystsNeedsNoActionAndIsResolved() {
        for (TailingsDisposition disposition : TailingsDisposition.values()) {
            TailingsDecision.Plan plan = TailingsDecision.plan(Map.of(), Map.of(), policy(disposition), Set.of());
            assertTrue(plan.resolved());
            assertTrue(plan.items().isEmpty());
            assertTrue(plan.actions().isEmpty());
            assertEquals("", plan.blockerCode());
        }
        Map<String, Integer> zeros = new LinkedHashMap<>();
        zeros.put("slag", 0);
        TailingsDecision.Plan zero = TailingsDecision.plan(zeros, Map.of("dust", 0),
                policy(TailingsDisposition.RETURN_TO_SOURCE), Set.of());
        assertTrue(zero.resolved());
        assertTrue(zero.items().isEmpty());
    }

    @Test
    void returnAndStoreDispositionsCreateExplicitActionsForEachTailingsKey() {
        Map<String, Integer> tailings = new LinkedHashMap<>();
        tailings.put("slag", 3);
        tailings.put("ash", 1500);
        TailingsDecision.Plan returned = TailingsDecision.plan(tailings, Map.of(),
                policy(TailingsDisposition.RETURN_TO_SOURCE), Set.of());
        assertFalse(returned.resolved());
        assertEquals(ReleaseGate.TAILINGS_UNRESOLVED, returned.blockerCode());
        assertEquals(2, returned.actions().size());
        assertEquals("ash", returned.items().get(0).key());
        assertEquals(1500, returned.items().get(0).amount());
        assertEquals(TailingsDecision.Action.RETURN_TO_SOURCE, returned.items().get(0).action());
        assertEquals("slag", returned.items().get(1).key());
        assertEquals(3, returned.items().get(1).amount());
        assertTrue(returned.items().stream().allMatch(i -> i.blockerCode().isEmpty()));

        TailingsDecision.Plan stored = TailingsDecision.plan(tailings, Map.of(),
                policy(TailingsDisposition.STORE_TO_OUTPUT), Set.of());
        assertFalse(stored.resolved());
        assertTrue(stored.items().stream().allMatch(i -> i.action() == TailingsDecision.Action.STORE_TO_OUTPUT));
        assertTrue(stored.items().stream().allMatch(i -> i.blockerCode().isEmpty()));
    }

    @Test
    void leaveConfirmedRequiresEvidenceAndNeverDropsUnconfirmedTailings() {
        Map<String, Integer> tailings = Map.of("slag", 2, "ash", 1);
        TailingsDecision.Plan missing = TailingsDecision.plan(tailings, Map.of(),
                policy(TailingsDisposition.LEAVE_CONFIRMED), Set.of("slag"));
        assertFalse(missing.resolved());
        assertEquals(ReleaseGate.TAILINGS_UNRESOLVED, missing.blockerCode());
        assertEquals(2, missing.items().size());
        TailingsDecision.Item slag = missing.items().stream().filter(i -> i.key().equals("slag")).findFirst()
                .orElseThrow();
        TailingsDecision.Item ash = missing.items().stream().filter(i -> i.key().equals("ash")).findFirst()
                .orElseThrow();
        assertEquals(TailingsDecision.Action.LEAVE_CONFIRMED, slag.action());
        assertEquals(TailingsDecision.Action.BLOCKED, ash.action());
        assertEquals(ReleaseGate.TAILINGS_UNRESOLVED, ash.blockerCode());
        assertTrue(missing.actions().isEmpty());

        TailingsDecision.Plan confirmed = TailingsDecision.plan(tailings, Map.of(),
                policy(TailingsDisposition.LEAVE_CONFIRMED), Set.of("slag", "ash"));
        assertTrue(confirmed.resolved());
        assertEquals("", confirmed.blockerCode());
        assertTrue(confirmed.items().stream().allMatch(i -> i.action() == TailingsDecision.Action.LEAVE_CONFIRMED));
        assertTrue(confirmed.actions().isEmpty());
        assertFalse(confirmed.items().isEmpty());
    }

    @Test
    void catalystsAlwaysNeedReturnAndCannotBeSatisfiedByLeaveConfirmed() {
        Map<String, Integer> catalysts = Map.of("dust", 4);
        for (TailingsDisposition disposition : TailingsDisposition.values()) {
            TailingsDecision.Plan plan = TailingsDecision.plan(Map.of(), catalysts, policy(disposition),
                    Set.of("dust"));
            assertFalse(plan.resolved(), disposition.name());
            assertEquals(ReleaseGate.TAILINGS_UNRESOLVED, plan.blockerCode());
            assertEquals(1, plan.items().size());
            TailingsDecision.Item item = plan.items().get(0);
            assertEquals("dust", item.key());
            assertEquals(4, item.amount());
            assertEquals(TailingsDecision.Action.RETURN_TO_SOURCE, item.action());
            assertEquals(List.of(item), plan.actions());
        }
        TailingsDecision.Plan both = TailingsDecision.plan(Map.of("slag", 3), catalysts,
                policy(TailingsDisposition.LEAVE_CONFIRMED), Set.of("slag", "dust"));
        assertFalse(both.resolved(), "evidenced tailings do not excuse an unrecovered catalyst");
        assertTrue(both.items().stream().anyMatch(i -> i.key().equals("slag")
                && i.action() == TailingsDecision.Action.LEAVE_CONFIRMED));
        assertTrue(both.items().stream().anyMatch(i -> i.key().equals("dust")
                && i.action() == TailingsDecision.Action.RETURN_TO_SOURCE));
    }

    @Test
    void sameKeyInTailingsAndCatalystsIsAmbiguousAndInvalidInputsFail() {
        TailingsDecision.Plan overlap = TailingsDecision.plan(Map.of("dust", 1), Map.of("dust", 2),
                policy(TailingsDisposition.RETURN_TO_SOURCE), Set.of());
        assertFalse(overlap.resolved());
        assertEquals(1, overlap.items().size());
        assertEquals(TailingsDecision.Action.BLOCKED, overlap.items().get(0).action());
        assertEquals(2, overlap.items().get(0).amount());
        assertEquals(ReleaseGate.TAILINGS_UNRESOLVED, overlap.blockerCode());
        assertThrows(IllegalArgumentException.class, () -> TailingsDecision.plan(Map.of("slag", -1), Map.of(),
                policy(TailingsDisposition.RETURN_TO_SOURCE), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> TailingsDecision.plan(Map.of(" ", 1), Map.of(),
                policy(TailingsDisposition.RETURN_TO_SOURCE), Set.of()));
        assertThrows(NullPointerException.class, () -> TailingsDecision.plan(Map.of(), Map.of(), null, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new TailingsDecision.Item("slag", 0,
                TailingsDecision.Action.RETURN_TO_SOURCE, ""));
        assertThrows(IllegalArgumentException.class, () -> new TailingsDecision.Plan(List.of(), false, ""));
    }
}
