package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Batch structural validation for a field and a multi-field set. Every invalid field set is
 * rejected as a whole (no partial acceptance); disabled fields are still structurally checked.
 */
public final class FieldSetValidator {

    public record Result(boolean valid, List<FieldIssue> issues) {

        public Result {
            Objects.requireNonNull(issues, "issues");
            List<FieldIssue> copy = new ArrayList<>();
            for (FieldIssue issue : issues) {
                copy.add(Objects.requireNonNull(issue, "issue"));
            }
            copy.sort(FieldIssue::compareTo);
            issues = Collections.unmodifiableList(copy);
        }

        public List<String> reasonCodes() {
            List<String> reasons = new ArrayList<>();
            for (FieldIssue issue : issues) {
                if (!reasons.contains(issue.reasonCode())) {
                    reasons.add(issue.reasonCode());
                }
            }
            return List.copyOf(reasons);
        }
    }

    private FieldSetValidator() {
    }

    public static Result validateField(CropField field) {
        Objects.requireNonNull(field, "field");
        List<FieldIssue> issues = new ArrayList<>();
        validateStructure(field, issues);
        return new Result(issues.isEmpty(), issues);
    }

    public static Result validate(FieldSet set) {
        Objects.requireNonNull(set, "set");
        List<FieldIssue> issues = new ArrayList<>();
        List<CropField> fields = set.fields();
        if (fields.size() > FieldShape.MAX_FIELDS_PER_SET) {
            issues.add(FieldIssue.fieldLevel(FieldIssue.Code.TOO_MANY_FIELDS, "set", "limit=" + FieldShape.MAX_FIELDS_PER_SET));
        }
        Set<String> ids = new HashSet<>();
        CropField baseline = fields.isEmpty() ? null : fields.get(0);
        for (CropField field : fields) {
            if (!ids.add(field.fieldId())) {
                issues.add(FieldIssue.fieldLevel(FieldIssue.Code.DUPLICATE_FIELD_ID, field.fieldId(), ""));
            }
            if (baseline != null) {
                if (field.dimension() != baseline.dimension()) {
                    issues.add(FieldIssue.fieldLevel(FieldIssue.Code.DIMENSION_MISMATCH, field.fieldId(), ""));
                }
                if (field.origin().y() != baseline.origin().y()) {
                    issues.add(FieldIssue.fieldLevel(FieldIssue.Code.Y_MISMATCH, field.fieldId(), ""));
                }
            }
            validateStructure(field, issues);
        }
        for (int i = 0; i < fields.size(); i++) {
            CropField left = fields.get(i);
            for (int j = i + 1; j < fields.size(); j++) {
                CropField right = fields.get(j);
                if (left.dimension() != right.dimension() || left.origin().y() != right.origin().y()) {
                    continue;
                }
                if (footprintsOverlap(left.origin(), right.origin())) {
                    issues.add(FieldIssue.fieldLevel(FieldIssue.Code.FIELD_OVERLAP, left.fieldId(), right.fieldId()));
                    issues.add(FieldIssue.fieldLevel(FieldIssue.Code.FIELD_OVERLAP, right.fieldId(), left.fieldId()));
                }
            }
        }
        return new Result(issues.isEmpty(), issues);
    }

    private static void validateStructure(CropField field, List<FieldIssue> issues) {
        List<FieldCell> cells = field.cells();
        if (cells.size() > FieldShape.CELL_COUNT) {
            issues.add(FieldIssue.fieldLevel(FieldIssue.Code.TOO_MANY_CELLS, field.fieldId(), "cells=" + cells.size()));
        }
        Set<Long> seen = new HashSet<>();
        int cropCells = 0;
        for (FieldCell cell : cells) {
            boolean inBounds = FieldShape.inBounds(cell.localX(), cell.localZ());
            if (!inBounds) {
                issues.add(FieldIssue.cellLevel(FieldIssue.Code.CELL_OUT_OF_BOUNDS, field.fieldId(),
                        cell.localX(), cell.localZ(), ""));
            }
            long coordinate = ((long) cell.localX() << 32) ^ (cell.localZ() & 0xffffffffL);
            if (!seen.add(coordinate)) {
                issues.add(FieldIssue.cellLevel(FieldIssue.Code.DUPLICATE_CELL, field.fieldId(),
                        cell.localX(), cell.localZ(), ""));
            }
            if (cell.role() == FieldCell.Role.CROP && inBounds) {
                cropCells++;
            }
        }
        if (cropCells == 0) {
            issues.add(FieldIssue.fieldLevel(FieldIssue.Code.NO_CROP_CELL, field.fieldId(), ""));
        }
    }

    private static boolean footprintsOverlap(BlockPos left, BlockPos right) {
        boolean overlapX = left.x() <= right.x() + FieldShape.MAX_LOCAL
                && right.x() <= left.x() + FieldShape.MAX_LOCAL;
        boolean overlapZ = left.z() <= right.z() + FieldShape.MAX_LOCAL
                && right.z() <= left.z() + FieldShape.MAX_LOCAL;
        return overlapX && overlapZ;
    }
}
