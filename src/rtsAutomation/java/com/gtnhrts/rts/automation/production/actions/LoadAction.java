package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** LOAD inventory/fuel/catalyst/tool key by key with readback and a single receipt per deposit. */
public final class LoadAction {
    private LoadAction() { }

    static MachineActionResult execute(MachineActionRequest request, MachineActionPorts ports,
            MachineActionExecutor executor) {
        MachineActionResult guard = MachineActionExecutor.preflight(MachineActionKind.LOAD, request, ports);
        if (guard != null) return guard;
        Map<String, Integer> planned;
        try {
            planned = MachineActionExecutor.plannedInputs(request);
        } catch (ArithmeticException overflow) {
            return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.TRANSITION_ILLEGAL,
                    ActionEvidence.of("reason", "planned_amount_overflow"), request.tick());
        }
        Optional<MachineActionPorts.MachineObservation> initial = ports.observe(request.stationId());
        if (initial.isEmpty() || !initial.get().available()) {
            return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE,
                    ActionEvidence.of("reason", "machine_observation_unknown"), request.tick());
        }
        MachineActionPorts.MachineObservation obs = initial.get();
        String stationProblem = stationProblem(obs, request);
        if (stationProblem != null) {
            return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.STATION_UNAVAILABLE, ActionEvidence.of("reason", stationProblem),
                    request.tick());
        }
        Map<String, Integer> shared = request.spec().sharedInputShares();
        if (!shared.isEmpty()) {
            PortClaim claim = authorizedClaim(request);
            if (claim == null || !obs.explicitSharedGroups().contains(claim.groupId())) {
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, List.of(),
                        MachineActionExecutor.TOPOLOGY_UNKNOWN,
                        ActionEvidence.of("reason", "shared_group_not_explicit_or_unknown"), request.tick());
            }
            for (String key : shared.keySet()) {
                if (!planned.containsKey(key)) {
                    return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED,
                            List.of(), MachineActionExecutor.TRANSITION_ILLEGAL,
                            ActionEvidence.of("reason", "shared_key_not_in_recipe_plan"), request.tick());
                }
            }
        }
        LinkedHashMap<String, Integer> targets = new LinkedHashMap<>();
        for (String key : planned.keySet()) targets.put(key, shared.getOrDefault(key, planned.get(key)));
        LinkedHashMap<String, Integer> remaining = new LinkedHashMap<>();
        int alreadyTotal = 0;
        for (Map.Entry<String, Integer> target : targets.entrySet()) {
            boolean isShared = shared.containsKey(target.getKey());
            int already = isShared ? 0 : obs.inputs().getOrDefault(target.getKey(), 0);
            alreadyTotal += already;
            int need = Math.max(0, target.getValue() - already);
            if (need > 0) remaining.put(target.getKey(), need);
        }
        if (remaining.isEmpty()) {
            return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.CONFIRMED, List.of(),
                    "", ActionEvidence.of("alreadyLoaded", alreadyTotal, "planned", targetTotal(targets)),
                    request.tick());
        }
        ActionEvidence base = ActionEvidence.of("alreadyLoaded", alreadyTotal, "planned", targetTotal(targets));
        if (request.spec().sourceRef() == null) {
            return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.TOPOLOGY_UNKNOWN,
                    base.with("reason", "source_binding_missing"), request.tick());
        }
        List<Receipt> receipts = new ArrayList<>();
        int loaded = 0;
        for (Map.Entry<String, Integer> needEntry : remaining.entrySet()) {
            String key = needEntry.getKey();
            int need = needEntry.getValue();
            MachineActionResult checkpoint = MachineActionExecutor.preflight(MachineActionKind.LOAD, request, ports);
            if (checkpoint != null) {
                if (!receipts.isEmpty()) {
                    return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            base.with("loaded", loaded).with("stopped_by", "preflight"), request.tick());
                }
                return checkpoint;
            }
            Optional<StorageSnapshot> foundSource = ports.readSource(request.spec().sourceRef(), request.tick());
            SourceCheck source = source(foundSource.orElse(null), key, request.tick());
            if (source.unknown()) {
                ActionEvidence evidence = base.with("loaded", loaded).with("source", source.state());
                if (!receipts.isEmpty()) {
                    return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            evidence.with("cause", MachineActionExecutor.RECEIPT_STALE), request.tick());
                }
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, receipts,
                        MachineActionExecutor.RECEIPT_STALE, evidence, request.tick());
            }
            if (source.available() <= 0L) {
                ActionEvidence evidence = base.with("loaded", loaded).with("available", 0L).with("needed", need);
                if (!receipts.isEmpty()) {
                    return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            evidence.with("cause", MachineActionExecutor.SHORTAGE), request.tick());
                }
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, receipts,
                        MachineActionExecutor.SHORTAGE, evidence, request.tick());
            }
            int take = (int) Math.min((long) need, source.available());
            MachineActionPorts.Actuation act;
            try {
                act = ports.actuator().perform(MachineActionKind.LOAD, request, key, take, Map.of());
            } catch (RuntimeException unavailable) {
                act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_exception", "true"));
            }
            if (act == null) act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_null", "true"));
            String sourceRef = "actuator:" + request.stationId();
            if (act.status() == MachineActionPorts.Actuation.Status.REJECTED) {
                String code = execCode(act.code(), MachineActionExecutor.STATION_BUSY);
                Receipt failed = ReceiptFactory.receipt(request, ReceiptKind.LOAD, key, take, 0,
                        ReceiptStatus.FAILED, sourceRef, request.tick(),
                        ActionEvidence.of("reason", "actuator_rejected").withAll(act.evidence()));
                receipts.add(failed);
                if (receipts.size() > 1) {
                    return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            base.with("loaded", loaded).with("cause", code), request.tick());
                }
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.FAILED, receipts,
                        code, base.with("loaded", loaded).with("cause", code), request.tick());
            }
            if (act.status() == MachineActionPorts.Actuation.Status.UNCERTAIN) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.LOAD, key, take, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        ActionEvidence.of("reason", "deposit_unknown").withAll(act.evidence())));
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED,
                        base.with("loaded", loaded).with("pending_key", key), request.tick());
            }
            Optional<MachineActionPorts.MachineObservation> readback = ports.observe(request.stationId());
            if (readback.isEmpty() || !readback.get().available()) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.LOAD, key, take, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        ActionEvidence.of("reason", "readback_unavailable").withAll(act.evidence())));
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED,
                        base.with("loaded", loaded).with("pending_key", key), request.tick());
            }
            MachineActionPorts.MachineObservation after = readback.get();
            int beforeCount = obs.inputs().getOrDefault(key, 0);
            int afterCount = after.inputs().getOrDefault(key, 0);
            int delta = afterCount - beforeCount;
            int reported = act.observed().getOrDefault(key, 0);
            ActionEvidence depositEvidence = ActionEvidence.of("reported", reported, "readback_delta", delta,
                    "shared", shared.containsKey(key)).withAll(act.evidence());
            if (delta < 0 || reported < 0 || reported > take) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.LOAD, key, take, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        depositEvidence.with("reason", "contradictory_readback")));
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED,
                        base.with("loaded", loaded).with("pending_key", key), request.tick());
            }
            int confirmed = Math.min(Math.min(reported, delta), take);
            if (confirmed <= 0) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.LOAD, key, take, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        depositEvidence.with("reason", "readback_not_confirmed")));
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED,
                        base.with("loaded", loaded).with("pending_key", key), request.tick());
            }
            loaded += confirmed;
            if (confirmed < take) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.LOAD, key, take, confirmed,
                        ReceiptStatus.PARTIAL, sourceRef, request.tick(), depositEvidence));
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.PARTIAL,
                        receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                        base.with("loaded", loaded).with("remaining", take - confirmed), request.tick());
            }
            receipts.add(ReceiptFactory.receipt(request, ReceiptKind.LOAD, key, take, confirmed,
                    ReceiptStatus.CONFIRMED, sourceRef, request.tick(), depositEvidence));
            obs = after;
            if (take < need) {
                return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.PARTIAL,
                        receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                        base.with("loaded", loaded).with("remaining", need - take), request.tick());
            }
        }
        return MachineActionExecutor.result(MachineActionKind.LOAD, request, ActionOutcome.CONFIRMED, receipts, "",
                base.with("loaded", loaded).with("verified", "fresh_readback"), request.tick());
    }

    private static int targetTotal(Map<String, Integer> targets) {
        int total = 0;
        for (int value : targets.values()) total = Math.addExact(total, value);
        return total;
    }

    private static String stationProblem(MachineActionPorts.MachineObservation obs, MachineActionRequest request) {
        RecipeConditions c = request.recipe().conditions();
        if (!obs.stationId().equals(request.stationId())) return "observation_station_mismatch";
        if (!obs.structureOk()) return "structure_not_yes";
        if (c.requireMaintenance() && !obs.maintenanceOk()) return "maintenance_not_ok";
        if (obs.tier() < c.minTier()) return "tier_insufficient";
        if (obs.heatK() < c.requiredHeatK()) return "heat_insufficient";
        if (c.cleanroom() && !obs.cleanroom()) return "cleanroom_unavailable";
        if (!c.allowedMachineIds().isEmpty() && !c.allowedMachineIds().contains(obs.machineId())) {
            return "machine_id_not_allowed";
        }
        return null;
    }

    static PortClaim authorizedClaim(MachineActionRequest request) {
        for (PortClaim claim : request.claims()) {
            if (claim.kind() == com.gtnhrts.rts.api.plan.ClaimKind.LOAD
                    && claim.state() == com.gtnhrts.rts.api.plan.ClaimState.HELD
                    && claim.orderId().equals(request.orderId()) && claim.stageIndex() == request.stageIndex()
                    && !claim.ports().isEmpty()) return claim;
        }
        return null;
    }

    static String execCode(String code, String fallback) {
        if (code == null) return fallback;
        return switch (code) {
            case MachineActionExecutor.SHORTAGE, MachineActionExecutor.STATION_UNAVAILABLE,
                    MachineActionExecutor.STATION_BUSY, MachineActionExecutor.PORT_BUSY,
                    MachineActionExecutor.TOPOLOGY_UNKNOWN, MachineActionExecutor.RECEIPT_UNCONFIRMED,
                    MachineActionExecutor.RECEIPT_PARTIAL, MachineActionExecutor.RECEIPT_STALE,
                    MachineActionExecutor.OUTPUT_INCOMPLETE, MachineActionExecutor.OWNERSHIP_AMBIGUOUS,
                    MachineActionExecutor.WAIT_TIMEOUT, MachineActionExecutor.NEEDS_ATTENTION,
                    MachineActionExecutor.TRANSITION_ILLEGAL -> code;
            default -> fallback;
        };
    }

    private record SourceCheck(long available, boolean unknown, String state) { }

    private static SourceCheck source(StorageSnapshot snapshot, String key, long tick) {
        if (snapshot == null) return new SourceCheck(0L, true, "missing");
        if (snapshot.confidence() != Confidence.CONFIRMED && snapshot.confidence() != Confidence.OBSERVED) {
            return new SourceCheck(0L, true, "confidence_unknown");
        }
        if (snapshot.observedAt() > tick) return new SourceCheck(0L, true, "future_observation");
        long available = 0L;
        for (StorageEntry entry : snapshot.entries()) {
            if (!entry.key().canonical().equals(key) || entry.unit() != entry.key().unit()) continue;
            if (entry.confidence() != Confidence.CONFIRMED && entry.confidence() != Confidence.OBSERVED) {
                return new SourceCheck(0L, true, "entry_confidence_unknown");
            }
            if (entry.observedAt() > tick) return new SourceCheck(0L, true, "future_entry");
            available = Math.addExact(available, entry.amount());
        }
        return new SourceCheck(available, false, "known");
    }
}
