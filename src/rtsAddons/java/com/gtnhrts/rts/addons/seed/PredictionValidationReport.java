package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only validation report. It never changes P117 records. HIT/MISS/PENDING describe each
 * prediction against MEASURED evidence and complete scan coverage; measuredOnly lists measured
 * deposits in the requested region that no prediction of the selected model matches.
 */
public record PredictionValidationReport(
        String scopeKey,
        int dimension,
        ScanScope box,
        String modelId,
        String modelVersion,
        long observedAtTick,
        long worldRevision,
        List<PredictionResult> predictions,
        List<String> measuredOnly,
        boolean available,
        String code) {

    public enum Outcome {
        HIT,
        MISS,
        PENDING
    }

    public record PredictionResult(String predictionId, Outcome outcome) {

        public PredictionResult {
            if (predictionId == null || predictionId.trim().isEmpty() || predictionId.length() > 160) {
                throw new IllegalArgumentException("predictionId must be non-blank and at most 160 chars");
            }
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    public PredictionValidationReport {
        requireText(scopeKey, "scopeKey", 256);
        Objects.requireNonNull(box, "box");
        requireText(modelId, "modelId", 64);
        requireText(modelVersion, "modelVersion", 64);
        if (observedAtTick < 0 || worldRevision < 0) {
            throw new IllegalArgumentException("observation counters must be >= 0");
        }
        Objects.requireNonNull(predictions, "predictions");
        Objects.requireNonNull(measuredOnly, "measuredOnly");
        List<PredictionResult> resultCopy = new ArrayList<>(predictions);
        Set<String> ids = new HashSet<>();
        for (PredictionResult result : resultCopy) {
            Objects.requireNonNull(result, "prediction result");
            if (!ids.add(result.predictionId())) {
                throw new IllegalArgumentException("duplicate prediction result id");
            }
        }
        resultCopy.sort(Comparator.comparing(PredictionResult::predictionId));
        List<String> measuredCopy = new ArrayList<>(measuredOnly);
        Set<String> measuredIds = new HashSet<>();
        for (String id : measuredCopy) {
            if (id == null || id.trim().isEmpty() || id.length() > 160 || !measuredIds.add(id)) {
                throw new IllegalArgumentException("measuredOnly ids must be non-blank and unique");
            }
        }
        measuredCopy.sort(String::compareTo);
        predictions = List.copyOf(resultCopy);
        measuredOnly = List.copyOf(measuredCopy);
        if (available) {
            if (code != null) {
                throw new IllegalArgumentException("an available report has no error code");
            }
        } else {
            if (code == null || code.trim().isEmpty() || code.length() > 128) {
                throw new IllegalArgumentException("an unavailable report needs a code");
            }
            if (!predictions.isEmpty() || !measuredOnly.isEmpty()) {
                throw new IllegalArgumentException("an unavailable report carries no partial results");
            }
        }
    }

    /** Report for missing session/request binding/read failure; never contains partial facts. */
    public static PredictionValidationReport unavailable(String scopeKey, int dimension, ScanScope box,
            String modelId, String modelVersion, String code) {
        return new PredictionValidationReport(scopeKey, dimension, box, modelId, modelVersion, 0L, 0L,
                List.of(), List.of(), false, code);
    }

    public int hitCount() {
        return count(Outcome.HIT);
    }

    public int missCount() {
        return count(Outcome.MISS);
    }

    public int pendingCount() {
        return count(Outcome.PENDING);
    }

    private int count(Outcome wanted) {
        int total = 0;
        for (PredictionResult result : predictions) {
            if (result.outcome() == wanted) {
                total++;
            }
        }
        return total;
    }

    public int totalPredictions() {
        return predictions.size();
    }

    public int measuredOnlyCount() {
        return measuredOnly.size();
    }

    /** Decided predictions (HIT or MISS) over all predictions; zero when there are none. */
    public double coverage() {
        if (predictions.isEmpty()) {
            return 0.0d;
        }
        return (double) (hitCount() + missCount()) / (double) predictions.size();
    }

    public boolean isFullyDecided() {
        return available && !predictions.isEmpty() && pendingCount() == 0;
    }

    private static void requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
