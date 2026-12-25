package com.gtnhrts.rts.api.exploration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Immutable result of one bounded read-only scan. Partial coverage is explicit: a result is
 * complete only when no position was unloaded, skipped or cut off by the block budget.
 */
public record ScanResult(
        String scope,
        int dimension,
        ScanScope box,
        long observedAtTick,
        long worldRevision,
        int maxBlocks,
        int consideredBlocks,
        int scannedBlocks,
        int skippedBlocks,
        int unloadedBlocks,
        boolean budgetExhausted,
        boolean complete,
        List<OreEvidence> hits,
        List<String> diagnostics) {

    public static final String DIAG_BUDGET_EXHAUSTED = "RTS-EXPLORATION-SCAN-BUDGET-EXHAUSTED";
    public static final String DIAG_UNLOADED_SKIPPED = "RTS-EXPLORATION-SCAN-UNLOADED-SKIPPED";
    public static final String DIAG_LOADED_UNREADABLE = "RTS-EXPLORATION-SCAN-LOADED-UNREADABLE";

    public ScanResult {
        requireText(scope, "scope", 256);
        Objects.requireNonNull(box, "box");
        if (observedAtTick < 0 || worldRevision < 0) {
            throw new IllegalArgumentException("observedAtTick and worldRevision must be >= 0");
        }
        if (maxBlocks <= 0 || consideredBlocks < 0 || consideredBlocks > maxBlocks) {
            throw new IllegalArgumentException("block counters are outside the request budget");
        }
        if (consideredBlocks > box.volume()) {
            throw new IllegalArgumentException("considered more blocks than the request box contains");
        }
        if (scannedBlocks < 0 || skippedBlocks < 0 || unloadedBlocks < 0) {
            throw new IllegalArgumentException("block counters must be >= 0");
        }
        if ((long) scannedBlocks + skippedBlocks + unloadedBlocks != consideredBlocks) {
            throw new IllegalArgumentException("scanned + skipped + unloaded must equal considered");
        }
        boolean expectedComplete = !budgetExhausted && skippedBlocks == 0 && unloadedBlocks == 0
                && consideredBlocks == box.volume();
        if (complete != expectedComplete) {
            throw new IllegalArgumentException("complete must be true exactly when nothing was skipped or cut off");
        }
        if (budgetExhausted && consideredBlocks != maxBlocks) {
            throw new IllegalArgumentException("an exhausted budget must have consumed exactly maxBlocks");
        }
        Objects.requireNonNull(hits, "hits");
        if (hits.size() > scannedBlocks) {
            throw new IllegalArgumentException("more hits than scanned blocks");
        }
        List<OreEvidence> hitCopy = new ArrayList<>(hits.size());
        for (OreEvidence hit : hits) {
            Objects.requireNonNull(hit, "hit");
            if (hit.grade() != EvidenceGrade.MEASURED || hit.dimension() != dimension
                    || !box.contains(hit.pos())) {
                throw new IllegalArgumentException("scan hit must be MEASURED, in this dimension and box");
            }
            hitCopy.add(hit);
        }
        hitCopy.sort(Comparator.comparing((OreEvidence e) -> e.pos().x())
                .thenComparingInt(e -> e.pos().y()).thenComparingInt(e -> e.pos().z()).thenComparing(OreEvidence::id));
        hits = List.copyOf(hitCopy);
        Objects.requireNonNull(diagnostics, "diagnostics");
        TreeSet<String> codes = new TreeSet<>();
        for (String code : diagnostics) {
            requireText(code, "diagnostic code", 128);
            codes.add(code);
        }
        diagnostics = List.copyOf(codes);
    }

    /** True when a complete result proves every block in the requested box was inspected. */
    public boolean isCompleteCoverage() {
        return complete;
    }

    /** True when this complete result proves all positions of {@code requested} were inspected. */
    public boolean coversFully(ScanScope requested) {
        Objects.requireNonNull(requested, "requested");
        return complete && box.contains(requested);
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field);
        if (value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
