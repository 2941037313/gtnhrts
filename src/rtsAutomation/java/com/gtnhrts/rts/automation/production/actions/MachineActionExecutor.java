package com.gtnhrts.rts.automation.production.actions;

import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.FuelSpec;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Receipt-driven action orchestrator. Main-thread instance scoped idempotency only: no static
 * mutable state, timers, threads, persistence ledger, claim creation/release, retry or scheduling.
 */
public final class MachineActionExecutor {
    public static final String SHORTAGE = "RTS-EXEC-003";
    public static final String STATION_UNAVAILABLE = "RTS-EXEC-004";
    public static final String STATION_BUSY = "RTS-EXEC-005";
    public static final String PORT_BUSY = "RTS-EXEC-006";
    public static final String TOPOLOGY_UNKNOWN = "RTS-EXEC-007";
    public static final String RECEIPT_UNCONFIRMED = "RTS-EXEC-008";
    public static final String RECEIPT_PARTIAL = "RTS-EXEC-009";
    public static final String RECEIPT_STALE = "RTS-EXEC-010";
    public static final String OUTPUT_INCOMPLETE = "RTS-EXEC-011";
    public static final String OWNERSHIP_AMBIGUOUS = "RTS-EXEC-012";
    public static final String WAIT_TIMEOUT = "RTS-EXEC-024";
    public static final String NEEDS_ATTENTION = "RTS-EXEC-028";
    public static final String TRANSITION_ILLEGAL = "RTS-EXEC-030";

    private final MachineActionPorts ports;
    private final LinkedHashMap<String, Entry> records = new LinkedHashMap<>();

    private static final class Entry {
        final String fingerprint;
        MachineActionResult result;
        Entry(String fingerprint, MachineActionResult result) {
            this.fingerprint = fingerprint;
            this.result = result;
        }
    }

    private final WaitAction waitAction = new WaitAction();

    public MachineActionExecutor(MachineActionPorts ports) {
        this.ports = Objects.requireNonNull(ports, "ports");
    }

    public MachineActionPorts ports() { return ports; }
    public MachineActionResult load(MachineActionRequest request) { return execute(MachineActionKind.LOAD, request); }
    public MachineActionResult configure(MachineActionRequest request) { return execute(MachineActionKind.CONFIGURE, request); }
    public MachineActionResult start(MachineActionRequest request) { return execute(MachineActionKind.START, request); }
    /** Exact P066 primitive name; overloads Object.wait by distinct parameter type. */
    public MachineActionResult wait(MachineActionRequest request) { return execute(MachineActionKind.WAIT, request); }
    public MachineActionResult waitAction(MachineActionRequest request) { return execute(MachineActionKind.WAIT, request); }
    public MachineActionResult wait_(MachineActionRequest request) { return waitAction(request); }
    public MachineActionResult collect(MachineActionRequest request) { return execute(MachineActionKind.COLLECT, request); }

    /** Alias for callers that prefer an explicit primitive noun. */
    public MachineActionResult waitFor(MachineActionRequest request) { return execute(MachineActionKind.WAIT, request); }

