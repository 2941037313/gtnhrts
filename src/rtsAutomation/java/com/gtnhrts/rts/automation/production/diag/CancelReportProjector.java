package com.gtnhrts.rts.automation.production.diag;

import com.gtnhrts.rts.autocore.production.diag.FailureEvidence;
import com.gtnhrts.rts.api.plan.CancelReport;
import java.util.ArrayList;
import java.util.List;

/** Cancellation is not failure; each report field is projected without inventing/removing work. */
public final class CancelReportProjector {
    public record Projection(CancelReport report, List<FailureEvidence> evidence, boolean failed) { }
    private CancelReportProjector() { }
    public static Projection project(String orderId, CancelReport report, long tick) {
        if (report == null) return new Projection(new CancelReport(List.of(), List.of(), List.of(), List.of(), false), List.of(), false);
        List<FailureEvidence> rows = new ArrayList<>();
        for (String id : report.inFlightUnconfirmed()) rows.add(FailureEvidence.of(orderId, -1, "", "", "", id,
                "CANCEL", "RTS-EXEC-008", id, tick, "IN_FLIGHT_UNCONFIRMED"));
        for (String id : report.machineLeftovers()) rows.add(FailureEvidence.of(orderId, -1, "", "", id, "",
                "CANCEL", "RTS-EXEC-028", id, tick, "MACHINE_LEFTOVER"));
        for (String id : report.outstandingOrders()) {
            String code = id.startsWith("ae2:") ? "RTS-EXEC-017" : id.startsWith("lp:") ? "RTS-EXEC-023" : "RTS-EXEC-028";
            rows.add(FailureEvidence.of(orderId, -1, "", "", "", "", "CANCEL", code, id, tick, "OUTSTANDING"));
        }
        return new Projection(report, List.copyOf(rows), false);
    }
}
