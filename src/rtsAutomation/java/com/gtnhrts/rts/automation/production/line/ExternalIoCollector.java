package com.gtnhrts.rts.automation.production.line;

import com.gtnhrts.rts.api.plan.CollectionResult;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.autocore.production.collect.CollectionPlan;
import com.gtnhrts.rts.autocore.production.collect.OutputClassifier;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.line.ExternalIoDelta;
import com.gtnhrts.rts.autocore.production.line.LineBaseline;
import com.gtnhrts.rts.autocore.production.line.LineCollectPlan;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * External-output collection over P069-supplied bindings/line snapshots. It uses only fresh
 * read-only observations, an injected collect port and P067's pure ReleaseGate. It never writes
 * a RELEASE receipt or changes a binding/baseline; P067's machine/port release authority stays
 * separate. BLACK_BOX uses the same protocol receipts without reading internal machine stock.
 */
public final class ExternalIoCollector {
    @FunctionalInterface
    public interface CollectPort {
        Receipt collect(LineBinding line, ExternalIoBinding binding, OutputSpec spec, int expected, int requested,
                long tick);
    }

    public record Outcome(List<Receipt> receipts, boolean complete, String blockerCode,
            Optional<ReleaseGate.Decision> gate, Optional<ExternalIoDelta> delta) {
        public Outcome {
            receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
            Objects.requireNonNull(blockerCode, "blockerCode");
            Objects.requireNonNull(gate, "gate");
            Objects.requireNonNull(delta, "delta");
            if (complete && !blockerCode.isEmpty()) throw new IllegalArgumentException("complete has no blocker");
        }

        public CollectionResult collection() {
            return new CollectionResult(complete, receipts, blockerCode);
        }
    }

    private final LineOutputReader reader;
    private final CollectPort port;

