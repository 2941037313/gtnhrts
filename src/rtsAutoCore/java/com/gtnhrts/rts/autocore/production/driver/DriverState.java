package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Pure immutable driver snapshot; transient bindings are never part of persistence. */
public record DriverState(ProductionOrder order, String planId, String planHash, List<StageRun> stages,
        boolean stopNewActions, long lastProgressTick) {
    public DriverState {
        Objects.requireNonNull(order, "order");
        planId = planId == null ? "" : planId; planHash = planHash == null ? "" : planHash;
        stages = List.copyOf(Objects.requireNonNull(stages, "stages"));
        if (lastProgressTick < 0L) throw new IllegalArgumentException("lastProgressTick");
        for (int i = 0; i < stages.size(); i++) if (stages.get(i).stageIndex() != i) throw new IllegalArgumentException("stage order");
    }
    public DriverState withOrder(ProductionOrder next) { return new DriverState(next, planId, planHash, stages, stopNewActions, lastProgressTick); }
    public DriverState withPlan(Plan plan) {
        Objects.requireNonNull(plan, "plan"); PlanId id = plan.id();
        return new DriverState(order, id.value(), plan.planHash(), stages, stopNewActions, lastProgressTick);
    }
    public DriverState withStages(List<StageRun> next, long tick) {
        return new DriverState(order, planId, planHash, next, stopNewActions, Math.max(lastProgressTick, tick));
    }
    public DriverState withStop(boolean stop) { return new DriverState(order, planId, planHash, stages, stop, lastProgressTick); }
    public Optional<StageRun> activeStage() {
        for (StageRun s : stages) if (s.state() != StageState.DONE && s.state() != StageState.CANCELLED) return Optional.of(s);
        return Optional.empty();
    }
    public boolean allStagesDone() { return !stages.isEmpty() && stages.stream().allMatch(s -> s.state() == StageState.DONE); }
}
