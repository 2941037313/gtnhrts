package com.gtnhrts.rts.test.addons.crops.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.addons.crops.model.CropCatalog;
import com.gtnhrts.rts.addons.crops.model.CropDataSource;
import com.gtnhrts.rts.addons.crops.model.CropField;
import com.gtnhrts.rts.addons.crops.model.CropRequirement;
import com.gtnhrts.rts.addons.crops.model.CropSpecies;
import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import com.gtnhrts.rts.addons.crops.model.CropTier;
import com.gtnhrts.rts.addons.crops.model.FieldCell;
import com.gtnhrts.rts.addons.crops.model.FieldEvaluation;
import com.gtnhrts.rts.addons.crops.model.FieldPriority;
import com.gtnhrts.rts.addons.crops.model.FieldSet;
import com.gtnhrts.rts.addons.crops.model.MutationRule;
import com.gtnhrts.rts.addons.crops.model.ParentPair;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.addons.crops.plan.BreedingPlan;
import com.gtnhrts.rts.addons.crops.plan.BreedingRound;
import com.gtnhrts.rts.addons.crops.plan.CropFieldModel;
import com.gtnhrts.rts.addons.crops.plan.CropGoal;
import com.gtnhrts.rts.addons.crops.plan.CropPlanAction;
import com.gtnhrts.rts.addons.crops.plan.CropPlanDiagnostic;
import com.gtnhrts.rts.addons.crops.plan.CropPlanMode;
import com.gtnhrts.rts.addons.crops.plan.CropPlanRequest;
import com.gtnhrts.rts.addons.crops.plan.CropPlanStatus;
import com.gtnhrts.rts.addons.crops.plan.CropPlanner;
import com.gtnhrts.rts.addons.crops.plan.CropPolicy;
import com.gtnhrts.rts.addons.crops.plan.CropStock;
import com.gtnhrts.rts.addons.crops.plan.CropUncertainty;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class CropPlannerTest {
    private static final String SOURCE = "plan-test";
    private static final String VERSION = "v1";
    private static final CropSpeciesId A = sp("alpha");
    private static final CropSpeciesId B = sp("beta");
    private static final CropSpeciesId T = sp("target");
    private static final CropStats HIGH = CropStats.of(5, 4, 3);
    private static final CropStats ZERO = CropStats.ZERO;

    private static CropSpeciesId sp(String name) {
        return CropSpeciesId.of("test", name);
    }

    private static CropSpecies species(CropSpeciesId id) {
        return new CropSpecies(id, "rts.crops.plan.test." + id.name(), CropTier.first(), ZERO,
                List.of(CropTestFixtures.key("test:seed_" + id.name())),
                List.of(CropTestFixtures.key("test:product_" + id.name())),
                CropTestFixtures.simpleRequirement(), SOURCE, VERSION);
    }

    private static MutationRule rule(String id, CropSpeciesId first, CropSpeciesId second, CropSpeciesId child,
            CropStats minParents) {
        return new MutationRule(id, ParentPair.of(first, second), child, minParents, null, 1.0d, SOURCE, VERSION);
    }

    private static CropCatalog catalog(CropSpeciesId... ids) {
        List<CropSpecies> species = new ArrayList<>();
        for (CropSpeciesId id : ids) species.add(species(id));
        return catalog(species, List.of());
    }

    private static CropCatalog catalog(List<CropSpecies> species, List<MutationRule> rules) {
        return CropCatalog.build(List.of(CropDataSource.Snapshot.ready(SOURCE, VERSION, species, rules,
                List.of("fixture"))));
    }

    private static CropStock.Seed seed(CropSpeciesId id, CropStats stats, int count) {
        return new CropStock.Seed(id, stats, count);
    }

    private static CropStock.Plant plant(CropSpeciesId id, CropStats stats, int count) {
        return new CropStock.Plant(id, stats, count);
    }

    private static CropStock.Parent parent(CropSpeciesId id, CropStats stats, int count) {
        return new CropStock.Parent(id, stats, count);
    }

    private static CropStock stock(List<? extends CropStock.Seed> seeds, List<? extends CropStock.Plant> plants,
            List<? extends CropStock.Parent> parents) {
        List<CropStock.Seed> seedCopy = new ArrayList<>();
        seedCopy.addAll(seeds);
        List<CropStock.Plant> plantCopy = new ArrayList<>();
        plantCopy.addAll(plants);
        List<CropStock.Parent> parentCopy = new ArrayList<>();
        parentCopy.addAll(parents);
        return new CropStock(seedCopy, plantCopy, parentCopy);
    }

    private static CropField field(String id, int priority, int originX, int crops) {
        List<FieldCell> cells = new ArrayList<>();
        for (int i = 0; i < crops; i++) cells.add(FieldCell.crop(i, 0, A));
        cells.add(FieldCell.water(0, 1));
        return new CropField(id, 0, new BlockPos(originX, 64, 0), FieldPriority.of(priority), cells);
    }

    private static CropFieldModel validFields(CropCatalog catalog, CropField... fields) {
        Map<String, FieldEvaluation> evaluations = new LinkedHashMap<>();
        for (CropField field : fields) {
            evaluations.put(field.fieldId(), evaluation(catalog, field, FieldEvaluation.Status.VALID, null));
        }
        return new CropFieldModel(FieldSet.of(fields), evaluations);
    }

    private static FieldEvaluation evaluation(CropCatalog catalog, CropField field,
            FieldEvaluation.Status status, String catalogVersion) {
        return new FieldEvaluation(field.fieldId(), status, List.of(), List.of(), 1L, 1L,
                catalogVersion == null ? catalog.version() : catalogVersion);
    }

    private static CropPolicy policy(int rounds, int nodes, int fields) {
        return new CropPolicy(rounds, nodes, fields, true, true, true, List.of());
    }

    private static CropPlanRequest request(CropGoal goal, CropStock stock, CropFieldModel fields, CropCatalog catalog) {
        return new CropPlanRequest(goal, stock, fields, policy(32, 256, 64), catalog);
    }

    private static List<CropPlanAction> actions(BreedingPlan plan) {
        return plan.rounds().stream().map(BreedingRound::action).toList();
    }

    @Test
    void alreadySatisfiedIsReadyWithoutRoundsOrFieldAccess() {
        CropCatalog catalog = catalog(A);
        CropStock stock = stock(List.of(), List.of(), List.of(parent(A, HIGH, 1)));
        CropPlanRequest request = new CropPlanRequest(
                new CropGoal(A, CropPlanMode.RAISE_ONLY, 1, CropStats.of(3, 0, 0)), stock,
                CropFieldModel.unverified(FieldSet.empty()), new CropPolicy(0, 0, 0, true, false, true, List.of()),
                catalog);
        BreedingPlan plan = CropPlanner.plan(request);
        assertEquals(CropPlanStatus.READY, plan.status());
        assertTrue(plan.ready());
        assertTrue(plan.rounds().isEmpty());
        assertTrue(plan.steps().isEmpty());
        assertTrue(plan.missing().isEmpty());
        assertTrue(plan.uncertainties().isEmpty());
        assertTrue(plan.diagnostics().stream().anyMatch(d -> d.code().equals(CropPlanDiagnostic.ALREADY_SATISFIED)));
        assertEquals(0, plan.budget().usedNodes());
        assertEquals(plan, CropPlanner.plan(request));
    }

    @Test
    void raiseOnlyExpandsSeedAndParentThenPlansAnUncertainRaise() {
        CropCatalog catalog = catalog(A);
        CropField field = field("field-main", 10, 0, 2);
        CropStock stock = stock(List.of(seed(A, ZERO, 1)), List.of(), List.of());
        CropPlanRequest request = new CropPlanRequest(new CropGoal(A, CropPlanMode.RAISE_ONLY, 1, HIGH), stock,
                validFields(catalog, field), new CropPolicy(10, 20, 2, false, true, true, List.of()), catalog);
        BreedingPlan plan = CropPlanner.plan(request);
        assertEquals(CropPlanStatus.READY, plan.status(), plan.diagnostics().toString());
        assertEquals(List.of(CropPlanAction.EXPAND_SEED, CropPlanAction.EXPAND_PARENT, CropPlanAction.RAISE), actions(plan));
        assertTrue(plan.rounds().get(0).parents().size() == 1);
        assertEquals("growth", plan.rounds().get(0).waitFor());
        assertEquals("outcome", plan.rounds().get(2).waitFor());
        assertTrue(plan.uncertainties().contains(CropUncertainty.STAT_UNCERTAIN));
        assertTrue(plan.uncertainties().contains(CropUncertainty.PARENT_LOSS_RISK));
        assertTrue(plan.uncertainties().contains(CropUncertainty.DROP_UNCERTAIN));
        assertTrue(plan.rounds().stream().allMatch(r -> r.fieldId().equals("field-main")));
        assertTrue(plan.rounds().stream().allMatch(r -> r.plannedOffspring() == 1
                && !r.expectation().contains("guarantee") && !r.expectation().contains("always")));
        assertEquals(3, plan.steps().size());
        assertEquals(plan, CropPlanner.plan(request));

        BreedingPlan expansionDisabled = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(A, CropPlanMode.RAISE_ONLY, 1, HIGH),
                stock(List.of(), List.of(), List.of(parent(A, ZERO, 1))), validFields(catalog, field),
                new CropPolicy(10, 20, 2, true, false, true, List.of()), catalog));
        assertEquals(CropPlanStatus.BLOCKED, expansionDisabled.status());
        assertTrue(expansionDisabled.missing().contains("expansion:" + A.canonical()));
        assertTrue(expansionDisabled.rounds().isEmpty());

        BreedingPlan retained = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(A, CropPlanMode.RAISE_ONLY, 1, HIGH), stock, validFields(catalog, field),
                new CropPolicy(10, 20, 2, true, true, true, List.of()), catalog));
        assertEquals(CropPlanStatus.BLOCKED, retained.status());
        assertTrue(retained.missing().contains("parent-retention:" + A.canonical()));
        assertTrue(retained.rounds().isEmpty());
        assertTrue(retained.diagnostics().stream().anyMatch(d -> d.code().equals(CropPlanDiagnostic.MISSING_PARENT)));
    }

    @Test
    void fieldEvaluationAndMissingFieldsBlockRatherThanAssumeAirIsFarmland() {
        CropCatalog catalog = catalog(A);
        CropGoal goal = new CropGoal(A, CropPlanMode.RAISE_ONLY, 1, HIGH);
        CropStock stock = stock(List.of(), List.of(), List.of(parent(A, HIGH, 2)));
        // already satisfied would bypass fields; use low stat parents so work is required
        CropStock low = stock(List.of(), List.of(), List.of(parent(A, ZERO, 2)));
        BreedingPlan none = CropPlanner.plan(new CropPlanRequest(goal, low, CropFieldModel.unverified(FieldSet.empty()),
                policy(10, 20, 2), catalog));
        assertEquals(CropPlanStatus.BLOCKED, none.status());
        assertTrue(none.missing().contains("field:none"));
        assertTrue(none.diagnostics().stream().anyMatch(d -> d.code().equals(CropPlanDiagnostic.FIELD_UNAVAILABLE)));

        CropField f = field("field-a", 10, 0, 2);
        CropFieldModel unverified = new CropFieldModel(FieldSet.of(f), Map.of());
        BreedingPlan unverifiedPlan = CropPlanner.plan(new CropPlanRequest(goal, low, unverified,
                policy(10, 20, 2), catalog));
        assertEquals(CropPlanStatus.BLOCKED, unverifiedPlan.status());
        assertTrue(unverifiedPlan.missing().contains("field-unverified:field-a"));

        CropFieldModel invalid = new CropFieldModel(FieldSet.of(f), Map.of("field-a",
                evaluation(catalog, f, FieldEvaluation.Status.INVALID, null)));
        BreedingPlan invalidPlan = CropPlanner.plan(new CropPlanRequest(goal, low, invalid,
                policy(10, 20, 2), catalog));
        assertEquals(CropPlanStatus.BLOCKED, invalidPlan.status());
        assertTrue(invalidPlan.missing().contains("field-unsuitable:field-a"));

        CropFieldModel stale = new CropFieldModel(FieldSet.of(f), Map.of("field-a",
                evaluation(catalog, f, FieldEvaluation.Status.VALID, "old-catalog")));
        BreedingPlan stalePlan = CropPlanner.plan(new CropPlanRequest(goal, low, stale,
                policy(10, 20, 2), catalog));
        assertEquals(CropPlanStatus.BLOCKED, stalePlan.status());
        assertTrue(stalePlan.missing().contains("field-stale:field-a"));
        assertEquals(CropPlanStatus.READY, CropPlanner.plan(new CropPlanRequest(goal, stock,
                validFields(catalog, f), policy(10, 20, 2), catalog)).status(), "qualified stock needs no field work");
    }

    @Test
    void acquireNewExpandsParentsAndUsesCatalogMutationWithoutProbabilityClaim() {
        CropCatalog catalog = catalog(List.of(species(A), species(B), species(T)),
                List.of(rule("rule-aa-t", A, A, T, ZERO)));
        CropField f1 = field("field-1", 10, 0, 2);
        CropField f2 = field("field-2", 30, 16, 2);
        CropStock stock = stock(List.of(), List.of(), List.of(parent(A, ZERO, 1)));
        CropPlanRequest request = request(new CropGoal(T, CropPlanMode.ACQUIRE_NEW, 1, ZERO), stock,
                validFields(catalog, f1, f2), catalog);
        BreedingPlan plan = CropPlanner.plan(request);
        assertEquals(CropPlanStatus.READY, plan.status(), plan.diagnostics().toString());
        assertEquals(List.of(CropPlanAction.EXPAND_PARENT, CropPlanAction.CROSS_MUTATION),
                actions(plan));
        BreedingRound cross = plan.rounds().get(1);
        assertEquals(T, cross.target());
        assertEquals(Set.of(A), Set.copyOf(cross.parents().stream().map(p -> p.species()).toList()));
        assertTrue(cross.uncertainties().contains(CropUncertainty.MUTATION_UNCERTAIN));
        assertTrue(cross.uncertainties().contains(CropUncertainty.PARENT_LOSS_RISK));
        assertTrue(cross.expectation().contains("randomness"));
        assertTrue(plan.rounds().stream().allMatch(r -> r.plannedOffspring() == 1));
        assertEquals("field-1", plan.rounds().get(0).fieldId());
        assertEquals("field-2", plan.rounds().get(1).fieldId());
        assertEquals(2, plan.budget().usedFields());
        assertEquals(plan, CropPlanner.plan(request));
    }

    @Test
    void mutationRuleMinParentStatsNeedRaiseAndMissingRouteIsBlocked() {
        CropCatalog catalog = catalog(List.of(species(A), species(B), species(T)),
                List.of(rule("rule-stats", A, B, T, CropStats.of(3, 0, 0))));
        CropField f = field("field-1", 0, 0, 2);
        CropStock lowParents = stock(List.of(), List.of(), List.of(parent(A, ZERO, 2), parent(B, ZERO, 2)));
        BreedingPlan plan = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.ACQUIRE_NEW, 1, ZERO), lowParents, validFields(catalog, f),
                policy(20, 40, 2), catalog));
        assertEquals(CropPlanStatus.READY, plan.status(), plan.diagnostics().toString());
        assertEquals(List.of(CropPlanAction.RAISE, CropPlanAction.RAISE, CropPlanAction.CROSS_MUTATION), actions(plan));
        BreedingRound cross = plan.rounds().get(2);
        assertTrue(cross.parents().stream().allMatch(p -> p.stats().meets(CropStats.of(3, 0, 0))));
        assertTrue(cross.parents().stream().allMatch(p -> p.stats().growth() == 3));

        CropCatalog noRoute = catalog(List.of(species(A), species(B), species(T)), List.of());
        BreedingPlan blocked = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.CROSS_AND_RAISE, 1, HIGH),
                stock(List.of(), List.of(), List.of(parent(A, HIGH, 2))), validFields(catalog, f),
                policy(20, 40, 2), noRoute));
        assertEquals(CropPlanStatus.BLOCKED, blocked.status());
        assertTrue(blocked.missing().contains("mutation-route:" + T.canonical()));
        assertTrue(blocked.rounds().isEmpty());
        assertTrue(blocked.diagnostics().stream().anyMatch(d -> d.code().equals(CropPlanDiagnostic.MISSING_ROUTE)));

        BreedingPlan missingTargetCatalog = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.ACQUIRE_NEW, 1, ZERO),
                stock(List.of(), List.of(), List.of(parent(A, ZERO, 2))), validFields(catalog, f),
                policy(20, 40, 2), catalog(List.of(species(A)), List.of())));
        assertEquals(CropPlanStatus.BLOCKED, missingTargetCatalog.status());
        assertTrue(missingTargetCatalog.missing().contains("catalog-unavailable:" + T.canonical()));
    }

    @Test
    void crossAndRaiseVsRaiseOnlyKeepModeBoundaries() {
        CropCatalog catalog = catalog(List.of(species(A), species(B), species(T)),
                List.of(rule("rule-ab-t", A, B, T, ZERO)));
        CropField f1 = field("field-1", 0, 0, 2);
        CropField f2 = field("field-2", 1, 16, 2);
        CropStock onlyTargetLow = stock(List.of(), List.of(), List.of(parent(T, ZERO, 2)));
        BreedingPlan raiseOnly = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.RAISE_ONLY, 1, HIGH), onlyTargetLow, validFields(catalog, f1, f2),
                policy(20, 40, 2), catalog));
        assertEquals(CropPlanStatus.READY, raiseOnly.status());
        assertEquals(List.of(CropPlanAction.RAISE), actions(raiseOnly));
        assertTrue(raiseOnly.rounds().get(0).uncertainties().contains(CropUncertainty.STAT_UNCERTAIN));
        assertTrue(raiseOnly.rounds().get(0).target().equals(T));

        CropStock targetMissing = stock(List.of(), List.of(), List.of(parent(A, ZERO, 2)));
        BreedingPlan raiseOnlyMissing = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.RAISE_ONLY, 1, HIGH), targetMissing, validFields(catalog, f1, f2),
                policy(20, 40, 2), catalog));
        assertEquals(CropPlanStatus.BLOCKED, raiseOnlyMissing.status(), "RAISE_ONLY must not use a mutation route");
        assertTrue(raiseOnlyMissing.missing().contains("parent:" + T.canonical()));
        assertTrue(raiseOnlyMissing.rounds().isEmpty());

        CropStock parents = stock(List.of(), List.of(), List.of(parent(A, ZERO, 2), parent(B, ZERO, 2)));
        BreedingPlan crossRaise = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.CROSS_AND_RAISE, 1, HIGH), parents, validFields(catalog, f1, f2),
                policy(20, 40, 2), catalog));
        assertEquals(CropPlanStatus.READY, crossRaise.status(), crossRaise.diagnostics().toString());
        assertEquals(List.of(CropPlanAction.CROSS_MUTATION, CropPlanAction.EXPAND_PARENT, CropPlanAction.RAISE),
                actions(crossRaise));
        assertTrue(crossRaise.uncertainties().contains(CropUncertainty.MUTATION_UNCERTAIN));
        assertTrue(crossRaise.uncertainties().contains(CropUncertainty.STAT_UNCERTAIN));
    }

    @Test
    void batchCountsAccessibleStockExpandsOneParentAndRetainsLastSeed() {
        CropCatalog catalog = catalog(T);
        CropField f1 = field("field-1", 0, 0, 2);
        CropField f2 = field("field-2", 1, 16, 2);
        CropStock oneParent = stock(List.of(), List.of(plant(T, ZERO, 1)), List.of());
        BreedingPlan plan = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.BATCH, 3, ZERO), oneParent, validFields(catalog, f1, f2),
                new CropPolicy(20, 40, 2, true, true, true, List.of()), catalog));
        assertEquals(CropPlanStatus.READY, plan.status());
        assertEquals(List.of(CropPlanAction.EXPAND_PARENT, CropPlanAction.BATCH_REPRODUCE), actions(plan));
        assertEquals("field-1", plan.rounds().get(0).fieldId());
        assertEquals("field-2", plan.rounds().get(1).fieldId());
        assertTrue(plan.rounds().get(1).uncertainties().contains(CropUncertainty.DROP_UNCERTAIN));
        assertEquals(3, plan.rounds().size() + 1, "two planned rounds bring a 1-parent stock to the requested total 3");

        CropStock oneSeed = stock(List.of(seed(T, ZERO, 1)), List.of(), List.of());
        BreedingPlan retained = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.BATCH, 2, ZERO), oneSeed, validFields(catalog, f1, f2),
                new CropPolicy(20, 40, 2, true, true, true, List.of()), catalog));
        assertEquals(CropPlanStatus.BLOCKED, retained.status());
        assertTrue(retained.missing().contains("parent-retention:" + T.canonical()));
        assertTrue(retained.rounds().isEmpty());
        BreedingPlan planted = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.BATCH, 2, ZERO), oneSeed, validFields(catalog, f1, f2),
                new CropPolicy(20, 40, 2, false, true, true, List.of()), catalog));
        assertEquals(CropPlanStatus.READY, planted.status());
        assertEquals(List.of(CropPlanAction.EXPAND_SEED, CropPlanAction.EXPAND_PARENT), actions(planted));

        BreedingPlan noStock = CropPlanner.plan(new CropPlanRequest(
                new CropGoal(T, CropPlanMode.BATCH, 2, ZERO), CropStock.empty(), validFields(catalog, f1, f2),
                policy(20, 40, 2), catalog));
        assertEquals(CropPlanStatus.BLOCKED, noStock.status());
        assertTrue(noStock.missing().contains("parent:" + T.canonical()));
    }

    @Test
    void budgetsReturnExplicitUncertainStopInsteadOfImpossibleAndUseFieldPriorityOverride() {
        CropCatalog catalog = catalog(T);
        CropField low = field("z-low", 90, 0, 2);
        CropField high = field("a-high", 1, 16, 2);
        CropField mid = field("m-mid", 40, 32, 2);
        CropStock stock = stock(List.of(), List.of(), List.of(parent(T, ZERO, 2)));
        CropGoal goal = new CropGoal(T, CropPlanMode.BATCH, 6, ZERO);
        CropPlanRequest ordered = new CropPlanRequest(goal, stock, validFields(catalog, low, high, mid),
                new CropPolicy(20, 40, 3, true, true, true, List.of("m-mid", "z-low")), catalog);
        BreedingPlan plan = CropPlanner.plan(ordered);
        assertEquals(CropPlanStatus.READY, plan.status(), plan.diagnostics().toString());
        assertEquals(4, plan.rounds().size(), "from two parents to total six needs four planned offspring");
        assertEquals(List.of("m-mid", "z-low", "a-high", "m-mid"),
                plan.rounds().stream().map(BreedingRound::fieldId).toList());
        assertTrue(plan.rounds().stream().allMatch(r -> r.action() == CropPlanAction.BATCH_REPRODUCE));
        assertEquals(plan, CropPlanner.plan(ordered));

        BreedingPlan truncated = CropPlanner.plan(new CropPlanRequest(goal, stock, validFields(catalog, low, high, mid),
                new CropPolicy(2, 2, 1, true, true, true, List.of()), catalog));
        assertEquals(CropPlanStatus.UNCERTAIN, truncated.status());
        assertTrue(truncated.budget().exhausted());
        assertEquals(2, truncated.budget().usedNodes());
        assertEquals(2, truncated.rounds().size());
        assertTrue(truncated.diagnostics().stream().anyMatch(d -> d.code().equals(CropPlanDiagnostic.BUDGET_EXHAUSTED)));
        assertFalse(truncated.missing().isEmpty());

        BreedingPlan stopped = CropPlanner.plan(new CropPlanRequest(goal, stock, validFields(catalog, low, high, mid),
                new CropPolicy(0, 10, 1, true, true, true, List.of()), catalog));
        assertEquals(CropPlanStatus.STOP, stopped.status());
        assertTrue(stopped.missing().contains("budget:max-rounds"));
        assertTrue(stopped.rounds().isEmpty());
    }
}
