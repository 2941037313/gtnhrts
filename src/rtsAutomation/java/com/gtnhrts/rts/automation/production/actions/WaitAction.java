package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.plan.MachinePhase;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Read-only WAIT clock/counters: no actuator calls, no progress writes, no automatic retries. */
public final class WaitAction {
    private static final class WaitState {
        long startTick;
        long lastTick;
        long waitedTicks;
        int idleTicks;
        String signature;
        long revision;
        boolean diagnosed;
        boolean everProgress;
    }
    private final LinkedHashMap<String, WaitState> states = new LinkedHashMap<>();

    WaitAction() { }

    MachineActionResult execute(MachineActionRequest request, MachineActionPorts ports) {
        MachineActionResult guard = MachineActionExecutor.preflight(MachineActionKind.WAIT, request, ports);
        if (guard != null) {
            states.remove(request.actionId());
            return guard;
        }
        Optional<MachineActionPorts.MachineObservation> found = ports.observe(request.stationId());
        if (found.isEmpty() || !found.get().available()) {
            states.remove(request.actionId());
            return MachineActionExecutor.result(MachineActionKind.WAIT, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "machine_unavailable_or_unknown"), request.tick());
        }
        MachineActionPorts.MachineObservation obs = found.get();
        if (!obs.stationId().equals(request.stationId())) {
            states.remove(request.actionId());
            return MachineActionExecutor.result(MachineActionKind.WAIT, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "observation_station_mismatch"), request.tick());
        }
        String signature = signature(obs);
        WaitState state = states.get(request.actionId());
        boolean diagnostic = false;
        if (state == null) {
            state = new WaitState();
            state.startTick = request.tick();
            state.lastTick = request.tick();
            state.signature = signature;
            state.revision = obs.revision();
            state.idleTicks = 1;
            states.put(request.actionId(), state);
        } else {
            if (obs.revision() < state.revision) {
                states.remove(request.actionId());
                return MachineActionExecutor.result(MachineActionKind.WAIT, request, ActionOutcome.FAILED, List.of(),
                        MachineActionExecutor.RECEIPT_STALE,
                        ActionEvidence.of("reason", "revision_regressed", "waited_ticks", state.waitedTicks),
                        request.tick());
            }
            long delta = Math.max(1L, request.tick() - state.lastTick);
            state.waitedTicks = Math.addExact(state.waitedTicks, delta);
            state.lastTick = request.tick();
            state.revision = obs.revision();
            if (signature.equals(state.signature)) {
                state.idleTicks = (int) Math.min(Integer.MAX_VALUE, state.idleTicks + delta);
            } else {
                state.signature = signature;
                state.idleTicks = 0;
                state.diagnosed = false;
                state.everProgress = true;
            }
        }
        ActionEvidence evidence = ActionEvidence.of("waited_ticks", state.waitedTicks, "idle_ticks",
                state.idleTicks, "progress", obs.progress());
        if (obs.phase() == MachinePhase.DONE || obs.phase() == MachinePhase.COLLECT
                || (!obs.running() && request.recipe().durationTicks() > 0
                && obs.progress() >= request.recipe().durationTicks())) {
            states.remove(request.actionId());
            return MachineActionExecutor.result(MachineActionKind.WAIT, request, ActionOutcome.CONFIRMED, List.of(),
                    "", evidence.with("observation", "machine_completed").with("read_only", "true"),
                    request.tick());
        }
        String confirmedReason = blocker(obs);
        if (!confirmedReason.isEmpty() && state.idleTicks >= request.spec().idleFailTicks()) {
            states.remove(request.actionId());
            String code = blockerCode(confirmedReason);
            return MachineActionExecutor.result(MachineActionKind.WAIT, request, ActionOutcome.FAILED, List.of(),
                    code, evidence.with("reason", confirmedReason), request.tick());
        }
        if (state.waitedTicks >= request.spec().machineWaitTimeoutTicks()) {
            states.remove(request.actionId());
            return MachineActionExecutor.result(MachineActionKind.WAIT, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.WAIT_TIMEOUT,
                    evidence.with("reason", "machine_wait_timeout"), request.tick());
        }
        if (!state.diagnosed && state.idleTicks >= request.spec().idleDiagnoseTicks()) {
            state.diagnosed = true;
            diagnostic = true;
        }
        if (diagnostic) evidence = evidence.with("diagnostic_idle", "true").with("diagnostic_ticks", state.idleTicks);
        evidence = evidence.with("observation", "waiting").with("read_only", "true");
        return MachineActionExecutor.result(MachineActionKind.WAIT, request, ActionOutcome.UNCONFIRMED, List.of(),
                MachineActionExecutor.RECEIPT_UNCONFIRMED, evidence, request.tick());
    }

    private static String signature(MachineActionPorts.MachineObservation obs) {
        StringBuilder out = new StringBuilder();
        out.append(obs.phase().name()).append('|').append(obs.running()).append('|').append(obs.progress());
        obs.outputs().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> out.append('|').append(e.getKey()).append('=').append(e.getValue()));
        return out.toString();
    }

    private static String blocker(MachineActionPorts.MachineObservation obs) {
        if (!obs.blocker().isEmpty()) return obs.blocker();
        if (!obs.powered()) return "power_loss";
        if (!obs.structureOk()) return "structure_invalid";
        if (obs.phase() == MachinePhase.FAILED) return "machine_failed";
        return "";
    }

    private static String blockerCode(String reason) {
        return switch (reason) {
            case "missing_input", "input_missing", "fuel_exhausted" -> MachineActionExecutor.SHORTAGE;
            case "output_full", "output_blocked" -> MachineActionExecutor.OUTPUT_INCOMPLETE;
            default -> MachineActionExecutor.STATION_UNAVAILABLE;
        };
    }
}
