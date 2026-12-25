package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** CONFIGURE circuit/mode/facing/recipe via the neutral host actuator, never consuming a tool. */
public final class ConfigureAction {
    private static final List<String> REQUIRED_KEYS = List.of("circuit", "mode", "facing", "recipe");
    private ConfigureAction() { }

    static MachineActionResult execute(MachineActionRequest request, MachineActionPorts ports) {
        MachineActionResult guard = MachineActionExecutor.preflight(MachineActionKind.CONFIGURE, request, ports);
        if (guard != null) return guard;
        Map<String, String> desired = request.spec().configuration();
        if (!desired.keySet().containsAll(REQUIRED_KEYS)) {
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.TRANSITION_ILLEGAL,
                    ActionEvidence.of("reason", "configuration_incomplete"), request.tick());
        }
        if (!desired.get("recipe").equals(request.run().recipeRef())) {
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.TRANSITION_ILLEGAL,
                    ActionEvidence.of("reason", "configuration_recipe_not_planned"), request.tick());
        }
        RecipeConditions conditions = request.recipe().conditions();
        if (conditions.requiredCircuit() >= 0
                && !desired.get("circuit").equals(Integer.toString(conditions.requiredCircuit()))) {
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "configured_circuit_not_required"), request.tick());
        }
        Optional<MachineActionPorts.MachineObservation> initial = ports.observe(request.stationId());
        if (initial.isEmpty() || !initial.get().available()) {
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "machine_observation_unknown"), request.tick());
        }
        MachineActionPorts.MachineObservation obs = initial.get();
        if (!obs.stationId().equals(request.stationId()) || !obs.structureOk()
                || (conditions.requireMaintenance() && !obs.maintenanceOk())
                || obs.tier() < conditions.minTier() || obs.heatK() < conditions.requiredHeatK()
                || (conditions.cleanroom() && !obs.cleanroom())
                || (!conditions.allowedMachineIds().isEmpty()
                && !conditions.allowedMachineIds().contains(obs.machineId()))) {
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "station_or_recipe_condition_mismatch"), request.tick());
        }
        if (matches(obs.configuration(), desired)) {
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.CONFIRMED,
                    List.of(), "", ActionEvidence.of("alreadyConfigured", "true", "mode", desired.get("mode")),
                    request.tick());
        }
        if (conditions.requiredCircuit() >= 0 && !obs.availableCircuits().contains(conditions.requiredCircuit())) {
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.FAILED,
                    List.of(), MachineActionExecutor.SHORTAGE,
                    ActionEvidence.of("reason", "required_circuit_missing",
                            "circuit", conditions.requiredCircuit()), request.tick());
        }
        String sourceRef = "actuator:" + request.stationId();
        MachineActionPorts.Actuation act;
        try {
            act = ports.actuator().perform(MachineActionKind.CONFIGURE, request, "configuration", 1, desired);
        } catch (RuntimeException unavailable) {
            act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_exception", "true"));
        }
        if (act == null) act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_null", "true"));
        if (act.status() == MachineActionPorts.Actuation.Status.REJECTED) {
            String code = LoadAction.execCode(act.code(), MachineActionExecutor.STATION_BUSY);
            Receipt failed = ReceiptFactory.receipt(request, ReceiptKind.CONFIGURE, "configuration", 1, 0,
                    ReceiptStatus.FAILED, sourceRef, request.tick(),
                    ActionEvidence.of("reason", "configure_rejected").withAll(act.evidence()));
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.FAILED,
                    List.of(failed), code, ActionEvidence.of("cause", code), request.tick());
        }
        if (act.status() == MachineActionPorts.Actuation.Status.UNCERTAIN) {
            Receipt pending = ReceiptFactory.receipt(request, ReceiptKind.CONFIGURE, "configuration", 1, 0,
                    ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                    ActionEvidence.of("reason", "configure_unknown").withAll(act.evidence()));
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.UNCONFIRMED,
                    List.of(pending), MachineActionExecutor.RECEIPT_UNCONFIRMED,
                    ActionEvidence.of("pending_key", "configuration"), request.tick());
        }
        Optional<MachineActionPorts.MachineObservation> readback = ports.observe(request.stationId());
        if (readback.isEmpty() || !readback.get().available()
                || !matches(readback.get().configuration(), desired)) {
            Receipt pending = ReceiptFactory.receipt(request, ReceiptKind.CONFIGURE, "configuration", 1, 0,
                    ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                    ActionEvidence.of("reason", "configuration_readback_unconfirmed").withAll(act.evidence()));
            return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.UNCONFIRMED,
                    List.of(pending), MachineActionExecutor.RECEIPT_UNCONFIRMED,
                    ActionEvidence.of("pending_key", "configuration"), request.tick());
        }
        ActionEvidence evidence = ActionEvidence.of("circuit_not_consumed", "true", "mode", desired.get("mode"),
                "facing", desired.get("facing"), "recipe", desired.get("recipe")).withAll(act.evidence());
        Receipt confirmed = ReceiptFactory.receipt(request, ReceiptKind.CONFIGURE, "configuration", 1, 1,
                ReceiptStatus.CONFIRMED, sourceRef, request.tick(), evidence);
        return MachineActionExecutor.result(MachineActionKind.CONFIGURE, request, ActionOutcome.CONFIRMED,
                List.of(confirmed), "", evidence.with("verified", "fresh_readback"), request.tick());
    }

    private static boolean matches(Map<String, String> observed, Map<String, String> desired) {
        for (String key : REQUIRED_KEYS) if (!desired.get(key).equals(observed.get(key))) return false;
        return true;
    }
}
