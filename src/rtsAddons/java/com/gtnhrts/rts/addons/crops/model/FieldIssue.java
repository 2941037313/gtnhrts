package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;

/**
 * One stable field/cell issue. Codes are the only diagnostic contract; {@code detail} is a short
 * stable token (never world data, raw exception text, display names or NBT).
 */
public record FieldIssue(Code code, String fieldId, int localX, int localZ, String detail) implements Comparable<FieldIssue> {

    public enum Code {
        TOO_MANY_FIELDS("field", "rts.crops.model.issue.tooManyFields"),
        DUPLICATE_FIELD_ID("field", "rts.crops.model.issue.duplicateFieldId"),
        TOO_MANY_CELLS("field", "rts.crops.model.issue.tooManyCells"),
        CELL_OUT_OF_BOUNDS("field", "rts.crops.model.issue.cellOutOfBounds"),
        DUPLICATE_CELL("field", "rts.crops.model.issue.duplicateCell"),
        NO_CROP_CELL("field", "rts.crops.model.issue.noCropCell"),
        DIMENSION_MISMATCH("field", "rts.crops.model.issue.dimensionMismatch"),
        Y_MISMATCH("field", "rts.crops.model.issue.yMismatch"),
        FIELD_OVERLAP("field", "rts.crops.model.issue.fieldOverlap"),
        SPECIES_UNKNOWN("catalog", "rts.crops.model.issue.speciesUnknown"),
        SNAPSHOT_STALE("snapshot", "rts.crops.model.issue.snapshotStale"),
        SOIL_NOT_LOADED("soil", "rts.crops.model.issue.soilNotLoaded"),
        SOIL_NOT_ALLOWED("soil", "rts.crops.model.issue.soilNotAllowed"),
        SOIL_MOISTURE_UNKNOWN("soil", "rts.crops.model.issue.soilMoistureUnknown"),
        SOIL_MOISTURE_TOO_LOW("soil", "rts.crops.model.issue.soilMoistureTooLow"),
        WATER_UNKNOWN("water", "rts.crops.model.issue.waterUnknown"),
        WATER_MISSING("water", "rts.crops.model.issue.waterMissing"),
        LIGHT_UNKNOWN("light", "rts.crops.model.issue.lightUnknown"),
        LIGHT_TOO_LOW("light", "rts.crops.model.issue.lightTooLow"),
        EVALUATION_FAILED("internal", "rts.crops.model.issue.evaluationFailed");

        private final String category;
        private final String messageKey;

        Code(String category, String messageKey) {
            this.category = category;
            this.messageKey = messageKey;
        }

        /** Stable diagnostic code in the frozen {@code CROPS.MODEL.*} segment. */
        public String reasonCode() {
            return "CROPS.MODEL." + name();
        }

        /** Only the affected axis/family, never a coordinate or field name. */
        public String category() {
            return category;
        }

        public String messageKey() {
            return messageKey;
        }
    }

    public FieldIssue {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(fieldId, "fieldId");
        if (fieldId.length() > 80) {
            throw new IllegalArgumentException("fieldId is too long for an issue");
        }
        detail = detail == null ? "" : detail.trim();
        if (detail.length() > 120) {
            throw new IllegalArgumentException("detail must be at most 120 characters");
        }
        for (int i = 0; i < detail.length(); i++) {
            char c = detail.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException("detail must not contain control characters");
            }
        }
    }

    public static FieldIssue fieldLevel(Code code, String fieldId, String detail) {
        return new FieldIssue(code, fieldId, -1, -1, detail);
    }

    public static FieldIssue cellLevel(Code code, String fieldId, int localX, int localZ, String detail) {
        return new FieldIssue(code, fieldId, localX, localZ, detail);
    }

    public String reasonCode() {
        return code.reasonCode();
    }

    public String messageKey() {
        return code.messageKey();
    }

    @Override
    public int compareTo(FieldIssue other) {
        int byField = fieldId.compareTo(other.fieldId);
        if (byField != 0) {
            return byField;
        }
        int byX = Integer.compare(localX, other.localX);
        if (byX != 0) {
            return byX;
        }
        int byZ = Integer.compare(localZ, other.localZ);
        if (byZ != 0) {
            return byZ;
        }
        int byCode = Integer.compare(code.ordinal(), other.code.ordinal());
        return byCode != 0 ? byCode : detail.compareTo(other.detail);
    }
}
