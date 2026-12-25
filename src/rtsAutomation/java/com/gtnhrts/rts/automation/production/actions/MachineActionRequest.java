package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.StageRun;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable action request snapshot. Tick/deadline/cancel are explicit inputs (no clock/random).
 * ActionSpec carries plan selections and baselines that frozen MachineRun does not carry.
 */
public record MachineActionRequest(
        String orderId,
        int stageIndex,
        int planGeneration,
        String runId,
        String actionId,
        MachineRun run,
        StageRun stage,
        String stationId,
        String planStage,
        Recipe recipe,
        int batches,
        List<PortClaim> claims,
        long tick,
        long deadlineTick,
        Map<String, Integer> baselines,
        CancelToken cancel,
        ActionSpec spec) {

    /** Package-internal plan-selection extensions not present in frozen C05 MachineRun. */
    public record ActionSpec(Map<String, Integer> sharedInputShares,
            Map<String, String> configuration, StorageRef sourceRef,
            long machineWaitTimeoutTicks, int idleDiagnoseTicks, int idleFailTicks) {
        private static final Set<String> CONFIG_KEYS = Set.of("circuit", "mode", "facing", "recipe");

        public ActionSpec {
            Objects.requireNonNull(sharedInputShares, "sharedInputShares");
            Objects.requireNonNull(configuration, "configuration");
            LinkedHashMap<String, Integer> shares = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> entry : sharedInputShares.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "share key");
                Integer amount = Objects.requireNonNull(entry.getValue(), "share amount");
                if (key.isBlank() || amount <= 0) throw new IllegalArgumentException("shared share");
                shares.put(key, amount);
            }
            sharedInputShares = Collections.unmodifiableMap(shares);
            LinkedHashMap<String, String> config = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : configuration.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "config key");
                String value = Objects.requireNonNull(entry.getValue(), "config value");
                if (!CONFIG_KEYS.contains(key) || value.isBlank()) throw new IllegalArgumentException("configuration");
                config.put(key, value);
            }
            configuration = Collections.unmodifiableMap(config);
            if (machineWaitTimeoutTicks <= 0 || idleDiagnoseTicks <= 0 || idleFailTicks <= idleDiagnoseTicks
                    || idleFailTicks > machineWaitTimeoutTicks) throw new IllegalArgumentException("wait limits");
        }

        public static ActionSpec standard() {
            return new ActionSpec(Map.of(), Map.of(), null, 2400L, 60, 200);
        }

        public ActionSpec withShares(Map<String, Integer> shares) {
            return new ActionSpec(shares, configuration, sourceRef, machineWaitTimeoutTicks, idleDiagnoseTicks,
                    idleFailTicks);
        }

        public ActionSpec withConfiguration(Map<String, String> config) {
            return new ActionSpec(sharedInputShares, config, sourceRef, machineWaitTimeoutTicks, idleDiagnoseTicks,
                    idleFailTicks);
        }

        public ActionSpec withSource(StorageRef source) {
            return new ActionSpec(sharedInputShares, configuration, source, machineWaitTimeoutTicks,
                    idleDiagnoseTicks, idleFailTicks);
        }

        public ActionSpec withWaitLimits(long timeout, int diagnose, int fail) {
            return new ActionSpec(sharedInputShares, configuration, sourceRef, timeout, diagnose, fail);
        }
    }

    public MachineActionRequest {
        requireText(orderId, "orderId");
        requireText(runId, "runId");
        requireText(actionId, "actionId");
        requireText(stationId, "stationId");
        requireText(planStage, "planStage");
        if (stageIndex < 0 || planGeneration < 0 || batches < 0 || tick < 0 || deadlineTick < tick) {
            throw new IllegalArgumentException("request counters");
        }
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(recipe, "recipe");
        Objects.requireNonNull(cancel, "cancel");
        claims = List.copyOf(Objects.requireNonNull(claims, "claims"));
        LinkedHashMap<String, Integer> bases = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : Objects.requireNonNull(baselines, "baselines").entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "baseline key");
            Integer value = Objects.requireNonNull(entry.getValue(), "baseline value");
            if (key.isBlank() || value < 0) throw new IllegalArgumentException("baseline");
            bases.put(key, value);
        }
        baselines = Collections.unmodifiableMap(bases);
        spec = spec == null ? ActionSpec.standard() : spec;
        if (!run.runId().equals(runId) || !run.stationId().equals(stationId)
                || !run.recipeRef().equals(recipe.id().canonical()) || run.recipeRef().isBlank()
                || run.batches() != batches || !stage.machineRun().map(r -> r.equals(run)).orElse(false)
                || !stage.planStageId().equals(planStage) || stage.planGeneration() != planGeneration
                || stage.stageIndex() != stageIndex
                || stage.assignedStation().map(s -> !s.equals(stationId)).orElse(true)) {
            throw new IllegalArgumentException("request does not match frozen run/stage snapshot");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name);
    }

    public MachineActionRequest withTick(long newTick, long newDeadline) {
        return new MachineActionRequest(orderId, stageIndex, planGeneration, runId, actionId, run, stage, stationId,
                planStage, recipe, batches, claims, newTick, newDeadline, baselines, cancel, spec);
    }

    public MachineActionRequest withAction(String newActionId, long newTick, long newDeadline) {
        return new MachineActionRequest(orderId, stageIndex, planGeneration, runId, newActionId, run, stage,
                stationId, planStage, recipe, batches, claims, newTick, newDeadline, baselines, cancel, spec);
    }

    public MachineActionRequest withBaselines(Map<String, Integer> newBaselines) {
        return new MachineActionRequest(orderId, stageIndex, planGeneration, runId, actionId, run, stage, stationId,
                planStage, recipe, batches, claims, tick, deadlineTick, newBaselines, cancel, spec);
    }

    public MachineActionRequest withSpec(ActionSpec newSpec) {
        return new MachineActionRequest(orderId, stageIndex, planGeneration, runId, actionId, run, stage, stationId,
                planStage, recipe, batches, claims, tick, deadlineTick, baselines, cancel, newSpec);
    }
}
