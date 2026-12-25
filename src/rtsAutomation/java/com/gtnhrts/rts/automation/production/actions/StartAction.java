package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** START only after read-only config/input/fuel/output checks; already-running is never re-clicked. */
public final class StartAction {
    private StartAction() { }

    static MachineActionResult execute(MachineActionRequest request, MachineActionPorts ports) {
        MachineActionResult guard = MachineActionExecutor.preflight(MachineActionKind.START, request, ports);
        if (guard != null) return guard;
        Map<String, String> desired = request.spec().configuration();
        if (!desired.keySet().containsAll(List.of("circuit", "mode", "facing", "recipe"))) {
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.TRANSITION_ILLEGAL,
                    ActionEvidence.of("reason", "start_without_complete_configuration"), request.tick());
        }
        RecipeConditions conditions = request.recipe().conditions();
        if (!desired.get("recipe").equals(request.run().recipeRef())
                || (conditions.requiredCircuit() >= 0
                && !desired.get("circuit").equals(Integer.toString(conditions.requiredCircuit())))) {
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "configuration_not_for_planned_recipe"), request.tick());
        }
        Optional<MachineActionPorts.MachineObservation> initial = ports.observe(request.stationId());
        if (initial.isEmpty() || !initial.get().available()) {
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "machine_observation_unknown"), request.tick());
        }
        MachineActionPorts.MachineObservation obs = initial.get();
        String stationProblem = stationProblem(obs, request);
        if (stationProblem != null) {
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE, ActionEvidence.of("reason", stationProblem),
                    request.tick());
        }
        if (!desiredMatches(obs.configuration(), desired)) {
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "configuration_mismatch"), request.tick());
        }
        if (obs.running()) {
            if (obs.recipeMatches() && obs.recipeRef().equals(request.run().recipeRef())) {
                return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.CONFIRMED,
                        List.of(), "", ActionEvidence.of("alreadyRunning", "true", "recipe", obs.recipeRef(),
                                "progress", obs.progress()), request.tick());
            }
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_BUSY,
                    ActionEvidence.of("reason", "machine_running_different_recipe"), request.tick());
        }
        Map<String, Integer> planned = MachineActionExecutor.plannedInputs(request);
        int missing = 0;
        for (Map.Entry<String, Integer> need : planned.entrySet()) {
            if (obs.inputs().getOrDefault(need.getKey(), 0) < need.getValue()) missing++;
        }
        if (missing > 0) {
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.SHORTAGE,
                    ActionEvidence.of("reason", "planned_inputs_or_fuel_not_loaded", "missing_keys", missing),
                    request.tick());
        }
        if (obs.outputBlocked() || !obs.outputCapacityAvailable()) {
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.OUTPUT_INCOMPLETE,
                    ActionEvidence.of("reason", "output_capacity_or_blocker", "blocker",
                            obs.blocker().isEmpty() ? "capacity" : obs.blocker()), request.tick());
        }
        String key = request.run().recipeRef();
        String sourceRef = "actuator:" + request.stationId();
        MachineActionPorts.Actuation act;
        try {
            act = ports.actuator().perform(MachineActionKind.START, request, key, 1, Map.of());
        } catch (RuntimeException unavailable) {
            act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_exception", "true"));
        }
        if (act == null) act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_null", "true"));
        if (act.status() == MachineActionPorts.Actuation.Status.REJECTED) {
            String code = LoadAction.execCode(act.code(), MachineActionExecutor.STATION_BUSY);
            Receipt failed = ReceiptFactory.receipt(request, ReceiptKind.START, key, 1, 0, ReceiptStatus.FAILED,
                    sourceRef, request.tick(),
                    ActionEvidence.of("reason", "start_rejected").withAll(act.evidence()));
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.FAILED,
                    List.of(failed), code, ActionEvidence.of("cause", code), request.tick());
        }
        if (act.status() == MachineActionPorts.Actuation.Status.UNCERTAIN) {
            Receipt pending = ReceiptFactory.receipt(request, ReceiptKind.START, key, 1, 0,
                    ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                    ActionEvidence.of("reason", "start_unknown").withAll(act.evidence()));
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.UNCONFIRMED,
                    List.of(pending), MachineActionExecutor.RECEIPT_UNCONFIRMED,
                    ActionEvidence.of("pending_key", key), request.tick());
        }
        Optional<MachineActionPorts.MachineObservation> readback = ports.observe(request.stationId());
        if (readback.isEmpty() || !readback.get().available() || !readback.get().running()
                || !readback.get().recipeMatches()
                || !readback.get().recipeRef().equals(request.run().recipeRef())) {
            Receipt pending = ReceiptFactory.receipt(request, ReceiptKind.START, key, 1, 0,
                    ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                    ActionEvidence.of("reason", "running_readback_unconfirmed").withAll(act.evidence()));
            return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.UNCONFIRMED,
                    List.of(pending), MachineActionExecutor.RECEIPT_UNCONFIRMED,
                    ActionEvidence.of("pending_key", key), request.tick());
        }
        ActionEvidence evidence = ActionEvidence.of("alreadyRunning", "false", "recipe", readback.get().recipeRef(),
                "progress", readback.get().progress()).withAll(act.evidence());
        Receipt confirmed = ReceiptFactory.receipt(request, ReceiptKind.START, key, 1, 1, ReceiptStatus.CONFIRMED,
                sourceRef, request.tick(), evidence);
        return MachineActionExecutor.result(MachineActionKind.START, request, ActionOutcome.CONFIRMED,
                List.of(confirmed), "", evidence.with("verified", "fresh_running_readback"), request.tick());
    }

    private static String stationProblem(MachineActionPorts.MachineObservation obs, MachineActionRequest request) {
        RecipeConditions c = request.recipe().conditions();
        if (!obs.stationId().equals(request.stationId())) return "observation_station_mismatch";
        if (!obs.structureOk()) return "structure_not_ready";
        if (c.requireMaintenance() && !obs.maintenanceOk()) return "maintenance_not_ok";
        if (obs.tier() < c.minTier()) return "tier_insufficient";
        if (obs.heatK() < c.requiredHeatK()) return "heat_insufficient";
        if (c.cleanroom() && !obs.cleanroom()) return "cleanroom_unavailable";
        if (!c.allowedMachineIds().isEmpty() && !c.allowedMachineIds().contains(obs.machineId())) {
            return "machine_id_not_allowed";
        }
        if (!obs.powered()) return "power_not_available";
        return null;
    }

    private static boolean desiredMatches(Map<String, String> observed, Map<String, String> desired) {
        for (String key : List.of("circuit", "mode", "facing", "recipe")) {
            if (!desired.get(key).equals(observed.get(key))) return false;
        }
        return true;
    }
}
