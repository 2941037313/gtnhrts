package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.PlacementCell;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Per-diagnostic-session progress accumulator. Only confirmed P090/placement/instruction receipts
 * with matching read-back count. No static cache, world write, optimistic count or replay.
 */
public final class BuildProgressTracker {
    public enum ConfirmationSource { P090, PLACEMENT, INSTRUCTION }
    public record Confirmation(ConfirmationSource source, String receiptId, GridPos target, int stepIndex,
            boolean confirmed, boolean readbackMatched, long revision) {
        public Confirmation {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(receiptId, "receiptId");
            Objects.requireNonNull(target, "target");
            if (receiptId.isBlank() || receiptId.length() > 128 || stepIndex < 0 || revision < 0) {
                throw new IllegalArgumentException("confirmation bounds");
            }
        }
    }
    private final BuildPlan plan;
    private final int totalSteps;
    private final int totalCells;
    private final Map<GridPos, Integer> targetStep = new LinkedHashMap<>();
    private final Set<GridPos> matched = new LinkedHashSet<>();
    public BuildProgressTracker(BuildPlan plan) {
        this.plan = Objects.requireNonNull(plan, "plan");
        this.totalSteps = plan.steps().size();
        int cells = 0;
        for (BuildStep step : plan.steps()) {
            cells += step.cells().size();
            for (PlacementCell cell : step.cells()) targetStep.putIfAbsent(cell.target(), step.index());
        }
        this.totalCells = cells;
    }
    /** Pure update; invalid/optimistic/old-revision confirmations never increase matched. */
    public synchronized BuildProgress update(long revision, long tick, Collection<Confirmation> confirmations,
            Set<GridPos> blockedNow, Set<GridPos> failedNow) {
        Objects.requireNonNull(confirmations, "confirmations");
        Objects.requireNonNull(blockedNow, "blockedNow");
        Objects.requireNonNull(failedNow, "failedNow");
        if (revision < 0 || tick < 0) throw new IllegalArgumentException("negative revision or tick");
        if (revision != plan.worldRevision()) {
            matched.clear();
            return new BuildProgress(plan.planId(), plan.planHash(), totalSteps, totalCells, 0, 0, totalCells,
                    countTargets(blockedNow), countTargets(failedNow), true, revision, tick);
        }
        for (Confirmation c : confirmations) {
            if (c == null) continue;
            Integer expectedStep = targetStep.get(c.target());
            if (c.confirmed() && c.readbackMatched() && c.revision() == revision
                    && expectedStep != null && expectedStep == c.stepIndex()) matched.add(c.target());
        }
        // A confirmed, read-back matching cell is completed even if an older failure/block was reported.
        Set<GridPos> blocked = targets(blockedNow);
        Set<GridPos> failed = targets(failedNow);
        blocked.removeAll(matched);
        failed.removeAll(matched);
        int done = matched.size();
        return new BuildProgress(plan.planId(), plan.planHash(), totalSteps, totalCells, done, done,
                totalCells - done, blocked.size(), failed.size(), false, revision, tick);
    }
    private Set<GridPos> targets(Set<GridPos> source) {
        Set<GridPos> out = new LinkedHashSet<>();
        for (GridPos pos : source) if (pos != null && targetStep.containsKey(pos) && !out.contains(pos)) out.add(pos);
        return out;
    }
    private int countTargets(Set<GridPos> source) { return targets(source).size(); }
    public synchronized int matchedCount() { return matched.size(); }
    public int totalCells() { return totalCells; }
    public int totalSteps() { return totalSteps; }
}