    public MachineActionResult execute(MachineActionKind kind, MachineActionRequest request) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(request, "request");
        String fingerprint = fingerprint(kind, request);
        Entry existing = records.get(request.actionId());
        if (existing != null) {
            if (!existing.fingerprint.equals(fingerprint)) {
                return result(kind, request, ActionOutcome.FAILED, List.of(), TRANSITION_ILLEGAL,
                        ActionEvidence.of("reason", "actionId_parameters_differ", "replay", "forbidden"),
                        request.tick());
            }
            if (kind == MachineActionKind.WAIT && existing.result.outcome() == ActionOutcome.UNCONFIRMED) {
                // WAIT is strictly read-only; continue polling the same wait action until terminal.
                MachineActionResult next = waitAction.execute(request, ports);
                existing.result = next;
                return next;
            }
            return existing.result;
        }
        Optional<MachineActionResult> recovered = recover(kind, request);
        if (recovered.isPresent() && recovered.get().outcome() == ActionOutcome.CONFIRMED) {
            records.put(request.actionId(), new Entry(fingerprint, recovered.get()));
            return recovered.get();
        }
        MachineActionResult fresh = dispatch(kind, request);
        records.put(request.actionId(), new Entry(fingerprint, fresh));
        return fresh;
    }

    private MachineActionResult dispatch(MachineActionKind kind, MachineActionRequest request) {
        return switch (kind) {
            case LOAD -> LoadAction.execute(request, ports, this);
            case CONFIGURE -> ConfigureAction.execute(request, ports);
            case START -> StartAction.execute(request, ports);
            case WAIT -> waitAction.execute(request, ports);
            case COLLECT -> CollectAction.execute(request, ports, this);
        };
    }

    /** Read-only recovery; only an observation carrying this exact action id plus matching effect confirms. */
    public MachineActionResult reconcile(MachineActionKind kind, MachineActionRequest request) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(request, "request");
        Entry existing = records.get(request.actionId());
        if (existing != null) {
            if (!existing.fingerprint.equals(fingerprint(kind, request))) {
                return result(kind, request, ActionOutcome.FAILED, List.of(), TRANSITION_ILLEGAL,
                        ActionEvidence.of("reason", "actionId_parameters_differ", "replay", "forbidden"),
                        request.tick());
            }
            if (existing.result.outcome() == ActionOutcome.UNCONFIRMED) {
                MachineActionResult old = existing.result;
                return result(kind, request, ActionOutcome.UNCONFIRMED, old.receipts(), RECEIPT_UNCONFIRMED,
                        old.evidence().with("reconcile", "read_only_cached", "replay", "forbidden"),
                        request.tick());
            }
            return existing.result;
        }
        Optional<MachineActionResult> recovered = recover(kind, request);
        if (recovered.isPresent() && recovered.get().outcome() == ActionOutcome.CONFIRMED) {
            records.put(request.actionId(), new Entry(fingerprint(kind, request), recovered.get()));
            return recovered.get();
        }
        return result(kind, request, ActionOutcome.UNCONFIRMED, List.of(), RECEIPT_UNCONFIRMED,
                ActionEvidence.of("reconcile", "no_readonly_proof", "replay", "forbidden"), request.tick());
    }

    private Optional<MachineActionResult> recover(MachineActionKind kind, MachineActionRequest request) {
        Optional<MachineActionPorts.MachineObservation> found = ports.observe(request.stationId());
        if (found.isEmpty() || !found.get().available()) return Optional.empty();
        MachineActionPorts.MachineObservation obs = found.get();
        if (!obs.lastActionId().equals(request.actionId())) return Optional.empty();
        List<Receipt> receipts = new ArrayList<>();
        ActionEvidence recovered = ActionEvidence.of("reconcile", "confirmed_readback");
        switch (kind) {
            case LOAD -> {
                Map<String, Integer> planned = plannedInputs(request);
                for (Map.Entry<String, Integer> need : planned.entrySet()) {
                    int observed = obs.inputs().getOrDefault(need.getKey(), 0);
                    if (observed < need.getValue()) return Optional.empty();
                    receipts.add(ReceiptFactory.receipt(request, ReceiptKind.LOAD, need.getKey(),
                            need.getValue(), need.getValue(), ReceiptStatus.CONFIRMED,
                            "readback:" + request.stationId(), request.tick(), recovered));
                }
            }
            case CONFIGURE -> {
                Map<String, String> desired = request.spec().configuration();
                if (!desired.keySet().containsAll(List.of("circuit", "mode", "facing", "recipe"))) return Optional.empty();
                for (Map.Entry<String, String> entry : desired.entrySet()) {
                    if (!entry.getValue().equals(obs.configuration().get(entry.getKey()))) return Optional.empty();
                }
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.CONFIGURE, "configuration", 1, 1,
                        ReceiptStatus.CONFIRMED, "readback:" + request.stationId(), request.tick(), recovered));
            }
            case START -> {
                if (!obs.running() || !obs.recipeMatches()
                        || !obs.recipeRef().equals(request.run().recipeRef())) return Optional.empty();
                receipts.add(ReceiptFactory.receipt(request, ReceiptKind.START, request.run().recipeRef(), 1, 1,
                        ReceiptStatus.CONFIRMED, "readback:" + request.stationId(), request.tick(), recovered));
            }
            case COLLECT -> {
                boolean any = false;
                for (Map.Entry<String, Integer> baseline : request.baselines().entrySet()) {
                    int remainingObserved = obs.outputs().getOrDefault(baseline.getKey(), 0);
                    if (remainingObserved > baseline.getValue()) return Optional.empty();
                    int collected = baseline.getValue() - remainingObserved;
                    if (collected > 0) {
                        any = true;
                        receipts.add(ReceiptFactory.receipt(request, ReceiptKind.COLLECT, baseline.getKey(),
                                collected, collected, ReceiptStatus.CONFIRMED, "readback:" + request.stationId(),
                                request.tick(), recovered));
                    }
                }
                if (!any && !request.baselines().isEmpty()) return Optional.empty();
            }
            case WAIT -> {
                if (obs.phase() != com.gtnhrts.rts.api.plan.MachinePhase.DONE
                        && obs.phase() != com.gtnhrts.rts.api.plan.MachinePhase.COLLECT) return Optional.empty();
            }
        }
        recovered = recovered.with("last_action", request.actionId());
        return Optional.of(result(kind, request, ActionOutcome.CONFIRMED, receipts, "", recovered, request.tick()));
    }

    /** Package-private guard called by every primitive before any read/act; null means allowed. */
    static MachineActionResult preflight(MachineActionKind kind, MachineActionRequest request,
            MachineActionPorts ports) {
        if (request.cancel().isCancelled()) {
            return result(kind, request, ActionOutcome.FAILED, List.of(), NEEDS_ATTENTION,
                    ActionEvidence.of("guard", "cancelled"), request.tick());
        }
        if (request.tick() >= request.deadlineTick()) {
            return result(kind, request, ActionOutcome.FAILED, List.of(), NEEDS_ATTENTION,
                    ActionEvidence.of("guard", "deadline"), request.tick());
        }
        PlayerControlState state;
        try {
            state = ports.control().state();
        } catch (RuntimeException unavailable) {
            state = null;
        }
        if (state == null || state.owner() != ControlOwner.AUTO) {
            return result(kind, request, ActionOutcome.FAILED, List.of(), NEEDS_ATTENTION,
                    ActionEvidence.of("guard", "control_not_auto"), request.tick());
        }
        ControlLease lease = state.lease();
        if (lease == null) {
            return result(kind, request, ActionOutcome.FAILED, List.of(), NEEDS_ATTENTION,
                    ActionEvidence.of("guard", "lease_missing"), request.tick());
        }
        ClaimKind expected = expectedClaim(kind);
        boolean authorized = false;
        for (PortClaim claim : request.claims()) {
            if (claim.kind() == expected && claim.state() == ClaimState.HELD
                    && claim.orderId().equals(request.orderId())
                    && claim.stageIndex() == request.stageIndex() && !claim.ports().isEmpty()) {
                authorized = true;
                break;
            }
        }
        if (!authorized) {
            return result(kind, request, ActionOutcome.FAILED, List.of(), PORT_BUSY,
                    ActionEvidence.of("guard", "claim_not_held_or_kind", "claim_kind", expected.name()),
                    request.tick());
        }
        return null;
    }

    static ClaimKind expectedClaim(MachineActionKind kind) {
        return switch (kind) {
            case LOAD -> ClaimKind.LOAD;
            case COLLECT -> ClaimKind.COLLECT;
            case CONFIGURE, START, WAIT -> ClaimKind.RUN;
        };
    }

    static String fingerprint(MachineActionKind kind, MachineActionRequest request) {
        StringBuilder out = new StringBuilder();
        out.append(kind.name()).append('|').append(request.orderId()).append('|').append(request.stageIndex())
                .append('|').append(request.planGeneration()).append('|').append(request.runId()).append('|')
                .append(request.actionId()).append('|').append(request.stationId()).append('|')
                .append(request.planStage()).append('|').append(request.recipe().id().canonical()).append('|')
                .append(request.batches());
        for (Map.Entry<String, Integer> entry : request.baselines().entrySet()) {
            out.append("|b=").append(entry.getKey()).append('=').append(entry.getValue());
        }
        for (Map.Entry<String, Integer> entry : request.spec().sharedInputShares().entrySet()) {
            out.append("|s=").append(entry.getKey()).append('=').append(entry.getValue());
        }
        request.spec().configuration().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(e -> out.append("|c=").append(e.getKey()).append('=').append(e.getValue()));
        out.append("|src=").append(request.spec().sourceRef());
        return out.toString();
    }

    /** Planned per-key inputs for this order (batches applied; CIRCUIT is configure, never load). */
    static Map<String, Integer> plannedInputs(MachineActionRequest request) {
        LinkedHashMap<String, Integer> planned = new LinkedHashMap<>();
        for (Ingredient ingredient : request.recipe().inputs()) {
            if (ingredient.use() == IngredientUse.CIRCUIT || ingredient.count() <= 0) continue;
            String key = ingredient.anyOfItems().isEmpty()
                    ? (ingredient.anyOfFluids().isEmpty() ? null : ingredient.anyOfFluids().get(0).canonical())
                    : ingredient.anyOfItems().get(0).canonical();
            if (key != null) merge(planned, key, Math.multiplyExact(ingredient.count(), request.batches()));
        }
        FuelSpec fuel = request.recipe().fuel();
        if (fuel != null) {
            String key = fuel.anyOfItems().isEmpty()
                    ? (fuel.anyOfFluids().isEmpty() ? null : fuel.anyOfFluids().get(0).canonical())
                    : fuel.anyOfItems().get(0).canonical();
            if (key != null) merge(planned, key, Math.multiplyExact(fuel.minUnitsPerBatch(), request.batches()));
        }
        return planned;
    }

    private static void merge(Map<String, Integer> map, String key, int amount) {
        map.merge(key, amount, Math::addExact);
    }

    static MachineActionResult result(MachineActionKind kind, MachineActionRequest request, ActionOutcome outcome,
            List<Receipt> receipts, String code, ActionEvidence evidence, long observedTick) {
        return new MachineActionResult(kind, request.actionId(), outcome, receipts, code, messageKey(code),
                evidence, observedTick);
    }

    static String messageKey(String code) {
        return "rts.automation.production.actions." + switch (code) {
            case "" -> "confirmed";
            case SHORTAGE -> "shortage";
            case STATION_UNAVAILABLE -> "stationUnavailable";
            case STATION_BUSY -> "stationBusy";
            case PORT_BUSY -> "portBusy";
            case TOPOLOGY_UNKNOWN -> "topologyUnknown";
            case RECEIPT_UNCONFIRMED -> "unconfirmed";
            case RECEIPT_PARTIAL -> "partial";
            case RECEIPT_STALE -> "stale";
            case OUTPUT_INCOMPLETE -> "outputIncomplete";
            case OWNERSHIP_AMBIGUOUS -> "ownershipAmbiguous";
            case WAIT_TIMEOUT -> "waitTimeout";
            case NEEDS_ATTENTION -> "needsAttention";
            default -> "transitionIllegal";
        };
    }
}
