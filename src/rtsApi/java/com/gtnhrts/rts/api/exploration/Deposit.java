package com.gtnhrts.rts.api.exploration;

import java.util.Objects;

/**
 * A vein or oil field summary. Records of different grades are never merged: in
 * particular a prediction never replaces or upgrades measured/inferred data.
 *
 * @param id stable caller-owned identifier, unique within a survey snapshot
 * @param oreKey block key for a vein; null for an oil field
 * @param fluidKey fluid key for an oil field; null for a vein
 * @param pressureKpa optional measured/inferred pressure reading; only for oil fields
 * @param yieldMbPerTick optional measured/inferred yield reading in mB/tick; only for oil fields
 * @param modelId P120 model id; present only for PREDICTED records
 * @param modelVersion P120 model version; present only for PREDICTED records
 * @param modelDigest P120 model digest; present only for PREDICTED records
 * @param depletionReason why a fresh recheck marked the deposit depleted; otherwise null
 */
public record Deposit(
        String id,
        DepositKind kind,
        int dimension,
        ScanScope bounds,
        String oreKey,
        String fluidKey,
        EvidenceGrade grade,
        int samples,
        long firstSeenTick,
        long lastSeenTick,
        String source,
        Double pressureKpa,
        Double yieldMbPerTick,
        String modelId,
        String modelVersion,
        String modelDigest,
        String depletionReason) {

    public Deposit {
        requireText(id, "id", 160);
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(grade, "grade");
        requireText(source, "source", 256);
        if (samples < 0) {
            throw new IllegalArgumentException("samples must be >= 0");
        }
        if (firstSeenTick < 0 || lastSeenTick < firstSeenTick) {
            throw new IllegalArgumentException("seen ticks must be ordered and >= 0");
        }
        if (grade == EvidenceGrade.MEASURED || grade == EvidenceGrade.INFERRED
                || grade == EvidenceGrade.DEPLETED) {
            if (samples == 0) {
                throw new IllegalArgumentException("observed or depleted deposit needs at least one sample");
            }
        }
        if (kind == DepositKind.VEIN) {
            requireText(oreKey, "oreKey", 256);
            if (fluidKey != null) {
                throw new IllegalArgumentException("vein must not carry a fluidKey");
            }
        } else {
            requireText(fluidKey, "fluidKey", 256);
            if (oreKey != null) {
                throw new IllegalArgumentException("oil field must not carry an oreKey");
            }
        }
        if (pressureKpa != null) {
            requireOilField(kind, "pressureKpa");
            requireFiniteNonNegative(pressureKpa, "pressureKpa");
        }
        if (yieldMbPerTick != null) {
            requireOilField(kind, "yieldMbPerTick");
            requireFiniteNonNegative(yieldMbPerTick, "yieldMbPerTick");
        }
        boolean hasModel = modelId != null || modelVersion != null || modelDigest != null;
        if (grade == EvidenceGrade.PREDICTED) {
            requireText(modelId, "modelId", 128);
            requireText(modelVersion, "modelVersion", 128);
            requireText(modelDigest, "modelDigest", 256);
            if (samples < 0) {
                throw new IllegalArgumentException("predicted samples must be >= 0");
            }
        } else if (hasModel) {
            throw new IllegalArgumentException("model provenance is reserved for PREDICTED deposits");
        }
        if (grade == EvidenceGrade.DEPLETED) {
            requireText(depletionReason, "depletionReason", 512);
        } else if (depletionReason != null) {
            throw new IllegalArgumentException("depletionReason is only valid for DEPLETED deposits");
        }
    }

    /** The single resource key relevant to this deposit kind. */
    public String primaryKey() {
        return kind == DepositKind.VEIN ? oreKey : fluidKey;
    }

    /** Immutable copy carrying a new evidence grade/summary while preserving identity. */
    public Deposit withDepleted(long tick, String reason) {
        return new Deposit(id, kind, dimension, bounds, oreKey, fluidKey, EvidenceGrade.DEPLETED, samples,
                firstSeenTick, tick, source, pressureKpa, yieldMbPerTick, null, null, null, reason);
    }

    /** Immutable copy replacing only the measured evidence summary fields. */
    public Deposit withMeasured(int newSamples, long first, long last, String newSource) {
        return new Deposit(id, kind, dimension, bounds, oreKey, fluidKey, EvidenceGrade.MEASURED, newSamples,
                first, last, newSource, pressureKpa, yieldMbPerTick, null, null, null, null);
    }

    private static void requireOilField(DepositKind kind, String field) {
        if (kind != DepositKind.OIL_FIELD) {
            throw new IllegalArgumentException(field + " is only valid for oil fields");
        }
    }

    private static void requireFiniteNonNegative(Double value, String field) {
        if (value.isNaN() || value.isInfinite() || value < 0.0d) {
            throw new IllegalArgumentException(field + " must be finite and >= 0");
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
