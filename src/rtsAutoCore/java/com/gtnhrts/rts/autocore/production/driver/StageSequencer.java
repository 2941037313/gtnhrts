package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Pure legal stage transitions from C05 §3; no stage may skip or revive a terminal row. */
public final class StageSequencer {
    public static final List<StageState> LINEAR = List.of(StageState.PENDING, StageState.READY, StageState.CLAIMED,
            StageState.LOADING, StageState.CONFIGURING, StageState.STARTING, StageState.WAITING, StageState.COLLECTING,
            StageState.DRAINING, StageState.RELEASING, StageState.DONE);
    public boolean canTransition(StageState from, StageState to) {
        if (from == null || to == null) return false;
        if (from == to) return true;
        if (from == StageState.FAILED || from == StageState.CANCELLED || from == StageState.DONE) return false;
        if (to == StageState.FAILED || to == StageState.CANCELLED) return true;
        int a = LINEAR.indexOf(from), b = LINEAR.indexOf(to);
        return a >= 0 && b == a + 1;
    }
    public StageState next(StageState current) {
        int i = LINEAR.indexOf(current);
        return current == StageState.RELEASING ? StageState.DONE : i < 0 || current == StageState.DONE ? current : LINEAR.get(i + 1);
    }
    public StageRun move(StageRun stage, StageState to, long tick) {
        Objects.requireNonNull(stage, "stage");
        if (!canTransition(stage.state(), to)) throw new IllegalArgumentException("RTS-EXEC-030 illegal stage transition");
        return new StageRun(stage.stageIndex(), stage.planStageId(), stage.planGeneration(), to, stage.assignedStation(),
                stage.deviation(), stage.machineRun(), stage.receipts(), stage.retryCount());
    }
    public List<StageRun> planStages(Plan plan, OrderState orderState) {
        Objects.requireNonNull(plan, "plan"); Objects.requireNonNull(orderState, "orderState");
        if (plan.status() != PlanStatus.READY) throw new IllegalArgumentException("RTS-EXEC-018 plan not READY");
        List<StageRun> stages = new ArrayList<>();
        for (PlanStage stage : plan.stages()) stages.add(new StageRun(stage.index(), stage.stageId(),
                (int) plan.generation(), StageState.PENDING, Optional.empty(), Optional.empty(), Optional.empty(), List.of(), 0));
        return List.copyOf(stages);
    }
    public int firstPending(List<StageRun> stages) {
        for (StageRun s : stages) if (s.state() != StageState.DONE) return s.stageIndex();
        return -1;
    }
}
