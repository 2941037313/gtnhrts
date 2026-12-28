package com.gtnhrts.rts.autocore.production.diag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Stage reconciliation is same-order old/new generation only; stale/late evidence is discarded. */
public record StageDiff(int oldGeneration, int newGeneration, boolean accepted, List<Change> changes) {
    public enum Kind { RETAINED, INVALIDATED, QUANTITY_CHANGED, ADDED, REMOVED }
    public record Snapshot(String semanticKey, int quantity, List<String> confirmedReceiptIds) {
        public Snapshot {
            semanticKey = Objects.requireNonNull(semanticKey, "semanticKey");
            confirmedReceiptIds = List.copyOf(Objects.requireNonNull(confirmedReceiptIds, "confirmedReceiptIds"));
            if (semanticKey.isBlank() || quantity < 0) throw new IllegalArgumentException("stage identity/quantity");
        }
    }
    public record Change(String semanticKey, Kind kind, int oldQuantity, int newQuantity, List<String> retainedReceiptIds) {
        public Change { retainedReceiptIds = List.copyOf(retainedReceiptIds); }
    }
    public StageDiff { changes = List.copyOf(changes); }
    public static boolean accepts(int evidenceGeneration, int currentGeneration) {
        return evidenceGeneration >= 0 && evidenceGeneration == currentGeneration;
    }
    public static StageDiff compare(int oldGeneration, int newGeneration, List<Snapshot> oldStages, List<Snapshot> newStages) {
        if (oldGeneration < 0 || newGeneration < oldGeneration) throw new IllegalArgumentException("generation");
        if (newGeneration == oldGeneration) return new StageDiff(oldGeneration, newGeneration, false, List.of());
        Map<String, Snapshot> oldBy = new LinkedHashMap<>(), newBy = new LinkedHashMap<>();
        for (Snapshot s : oldStages) oldBy.put(s.semanticKey(), s);
        for (Snapshot s : newStages) newBy.put(s.semanticKey(), s);
        List<Change> changes = new ArrayList<>();
        for (Snapshot o : oldBy.values()) {
            Snapshot n = newBy.get(o.semanticKey());
            if (n == null) { changes.add(new Change(o.semanticKey(), Kind.REMOVED, o.quantity(), 0, o.confirmedReceiptIds())); continue; }
            if (o.quantity() != n.quantity()) changes.add(new Change(o.semanticKey(), Kind.QUANTITY_CHANGED, o.quantity(), n.quantity(), o.confirmedReceiptIds()));
            else changes.add(new Change(o.semanticKey(), Kind.RETAINED, o.quantity(), n.quantity(), o.confirmedReceiptIds()));
        }
        for (Snapshot n : newBy.values()) if (!oldBy.containsKey(n.semanticKey()))
            changes.add(new Change(n.semanticKey(), Kind.ADDED, 0, n.quantity(), List.of()));
        return new StageDiff(oldGeneration, newGeneration, true, changes);
    }
}
