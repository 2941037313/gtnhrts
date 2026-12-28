package com.gtnhrts.rts.automation.production.diag;

import com.gtnhrts.rts.autocore.production.diag.FailureEvidence;
import com.gtnhrts.rts.autocore.production.diag.FailureClassifier;
import com.gtnhrts.rts.api.plan.*;
import java.util.ArrayList;
import java.util.List;

/** Converts structured receipts only; never treats confirmed text or success boolean as proof. */
public final class ReceiptEvidenceReader {
    private ReceiptEvidenceReader() { }
    public static String codeFor(ReceiptStatus status) {
        if (status == null) return "RTS-EXEC-008";
        return switch (status) {
            case UNCONFIRMED -> "RTS-EXEC-008";
            case PARTIAL -> "RTS-EXEC-009";
            case STALE -> "RTS-EXEC-010";
            case FAILED -> "RTS-EXEC-025";
            case CONFIRMED -> "";
        };
    }
    public static FailureEvidence read(String orderId, int stageIndex, String stageId, String stationId,
            String machineRunId, Receipt receipt, long tick) {
        if (receipt == null) return new FailureEvidence(orderId, stageIndex, stageId, stationId, machineRunId,
                "", "RECEIPT", "RTS-EXEC-008", FailureClassifier.Category.EVIDENCE_INCOMPLETE, "", tick,
                "missingReceipt", "");
        String code = codeFor(receipt.status());
        return FailureEvidence.of(orderId, stageIndex, stageId, stationId, machineRunId, receipt.receiptId(),
                receipt.kind().name(), code, receipt.sourceRef(), receipt.observedTick(), receipt.status().name());
    }
    public static List<FailureEvidence> read(String orderId, int stageIndex, StageRun stage, long tick) {
        List<FailureEvidence> out = new ArrayList<>();
        if (stage == null) return out;
        String station = stage.assignedStation().orElse("");
        String runId = stage.machineRun().map(MachineRun::runId).orElse("");
        for (Receipt receipt : stage.receipts()) {
            if (receipt.status() == ReceiptStatus.CONFIRMED) continue;
            out.add(read(orderId, stageIndex, stage.planStageId(), station, runId, receipt, tick));
        }
        return List.copyOf(out);
    }
    public static List<FailureEvidence> read(String orderId, int stageIndex, StageRun stage, CollectionResult result, long tick) {
        List<FailureEvidence> out = new ArrayList<>();
        if (result == null) return out;
        String station = stage == null ? "" : stage.assignedStation().orElse("");
        String runId = stage != null && stage.machineRun().isPresent() ? stage.machineRun().get().runId() : "";
        String stageId = stage == null ? "" : stage.planStageId();
        for (Receipt receipt : result.receipts()) {
            if (receipt.status() == ReceiptStatus.CONFIRMED) continue;
            out.add(read(orderId, stageIndex, stageId, station, runId, receipt, tick));
        }
        if (!result.complete() && result.receipts().stream().allMatch(r -> r.status() == ReceiptStatus.CONFIRMED)) {
            String code = result.blockerCode() == null || result.blockerCode().isBlank()
                    ? "RTS-EXEC-011" : result.blockerCode();
            out.add(FailureEvidence.of(orderId, stageIndex, stageId, station, runId, "", "COLLECT", code,
                    runId.isBlank() ? "collectionResult" : runId, tick, "INCOMPLETE"));
        }
        return List.copyOf(out);
    }
}
