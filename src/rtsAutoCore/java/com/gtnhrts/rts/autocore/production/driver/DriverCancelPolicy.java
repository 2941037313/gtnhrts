package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Cancel/emergency stops new actions only. Active work is reported, never withdrawn or replayed. */
public final class DriverCancelPolicy {
    public record Facts(List<StageRun> stages, List<String> releasedClaims, List<String> unconfirmedOperationIds,
            List<String> outstandingOrders, List<String> machineLeftovers) {
        public Facts {
            stages = List.copyOf(Objects.requireNonNull(stages, "stages"));
            releasedClaims = List.copyOf(Objects.requireNonNull(releasedClaims, "releasedClaims"));
            unconfirmedOperationIds = List.copyOf(Objects.requireNonNull(unconfirmedOperationIds, "unconfirmedOperationIds"));
            outstandingOrders = List.copyOf(Objects.requireNonNull(outstandingOrders, "outstandingOrders"));
            machineLeftovers = List.copyOf(Objects.requireNonNull(machineLeftovers, "machineLeftovers"));
        }
    }
    public record Decision(boolean accepted, OrderState state, boolean stopNewActions, CancelReport report, boolean replayAllowed) { }
    public Decision cancel(ProductionOrder order, Facts facts) {
        Objects.requireNonNull(order, "order"); Objects.requireNonNull(facts, "facts");
        if (order.state() == OrderState.COMPLETED || order.state() == OrderState.FAILED || order.state() == OrderState.CANCELLED)
            return new Decision(false, order.state(), true, report(facts, false), false);
        LinkedHashSet<String> unconfirmed = new LinkedHashSet<>(facts.unconfirmedOperationIds());
        LinkedHashSet<String> leftovers = new LinkedHashSet<>(facts.machineLeftovers());
        for (StageRun stage : facts.stages()) {
            for (Receipt r : stage.receipts()) if (r.status() == ReceiptStatus.UNCONFIRMED || r.status() == ReceiptStatus.STALE)
                unconfirmed.add(r.receiptId());
            if (stage.machineRun().isPresent()) {
                MachineRun run = stage.machineRun().get();
                if (run.phase() != MachinePhase.DONE && run.phase() != MachinePhase.FAILED) leftovers.add(run.runId());
            }
        }
        CancelReport report = new CancelReport(facts.releasedClaims(), new ArrayList<>(unconfirmed), new ArrayList<>(leftovers),
                facts.outstandingOrders(), !unconfirmed.isEmpty() || !leftovers.isEmpty() || !facts.outstandingOrders().isEmpty());
        return new Decision(true, report.recoveryRequired() ? OrderState.NEEDS_ATTENTION : OrderState.CANCELLED, true, report, false);
    }
    private static CancelReport report(Facts f, boolean recovery) { return new CancelReport(f.releasedClaims(), f.unconfirmedOperationIds(), f.machineLeftovers(), f.outstandingOrders(), recovery); }
}
