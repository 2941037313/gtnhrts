package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

/** Pure read-only projection of the authoritative BuildPlan; never recalculates anchor, transform, array offsets or costs. */
public record HologramPlanMapping(String planId, String planHash, String sourceHash, long worldRevision,
        int dimension, GridPos anchorCell, Pivot pivot, Transform transform, ArraySpec array,
        HologramProjection projection, List<MaterialLine> materials, List<StepLine> steps) {
    public record MaterialLine(ItemKey item, int amount) {
        public MaterialLine {
            Objects.requireNonNull(item, "item");
            if (amount < 0) throw new IllegalArgumentException("amount must be >= 0");
        }
    }
    public record StepLine(int stepIndex, BuildStepKind kind, int cellCount, boolean atomic,
            Set<Integer> dependsOn, List<MaterialLine> materials) {
        public StepLine {
            if (stepIndex < 0) throw new IllegalArgumentException("stepIndex must be >= 0");
            Objects.requireNonNull(kind, "kind");
            if (cellCount < 0) throw new IllegalArgumentException("cellCount must be >= 0");
            dependsOn = Collections.unmodifiableSet(new TreeSet<>(Objects.requireNonNull(dependsOn, "dependsOn")));
            materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
        }
    }
    public HologramPlanMapping {
        planId = planId == null ? "" : planId;
        planHash = planHash == null ? "" : planHash;
        sourceHash = sourceHash == null ? "" : sourceHash;
        Objects.requireNonNull(anchorCell, "anchorCell");
        Objects.requireNonNull(pivot, "pivot");
        Objects.requireNonNull(transform, "transform");
        Objects.requireNonNull(array, "array");
        Objects.requireNonNull(projection, "projection");
        materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
    }
    public static HologramPlanMapping from(BuildPlan plan) {
        Objects.requireNonNull(plan, "plan");
        if (plan.planId().isBlank() || plan.sourceHash().isBlank() || plan.planHash().isBlank())
            throw new IllegalArgumentException("plan identity/hash must not be blank");
        TreeSet<String> canonical = new TreeSet<>();
        LinkedHashMap<ItemKey, Integer> totals = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : plan.materialCost().entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() < 0) throw new IllegalArgumentException("invalid plan material cost");
            totals.put(e.getKey(), e.getValue());
        }
        List<MaterialLine> materials = materialLines(totals);
        List<BuildStep> sortedSteps = new ArrayList<>(plan.steps());
        sortedSteps.sort(Comparator.comparingInt(BuildStep::index));
        Set<Integer> indices = new HashSet<>();
        for (BuildStep step : sortedSteps) if (!indices.add(step.index())) throw new IllegalArgumentException("duplicate step index");
        int expectedIndex = 0;
        for (BuildStep step : sortedSteps) {
            if (step.index() != expectedIndex) throw new IllegalArgumentException("non-contiguous step indexes");
            expectedIndex++;
            for (Integer dep : step.dependsOn()) if (!indices.contains(dep) || dep >= step.index())
                throw new IllegalArgumentException("invalid step dependency");
        }
        List<HologramProjection.Cell> cells = new ArrayList<>();
        List<StepLine> stepLines = new ArrayList<>();
        for (BuildStep step : sortedSteps) {
            LinkedHashMap<ItemKey, Integer> stepMaterials = new LinkedHashMap<>(step.materialCost());
            stepLines.add(new StepLine(step.index(), step.kind(), step.cells().size(), step.atomic(),
                    step.dependsOn(), materialLines(stepMaterials)));
            for (PlacementCell cell : step.cells()) {
                cells.add(new HologramProjection.Cell(step.index(), cell.target(), cell.sourceLocal(), cell.copyIndex(),
                        cell.action(), cell.expectedBlockId(), cell.expectedMeta(), cell.expectedConfig(), cell.role(), cell.group()));
            }
        }
        Optional<GridPos> min = Optional.empty(), max = Optional.empty();
        if (!cells.isEmpty()) {
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (HologramProjection.Cell cell : cells) {
                GridPos t = cell.target();
                minX = Math.min(minX, t.x()); minY = Math.min(minY, t.y()); minZ = Math.min(minZ, t.z());
                maxX = Math.max(maxX, t.x()); maxY = Math.max(maxY, t.y()); maxZ = Math.max(maxZ, t.z());
            }
            min = Optional.of(new GridPos(minX, minY, minZ));
            max = Optional.of(new GridPos(maxX, maxY, maxZ));
        }
        return new HologramPlanMapping(plan.planId(), plan.planHash(), plan.sourceHash(), plan.worldRevision(),
                plan.dimension(), plan.anchorCell(), plan.pivot(), plan.transform(), plan.array(),
                new HologramProjection(min, max, cells), materials, stepLines);
    }
    private static List<MaterialLine> materialLines(Map<ItemKey, Integer> amounts) {
        List<MaterialLine> out = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> e : amounts.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() < 0) throw new IllegalArgumentException("invalid material cost");
            out.add(new MaterialLine(e.getKey(), e.getValue()));
        }
        out.sort(Comparator.comparing(m -> m.item().canonical()));
        return out;
    }
}
