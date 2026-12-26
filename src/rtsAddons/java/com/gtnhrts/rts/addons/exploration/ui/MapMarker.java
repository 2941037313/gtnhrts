package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.Objects;

/**
 * Immutable display marker. Layer comes only from stored evidence grade/source, never UI promotion.
 * Predicted markers are preview-only and cannot be treated as measured targets.
 */
public record MapMarker(String markerId, MarkerLayer layer, String kind, int x, int y, int z, int sizeX, int sizeY,
        int sizeZ, String labelKey, EvidenceGrade grade, int samples, long observedAtTick, String source,
        Actionability actionability, String provenance) {
    public enum Actionability {
        DISPLAY_ONLY,
        PREVIEW_ONLY
    }

    public MapMarker {
        requireText(markerId, "markerId");
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(labelKey, "labelKey");
        Objects.requireNonNull(grade, "grade");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(actionability, "actionability");
        Objects.requireNonNull(provenance, "provenance");
        if (sizeX < 1 || sizeY < 1 || sizeZ < 1 || samples < 0 || observedAtTick < 0) {
            throw new IllegalArgumentException("invalid marker geometry/counts");
        }
        MarkerLayer expected = layerOf(grade);
        if (expected != layer) throw new IllegalArgumentException("marker layer must equal evidence grade layer");
        if (layer == MarkerLayer.PREDICTED && actionability != Actionability.PREVIEW_ONLY) {
            throw new IllegalArgumentException("predicted markers are preview-only");
        }
    }

    public static MarkerLayer layerOf(EvidenceGrade grade) {
        Objects.requireNonNull(grade, "grade");
        return switch (grade) {
            case MEASURED -> MarkerLayer.MEASURED;
            case INFERRED -> MarkerLayer.INFERRED;
            case PREDICTED -> MarkerLayer.PREDICTED;
            case DEPLETED -> MarkerLayer.DEPLETED;
            case UNKNOWN -> throw new IllegalArgumentException("UNKNOWN is never promoted to a known layer");
        };
    }

    public static MapMarker fromDeposit(Deposit deposit) {
        Objects.requireNonNull(deposit, "deposit");
        if (deposit.grade() == EvidenceGrade.UNKNOWN) throw new IllegalArgumentException("unknown deposit grade");
        ScanScope b = deposit.bounds();
        MarkerLayer layer = layerOf(deposit.grade());
        Actionability action = layer == MarkerLayer.PREDICTED ? Actionability.PREVIEW_ONLY : Actionability.DISPLAY_ONLY;
        String provenance;
        if (layer == MarkerLayer.PREDICTED) {
            provenance = deposit.modelId() + "@" + deposit.modelVersion() + "#" + deposit.modelDigest();
        } else {
            provenance = deposit.source();
        }
        String label = switch (layer) {
            case MEASURED -> ExplorationUiKeys.LEGEND_MEASURED;
            case INFERRED -> ExplorationUiKeys.LEGEND_INFERRED;
            case PREDICTED -> ExplorationUiKeys.LEGEND_PREDICTED;
            case DEPLETED -> ExplorationUiKeys.LEGEND_DEPLETED;
        };
        return new MapMarker("deposit:" + deposit.id(), layer,
                deposit.kind() == DepositKind.OIL_FIELD ? "OIL_FIELD" : "VEIN", b.minX(), b.minY(), b.minZ(),
                b.maxX() - b.minX() + 1, b.maxY() - b.minY() + 1, b.maxZ() - b.minZ() + 1, label,
                deposit.grade(), deposit.samples(), deposit.lastSeenTick(), deposit.source(), action, provenance);
    }

    public static MapMarker fromEvidence(OreEvidence evidence) {
        Objects.requireNonNull(evidence, "evidence");
        if (evidence.grade() == EvidenceGrade.UNKNOWN) throw new IllegalArgumentException("unknown evidence grade");
        MarkerLayer layer = layerOf(evidence.grade());
        Actionability action = layer == MarkerLayer.PREDICTED ? Actionability.PREVIEW_ONLY : Actionability.DISPLAY_ONLY;
        String label = switch (layer) {
            case MEASURED -> ExplorationUiKeys.LEGEND_MEASURED;
            case INFERRED -> ExplorationUiKeys.LEGEND_INFERRED;
            case PREDICTED -> ExplorationUiKeys.LEGEND_PREDICTED;
            case DEPLETED -> ExplorationUiKeys.LEGEND_DEPLETED;
        };
        return new MapMarker("evidence:" + evidence.id(), layer, "SAMPLE", evidence.pos().x(), evidence.pos().y(),
                evidence.pos().z(), 1, 1, 1, label, evidence.grade(), evidence.samples(),
                evidence.observedAtTick(), evidence.source(), action, evidence.source());
    }

    public boolean canInitiateMeasuredAction() {
        return layer == MarkerLayer.MEASURED && actionability == Actionability.DISPLAY_ONLY;
    }

    public boolean prediction() {
        return layer == MarkerLayer.PREDICTED;
    }

    public double centerX() {
        return x + (sizeX - 1) / 2.0d;
    }

    public double centerZ() {
        return z + (sizeZ - 1) / 2.0d;
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " required");
    }
}
