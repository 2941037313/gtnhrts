package com.gtnhrts.rts.autocore.production.diag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable deterministic ordering and idempotent evidence deduplication. */
public final class EvidenceOrder {
    private EvidenceOrder() { }
    public static final Comparator<FailureEvidence> COMPARATOR = Comparator
            .comparingLong(FailureEvidence::tick)
            .thenComparing(FailureEvidence::orderId)
            .thenComparingInt(FailureEvidence::stageIndex)
            .thenComparing(FailureEvidence::receiptId)
            .thenComparing(FailureEvidence::code)
            .thenComparing(FailureEvidence::evidenceRef);
    public static List<FailureEvidence> order(List<FailureEvidence> rows) {
        List<FailureEvidence> sorted = new ArrayList<>(rows);
        sorted.sort(COMPARATOR);
        return List.copyOf(sorted);
    }
    /** Same order/stage/receipt/code is one row: earliest proof fields kept, latest state wins. */
    public static List<FailureEvidence> dedupe(List<FailureEvidence> rows) {
        Map<String, FailureEvidence> byKey = new LinkedHashMap<>();
        for (FailureEvidence row : order(rows)) {
            String key = row.orderId() + "|" + row.stageIndex() + "|" + row.receiptId() + "|" + row.code();
            FailureEvidence existing = byKey.get(key);
            if (existing == null) { byKey.put(key, row); continue; }
            if (!row.state().equals(existing.state())) {
                byKey.put(key, new FailureEvidence(existing.orderId(), existing.stageIndex(), existing.stageId(),
                        existing.stationId(), existing.machineRunId(), existing.receiptId(), existing.action(),
                        existing.code(), existing.category(), existing.evidenceRef(), existing.tick(), row.state(),
                        existing.dedupeKey()));
            }
        }
        return List.copyOf(byKey.values());
    }
    public static List<FailureEvidence> normalize(List<FailureEvidence> rows) { return dedupe(rows); }
}