    public ExternalIoCollector(LineOutputReader reader, CollectPort port) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.port = Objects.requireNonNull(port, "port");
    }

    public Outcome collect(LineCollectPlan plan, long tick) {
        Objects.requireNonNull(plan, "plan");
        return collect(plan, LineBaseline.from(plan.binding()), tick);
    }

    public Outcome collect(LineCollectPlan plan, LineBaseline baseline, long tick) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(baseline, "baseline");
        if (tick < 0) throw new IllegalArgumentException("tick must be >= 0");
        LineBinding line = plan.line();
        ExternalIoBinding binding = plan.binding();
        if (!line.enabled()) {
            return blocked(List.of(), ExternalIoDelta.BINDING_INVALID, Optional.empty(), "disabled-line");
        }
        if (line.mode() == LineMode.PASSIVE || binding.role() == IoRole.PASSIVE_OUTPUT) {
            return blocked(List.of(), "RTS-EXEC-016", Optional.empty(), "passive-line-read-only");
        }
        if (binding.role() != IoRole.OUTPUT) {
            return blocked(List.of(), ExternalIoDelta.BINDING_INVALID, Optional.empty(), "binding-role");
        }
        if (!baseline.matches(binding)) {
            return blocked(List.of(), ExternalIoDelta.BINDING_INVALID, Optional.empty(), "stale-baseline");
        }
        LineOutputReader.Observation before = reader.read(line, binding);
        if (!before.confirmed()) {
            Receipt unknown = synthetic(line, binding, ReceiptKind.COLLECT, "line.readback", 0, 0,
                    ReceiptStatus.UNCONFIRMED, before.sourceRef(), tick, "reason=output_unstable");
            return blocked(List.of(unknown), ExternalIoDelta.UNSTABLE, Optional.empty(), "output-unstable");
        }
        if (before.blockedByInventory()) {
            return blocked(List.of(), "RTS-EXEC-011", Optional.empty(), "output-blocked-by-inventory");
        }
        ExternalIoDelta delta = ExternalIoDelta.compute(baseline, binding, before.counts(), true);
        if (!delta.stable()) {
            Receipt stale = synthetic(line, binding, ReceiptKind.COLLECT, "line.readback", 0, 0, ReceiptStatus.STALE,
                    before.sourceRef(), tick, "reason=delta_unstable");
            return blocked(List.of(stale), delta.blockerCode(), Optional.of(delta), "delta-unstable");
        }
        List<Receipt> receipts = new ArrayList<>();
        List<OutputSpec> gateOutputs = plan.gateOutputs();
        LinkedHashMap<String, Integer> projectedOutputs = new LinkedHashMap<>(plan.gateReceivedOutputs());
        LinkedHashMap<String, Integer> projectedExtras = new LinkedHashMap<>(plan.gateReceivedExtras());
        boolean receiptMismatch = false;
        for (OutputSpec spec : gateOutputs) {
            String key = OutputClassifier.key(spec);
            boolean counted = OutputClassifier.requiresCountedTarget(spec);
            long deltaAmount = delta.deltaFor(key);
            if (deltaAmount <= 0) continue;
            int expected;
            int requested;
            if (counted) {
                int target = plan.expectedFor(key);
                int already = projectedOutputs.getOrDefault(key, 0);
                long remaining = Math.max(0L, (long) target - already);
                long want = Math.min(remaining, deltaAmount);
                if (want <= 0) continue;
                if (want > Integer.MAX_VALUE) {
                    return blocked(receipts, ExternalIoDelta.UNSTABLE, Optional.of(delta), "amount-overflow");
                }
                expected = target;
                requested = (int) want;
            } else {
                if (deltaAmount > Integer.MAX_VALUE) {
                    return blocked(receipts, ExternalIoDelta.UNSTABLE, Optional.of(delta), "amount-overflow");
                }
                requested = (int) deltaAmount;
                expected = requested;
            }
            Receipt receipt;
            try {
                receipt = port.collect(line, binding, spec, expected, requested, tick);
            } catch (RuntimeException unavailable) {
                receipt = null;
            }
            if (receipt == null || receipt.kind() != ReceiptKind.COLLECT || !key.equals(receipt.key())
                    || receipt.expected() != expected || receipt.observed() > requested) {
                receipts.add(synthetic(line, binding, ReceiptKind.COLLECT, key, expected, 0,
                        ReceiptStatus.UNCONFIRMED, "collector:" + binding.bindingId(), tick,
                        "reason=invalid_collect_receipt"));
                return blocked(receipts, "RTS-EXEC-008", Optional.of(delta), "invalid-collect-receipt");
            }
            receipts.add(receipt);
            switch (receipt.status()) {
                case CONFIRMED, PARTIAL -> {
                    if (receipt.observed() > 0) {
                        if (counted) projectedOutputs.merge(key, receipt.observed(), Integer::sum);
                        else projectedExtras.merge(key, receipt.observed(), Integer::sum);
                    }
                    if (receipt.status() != ReceiptStatus.CONFIRMED || receipt.observed() != requested) {
                        receiptMismatch = true;
                    }
                }
                case UNCONFIRMED -> {
                    return blocked(receipts, "RTS-EXEC-008", Optional.of(delta), "collect-receipt-unconfirmed");
                }
                case STALE -> {
                    return blocked(receipts, "RTS-EXEC-010", Optional.of(delta), "collect-receipt-stale");
                }
                case FAILED -> {
                    String code = receipt.observed() > 0 ? "RTS-EXEC-009" : "RTS-EXEC-011";
                    return blocked(receipts, code, Optional.of(delta), "collect-receipt-failed");
                }
            }
        }
        CollectionPlan p067Plan;
        try {
            p067Plan = new CollectionPlan(line.lineId() + ":" + binding.bindingId(), line.recipeRef(), 1, gateOutputs,
                    plan.gateExpectedOutputs(), projectedOutputs, projectedExtras);
        } catch (RuntimeException invalidProjection) {
            return blocked(receipts, ExternalIoDelta.BINDING_INVALID, Optional.of(delta), "line-projection-invalid");
        }
        LineOutputReader.Observation after = reader.read(line, binding);
        ReleaseGate.Decision gate = ReleaseGate.evaluate(new ReleaseGate.Input(p067Plan, plan.policy(), true, true,
                true, after.confirmed(), after.empty(), after.blockedByInventory(), plan.sharedOutputReady(),
                Set.of(), 0, 0));
        if (!after.confirmed()) {
            return new Outcome(receipts, false, ExternalIoDelta.UNSTABLE, Optional.of(gate), Optional.of(delta));
        }
        if (gate.canRelease()) {
            if (receiptMismatch) {
                return new Outcome(receipts, false, ExternalIoDelta.UNSTABLE, Optional.of(gate), Optional.of(delta));
            }
            return new Outcome(receipts, true, "", Optional.of(gate), Optional.of(delta));
        }
        return new Outcome(receipts, false, gate.blockerCode(), Optional.of(gate), Optional.of(delta));
    }

    private static Outcome blocked(List<Receipt> receipts, String code, Optional<ExternalIoDelta> delta,
            String reason) {
        ReleaseGate.Decision gate = new ReleaseGate.Decision(false, code, "BLOCKED", 0, 0, List.of());
        return new Outcome(receipts, false, code, Optional.of(gate), delta);
    }

    /** Stable diagnostic keys for existing C05 codes; no new error code is invented. */
    public static String messageKey(String blockerCode) {
        if (blockerCode == null || blockerCode.isEmpty()) return "rts.automation.production.line.complete";
        return switch (blockerCode) {
            case "RTS-EXEC-008" -> "rts.automation.production.line.blocker.008";
            case "RTS-EXEC-009" -> "rts.automation.production.line.blocker.009";
            case "RTS-EXEC-010" -> "rts.automation.production.line.blocker.010";
            case "RTS-EXEC-011" -> "rts.automation.production.line.blocker.011";
            case "RTS-EXEC-012" -> "rts.automation.production.line.blocker.012";
            case "RTS-EXEC-013" -> "rts.automation.production.line.blocker.013";
            case "RTS-EXEC-014" -> "rts.automation.production.line.blocker.014";
            case "RTS-EXEC-015" -> "rts.automation.production.line.blocker.015";
            case "RTS-EXEC-016" -> "rts.automation.production.line.blocker.016";
            default -> "rts.automation.production.line.blocker.other";
        };
    }

    private static Receipt synthetic(LineBinding line, ExternalIoBinding binding, ReceiptKind kind, String key,
            int expected, int observed, ReceiptStatus status, String sourceRef, long tick, String evidence) {
        return new Receipt(line.lineId() + ":" + kind.name() + ":" + key + ":" + tick, kind, key, expected, observed,
                status, sourceRef.isBlank() ? "line:" + binding.bindingId() : sourceRef, tick, evidence);
    }
}
