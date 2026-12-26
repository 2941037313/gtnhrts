package com.gtnhrts.rts.automation.production.collect;

import com.gtnhrts.rts.api.plan.CollectionResult;
import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.autocore.production.collect.CollectionPlan;
import com.gtnhrts.rts.autocore.production.collect.OutputClassifier;
import com.gtnhrts.rts.autocore.production.collect.OutputDelta;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * P067 receipt-driven collection implementation. It does not implement P078 dispatch and does
 * not directly implement MachineRunPort; its exact C05 collect signature is the collect slice.
 * C05 MachineRun lacks OutputSpec/baseline/recovery facts, so callers inject explicit
 * OutputSpec, baseline and recovery/leave context sources; no type is redefined.
 */
public final class MachineRunCollector {
    @FunctionalInterface
    public interface OutputSpecProjection {
        List<OutputSpec> outputsFor(MachineRun run);
    }

    @FunctionalInterface
    public interface OutputCollectPort {
        Receipt collect(MachineRun run, OutputSpec spec, int expected, int requested, long tick);
    }

    @FunctionalInterface
    public interface BaselineSource {
        Map<String, Integer> baselineFor(MachineRun run);
    }

    @FunctionalInterface
    public interface TickSource {
        long now();
    }

    public record RecoveryState(int localTopUpsUsed, int orderReplansUsed, Set<String> explicitLeaveConfirmed) {
        public RecoveryState {
            if (localTopUpsUsed < 0 || orderReplansUsed < 0) {
                throw new IllegalArgumentException("recovery counters must be >= 0");
            }
            explicitLeaveConfirmed = Set.copyOf(Objects.requireNonNull(explicitLeaveConfirmed,
                    "explicitLeaveConfirmed"));
        }

        public static RecoveryState initial() {
            return new RecoveryState(0, 0, Set.of());
        }
    }

    @FunctionalInterface
    public interface ContextSource {
        RecoveryState contextFor(MachineRun run);
    }

    private final MachineOutputReader reader;
    private final OutputCollectPort outputPort;
    private final OutputSpecProjection projection;
    private final BaselineSource baselineSource;
    private final TickSource tickSource;
    private final TailingsDrainer drainer;
    private final ReleaseVerifier verifier;
    private final ContextSource contextSource;
    private final Map<String, CollectionResult> completedRuns = new LinkedHashMap<>();

    public MachineRunCollector(MachineOutputReader reader, OutputCollectPort outputPort,
            OutputSpecProjection projection, BaselineSource baselineSource, TickSource tickSource,
            TailingsDrainer drainer, ReleaseVerifier verifier) {
        this(reader, outputPort, projection, baselineSource, tickSource, drainer, verifier,
                run -> RecoveryState.initial());
    }

