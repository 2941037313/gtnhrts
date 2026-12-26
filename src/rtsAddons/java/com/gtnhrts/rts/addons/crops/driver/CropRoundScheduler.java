package com.gtnhrts.rts.addons.crops.driver;

import com.gtnhrts.rts.addons.crops.plan.BreedingPlan;
import com.gtnhrts.rts.addons.crops.plan.BreedingRound;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Pure bounded round choice over fresh observed field facts; waiting never guesses maturity from ticks. */
public final class CropRoundScheduler {
    public enum Kind { ACT, WAIT, REPLAN, COMPLETE, BLOCKED }

    /** Host observation port record; loaded/ready/occupied come from actual current field/plant facts. */
    public record FieldStatus(String fieldId, boolean loaded, boolean ready, boolean occupied, long nextCheckTick) {
        public FieldStatus {
            Objects.requireNonNull(fieldId, "fieldId");
            if (fieldId.isBlank() || nextCheckTick < 0) throw new IllegalArgumentException("invalid field status");
        }
    }

    public record Decision(Kind kind, Optional<Integer> roundIndex, Optional<BreedingRound> round,
            Optional<FieldStatus> field, long wakeAtTick, int diagnosticCode) {
        public Decision {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(roundIndex, "roundIndex");
            Objects.requireNonNull(round, "round");
            Objects.requireNonNull(field, "field");
            if (diagnosticCode != 0 && (diagnosticCode < 201 || diagnosticCode > 208)) {
                throw new IllegalArgumentException("invalid diagnostic code");
            }
        }

        public static Decision act(int index, BreedingRound round, FieldStatus field) {
            return new Decision(Kind.ACT, Optional.of(index), Optional.of(round), Optional.of(field), 0L, 0);
        }

        public static Decision wait(long wakeAtTick, FieldStatus field) {
            return new Decision(Kind.WAIT, Optional.empty(), Optional.empty(), Optional.of(field), wakeAtTick, 0);
        }

        public static Decision replan(int diagnosticCode) {
            return new Decision(Kind.REPLAN, Optional.empty(), Optional.empty(), Optional.empty(), 0L,
                    diagnosticCode);
        }

        public static Decision complete() {
            return new Decision(Kind.COMPLETE, Optional.empty(), Optional.empty(), Optional.empty(), 0L, 0);
        }

        public static Decision blocked(int diagnosticCode) {
            return new Decision(Kind.BLOCKED, Optional.empty(), Optional.empty(), Optional.empty(), 0L,
                    diagnosticCode);
        }
    }

    private CropRoundScheduler() {
    }

    public static Decision next(BreedingPlan plan, List<FieldStatus> statuses, Set<Integer> completedRounds, long tick,
            CropWaitPolicy waitPolicy) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(statuses, "statuses");
        Objects.requireNonNull(completedRounds, "completedRounds");
        Objects.requireNonNull(waitPolicy, "waitPolicy");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        if (!plan.ready()) return Decision.blocked(CropDriverDiagnostics.PLAN_INFEASIBLE);
        List<BreedingRound> rounds = plan.rounds();
        if (rounds.isEmpty()) return Decision.complete();
        boolean anyRemaining = false;
        boolean sawConflict = false;
        List<FieldQueue.Work> ready = new ArrayList<>();
        List<FieldQueue.Work> waiting = new ArrayList<>();
        java.util.LinkedHashMap<Integer, FieldStatus> fields = new java.util.LinkedHashMap<>();
        for (int index = 0; index < rounds.size(); index++) {
            if (completedRounds.contains(index)) continue;
            anyRemaining = true;
            BreedingRound round = rounds.get(index);
            FieldStatus field = find(statuses, round.fieldId());
            if (field == null || !field.loaded()) return Decision.replan(CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT);
            fields.putIfAbsent(index, field);
            if (field.occupied()) {
                sawConflict = true;
                continue;
            }
            if (field.ready()) {
                ready.add(new FieldQueue.Work(field.fieldId(), priority(round), index, tick));
            } else {
                waiting.add(new FieldQueue.Work(field.fieldId(), priority(round), index, field.nextCheckTick()));
            }
        }
        if (!anyRemaining) return Decision.complete();
        Optional<FieldQueue.Work> chosen = FieldQueue.nextReady(ready, Set.of(), tick);
        if (chosen.isPresent()) {
            FieldQueue.Work work = chosen.get();
            int index = work.sequence();
            return Decision.act(index, rounds.get(index), fields.get(index));
        }
        List<FieldQueue.Work> pending = FieldQueue.waiting(waiting, Set.of(), tick);
        if (!pending.isEmpty()) {
            long earliest = pending.get(0).readyAtTick();
            FieldQueue.Work first = pending.get(0);
            BreedingRound round = rounds.get(first.sequence());
            FieldStatus field = fields.get(first.sequence());
            return Decision.wait(waitPolicy.wakeAt(tick, earliest), field);
        }
        if (sawConflict) return Decision.replan(CropDriverDiagnostics.FIELD_OR_PARENT_CONFLICT);
        return Decision.replan(CropDriverDiagnostics.PLAN_INFEASIBLE);
    }

    private static int priority(BreedingRound round) {
        String gate = round.waitFor();
        if ("outcome".equals(gate)) return 1;
        if ("growth".equals(gate)) return 2;
        return 3;
    }

    private static FieldStatus find(List<FieldStatus> statuses, String fieldId) {
        for (FieldStatus status : statuses) {
            if (status != null && status.fieldId().equals(fieldId)) return status;
        }
        return null;
    }
}
