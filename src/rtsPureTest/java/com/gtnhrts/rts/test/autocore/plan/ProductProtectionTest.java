package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.direction.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProductProtectionTest {
    private static final ItemKey TARGET = RecycleDirectionTest.Fixtures.item("test:target");
    private static final ItemKey OTHER = RecycleDirectionTest.Fixtures.item("test:other");
    private static final ItemKey TOOL_KEY = RecycleDirectionTest.Fixtures.item("test:reserved_tool");
    private static final ItemKey CATALYST_KEY = RecycleDirectionTest.Fixtures.item("test:reserved_catalyst");
    private static final ItemKey CIRCUIT_KEY = RecycleDirectionTest.Fixtures.item("test:reserved_circuit");
    private static final ItemKey BYPRODUCT = RecycleDirectionTest.Fixtures.item("test:byproduct");

    @Test
    void protectedKeysContainGoalAndReservedKeysAndAreImmutable() {
        Goal goal = new Goal(TARGET, 2);
        PlanPolicy policy = RecycleDirectionTest.Fixtures.policy(false, false);
        Set<ResourceKey> protectedKeys = ProductProtection.protectedKeys(goal, policy,
                Set.of(TOOL_KEY, CATALYST_KEY, CIRCUIT_KEY, TARGET));
        assertEquals(Set.of(TARGET, TOOL_KEY, CATALYST_KEY, CIRCUIT_KEY), protectedKeys);
        assertEquals(4, protectedKeys.size());
        assertThrows(UnsupportedOperationException.class, () -> protectedKeys.add(OTHER));
        assertEquals(Set.of(TARGET), ProductProtection.protectedKeys(goal, policy, Set.of()));
        assertEquals(goal.key(), ProductProtection.protectedKeys(goal, policy, Set.of()).iterator().next());
        assertThrows(IllegalArgumentException.class,
                () -> ProductProtection.protectedKeys(null, policy, Set.of()));
        assertThrows(IllegalArgumentException.class,
                () -> ProductProtection.protectedKeys(goal, null, Set.of()));
        assertThrows(IllegalArgumentException.class,
                () -> ProductProtection.protectedKeys(goal, policy, null));
        Set<ResourceKey> withNull = new HashSet<>();
        withNull.add(null);
        assertThrows(IllegalArgumentException.class,
                () -> ProductProtection.protectedKeys(goal, policy, withNull));
    }

    @Test
    void onlyConsumeAlternativesCountAsConsumedAndNonConsumeSlotsAreIgnored() {
        FluidKey water = RecycleDirectionTest.Fixtures.fluid("test:water");
        Ingredient consumeBoth = RecycleDirectionTest.Fixtures.consumeBoth(List.of(OTHER, TARGET), List.of(water), 1);
        Recipe recipe = RecycleDirectionTest.Fixtures.recipe("test:consumer", List.of(
                consumeBoth,
                RecycleDirectionTest.Fixtures.nonConsume(TOOL_KEY, IngredientUse.TOOL),
                RecycleDirectionTest.Fixtures.nonConsume(CATALYST_KEY, IngredientUse.CATALYST),
                RecycleDirectionTest.Fixtures.nonConsume(CIRCUIT_KEY, IngredientUse.CIRCUIT)),
                List.of(RecycleDirectionTest.Fixtures.primary(OTHER)), Set.of());
        assertTrue(ProductProtection.isConsumed(recipe, Set.of(TARGET)));
        assertTrue(ProductProtection.isConsumed(recipe, Set.of(water)));
        assertTrue(ProductProtection.consumesGoal(recipe, new Goal(TARGET, 1)));
        assertFalse(ProductProtection.isConsumed(recipe, Set.of(TOOL_KEY)));
        assertFalse(ProductProtection.isConsumed(recipe, Set.of(CATALYST_KEY)));
        assertFalse(ProductProtection.isConsumed(recipe, Set.of(CIRCUIT_KEY)));
        assertFalse(ProductProtection.isConsumed(recipe, Set.of()));
        assertTrue(ProductProtection.consumesGoal(recipe, new Goal(OTHER, 1)));
        assertFalse(ProductProtection.consumesGoal(recipe, new Goal(TOOL_KEY, 1)));
        assertThrows(IllegalArgumentException.class, () -> ProductProtection.isConsumed(null, Set.of(TARGET)));
        assertThrows(IllegalArgumentException.class, () -> ProductProtection.isConsumed(recipe, null));
        assertThrows(IllegalArgumentException.class, () -> ProductProtection.consumesGoal(recipe, null));
        assertThrows(IllegalArgumentException.class, () -> ProductProtection.consumesGoal(null, new Goal(TARGET, 1)));
    }

    @Test
    void boundary8ForwardGoalConsumptionIsProtectedWhilePinnedRecycleIsExplicitlyAllowed() {
        Ingredient consumesTarget = RecycleDirectionTest.Fixtures.consume(OTHER, TARGET);
        Recipe forward = RecycleDirectionTest.Fixtures.recipe("test:forward_goal", List.of(consumesTarget),
                List.of(RecycleDirectionTest.Fixtures.primary(TARGET)), Set.of());
        DirectionDecision forwardDecision = RecycleDirectionTest.Fixtures.evaluate(List.of(forward),
                RecycleDirectionTest.Fixtures.context(TARGET, RecycleDirectionTest.Fixtures.policy(false, false)));
        assertTrue(forwardDecision.eligible().isEmpty());
        assertEquals(RouteRejectionReason.TARGET_PROTECTED,
                RecycleDirectionTest.Fixtures.onlyReason(forwardDecision, "test:forward_goal"));
        Recipe recycle = RecycleDirectionTest.Fixtures.recipe("test:recycle_goal", List.of(consumesTarget),
                List.of(RecycleDirectionTest.Fixtures.primary(TARGET)), Set.of(RecipeFlag.RECYCLE));
        // Unpinned recycle is never allowed to consume the finished goal.
        DirectionDecision unpinned = RecycleDirectionTest.Fixtures.evaluate(List.of(recycle),
                RecycleDirectionTest.Fixtures.context(TARGET, RecycleDirectionTest.Fixtures.policy(true, false)));
        assertTrue(unpinned.eligible().isEmpty());
        assertEquals(RouteRejectionReason.RECYCLE_NOT_PINNED,
                RecycleDirectionTest.Fixtures.onlyReason(unpinned, "test:recycle_goal"));
        // Explicit pin + allowRecycle permits consuming goal/target (no automatic disassembly).
        PlanPolicy pinnedPolicy = RecycleDirectionTest.Fixtures.policy(
                Map.of(TARGET, RecycleDirectionTest.Fixtures.rid("test:recycle_goal")), true, false);
        DirectionDecision pinned = RecycleDirectionTest.Fixtures.evaluate(List.of(forward, recycle),
                RecycleDirectionTest.Fixtures.context(TARGET, pinnedPolicy));
        assertEquals(List.of("test:recycle_goal"),
                pinned.eligible().stream().map(o -> o.recipe().id().canonical()).toList());
        assertTrue(pinned.eligible().get(0).pinned());
        assertEquals(DirectionKind.RECYCLE, pinned.eligible().get(0).kind());
        assertEquals(RouteRejectionReason.PIN_DISABLED,
                RecycleDirectionTest.Fixtures.onlyReason(pinned, "test:forward_goal"));
    }

    @Test
    void boundary9ReservedToolKeysAreNeverConsumedEvenByAllowedPinnedRecycle() {
        Ingredient reservedAlt = RecycleDirectionTest.Fixtures.consume(OTHER, TOOL_KEY);
        Recipe forwardConsumesReserved = RecycleDirectionTest.Fixtures.recipe("test:forward_reserved",
                List.of(reservedAlt), List.of(RecycleDirectionTest.Fixtures.primary(TARGET)), Set.of());
        DirectionDecision forwardDecision = RecycleDirectionTest.Fixtures.evaluate(List.of(forwardConsumesReserved),
                RecycleDirectionTest.Fixtures.context(TARGET, RecycleDirectionTest.Fixtures.policy(false, false),
                        Map.of(), Set.of(TOOL_KEY)));
        assertTrue(forwardDecision.eligible().isEmpty());
        assertEquals(RouteRejectionReason.RESERVED_TOOL_PROTECTED,
                RecycleDirectionTest.Fixtures.onlyReason(forwardDecision, "test:forward_reserved"));
        // Pinned recycle consuming target AND reserved tool: reserved protection is never waived.
        Recipe recycleReserved = RecycleDirectionTest.Fixtures.recipe("test:recycle_reserved",
                List.of(RecycleDirectionTest.Fixtures.consume(TARGET, TOOL_KEY)),
                List.of(RecycleDirectionTest.Fixtures.primary(TARGET)), Set.of(RecipeFlag.RECYCLE));
        PlanPolicy pinnedAllowed = RecycleDirectionTest.Fixtures.policy(
                Map.of(TARGET, RecycleDirectionTest.Fixtures.rid("test:recycle_reserved")), true, false);
        DirectionDecision recycleDecision = RecycleDirectionTest.Fixtures.evaluate(List.of(recycleReserved),
                RecycleDirectionTest.Fixtures.context(TARGET, pinnedAllowed, Map.of(), Set.of(TOOL_KEY)));
        assertTrue(recycleDecision.eligible().isEmpty());
        assertEquals(RouteRejectionReason.RESERVED_TOOL_PROTECTED,
                RecycleDirectionTest.Fixtures.onlyReason(recycleDecision, "test:recycle_reserved"));
        // Reserved key present only in TOOL/CATALYST/CIRCUIT slots is not consumption.
        Recipe nonConsumeSlots = RecycleDirectionTest.Fixtures.recipe("test:nonconsume_reserved", List.of(
                RecycleDirectionTest.Fixtures.consume(OTHER),
                RecycleDirectionTest.Fixtures.nonConsume(TOOL_KEY, IngredientUse.TOOL),
                RecycleDirectionTest.Fixtures.nonConsume(CATALYST_KEY, IngredientUse.CATALYST),
                RecycleDirectionTest.Fixtures.nonConsume(CIRCUIT_KEY, IngredientUse.CIRCUIT)),
                List.of(RecycleDirectionTest.Fixtures.primary(TARGET)), Set.of());
        DirectionDecision allowed = RecycleDirectionTest.Fixtures.evaluate(List.of(nonConsumeSlots),
                RecycleDirectionTest.Fixtures.context(TARGET, RecycleDirectionTest.Fixtures.policy(false, false),
                        Map.of(), Set.of(TOOL_KEY, CATALYST_KEY, CIRCUIT_KEY)));
        assertEquals(List.of("test:nonconsume_reserved"),
                allowed.eligible().stream().map(o -> o.recipe().id().canonical()).toList());
        assertFalse(allowed.eligible().get(0).pinned());
        assertEquals(DirectionKind.FORWARD, allowed.eligible().get(0).kind());
    }

    @Test
    void boundary10SelfLoopIsReportedAndGoalProtectionWinsWhenBothApply() {
        Recipe forwardConsumesTarget = RecycleDirectionTest.Fixtures.recipe("test:forward_self",
                List.of(RecycleDirectionTest.Fixtures.consume(TARGET)),
                List.of(RecycleDirectionTest.Fixtures.primary(TARGET)), Set.of());
        DirectionDecision both = RecycleDirectionTest.Fixtures.evaluate(List.of(forwardConsumesTarget),
                RecycleDirectionTest.Fixtures.context(TARGET, RecycleDirectionTest.Fixtures.policy(false, false)));
        assertTrue(both.eligible().isEmpty());
        assertEquals(RouteRejectionReason.TARGET_PROTECTED,
                RecycleDirectionTest.Fixtures.onlyReason(both, "test:forward_self"));
        // A route consuming another output it produces is a pure self-loop (no goal protection hit).
        Recipe selfLoop = RecycleDirectionTest.Fixtures.recipe("test:self_loop",
                List.of(RecycleDirectionTest.Fixtures.consume(BYPRODUCT)),
                List.of(RecycleDirectionTest.Fixtures.primary(TARGET),
                        RecycleDirectionTest.Fixtures.output(BYPRODUCT, 1, 10_000, OutputRole.EXTRA)),
                Set.of());
        DirectionDecision loop = RecycleDirectionTest.Fixtures.evaluate(List.of(selfLoop),
                RecycleDirectionTest.Fixtures.context(TARGET, RecycleDirectionTest.Fixtures.policy(false, false)));
        assertTrue(loop.eligible().isEmpty());
        assertEquals(RouteRejectionReason.SELF_LOOP,
                RecycleDirectionTest.Fixtures.onlyReason(loop, "test:self_loop"));
        // Pinned recycle may consume target, but not a self-produced non-target byproduct.
        Recipe recycleByproduct = RecycleDirectionTest.Fixtures.recipe("test:recycle_byproduct",
                List.of(RecycleDirectionTest.Fixtures.consume(TARGET, BYPRODUCT)),
                List.of(RecycleDirectionTest.Fixtures.primary(TARGET),
                        RecycleDirectionTest.Fixtures.output(BYPRODUCT, 1, 10_000, OutputRole.EXTRA)),
                Set.of(RecipeFlag.DISASSEMBLY));
        PlanPolicy pinnedAllowed = RecycleDirectionTest.Fixtures.policy(
                Map.of(TARGET, RecycleDirectionTest.Fixtures.rid("test:recycle_byproduct")), true, false);
        DirectionDecision byproduct = RecycleDirectionTest.Fixtures.evaluate(List.of(recycleByproduct),
                RecycleDirectionTest.Fixtures.context(TARGET, pinnedAllowed));
        assertTrue(byproduct.eligible().isEmpty());
        assertEquals(RouteRejectionReason.PIN_INFEASIBLE,
                RecycleDirectionTest.Fixtures.onlyReason(byproduct, "test:recycle_byproduct"));
    }
}