    public MachineRunCollector(MachineOutputReader reader, OutputCollectPort outputPort,
            OutputSpecProjection projection, BaselineSource baselineSource, TickSource tickSource,
            TailingsDrainer drainer, ReleaseVerifier verifier, ContextSource contextSource) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.outputPort = Objects.requireNonNull(outputPort, "outputPort");
        this.projection = Objects.requireNonNull(projection, "projection");
        this.baselineSource = Objects.requireNonNull(baselineSource, "baselineSource");
        this.tickSource = Objects.requireNonNull(tickSource, "tickSource");
        this.drainer = Objects.requireNonNull(drainer, "drainer");
        this.verifier = Objects.requireNonNull(verifier, "verifier");
        this.contextSource = Objects.requireNonNull(contextSource, "contextSource");
    }

    /** Exact C05 collect signature; OutputSpec projection is supplied by the constructor. */
    public CollectionResult collect(MachineRun run, OutputPolicy policy) {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(policy, "policy");
        CollectionResult completed = completedRuns.get(run.runId());
        if (completed != null) return completed;
        List<OutputSpec> outputs;
        try {
            outputs = projection.outputsFor(run);
        } catch (RuntimeException unavailable) {
            outputs = null;
        }
        if (outputs == null) {
            return new CollectionResult(false, List.of(), ReleaseGate.OUTPUT_INCOMPLETE);
        }
        return collect(run, policy, outputs);
    }

    /** Explicit projection overload useful to callers that do not install a long-lived projection. */
    public CollectionResult collect(MachineRun run, OutputPolicy policy, List<OutputSpec> outputs) {
        Objects.requireNonNull(run, "run");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(outputs, "outputs");
        CollectionResult completed = completedRuns.get(run.runId());
        if (completed != null) return completed;
        long tick = Math.max(0L, tickSource.now());
        CollectionPlan plan;
        try {
            plan = CollectionPlan.from(run, outputs);
        } catch (RuntimeException invalidProjection) {
            return new CollectionResult(false, List.of(), ReleaseGate.OUTPUT_INCOMPLETE);
        }
        MachineOutputReader.Observation before = reader.read(run);
        if (!before.confirmed()) {
            Receipt unknown = synthetic(run, ReceiptKind.COLLECT, "output.readback", 0, 0,
                    ReceiptStatus.UNCONFIRMED, before.sourceRef(), tick, "reason=output_readback_unknown");
            return new CollectionResult(false, List.of(unknown), ReleaseGate.UNCONFIRMED);
        }
        if (before.blockedByInventory()) {
            return new CollectionResult(false, List.of(), ReleaseGate.OUTPUT_INCOMPLETE);
        }
        Map<String, Integer> baseline;
        try {
            baseline = baselineSource.baselineFor(run);
        } catch (RuntimeException unavailable) {
            baseline = null;
        }
        if (baseline == null) {
            Receipt stale = synthetic(run, ReceiptKind.COLLECT, "output.readback", 0, 0, ReceiptStatus.STALE,
                    "baseline:" + run.stationId(), tick, "reason=baseline_unknown");
            return new CollectionResult(false, List.of(stale), ReleaseGate.STALE);
        }
        OutputDelta delta;
        try {
            delta = OutputDelta.compute(plan, policy, before.outputs(), baseline);
        } catch (RuntimeException invalid) {
            delta = null;
        }
        if (delta == null || !delta.blockerCode().isEmpty()) {
            String code = delta == null ? ReleaseGate.STALE : delta.blockerCode();
            Receipt stale = synthetic(run, ReceiptKind.COLLECT, "output.readback", 0, 0, ReceiptStatus.STALE,
                    before.sourceRef(), tick, "reason=delta_stale");
            return new CollectionResult(false, List.of(stale), code);
        }
        List<Receipt> receipts = new ArrayList<>();
        LinkedHashMap<String, Integer> projectedOutputs = new LinkedHashMap<>(plan.receivedOutputs());
        LinkedHashMap<String, Integer> projectedExtras = new LinkedHashMap<>(plan.receivedExtras());
        for (OutputSpec spec : plan.outputs()) {
            String key = OutputClassifier.key(spec);
            int requested = delta.requested(key);
            if (requested <= 0) continue;
            boolean counted = OutputClassifier.requiresCountedTarget(spec);
            int expected = counted ? plan.expectedFor(key) : requested;
            Receipt receipt;
            try {
                receipt = outputPort.collect(run, spec, expected, requested, tick);
            } catch (RuntimeException unavailable) {
                receipt = null;
            }
            if (receipt == null || receipt.kind() != ReceiptKind.COLLECT || !key.equals(receipt.key())
                    || receipt.expected() != expected || receipt.observed() > requested) {
                Receipt unusable = synthetic(run, ReceiptKind.COLLECT, key, expected, 0, ReceiptStatus.UNCONFIRMED,
                        "collector:unusable-receipt", tick, "reason=invalid_collect_receipt");
                receipts.add(unusable);
                return new CollectionResult(false, receipts, ReleaseGate.UNCONFIRMED);
            }
            receipts.add(receipt);
            switch (receipt.status()) {
                case CONFIRMED, PARTIAL -> {
                    if (receipt.observed() > 0) {
                        if (counted) projectedOutputs.merge(key, receipt.observed(), Integer::sum);
                        else projectedExtras.merge(key, receipt.observed(), Integer::sum);
                    }
                    // PARTIAL records only its observed amount; the following gate/re-read decides next action.
                }
                case UNCONFIRMED -> {
                    return new CollectionResult(false, receipts, ReleaseGate.UNCONFIRMED);
                }
                case STALE -> {
                    return new CollectionResult(false, receipts, ReleaseGate.STALE);
                }
                case FAILED -> {
                    return new CollectionResult(false, receipts,
                            receipt.observed() > 0 ? ReleaseGate.PARTIAL : ReleaseGate.OUTPUT_INCOMPLETE);
                }
            }
        }
        TailingsDrainer.Outcome tailings;
        try {
            tailings = drainer.drain(run, policy, tick);
        } catch (RuntimeException unavailable) {
            tailings = null;
        }
        if (tailings == null) {
            return new CollectionResult(false, receipts, ReleaseGate.TAILINGS_UNRESOLVED);
        }
        receipts.addAll(tailings.receipts());
        if (!tailings.resolved()) {
            String code = tailings.blockerCode().isEmpty() ? ReleaseGate.TAILINGS_UNRESOLVED : tailings.blockerCode();
            return new CollectionResult(false, receipts, code);
        }
        RecoveryState recovery;
        try {
            recovery = contextSource.contextFor(run);
        } catch (RuntimeException unavailable) {
            recovery = null;
        }
        if (recovery == null) {
            return new CollectionResult(false, receipts, ReleaseGate.UNCONFIRMED);
        }
        CollectionPlan projected;
        try {
            projected = new CollectionPlan(plan.runId(), plan.recipeRef(), plan.batches(), plan.outputs(),
                    plan.expectedOutputs(), projectedOutputs, projectedExtras);
        } catch (RuntimeException invalid) {
            return new CollectionResult(false, receipts, ReleaseGate.OUTPUT_INCOMPLETE);
        }
        ReleaseGate.Decision outputDecision = ReleaseGate.evaluate(new ReleaseGate.Input(projected, policy, true, true,
                true, true, true, false, true, recovery.explicitLeaveConfirmed(), recovery.localTopUpsUsed(),
                recovery.orderReplansUsed()));
        boolean memberOutputsComplete = outputDecision.pendingKeys().isEmpty()
                && !ReleaseGate.STALE.equals(outputDecision.blockerCode());
        ReleaseVerifier.Verification verification = verifier.verify(run, projected, policy, tailings,
                recovery.explicitLeaveConfirmed(), recovery.localTopUpsUsed(), recovery.orderReplansUsed(),
                memberOutputsComplete, tick);
        if (!verification.canRelease()) {
            return new CollectionResult(false, receipts, verification.blockerCode());
        }
        ReleaseVerifier.ReleaseOutcome release = verifier.performRelease(run, verification, tick);
        if (release.releaseReceipt() != null) receipts.add(release.releaseReceipt());
        CollectionResult result = new CollectionResult(release.released(), receipts, release.blockerCode());
        if (result.complete()) completedRuns.put(run.runId(), result);
        return result;
    }

    /**
     * Stable diagnostic message keys for C05 codes (no surgery on C05 types); collector results
     * expose only blockerCode/receipts, so callers map non-empty blockerCode through this table.
     */
    public static String messageKey(String blockerCode) {
        if (blockerCode == null || blockerCode.isEmpty()) return "rts.automation.production.collect.complete";
        return switch (blockerCode) {
            case ReleaseGate.UNCONFIRMED -> "rts.automation.production.collect.blocker.008";
            case ReleaseGate.PARTIAL -> "rts.automation.production.collect.blocker.009";
            case ReleaseGate.STALE -> "rts.automation.production.collect.blocker.010";
            case ReleaseGate.OUTPUT_INCOMPLETE -> "rts.automation.production.collect.blocker.011";
            case ReleaseGate.OWNERSHIP_AMBIGUOUS -> "rts.automation.production.collect.blocker.012";
            case ReleaseGate.TAILINGS_UNRESOLVED -> "rts.automation.production.collect.blocker.013";
            default -> "rts.automation.production.collect.blocker.other";
        };
    }

    private static Receipt synthetic(MachineRun run, ReceiptKind kind, String key, int expected, int observed,
            ReceiptStatus status, String sourceRef, long tick, String evidence) {
        return new Receipt(run.runId() + ":" + kind.name() + ":" + key + ":" + tick, kind, key, expected, observed,
                status, sourceRef.isBlank() ? "machine:" + run.stationId() : sourceRef, tick, evidence);
    }
}
