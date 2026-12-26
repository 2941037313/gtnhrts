package com.gtnhrts.rts.addons.research.thaum;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ResearchModelTest {
    @Test
    void recordsNormalizeAndExposeOnlyUnmodifiableCollections() {
        assertEquals(new ResearchLink(ResearchFixtures.pos(1), ResearchFixtures.pos(0)),
                new ResearchLink(ResearchFixtures.pos(0), ResearchFixtures.pos(1)));
        assertEquals(new AspectCompatibility("aqua", "ignis"), new AspectCompatibility("ignis", "aqua"));
        assertEquals(new AspectRecipe("lux", "aqua", "ignis"), new AspectRecipe("lux", "ignis", "aqua"));
        assertThrows(IllegalArgumentException.class, () -> new ResearchLink(ResearchFixtures.pos(0), ResearchFixtures.pos(0)));
        assertThrows(IllegalArgumentException.class, () -> new AspectRecipe("lux", "lux", "aqua"));
        assertThrows(IllegalArgumentException.class, () -> new ResearchNode(ResearchFixtures.pos(0),
                ResearchNodeType.BLOCKED, "ignis", false));
        assertThrows(IllegalArgumentException.class, () -> new ResearchNode(ResearchFixtures.pos(0),
                ResearchNodeType.REQUIRED, "Bad Aspect", false));
        ResearchPaper paper = ResearchFixtures.directGap(Map.of("ignis", 2));
        assertThrows(UnsupportedOperationException.class, () -> paper.cells().clear());
        assertThrows(UnsupportedOperationException.class, () -> paper.links().clear());
        assertThrows(UnsupportedOperationException.class, () -> paper.nodes().clear());
        assertThrows(UnsupportedOperationException.class, () -> paper.aspects().clear());
        assertThrows(UnsupportedOperationException.class, () -> paper.target().requiredPositions().clear());
        ResearchMove combine = ResearchMove.combine("ignis", "aqua", "lux");
        assertEquals(Map.of("aqua", -1, "ignis", -1, "lux", 1), combine.aspects());
        assertThrows(UnsupportedOperationException.class, () -> combine.aspects().clear());
        assertEquals(Map.of("lux", -1), ResearchMove.place("lux", ResearchFixtures.pos(1)).aspects());
    }

    @Test
    void paperRejectsInconsistentTargetsLinksBalancesAndBlockedNodes() {
        assertThrows(IllegalArgumentException.class, () -> ResearchFixtures.chain("bad-target", 3,
                Map.of(0, "ignis"), Set.of(0, 2), Map.of(), ResearchRules.SUPPORTED_PROFILE));
        assertThrows(IllegalArgumentException.class, () -> ResearchFixtures.chain("bad-pool", 3,
                Map.of(0, "ignis", 2, "ignis"), Set.of(0, 2), Map.of("ignis", 0), ResearchRules.SUPPORTED_PROFILE));
        assertThrows(IllegalArgumentException.class, () -> new ResearchPaper("bad-link", 1L, ResearchRules.SUPPORTED_PROFILE,
                List.of(ResearchFixtures.pos(0)), List.of(new ResearchLink(ResearchFixtures.pos(0), ResearchFixtures.pos(1))),
                List.of(new ResearchNode(ResearchFixtures.pos(0), ResearchNodeType.REQUIRED, "ignis", false)),
                Map.of(), new ResearchTarget(Set.of(ResearchFixtures.pos(0)))));
        assertThrows(IllegalArgumentException.class, () -> new ResearchPaper("dup-node", 1L, ResearchRules.SUPPORTED_PROFILE,
                List.of(ResearchFixtures.pos(0)), List.of(),
                List.of(new ResearchNode(ResearchFixtures.pos(0), ResearchNodeType.REQUIRED, "ignis", false),
                        new ResearchNode(ResearchFixtures.pos(0), ResearchNodeType.PLACED, "aqua", false)),
                Map.of(), new ResearchTarget(Set.of(ResearchFixtures.pos(0)))));
        assertThrows(IllegalArgumentException.class, () -> new ResearchRules(ResearchRules.SUPPORTED_PROFILE, true,
                Set.of("ignis"), Set.of(new AspectCompatibility("ignis", "aqua")), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ResearchMove(ResearchMove.Kind.PLACE, "ignis",
                ResearchFixtures.pos(1), null, null, Map.of("ignis", -2)));
        assertThrows(IllegalArgumentException.class, () -> new ResearchBudget(-1, 1, 1, 1));
        ResearchPlan.Stats zero = new ResearchPlan.Stats(0, 0, 0, 0, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> new ResearchPlan(ResearchPlanStatus.UNSOLVABLE,
                List.of(ResearchMove.place("ignis", ResearchFixtures.pos(1))), List.of(), List.of("why"), ResearchFixtures.STANDARD, zero));
        assertThrows(IllegalArgumentException.class, () -> new ResearchPlan(ResearchPlanStatus.COMPLETE,
                List.of(), List.of(), List.of(), ResearchFixtures.STANDARD, zero));
        assertThrows(IllegalArgumentException.class, () -> new ResearchPlan.Stats(0, 0, 2, 1, 1, 0));
    }

    @Test
    void applyConsumesOnlyTheObservedBalanceAndNeverMutatesInput() {
        ResearchRules rules = ResearchFixtures.bridgeRules(true);
        ResearchPaper paper = ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1));
        ResearchObservation initial = ResearchFixtures.observation(paper, rules);
        ResearchMove combine = ResearchMove.combine("ignis", "aqua", "lux");
        ResearchObservation afterCombine = ResearchModel.apply(initial, combine);
        assertEquals(Map.of("ignis", 1, "lux", 1), afterCombine.paper().aspects());
        assertEquals(paper.revision() + 1, afterCombine.paper().revision());
        assertEquals(initial.tick() + 1, afterCombine.tick());
        assertEquals(initial.paper().nodes(), afterCombine.paper().nodes());
        assertEquals(initial.paper().aspects(), paper.aspects(), "input observation must stay unchanged");
        assertEquals(initial.paper().revision(), paper.revision());
        ResearchMove place = ResearchMove.place("lux", ResearchFixtures.pos(1));
        ResearchObservation afterPlace = ResearchModel.apply(afterCombine, place);
        assertEquals(Map.of("ignis", 1), afterPlace.paper().aspects());
        assertTrue(afterPlace.paper().occupiedAspects().containsKey(ResearchFixtures.pos(1)));
        assertEquals("lux", afterPlace.paper().occupiedAspects().get(ResearchFixtures.pos(1)));
        assertTrue(ResearchPlanVerifier.isGoalConnected(afterPlace.paper(), rules));
        assertThrows(UnsupportedOperationException.class, () -> afterPlace.paper().occupiedAspects().clear());
    }

    @Test
    void applyRejectsUnobservedRecipeUnknownAspectOccupiedTargetAndOverdraft() {
        ResearchRules rules = ResearchFixtures.bridgeRules(true);
        ResearchObservation initial = ResearchFixtures.observation(
                ResearchFixtures.synthesisGap(Map.of("ignis", 2, "aqua", 1)), rules);
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(initial,
                ResearchMove.combine("aqua", "aqua", "lux")));
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(initial,
                ResearchMove.place("lux", ResearchFixtures.pos(1))));
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(initial,
                ResearchMove.place("ignis", ResearchFixtures.pos(0))));
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(initial,
                ResearchMove.place("ignis", new ResearchPos(99, 99))));
        ResearchRules knownWithout = ResearchFixtures.rules(true, List.of("ignis", "aqua"),
                List.of(ResearchFixtures.compatible("ignis", "ignis")), List.of());
        ResearchObservation unknownPool = new ResearchObservation("win-1", ResearchFixtures.window(7), 100L,
                ResearchInterfaceState.READY, ResearchFixtures.chain("unknown", 3, Map.of(0, "ignis", 2, "ignis"),
                Set.of(0, 2), Map.of("mystery", 1), ResearchRules.SUPPORTED_PROFILE), knownWithout);
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(unknownPool,
                ResearchMove.place("ignis", ResearchFixtures.pos(1))));
        ResearchObservation once = ResearchModel.apply(initial, ResearchMove.combine("ignis", "aqua", "lux"));
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(once, ResearchMove.combine("ignis", "aqua", "lux")));
        ResearchObservation placed = ResearchModel.apply(once, ResearchMove.place("lux", ResearchFixtures.pos(1)));
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(placed, ResearchMove.place("ignis", ResearchFixtures.pos(1))));
        ResearchObservation unavailable = ResearchObservation.unavailable("win-1", null, 0L, ResearchInterfaceState.NO_WINDOW);
        assertThrows(IllegalArgumentException.class, () -> ResearchModel.apply(unavailable, ResearchMove.place("ignis", ResearchFixtures.pos(1))));
    }
}
