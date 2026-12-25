package com.gtnhrts.rts.addons.crops.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable result of evaluating one field against one world snapshot/catalog version. VALID is
 * returned only when every CROP cell has all three axes determined and satisfied; unknown facts
 * never default to valid.
 */
public final class FieldEvaluation {

    public enum Status {
        VALID,
        INVALID,
        UNKNOWN;

        static Status combine(Status left, Status right) {
            if (left == INVALID || right == INVALID) {
                return INVALID;
            }
            if (left == UNKNOWN || right == UNKNOWN) {
                return UNKNOWN;
            }
            return VALID;
        }
    }

    public record CellResult(int localX, int localZ, CropSpeciesId species, Status status,
            List<FieldIssue> issues) {

        public CellResult {
            Objects.requireNonNull(species, "species");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(issues, "issues");
            List<FieldIssue> copy = new ArrayList<>();
            for (FieldIssue issue : issues) {
                copy.add(Objects.requireNonNull(issue, "issue"));
            }
            copy.sort(FieldIssue::compareTo);
            issues = Collections.unmodifiableList(copy);
        }
    }

    private final String fieldId;
    private final Status status;
    private final List<CellResult> cells;
    private final List<FieldIssue> issues;
    private final long worldRevision;
    private final long observedAtTick;
    private final String catalogVersion;

    public FieldEvaluation(String fieldId, Status status, Collection<CellResult> cells,
            Collection<FieldIssue> issues, long worldRevision, long observedAtTick, String catalogVersion) {
        this.fieldId = Objects.requireNonNull(fieldId, "fieldId");
        this.status = Objects.requireNonNull(status, "status");
        if (worldRevision < 0 || observedAtTick < 0) {
            throw new IllegalArgumentException("revision and tick must be >= 0");
        }
        this.worldRevision = worldRevision;
        this.observedAtTick = observedAtTick;
        Objects.requireNonNull(catalogVersion, "catalogVersion");
        if (catalogVersion.isEmpty() || catalogVersion.length() > 128) {
            throw new IllegalArgumentException("catalogVersion must be 1..128 characters");
        }
        this.catalogVersion = catalogVersion;
        Objects.requireNonNull(cells, "cells");
        List<CellResult> cellCopy = new ArrayList<>();
        for (CellResult cell : cells) {
            cellCopy.add(Objects.requireNonNull(cell, "cell"));
        }
        cellCopy.sort((left, right) -> {
            int byX = Integer.compare(left.localX(), right.localX());
            return byX != 0 ? byX : Integer.compare(left.localZ(), right.localZ());
        });
        this.cells = Collections.unmodifiableList(cellCopy);
        Objects.requireNonNull(issues, "issues");
        List<FieldIssue> issueCopy = new ArrayList<>();
        for (FieldIssue issue : issues) {
            issueCopy.add(Objects.requireNonNull(issue, "issue"));
        }
        issueCopy.sort(FieldIssue::compareTo);
        this.issues = Collections.unmodifiableList(issueCopy);
    }

    public String fieldId() {
        return fieldId;
    }

    public Status status() {
        return status;
    }

    public boolean valid() {
        return status == Status.VALID;
    }

    public List<CellResult> cells() {
        return cells;
    }

    public List<FieldIssue> issues() {
        return issues;
    }

    public long worldRevision() {
        return worldRevision;
    }

    public long observedAtTick() {
        return observedAtTick;
    }

    public String catalogVersion() {
        return catalogVersion;
    }

    public int evaluatedCropCells() {
        return cells.size();
    }
}
