package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.BeeDiagnostic;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics.SourceStatus;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeHiveState;
import com.gtnhrts.rts.addons.bees.model.BeeSourcePolicy;
import com.gtnhrts.rts.addons.bees.model.BeeSpeciesId;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure, read-only translation of a P125 hive observation into a bounded inspection. An UNKNOWN
 * hive never becomes empty/collectable/placeable; no item, mutation or product is predicted.
 */
public final class BeeHiveInspector {
    public enum Issue { UNLOADED, UNREADABLE, NO_SOURCE, SLOT_FULL, CONDITION_BLOCKED, LAST_SOURCE, OCCUPIED }
    public enum Conclusion { READY_COLLECT, READY_BREED, WAIT, BLOCKED, UNKNOWN }

    public record HiveInspection(String hiveId, WorldPos pos, int dim, boolean loaded, BeeHiveKind kind,
            BeeHiveState state, Map<BeeUnitKind, Integer> unitCounts, List<ResourceAmount> products,
            Set<Issue> issues, SourceStatus sourceStatus, long observedAtTick, Confidence confidence,
            List<BeeDiagnostic> diagnostics, Conclusion conclusion) {
        public HiveInspection {
            Objects.requireNonNull(hiveId, "hiveId");
            Objects.requireNonNull(pos, "pos");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(sourceStatus, "sourceStatus");
            if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
            Objects.requireNonNull(confidence, "confidence");
            Objects.requireNonNull(conclusion, "conclusion");
            EnumMap<BeeUnitKind, Integer> counts = new EnumMap<>(BeeUnitKind.class);
            for (BeeUnitKind unitKind : BeeUnitKind.values())
                counts.put(unitKind, Objects.requireNonNull(unitCounts.get(unitKind), "unit count"));
            unitCounts = Collections.unmodifiableMap(counts);
            products = List.copyOf(Objects.requireNonNull(products, "products"));
            EnumSet<Issue> issueCopy = EnumSet.noneOf(Issue.class);
            issueCopy.addAll(Objects.requireNonNull(issues, "issues"));
            issues = Collections.unmodifiableSet(issueCopy);
            diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        }

        public int unitTotal() {
            int total = 0;
            for (int count : unitCounts.values()) total += count;
            return total;
        }

        public long productAmount(String canonicalKey) {
            long total = 0L;
            for (ResourceAmount amount : products)
                if (amount.key().canonical().equals(canonicalKey)) total += amount.amount();
            return total;
        }

        public boolean has(Issue issue) { return issues.contains(issue); }
    }

    private BeeHiveInspector() { }

    public static HiveInspection inspect(String hiveId, BeeHiveModel model, boolean occupied) {
        return inspect(hiveId, model, occupied, null, null);
    }

    public static HiveInspection inspect(String hiveId, BeeHiveModel model, boolean occupied,
            BeeStock combinedStock, BeeSourcePolicy policy) {
        Objects.requireNonNull(hiveId, "hiveId");
        Objects.requireNonNull(model, "model");
        if (combinedStock != null) Objects.requireNonNull(policy, "policy");
        EnumSet<Issue> issues = EnumSet.noneOf(Issue.class);
        EnumMap<BeeUnitKind, Integer> counts = new EnumMap<>(BeeUnitKind.class);
        for (BeeUnitKind kind : BeeUnitKind.values()) counts.put(kind, 0);
        if (!model.loaded()) issues.add(Issue.UNLOADED);
        else if (model.kind() == BeeHiveKind.UNKNOWN || model.state() == BeeHiveState.UNKNOWN
                || !model.actionable()) issues.add(Issue.UNREADABLE);
        if (occupied && model.loaded()) issues.add(Issue.OCCUPIED);
        int actionableUnits = 0;
        if (model.loaded() && model.actionable()) {
            for (BeeUnit unit : model.units()) {
                if (!unit.actionable()) continue;
                if (!unit.identityKnown()) {
                    issues.add(Issue.UNREADABLE);
                    continue;
                }
                actionableUnits++;
                counts.merge(unit.kind(), 1, Integer::sum);
                if (combinedStock != null && protectedSource(unit, combinedStock, policy))
                    issues.add(Issue.LAST_SOURCE);
            }
            boolean violated = false;
            for (var condition : model.conditions()) if (condition.violated()) violated = true;
            if (violated) issues.add(Issue.CONDITION_BLOCKED);
            if (model.productSlotsFull()) issues.add(Issue.SLOT_FULL);
            if (combinedStock != null && actionableUnits == 0 && combinedStock.actionableUnits().isEmpty())
                issues.add(Issue.NO_SOURCE);
        }
        Conclusion conclusion;
        if (issues.contains(Issue.UNLOADED) || issues.contains(Issue.UNREADABLE)) conclusion = Conclusion.UNKNOWN;
        else if (issues.contains(Issue.OCCUPIED)) conclusion = Conclusion.BLOCKED;
        else if (issues.contains(Issue.SLOT_FULL) || issues.contains(Issue.CONDITION_BLOCKED)
                || issues.contains(Issue.LAST_SOURCE) || issues.contains(Issue.NO_SOURCE)) conclusion = Conclusion.BLOCKED;
        else if (!model.products().isEmpty()) conclusion = Conclusion.READY_COLLECT;
        else if (model.state() == BeeHiveState.EMPTY) conclusion = Conclusion.READY_BREED;
        else if (model.units().isEmpty()) conclusion = Conclusion.WAIT;
        else conclusion = Conclusion.WAIT;

        List<ResourceAmount> products = new ArrayList<>(model.products());
        products.sort(java.util.Comparator.comparing((ResourceAmount amount) -> amount.key().canonical())
                .thenComparing(amount -> amount.unit().name()).thenComparingLong(ResourceAmount::amount));
        return new HiveInspection(hiveId, model.pos(), model.dim(), model.loaded(), model.kind(), model.state(),
                counts, products, issues, model.sourceStatus(), model.observedAtTick(), model.confidence(),
                model.diagnostics(), conclusion);
    }

    private static boolean protectedSource(BeeUnit unit, BeeStock stock, BeeSourcePolicy policy) {
        BeeSpeciesId species = unit.species();
        if (species == null || !unit.identityKnown()) return false;
        if (stock.count(species, unit.kind()) <= policy.minimumFor(unit.kind())) return true;
        return policy.protectLastOfSpecies() && stock.countSpecies(species) <= 1L;
    }
}
