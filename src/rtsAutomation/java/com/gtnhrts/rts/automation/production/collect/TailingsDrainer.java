package com.gtnhrts.rts.automation.production.collect;

import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.collect.TailingsDecision;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Executes pure tailings/catalyst disposition through an injected drain port and returns only
 * actual receipts. Unknown observations or unconfirmed/partial drain receipts leave the tail
 * unresolved; nothing is dropped, stored in an unlisted container or marked complete early.
 */
public final class TailingsDrainer {
    public record Observation(boolean confirmed, Map<String, Integer> tailings, Map<String, Integer> catalysts,
            Set<String> leaveConfirmed) {
        public Observation {
            tailings = counts(tailings, "tailings");
            catalysts = counts(catalysts, "catalysts");
            leaveConfirmed = Set.copyOf(Objects.requireNonNull(leaveConfirmed, "leaveConfirmed"));
            for (String key : leaveConfirmed) {
                if (key == null || key.isBlank()) throw new IllegalArgumentException("leaveConfirmed key");
            }
        }

        public static Observation confirmedEmpty() {
            return new Observation(true, Map.of(), Map.of(), Set.of());
        }

        public static Observation unknown() {
            return new Observation(false, Map.of(), Map.of(), Set.of());
        }
    }

    @FunctionalInterface
    public interface Probe {
        Observation read(MachineRun run);
    }

    @FunctionalInterface
    public interface DrainPort {
        Receipt drain(MachineRun run, TailingsDecision.Item item, long tick);
    }

    public record Outcome(List<Receipt> receipts, boolean tailingsResolved, boolean catalystsResolved,
            String blockerCode, TailingsDecision.Plan plan) {
        public Outcome {
            receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
            Objects.requireNonNull(blockerCode, "blockerCode");
            Objects.requireNonNull(plan, "plan");
            if (tailingsResolved && catalystsResolved && !blockerCode.isEmpty()) {
                throw new IllegalArgumentException("resolved tailings carries no blockerCode");
            }
        }

        public boolean resolved() {
            return tailingsResolved && catalystsResolved;
        }
    }

    private final Probe probe;
    private final DrainPort port;

    public TailingsDrainer(Probe probe, DrainPort port) {
        this.probe = Objects.requireNonNull(probe, "probe");
        this.port = Objects.requireNonNull(port, "port");
    }

    public Outcome drain(MachineRun run, OutputPolicy policy, long tick) {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(policy, "policy");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        Observation observation;
        try {
            observation = probe.read(run);
        } catch (RuntimeException unavailable) {
            observation = null;
        }
        if (observation == null || !observation.confirmed()) {
            TailingsDecision.Plan unknown = new TailingsDecision.Plan(List.of(), false, ReleaseGate.UNCONFIRMED);
            return new Outcome(List.of(), false, false, ReleaseGate.UNCONFIRMED, unknown);
        }
        TailingsDecision.Plan plan = TailingsDecision.plan(observation.tailings(), observation.catalysts(), policy,
                observation.leaveConfirmed());
        List<Receipt> receipts = new ArrayList<>();
        boolean tailingsResolved = true;
        boolean catalystsResolved = true;
        String failureCode = "";
        for (TailingsDecision.Item item : plan.items()) {
            boolean catalyst = observation.catalysts().containsKey(item.key());
            if (item.action() == TailingsDecision.Action.LEAVE_CONFIRMED) {
                String evidence = "disposition=LEAVE_CONFIRMED;readback=confirmed";
                receipts.add(new Receipt(run.runId() + ":DRAIN:leave:" + item.key() + ":" + tick,
                        ReceiptKind.DRAIN, item.key(), item.amount(), item.amount(), ReceiptStatus.CONFIRMED,
                        "tailings:" + run.stationId(), tick, evidence));
                continue;
            }
            if (item.action() == TailingsDecision.Action.BLOCKED) {
                tailingsResolved = false;
                if (catalyst) catalystsResolved = false;
                if (failureCode.isEmpty()) failureCode = item.blockerCode().isEmpty()
                        ? ReleaseGate.TAILINGS_UNRESOLVED : item.blockerCode();
                continue;
            }
            Receipt receipt;
            try {
                receipt = port.drain(run, item, tick);
            } catch (RuntimeException unavailable) {
                receipt = null;
            }
            if (receipt == null || !item.key().equals(receipt.key()) || !allowedKind(item.action(), receipt.kind())) {
                if (catalyst) catalystsResolved = false; else tailingsResolved = false;
                if (failureCode.isEmpty()) failureCode = ReleaseGate.UNCONFIRMED;
                break;
            }
            receipts.add(receipt);
            if ((receipt.status() == ReceiptStatus.CONFIRMED || receipt.status() == ReceiptStatus.PARTIAL)
                    && receipt.observed() == item.amount() && receipt.status() == ReceiptStatus.CONFIRMED) {
                continue;
            }
            if (catalyst) catalystsResolved = false; else tailingsResolved = false;
            if (failureCode.isEmpty()) {
                failureCode = switch (receipt.status()) {
                    case UNCONFIRMED -> ReleaseGate.UNCONFIRMED;
                    case STALE -> ReleaseGate.STALE;
                    case FAILED -> ReleaseGate.TAILINGS_UNRESOLVED;
                    case PARTIAL, CONFIRMED -> receipt.observed() > item.amount() ? ReleaseGate.STALE
                            : ReleaseGate.TAILINGS_UNRESOLVED;
                };
            }
            if (receipt.status() == ReceiptStatus.UNCONFIRMED || receipt.status() == ReceiptStatus.STALE) break;
        }
        boolean resolved = tailingsResolved && catalystsResolved;
        String code = resolved ? "" : failureCode.isEmpty() ? ReleaseGate.TAILINGS_UNRESOLVED : failureCode;
        return new Outcome(receipts, tailingsResolved, catalystsResolved, code, plan);
    }

    private static boolean allowedKind(TailingsDecision.Action action, ReceiptKind kind) {
        if (action == TailingsDecision.Action.RETURN_TO_SOURCE) {
            return kind == ReceiptKind.RETURN || kind == ReceiptKind.DRAIN;
        }
        if (action == TailingsDecision.Action.STORE_TO_OUTPUT) {
            return kind == ReceiptKind.COLLECT || kind == ReceiptKind.DEPOSIT;
        }
        return false;
    }

    private static Map<String, Integer> counts(Map<String, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        LinkedHashMap<String, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            Integer amount = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isBlank() || amount < 0) throw new IllegalArgumentException(name + " key/amount");
            if (amount > 0) copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }
}
