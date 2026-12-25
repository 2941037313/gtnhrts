package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

/**
 * Single material allocation algorithm: only PLACE/REPLACE/CONFIGURE pending cells participate;
 * each step contributes its whole materialCost if it has pending cells and deducts the whole step
 * atomically from the running pool. A failed step is degraded without deducting its cost.
 */
public final class ProjectionMaterialAllocator {
    public record Result(List<ProjectionCell> cells, Map<ItemKey, Integer> required,
            Map<ItemKey, Integer> available, Map<ItemKey, Integer> missing, boolean materialKnown) { }
    private ProjectionMaterialAllocator() { }
    public static Result allocate(Collection<ProjectionCell> input, Collection<BuildStep> steps, ProjectionStock stock) {
        Objects.requireNonNull(input, "input"); Objects.requireNonNull(steps, "steps"); Objects.requireNonNull(stock, "stock");
        List<ProjectionCell> cells = new ArrayList<>(input);
        TreeMap<Integer, BuildStep> stepByIndex = new TreeMap<>();
        for (BuildStep step : steps) stepByIndex.put(step.index(), step);
        TreeMap<ItemKey, Integer> required = new TreeMap<>(ProjectionRules.ITEM_ORDER);
        LinkedHashMap<Integer, List<Integer>> pendingByStep = new LinkedHashMap<>();
        for (int i = 0; i < cells.size(); i++) {
            ProjectionCell cell = cells.get(i);
            if (!needsMaterial(cell)) continue;
            List<Integer> pending = pendingByStep.computeIfAbsent(cell.stepIndex(), k -> new ArrayList<>());
            pending.add(i);
        }
        for (Integer stepIndex : new TreeSet<>(pendingByStep.keySet())) {
            BuildStep step = stepByIndex.get(stepIndex);
            if (step == null) continue;
            for (Map.Entry<ItemKey, Integer> e : step.materialCost().entrySet())
                required.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        TreeMap<ItemKey, Integer> available = new TreeMap<>(ProjectionRules.ITEM_ORDER);
        if (stock.known()) for (Map.Entry<ItemKey, Integer> e : stock.confirmedAvailable().entrySet()) available.put(e.getKey(), e.getValue());
        TreeMap<ItemKey, Integer> pool = new TreeMap<>(available);
        boolean known = stock.known();
        for (Integer stepIndex : new TreeSet<>(pendingByStep.keySet())) {
            List<Integer> pendingIndices = pendingByStep.get(stepIndex);
            if (!known) {
                for (int i : pendingIndices) cells.set(i, degraded(cells.get(i), ProjectionReason.STOCK_UNKNOWN, "stock-unknown"));
                continue;
            }
            Map<ItemKey, Integer> cost = stepByIndex.get(stepIndex).materialCost();
            boolean sufficient = true;
            for (Map.Entry<ItemKey, Integer> e : cost.entrySet()) {
                if (pool.getOrDefault(e.getKey(), 0) < e.getValue()) { sufficient = false; break; }
            }
            if (sufficient) {
                for (Map.Entry<ItemKey, Integer> e : cost.entrySet()) {
                    if (e.getValue() > 0) pool.put(e.getKey(), pool.get(e.getKey()) - e.getValue());
                }
            } else {
                String detail = "missing_material:step=" + stepIndex;
                for (int i : pendingIndices) cells.set(i, degraded(cells.get(i), ProjectionReason.MISSING_MATERIAL, detail));
            }
        }
        TreeMap<ItemKey, Integer> missing = new TreeMap<>(ProjectionRules.ITEM_ORDER);
        for (Map.Entry<ItemKey, Integer> e : required.entrySet())
            missing.put(e.getKey(), Math.max(0, e.getValue() - available.getOrDefault(e.getKey(), 0)));
        return new Result(List.copyOf(cells), sorted(required), sorted(available), sorted(missing), known);
    }
    private static boolean needsMaterial(ProjectionCell cell) {
        if (cell.action() != CellAction.PLACE && cell.action() != CellAction.REPLACE && cell.action() != CellAction.CONFIGURE)
            return false;
        return cell.status() == ProjectionStatus.PLACEABLE || cell.status() == ProjectionStatus.CONFIG_MISMATCH;
    }
    private static ProjectionCell degraded(ProjectionCell cell, ProjectionReason reason, String detail) {
        return new ProjectionCell(cell.target(), cell.sourceLocal(), cell.copyIndex(), cell.stepIndex(), cell.stepKind(),
                cell.action(), cell.expectedBlockId(), cell.expectedMeta(), cell.expectedConfig(), cell.role(), cell.group(),
                ProjectionStatus.MISSING_MATERIAL, reason, ProjectionRules.codeFor(reason), detail);
    }
    private static Map<ItemKey, Integer> sorted(TreeMap<ItemKey, Integer> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
