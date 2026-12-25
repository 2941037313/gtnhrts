package com.gtnhrts.rts.api.exploration;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.Objects;

/**
 * Traceable evidence for one observed, inferred, predicted or depletion-recheck point.
 * The {@code source}, tick and optional observer id make an evidence record auditable.
 */
public record OreEvidence(
        String id,
        String depositId,
        int dimension,
        BlockPos pos,
        String oreKey,
        EvidenceGrade grade,
        Confidence confidence,
        int samples,
        long observedAtTick,
        long worldRevision,
        String source,
        String playerId) {

    public OreEvidence {
        requireText(id, "id", 160);
        if (depositId != null) {
            requireText(depositId, "depositId", 160);
        }
        Objects.requireNonNull(pos, "pos");
        requireText(oreKey, "oreKey", 256);
        Objects.requireNonNull(grade, "grade");
        Objects.requireNonNull(confidence, "confidence");
        requireText(source, "source", 256);
        if (grade == EvidenceGrade.UNKNOWN) {
            throw new IllegalArgumentException("UNKNOWN evidence is not recorded");
        }
        if (samples < 0) {
            throw new IllegalArgumentException("samples must be >= 0");
        }
        if (observedAtTick < 0 || worldRevision < 0) {
            throw new IllegalArgumentException("observedAtTick and worldRevision must be >= 0");
        }
        if (grade == EvidenceGrade.MEASURED) {
            if (samples < 1) {
                throw new IllegalArgumentException("measured evidence needs at least one sample");
            }
            if (confidence != Confidence.CONFIRMED && confidence != Confidence.OBSERVED) {
                throw new IllegalArgumentException("measured evidence must be observed or confirmed");
            }
        } else if (grade == EvidenceGrade.INFERRED) {
            if (samples < 1) {
                throw new IllegalArgumentException("inferred evidence needs at least one sample");
            }
            if (confidence != Confidence.ESTIMATED) {
                throw new IllegalArgumentException("inferred evidence must stay ESTIMATED, not a direct observation");
            }
        } else if (grade == EvidenceGrade.DEPLETED && confidence != Confidence.CONFIRMED) {
            throw new IllegalArgumentException("depletion evidence must be confirmed by a fresh recheck");
        }
        if (playerId != null) {
            requireText(playerId, "playerId", 128);
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
