package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/** COLLECT baseline-delta for this order only: never scans old goods or withdraws other owners' increments. */
public final class CollectAction {
    private CollectAction() { }

    static MachineActionResult execute(MachineActionRequest request, MachineActionPorts ports,
            MachineActionExecutor executor) {
        MachineActionResult guard = MachineActionExecutor.preflight(MachineActionKind.COLLECT, request, ports);
        if (guard != null) return guard;
        Optional<MachineActionPorts.MachineObservation> initial = ports.observe(request.stationId());
        if (initial.isEmpty() || !initial.get().available()) {
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.UNCONFIRMED,
                    List.of(), MachineActionExecutor.RECEIPT_UNCONFIRMED,
                    ActionEvidence.of("reason", "output_readback_unknown", "replay", "forbidden"), request.tick());
        }
        MachineActionPorts.MachineObservation obs = initial.get();
        if (!obs.stationId().equals(request.stationId())) {
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.STALE, List.of(),
                    MachineActionExecutor.RECEIPT_STALE,
                    ActionEvidence.of("reason", "observation_station_mismatch"), request.tick());
        }
        ActionEvidence ownership = ownershipProblem(request, obs);
        if (ownership != null) {
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.FAILED, List.of(),
                    MachineActionExecutor.OWNERSHIP_AMBIGUOUS, ownership, request.tick());
        }
        Map<String, Integer> expected = request.run().expectedOutputs();
        TreeSet<String> requiredKeys = new TreeSet<>(expected.keySet());
        TreeSet<String> optionalKeys = new TreeSet<>();
        for (OutputSpec output : request.recipe().outputs()) {
            String key = output.item() != null ? output.item().canonical() : output.fluid().canonical();
            boolean guaranteed = output.role() == OutputRole.PRIMARY || output.chanceBp() == 10_000;
            if (guaranteed && !expected.containsKey(key)) {
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.FAILED,
                        List.of(), MachineActionExecutor.TRANSITION_ILLEGAL,
                        ActionEvidence.of("reason", "guaranteed_output_missing_from_expected"), request.tick());
            }
            if (!expected.containsKey(key)) optionalKeys.add(key);
        }
        for (String key : expected.keySet()) {
            if (request.recipe().outputs().stream().noneMatch(o -> (o.item() != null ? o.item().canonical()
                    : o.fluid().canonical()).equals(key))) {
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.FAILED,
                        List.of(), MachineActionExecutor.TRANSITION_ILLEGAL,
                        ActionEvidence.of("reason", "expected_output_not_in_recipe"), request.tick());
            }
        }
        for (Map.Entry<String, Integer> entry : expected.entrySet()) {
            if (request.run().receivedOutputs().getOrDefault(entry.getKey(), 0) > entry.getValue()) {
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.STALE,
                        List.of(), MachineActionExecutor.RECEIPT_STALE,
                        ActionEvidence.of("reason", "received_exceeds_expected"), request.tick());
            }
        }
        LinkedHashMap<String, Integer> wants = new LinkedHashMap<>();
        for (String key : requiredKeys) {
            int remaining = expected.get(key)
                    - request.run().receivedOutputs().getOrDefault(key, 0);
            int baseline = request.baselines().getOrDefault(key, 0);
            int delta = obs.outputs().getOrDefault(key, 0) - baseline;
            if (delta < 0) {
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.STALE,
                        List.of(), MachineActionExecutor.RECEIPT_STALE,
                        ActionEvidence.of("reason", "negative_output_delta"), request.tick());
            }
            int want = Math.min(remaining, delta);
            if (want > 0) wants.put(key, want);
        }
        for (String key : optionalKeys) {
            int baseline = request.baselines().getOrDefault(key, 0);
            int delta = obs.outputs().getOrDefault(key, 0) - baseline;
            if (delta < 0) {
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.STALE,
                        List.of(), MachineActionExecutor.RECEIPT_STALE,
                        ActionEvidence.of("reason", "negative_extra_delta"), request.tick());
            }
            if (delta > 0) wants.put(key, delta);
        }
        int requiredRemaining = 0;
        boolean anyDelta = !wants.isEmpty();
        for (String key : requiredKeys) requiredRemaining += expected.get(key)
                - request.run().receivedOutputs().getOrDefault(key, 0);
        if (!anyDelta) {
            if (requiredRemaining > 0) {
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.BLOCKED,
                        List.of(), MachineActionExecutor.OUTPUT_INCOMPLETE,
                        ActionEvidence.of("reason", "no_new_output_for_required_remaining",
                                "blocked", "true", "blocker_code", MachineActionExecutor.OUTPUT_INCOMPLETE),
                        request.tick());
            }
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.CONFIRMED,
                    List.of(), "", ActionEvidence.of("alreadyCollected", "true", "read_only", "true"),
                    request.tick());
        }
        if (obs.outputBlocked() || !obs.outputCapacityAvailable()) {
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.BLOCKED, List.of(),
                    MachineActionExecutor.OUTPUT_INCOMPLETE,
                    ActionEvidence.of("reason", "output_or_destination_blocked", "blocked", "true",
                            "blocker_code", MachineActionExecutor.OUTPUT_INCOMPLETE), request.tick());
        }
        List<Receipt> receipts = new ArrayList<>();
        ActionEvidence base = ActionEvidence.of("baseline_scope", "this_order_only");
        int requiredOutstanding = 0;
        for (String requiredKey : requiredKeys) {
            requiredOutstanding += Math.max(0, expected.get(requiredKey)
                    - request.run().receivedOutputs().getOrDefault(requiredKey, 0));
        }
        for (Map.Entry<String, Integer> wantEntry : wants.entrySet()) {
            String key = wantEntry.getKey();
            MachineActionResult checkpoint = MachineActionExecutor.preflight(MachineActionKind.COLLECT, request, ports);
            if (checkpoint != null) {
                if (!receipts.isEmpty()) {
                    return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            base.with("stopped_by", "preflight"), request.tick());
                }
                return checkpoint;
            }
            Optional<MachineActionPorts.MachineObservation> beforeOpt = ports.observe(request.stationId());
            if (beforeOpt.isEmpty() || !beforeOpt.get().available()) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, wantEntry.getValue(), 0,
                        ReceiptStatus.UNCONFIRMED, "actuator:" + request.stationId(), request.tick(),
                        base.with("reason", "pre_collect_read_unknown")));
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED, base.with("pending_key", key),
                        request.tick());
            }
            MachineActionPorts.MachineObservation before = beforeOpt.get();
            ActionEvidence ownerAgain = ownershipProblem(request, before);
            if (ownerAgain != null) {
                if (!receipts.isEmpty()) {
                    return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            base.with("cause", MachineActionExecutor.OWNERSHIP_AMBIGUOUS), request.tick());
                }
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.FAILED,
                        receipts, MachineActionExecutor.OWNERSHIP_AMBIGUOUS, ownerAgain, request.tick());
            }
            if (before.outputBlocked() || !before.outputCapacityAvailable()) {
                if (!receipts.isEmpty()) {
                    return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            base.with("blocker_code", MachineActionExecutor.OUTPUT_INCOMPLETE), request.tick());
                }
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.BLOCKED,
                        receipts, MachineActionExecutor.OUTPUT_INCOMPLETE,
                        base.with("blocked", "true", "reason", "destination_blocked"), request.tick());
            }
            int baseline = request.baselines().getOrDefault(key, 0);
            int currentDelta = before.outputs().getOrDefault(key, 0) - baseline;
            if (currentDelta < 0) {
                Receipt pending = ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, wantEntry.getValue(), 0,
                        ReceiptStatus.UNCONFIRMED, "actuator:" + request.stationId(), request.tick(),
                        base.with("reason", "negative_delta_at_collect"));
                receipts.add(pending);
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.STALE,
                        receipts, MachineActionExecutor.RECEIPT_STALE,
                        base.with("cause", MachineActionExecutor.RECEIPT_STALE), request.tick());
            }
            int want = Math.min(wantEntry.getValue(), currentDelta);
            if (want <= 0) continue;
            MachineActionPorts.Actuation act;
            try {
                act = ports.actuator().perform(MachineActionKind.COLLECT, request, key, want, Map.of());
            } catch (RuntimeException unavailable) {
                act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_exception", "true"));
            }
            if (act == null) act = MachineActionPorts.Actuation.uncertain(ActionEvidence.of("actuation_null", "true"));
            String sourceRef = "actuator:" + request.stationId();
            if (act.status() == MachineActionPorts.Actuation.Status.REJECTED) {
                String code = LoadAction.execCode(act.code(), MachineActionExecutor.PORT_BUSY);
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, want, 0,
                        ReceiptStatus.FAILED, sourceRef, request.tick(),
                        base.with("reason", "collect_rejected").withAll(act.evidence())));
                if (code.equals(MachineActionExecutor.OUTPUT_INCOMPLETE)) {
                    ActionOutcome outcome = receipts.size() > 1 ? ActionOutcome.PARTIAL : ActionOutcome.BLOCKED;
                    String resultCode = receipts.size() > 1 ? MachineActionExecutor.RECEIPT_PARTIAL
                            : MachineActionExecutor.OUTPUT_INCOMPLETE;
                    return MachineActionExecutor.result(MachineActionKind.COLLECT, request, outcome, receipts,
                            resultCode, base.with("blocked", "true", "blocker_code", code), request.tick());
                }
                if (receipts.size() > 1) {
                    return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.PARTIAL,
                            receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                            base.with("cause", code), request.tick());
                }
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.FAILED,
                        receipts, code, base.with("cause", code), request.tick());
            }
            if (act.status() == MachineActionPorts.Actuation.Status.UNCERTAIN) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, want, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        base.with("reason", "withdraw_unknown").withAll(act.evidence())));
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED,
                        base.with("pending_key", key), request.tick());
            }
            Optional<MachineActionPorts.MachineObservation> afterOpt = ports.observe(request.stationId());
            if (afterOpt.isEmpty() || !afterOpt.get().available()) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, want, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        base.with("reason", "withdraw_readback_unavailable").withAll(act.evidence())));
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED, base.with("pending_key", key),
                        request.tick());
            }
            MachineActionPorts.MachineObservation after = afterOpt.get();
            ActionEvidence ownerAfter = ownershipProblem(request, after);
            int beforeCount = before.outputs().getOrDefault(key, 0);
            int afterCount = after.outputs().getOrDefault(key, 0);
            int decrease = beforeCount - afterCount;
            int reported = act.observed().getOrDefault(key, 0);
            ActionEvidence collectEvidence = ActionEvidence.of("reported", reported, "readback_decrease", decrease,
                    "baseline", baseline).withAll(act.evidence());
            if (ownerAfter != null || decrease < 0 || reported < 0 || reported > want) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, want, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        collectEvidence.with("reason", ownerAfter == null ? "contradictory_withdraw_readback"
                                : "ownership_changed_during_collect")));
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request,
                        ownerAfter == null ? ActionOutcome.UNCONFIRMED : ActionOutcome.PARTIAL,
                        receipts, ownerAfter == null ? MachineActionExecutor.RECEIPT_UNCONFIRMED
                                : MachineActionExecutor.RECEIPT_PARTIAL,
                        base.with("pending_key", key).with("cause", ownerAfter == null
                                ? MachineActionExecutor.RECEIPT_UNCONFIRMED : MachineActionExecutor.OWNERSHIP_AMBIGUOUS),
                        request.tick());
            }
            int confirmed = Math.min(Math.min(reported, decrease), want);
            if (confirmed <= 0) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, want, 0,
                        ReceiptStatus.UNCONFIRMED, sourceRef, request.tick(),
                        collectEvidence.with("reason", "withdraw_not_confirmed")));
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.UNCONFIRMED,
                        receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED, base.with("pending_key", key),
                        request.tick());
            }
            if (confirmed < want) {
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, want, confirmed,
                        ReceiptStatus.PARTIAL, sourceRef, request.tick(), collectEvidence));
                boolean blockedAfter = after.outputBlocked() || !after.outputCapacityAvailable();
                return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.PARTIAL,
                        receipts, MachineActionExecutor.RECEIPT_PARTIAL,
                        base.with("collected_key", key).with("collected", confirmed)
                                .with("blocker_code", blockedAfter ? MachineActionExecutor.OUTPUT_INCOMPLETE
                                        : MachineActionExecutor.RECEIPT_PARTIAL), request.tick());
            }
            receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, key, want, confirmed,
                    ReceiptStatus.CONFIRMED, sourceRef, request.tick(), collectEvidence));
            if (requiredKeys.contains(key)) requiredOutstanding -= confirmed;
            obs = after;
        }
        Optional<MachineActionPorts.MachineObservation> finalOpt = ports.observe(request.stationId());
        if (finalOpt.isEmpty() || !finalOpt.get().available()) {
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.UNCONFIRMED,
                    receipts, MachineActionExecutor.RECEIPT_UNCONFIRMED,
                    base.with("reason", "final_readback_unknown"), request.tick());
        }
        MachineActionPorts.MachineObservation finalObs = finalOpt.get();
        ActionEvidence finalOwner = ownershipProblem(request, finalObs);
        if (finalOwner != null) {
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.PARTIAL, receipts,
                    MachineActionExecutor.RECEIPT_PARTIAL,
                    base.with("cause", MachineActionExecutor.OWNERSHIP_AMBIGUOUS), request.tick());
        }
        boolean residual = false;
        for (String key : requiredKeys) {
            int baseline = request.baselines().getOrDefault(key, 0);
            if (finalObs.outputs().getOrDefault(key, 0) > baseline) residual = true;
        }
        for (String key : optionalKeys) {
            int baseline = request.baselines().getOrDefault(key, 0);
            if (finalObs.outputs().getOrDefault(key, 0) > baseline) residual = true;
        }
        if (residual || requiredOutstanding > 0 || finalObs.outputBlocked() || !finalObs.outputCapacityAvailable()) {
            boolean blocked = finalObs.outputBlocked() || !finalObs.outputCapacityAvailable();
            return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.PARTIAL, receipts,
                    MachineActionExecutor.RECEIPT_PARTIAL,
                    base.with("blocker_code", blocked ? MachineActionExecutor.OUTPUT_INCOMPLETE
                            : MachineActionExecutor.RECEIPT_PARTIAL).with("residual", residual)
                            .with("required_remaining", requiredOutstanding), request.tick());
        }
        return MachineActionExecutor.result(MachineActionKind.COLLECT, request, ActionOutcome.CONFIRMED, receipts,
                "", base.with("verified", "fresh_slot_readback"), request.tick());
    }

    private static ActionEvidence ownershipProblem(MachineActionRequest request,
            MachineActionPorts.MachineObservation obs) {
        OutputOwner expected = request.run().outputOwner();
        if (!expected.orderId().equals(request.orderId()) || expected.stageIndex() != request.stageIndex()) {
            return ActionEvidence.of("reason", "output_owner_not_this_order_stage");
        }
        PortClaim authorized = null;
        for (PortClaim claim : request.claims()) {
            if (claim.kind() == ClaimKind.COLLECT && claim.state() == ClaimState.HELD
                    && claim.orderId().equals(request.orderId()) && claim.stageIndex() == request.stageIndex()
                    && !claim.ports().isEmpty()) {
                authorized = claim;
                break;
            }
        }
        if (authorized == null || !authorized.claimId().equals(expected.claimId())) {
            return ActionEvidence.of("reason", "collect_claim_does_not_own_output",
                    "expected_claim", expected.claimId(), "authorized_claim",
                    authorized == null ? "missing" : authorized.claimId());
        }
        if (obs.outputOwner() != null && !obs.outputOwner().equals(expected)) {
            return ActionEvidence.of("reason", "observed_output_owner_mismatch");
        }
        if (obs.outputOwner() == null && obs.explicitSharedGroups().contains(authorized.groupId())) {
            return ActionEvidence.of("reason", "shared_output_owner_ambiguous");
        }
        return null;
    }
}
