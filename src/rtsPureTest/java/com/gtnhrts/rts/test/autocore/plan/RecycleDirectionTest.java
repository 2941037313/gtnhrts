package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.direction.*;
import java.util.*;
import org.junit.jupiter.api.Test;

public final class RecycleDirectionTest {
    public static final class Fixtures {
        private Fixtures() { }
        public static ItemKey item(String id) { return new ItemKey(id, 0, ""); }
        public static FluidKey fluid(String id) { return new FluidKey(id, ""); }
        public static RecipeId rid(String id) { return RecipeId.parse(id); }
        public static RecipeConditions baseConditions() {
            return new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false);
        }
        public static Ingredient consume(ItemKey... alternatives) {
            return new Ingredient(List.of(alternatives), List.of(), 1, IngredientUse.CONSUME, 10_000, 0, 0);
        }
        public static Ingredient consume(List<ItemKey> alternatives) {
            return new Ingredient(alternatives, List.of(), 1, IngredientUse.CONSUME, 10_000, 0, 0);
        }
        public static Ingredient consumeBoth(List<ItemKey> items, List<FluidKey> fluids, int count) {
            return new Ingredient(items, fluids, count, IngredientUse.CONSUME, 8_000, 0, 0);
        }
        public static Ingredient nonConsume(ItemKey key, IngredientUse use) {
            return new Ingredient(List.of(key), List.of(), use == IngredientUse.TOOL ? 1 : 0,
                    use, 0, 0, use == IngredientUse.TOOL ? 4 : 0);
        }
        public static OutputSpec output(ResourceKey key, int count, int chanceBp, OutputRole role) {
            if (key instanceof ItemKey item) return new OutputSpec(item, null, count, chanceBp, role);
            if (key instanceof FluidKey fluid) return new OutputSpec(null, fluid, count, chanceBp, role);
            throw new IllegalArgumentException("unsupported key");
        }
        public static OutputSpec primary(ResourceKey key) { return output(key, 1, 10_000, OutputRole.PRIMARY); }
        public static OutputSpec primary(ResourceKey key, int count) { return output(key, count, 10_000, OutputRole.PRIMARY); }
        public static Recipe recipe(String id, List<Ingredient> inputs, List<OutputSpec> outputs,
                Set<RecipeFlag> flags) {
            return new Recipe(rid(id), "test:source", RecipeKind.MACHINE, "test:group", inputs, outputs,
                    baseConditions(), null, 20, flags);
        }
        public static Recipe forward(String id, ItemKey input, ItemKey output, RecipeFlag... flags) {
            return recipe(id, List.of(consume(input)), List.of(primary(output)), Set.of(flags));
        }
        public static PlanPolicy policy(Map<ResourceKey, RecipeId> pins, boolean allowRecycle,
                boolean allowChancedTarget) {
            return new PlanPolicy(PlanMode.AUTO, pins, allowRecycle, allowChancedTarget, true,
                    List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID), "v1");
        }
        public static PlanPolicy policy(boolean allowRecycle, boolean allowChancedTarget) {
            return policy(Map.of(), allowRecycle, allowChancedTarget);
        }
        public static DirectionContext context(ResourceKey target, PlanPolicy policy,
                Map<ResourceKey, Integer> available, Set<ResourceKey> reserved) {
            return new DirectionContext(target, new Goal(target, 1), policy, available, reserved);
        }
        public static DirectionContext context(ResourceKey target, PlanPolicy policy) {
            return context(target, policy, Map.of(), Set.of());
        }
        public static RecipeCatalog catalog(Recipe... recipes) { return catalog(List.of(recipes)); }
        public static RecipeCatalog catalog(List<Recipe> recipes) {
            return new RecipeCatalog("test:catalog", 1L, recipes, List.of());
        }
        public static DirectionDecision evaluate(List<Recipe> recipes, DirectionContext context) {
            return DirectionFilter.evaluate(catalog(recipes), context);
        }
        public static RouteRejectionReason onlyReason(DirectionDecision decision, String id) {
            List<RouteRejectionReason> reasons = decision.rejected().stream()
                    .filter(r -> r.recipeId().canonical().equals(id)).map(RouteRejection::reason).toList();
            assertEquals(1, reasons.size(), "expected exactly one rejection for " + id + " but got " + reasons);
            return reasons.get(0);
        }
    }

    @Test
    void boundary1ForwardGuaranteedTargetIsEligibleDeterministicallyAcrossInputOrder() {
        ItemKey target = Fixtures.item("test:target");
        ItemKey input = Fixtures.item("test:input");
        Recipe b = Fixtures.forward("test:route_b", input, target);
        Recipe a = Fixtures.forward("test:route_a", input, target);
        DirectionContext ctx = Fixtures.context(target, Fixtures.policy(false, false));
        DirectionDecision first = Fixtures.evaluate(List.of(b, a), ctx);
        assertEquals(target, first.targetKey());
        assertEquals(List.of("test:route_a", "test:route_b"),
                first.eligible().stream().map(o -> o.recipe().id().canonical()).toList());
        for (RouteOption option : first.eligible()) {
            assertEquals(DirectionKind.FORWARD, option.kind());
            assertFalse(option.pinned());
            assertFalse(option.probabilistic());
        }
        assertTrue(first.rejected().isEmpty());
        assertTrue(first.diagnostics().isEmpty());
        DirectionDecision reordered = Fixtures.evaluate(List.of(a, b), ctx);
        assertEquals(first, reordered);
        assertEquals(first, DirectionFilter.evaluate(Fixtures.catalog(List.of(a, b)), ctx));
        // A guaranteed EXTRA target output is also a valid producer.
        Recipe extra = Fixtures.recipe("test:extra", List.of(Fixtures.consume(input)),
                List.of(Fixtures.output(Fixtures.item("test:other"), 1, 10_000, OutputRole.PRIMARY),
                        Fixtures.output(target, 1, 10_000, OutputRole.EXTRA)), Set.of());
        DirectionDecision withExtra = Fixtures.evaluate(List.of(extra), ctx);
        assertEquals(1, withExtra.eligible().size());
        assertEquals("test:extra", withExtra.eligible().get(0).recipe().id().canonical());
        assertFalse(withExtra.eligible().get(0).probabilistic());
    }

    @Test
    void boundary2And3RecycleNeedsBothAllowRecycleAndExplicitPin() {
        ItemKey target = Fixtures.item("test:target");
        ItemKey other = Fixtures.item("test:other");
        Recipe recycle = Fixtures.forward("test:recycle", other, target, RecipeFlag.RECYCLE);
        Recipe disassembly = Fixtures.forward("test:disassembly", other, target, RecipeFlag.DISASSEMBLY);
        ItemKey target2 = Fixtures.item("test:target2");
        Recipe targetRecycle = Fixtures.forward("test:recycle2", other, target2, RecipeFlag.RECYCLE);
        // Default allowRecycle=false and unpinned.
        DirectionDecision disabled = Fixtures.evaluate(List.of(recycle),
                Fixtures.context(target, Fixtures.policy(false, false)));
        assertTrue(disabled.eligible().isEmpty());
        assertEquals(RouteRejectionReason.RECYCLE_DISABLED, Fixtures.onlyReason(disabled, "test:recycle"));
        DirectionDecision dis = Fixtures.evaluate(List.of(disassembly),
                Fixtures.context(target, Fixtures.policy(false, false)));
        assertEquals(RouteRejectionReason.RECYCLE_DISABLED, Fixtures.onlyReason(dis, "test:disassembly"));
        // allowRecycle=true without pin still does not auto-select a recycle route.
        DirectionDecision unpinned = Fixtures.evaluate(List.of(recycle),
                Fixtures.context(target, Fixtures.policy(true, false)));
        assertTrue(unpinned.eligible().isEmpty());
        assertEquals(RouteRejectionReason.RECYCLE_NOT_PINNED, Fixtures.onlyReason(unpinned, "test:recycle"));
        // allowRecycle=false with explicit pin is infeasible, never falls back.
        PlanPolicy pinnedNoAllow = Fixtures.policy(Map.of(target, Fixtures.rid("test:recycle")), false, false);
        DirectionDecision denied = Fixtures.evaluate(List.of(recycle),
                Fixtures.context(target, pinnedNoAllow));
        assertTrue(denied.eligible().isEmpty());
        assertEquals(RouteRejectionReason.PIN_INFEASIBLE, Fixtures.onlyReason(denied, "test:recycle"));
        // The single allowed shape: allowRecycle && pin == this recipe.
        PlanPolicy pinnedAllowed = Fixtures.policy(Map.of(target, Fixtures.rid("test:recycle")), true, false);
        DirectionDecision allowed = Fixtures.evaluate(List.of(recycle),
                Fixtures.context(target, pinnedAllowed));
        assertEquals(1, allowed.eligible().size());
        assertEquals(DirectionKind.RECYCLE, allowed.eligible().get(0).kind());
        assertTrue(allowed.eligible().get(0).pinned());
        assertFalse(allowed.eligible().get(0).probabilistic());
        assertTrue(allowed.rejected().isEmpty());
        // A different target with no pin when allowRecycle=true also gets RECYCLE_NOT_PINNED.
        DirectionDecision otherTarget = Fixtures.evaluate(List.of(targetRecycle),
                Fixtures.context(target2, Fixtures.policy(true, false)));
        assertEquals(RouteRejectionReason.RECYCLE_NOT_PINNED,
                Fixtures.onlyReason(otherTarget, "test:recycle2"));
    }

    @Test
    void boundary4PinnedOtherDisablesAlternativesAndInfeasiblePinNeverRelaxes() {
        ItemKey target = Fixtures.item("test:target");
        ItemKey input = Fixtures.item("test:input");
        Recipe r1 = Fixtures.forward("test:r1", input, target);
        Recipe r2 = Fixtures.forward("test:r2", input, target);
        ItemKey elsewhere = Fixtures.item("test:elsewhere");
        Recipe notProducer = Fixtures.forward("test:notproducer", input, elsewhere);
        PlanPolicy pinR2 = Fixtures.policy(Map.of(target, Fixtures.rid("test:r2")), false, false);
        DirectionDecision pinned = Fixtures.evaluate(List.of(r1, r2, notProducer),
                Fixtures.context(target, pinR2));
        assertEquals(List.of("test:r2"), pinned.eligible().stream().map(o -> o.recipe().id().canonical()).toList());
        assertTrue(pinned.eligible().get(0).pinned());
        assertEquals(RouteRejectionReason.PIN_DISABLED, Fixtures.onlyReason(pinned, "test:r1"));
        assertEquals(1, pinned.rejected().size());
        // Pin to a recipe that exists but does not produce target -> infeasible, alternatives disabled.
        PlanPolicy pinNonProducer = Fixtures.policy(Map.of(target, Fixtures.rid("test:notproducer")), false, false);
        DirectionDecision infeasible = Fixtures.evaluate(List.of(r1, r2, notProducer),
                Fixtures.context(target, pinNonProducer));
        assertTrue(infeasible.eligible().isEmpty());
        assertEquals(RouteRejectionReason.PIN_INFEASIBLE, Fixtures.onlyReason(infeasible, "test:notproducer"));
        assertEquals(RouteRejectionReason.PIN_DISABLED, Fixtures.onlyReason(infeasible, "test:r1"));
        assertEquals(RouteRejectionReason.PIN_DISABLED, Fixtures.onlyReason(infeasible, "test:r2"));
        // Pin to a recipe id absent from catalog -> PIN_INFEASIBLE and alternatives disabled.
        PlanPolicy pinMissing = Fixtures.policy(Map.of(target, Fixtures.rid("test:missing")), false, false);
        DirectionDecision missing = Fixtures.evaluate(List.of(r1, r2),
                Fixtures.context(target, pinMissing));
        assertTrue(missing.eligible().isEmpty());
        assertEquals(RouteRejectionReason.PIN_INFEASIBLE, Fixtures.onlyReason(missing, "test:missing"));
        assertEquals(RouteRejectionReason.PIN_DISABLED, Fixtures.onlyReason(missing, "test:r1"));
        assertEquals(RouteRejectionReason.PIN_DISABLED, Fixtures.onlyReason(missing, "test:r2"));
        // Pinning a probabilistic target while chanced targets are disallowed is infeasible.
        Recipe chanced = Fixtures.recipe("test:chanced", List.of(Fixtures.consume(input)),
                List.of(Fixtures.output(target, 1, 5000, OutputRole.PRIMARY)), Set.of());
        PlanPolicy pinChanced = Fixtures.policy(Map.of(target, Fixtures.rid("test:chanced")), false, false);
        DirectionDecision chancedPin = Fixtures.evaluate(List.of(chanced, r1),
                Fixtures.context(target, pinChanced));
        assertTrue(chancedPin.eligible().isEmpty());
        assertEquals(RouteRejectionReason.PIN_INFEASIBLE, Fixtures.onlyReason(chancedPin, "test:chanced"));
        assertEquals(RouteRejectionReason.PIN_DISABLED, Fixtures.onlyReason(chancedPin, "test:r1"));
    }

    @Test
    void boundary5OnlyRecycleOrSelfLoopRoutesNeverFabricateForwardRoutes() {
        ItemKey target = Fixtures.item("test:target");
        ItemKey input = Fixtures.item("test:input");
        ItemKey byproduct = Fixtures.item("test:byproduct");
        Recipe recycle = Fixtures.forward("test:recycle", input, target, RecipeFlag.RECYCLE);
        DirectionDecision onlyRecycle = Fixtures.evaluate(List.of(recycle),
                Fixtures.context(target, Fixtures.policy(false, false)));
        assertTrue(onlyRecycle.eligible().isEmpty());
        assertEquals(RouteRejectionReason.RECYCLE_DISABLED, Fixtures.onlyReason(onlyRecycle, "test:recycle"));
        Recipe selfLoop = Fixtures.recipe("test:selfloop", List.of(Fixtures.consume(byproduct)),
                List.of(Fixtures.primary(target), Fixtures.output(byproduct, 1, 10_000, OutputRole.EXTRA)),
                Set.of());
        DirectionDecision onlyLoop = Fixtures.evaluate(List.of(selfLoop),
                Fixtures.context(target, Fixtures.policy(true, false)));
        assertTrue(onlyLoop.eligible().isEmpty());
        assertEquals(RouteRejectionReason.SELF_LOOP, Fixtures.onlyReason(onlyLoop, "test:selfloop"));
        assertTrue(onlyLoop.diagnostics().isEmpty());
    }

    @Test
    void boundary6ProbabilisticTargetOnlyHonorsAllowChancedTarget() {
        ItemKey target = Fixtures.item("test:target");
        ItemKey input = Fixtures.item("test:input");
        Recipe chanced = Fixtures.recipe("test:chanced", List.of(Fixtures.consume(input)),
                List.of(Fixtures.output(target, 1, 5000, OutputRole.PRIMARY)), Set.of());
        DirectionDecision disallowed = Fixtures.evaluate(List.of(chanced),
                Fixtures.context(target, Fixtures.policy(false, false)));
        assertTrue(disallowed.eligible().isEmpty());
        assertEquals(RouteRejectionReason.CHANCED_TARGET_DISALLOWED,
                Fixtures.onlyReason(disallowed, "test:chanced"));
        DirectionDecision allowed = Fixtures.evaluate(List.of(chanced),
                Fixtures.context(target, Fixtures.policy(false, true)));
        assertEquals(1, allowed.eligible().size());
        assertTrue(allowed.eligible().get(0).probabilistic());
        assertEquals(DirectionKind.FORWARD, allowed.eligible().get(0).kind());
        assertFalse(allowed.eligible().get(0).pinned());
        // Guaranteed output of the target alongside a probabilistic one is still guaranteed.
        Recipe mixed = Fixtures.recipe("test:mixed", List.of(Fixtures.consume(input)),
                List.of(Fixtures.output(target, 1, 5000, OutputRole.EXTRA), Fixtures.primary(target)), Set.of());
        DirectionDecision guaranteed = Fixtures.evaluate(List.of(mixed),
                Fixtures.context(target, Fixtures.policy(false, false)));
        assertEquals(1, guaranteed.eligible().size());
        assertFalse(guaranteed.eligible().get(0).probabilistic());
        // Pinned probabilistic target is feasible only when chanced targets are allowed.
        PlanPolicy pin = Fixtures.policy(Map.of(target, Fixtures.rid("test:chanced")), false, true);
        DirectionDecision pinnedAllowed = Fixtures.evaluate(List.of(chanced),
                Fixtures.context(target, pin));
        assertEquals(1, pinnedAllowed.eligible().size());
        assertTrue(pinnedAllowed.eligible().get(0).pinned());
        assertTrue(pinnedAllowed.eligible().get(0).probabilistic());
    }

    @Test
    void boundary7PassiveAndManualOnlyNeverEnterEligibleRoutes() {
        ItemKey target = Fixtures.item("test:target");
        ItemKey input = Fixtures.item("test:input");
        Recipe passive = Fixtures.forward("test:passive", input, target, RecipeFlag.PASSIVE_LINE);
        Recipe manual = Fixtures.forward("test:manual", input, target, RecipeFlag.MANUAL_ONLY);
        Recipe both = Fixtures.forward("test:both", input, target,
                RecipeFlag.MANUAL_ONLY, RecipeFlag.PASSIVE_LINE);
        Recipe forward = Fixtures.forward("test:forward", input, target);
        DirectionDecision decision = Fixtures.evaluate(List.of(passive, manual, both, forward),
                Fixtures.context(target, Fixtures.policy(true, true)));
        assertEquals(List.of("test:forward"),
                decision.eligible().stream().map(o -> o.recipe().id().canonical()).toList());
        assertEquals(RouteRejectionReason.PASSIVE_LINE, Fixtures.onlyReason(decision, "test:passive"));
        assertEquals(RouteRejectionReason.MANUAL_ONLY, Fixtures.onlyReason(decision, "test:manual"));
        assertEquals(RouteRejectionReason.PASSIVE_LINE, Fixtures.onlyReason(decision, "test:both"));
        DirectionDecision onlyPassive = Fixtures.evaluate(List.of(passive, manual),
                Fixtures.context(target, Fixtures.policy(false, false)));
        assertTrue(onlyPassive.eligible().isEmpty());
        assertEquals(RouteRejectionReason.PASSIVE_LINE, Fixtures.onlyReason(onlyPassive, "test:passive"));
        assertEquals(RouteRejectionReason.MANUAL_ONLY, Fixtures.onlyReason(onlyPassive, "test:manual"));
        assertTrue(onlyPassive.diagnostics().isEmpty());
    }

    @Test
    void boundary12InvalidRecipeIsRejectedWithDiagnosticWithoutAffectingValidRoutes() {
        ItemKey target = Fixtures.item("test:target");
        ItemKey input = Fixtures.item("test:input");
        Recipe valid = Fixtures.forward("test:valid", input, target);
        Recipe emptyInputs = Fixtures.recipe("test:invalid", List.of(), List.of(Fixtures.primary(target)), Set.of());
        ResourceKey fluidTarget = Fixtures.fluid("test:fluid_target");
        Recipe invalidFluid = Fixtures.recipe("test:invalid_fluid", List.of(), List.of(Fixtures.primary(fluidTarget)),
                Set.of());
        assertTrue(emptyInputs.inputs().isEmpty());
        assertTrue(emptyInputs.outputs().size() == 1);
        List<Recipe> recipes = new ArrayList<>();
        recipes.add(emptyInputs);
        recipes.add(valid);
        DirectionDecision decision = Fixtures.evaluate(recipes, Fixtures.context(target, Fixtures.policy(false, false)));
        assertEquals(List.of("test:valid"),
                decision.eligible().stream().map(o -> o.recipe().id().canonical()).toList());
        assertEquals(RouteRejectionReason.INVALID_RECIPE, Fixtures.onlyReason(decision, "test:invalid"));
        assertEquals(1, decision.rejected().size());
        assertEquals(1, decision.diagnostics().size());
        PlanDiagnostic diagnostic = decision.diagnostics().get(0);
        assertEquals("RTS-PLAN-002", diagnostic.code());
        assertEquals(PlanSeverity.WARN, diagnostic.severity());
        assertEquals("rts.automation.recipe.direction.diag.invalid_recipe", diagnostic.messageKey());
        assertEquals(-1, diagnostic.stageIndex());
        assertEquals("test:invalid", diagnostic.nodeKey());
        assertEquals("test:invalid", diagnostic.args().get("recipeId"));
        // A malformed recipe targeting a fluid is also isolated and diagnosed.
        DirectionDecision fluidDecision = Fixtures.evaluate(List.of(invalidFluid),
                Fixtures.context(fluidTarget, Fixtures.policy(false, false)));
        assertTrue(fluidDecision.eligible().isEmpty());
        assertEquals(RouteRejectionReason.INVALID_RECIPE,
                Fixtures.onlyReason(fluidDecision, "test:invalid_fluid"));
        assertEquals(1, fluidDecision.diagnostics().size());
        // Two invalid entries with different recipe ids do not stop one another or the valid route.
        Recipe anotherInvalid = Fixtures.recipe("test:invalid2", List.of(), List.of(Fixtures.primary(target)), Set.of());
        DirectionDecision multiple = Fixtures.evaluate(List.of(emptyInputs, anotherInvalid, valid),
                Fixtures.context(target, Fixtures.policy(false, false)));
        assertEquals(1, multiple.eligible().size());
        assertEquals(2, multiple.diagnostics().size());
        assertEquals(List.of("test:invalid", "test:invalid2"),
                multiple.diagnostics().stream().map(PlanDiagnostic::nodeKey).toList());
        // Empty outputs is invalid too; it cannot be a byOutput candidate, but a pin can address it by id.
        Recipe emptyOutputs = Fixtures.recipe("test:empty_outputs", List.of(Fixtures.consume(input)),
                List.of(), Set.of());
        PlanPolicy pinEmptyOutputs = Fixtures.policy(Map.of(target, Fixtures.rid("test:empty_outputs")),
                false, false);
        DirectionDecision pinnedInvalid = Fixtures.evaluate(List.of(emptyOutputs, valid),
                Fixtures.context(target, pinEmptyOutputs));
        assertTrue(pinnedInvalid.eligible().isEmpty());
        assertEquals(RouteRejectionReason.INVALID_RECIPE,
                Fixtures.onlyReason(pinnedInvalid, "test:empty_outputs"));
        assertEquals(RouteRejectionReason.PIN_DISABLED, Fixtures.onlyReason(pinnedInvalid, "test:valid"));
        assertEquals(1, pinnedInvalid.diagnostics().size());
        assertEquals("test:empty_outputs", pinnedInvalid.diagnostics().get(0).nodeKey());
        assertTrue(emptyOutputs.outputs().isEmpty());
    }
}
