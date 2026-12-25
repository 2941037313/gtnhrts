package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable raw field definition. Geometry (bounds, duplicates, cross-dimension/y, overlap,
 * 49-cell/64-field limits, at least one CROP cell) is decided by {@link FieldSetValidator}; this
 * type only normalizes ordering so that every consumer sees deterministic cell order.
 */
public final class CropField {

    private static final Pattern FIELD_ID = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}");

    private final String fieldId;
    private final int dimension;
    private final BlockPos origin;
    private final FieldPriority priority;
    private final boolean disabled;
    private final List<FieldCell> cells;

    public CropField(String fieldId, int dimension, BlockPos origin, FieldPriority priority, boolean disabled,
            Collection<FieldCell> cells) {
        this.fieldId = Objects.requireNonNull(fieldId, "fieldId");
        if (!FIELD_ID.matcher(fieldId).matches()) {
            throw new IllegalArgumentException("invalid fieldId");
        }
        this.dimension = dimension;
        this.origin = Objects.requireNonNull(origin, "origin");
        this.priority = Objects.requireNonNull(priority, "priority");
        this.disabled = disabled;
        Objects.requireNonNull(cells, "cells");
        List<FieldCell> copy = new ArrayList<>();
        for (FieldCell cell : cells) {
            copy.add(Objects.requireNonNull(cell, "cell"));
        }
        copy.sort(Comparator.comparingInt(FieldCell::localX).thenComparingInt(FieldCell::localZ)
                .thenComparing(cell -> cell.role().ordinal()));
        this.cells = Collections.unmodifiableList(copy);
    }

    public CropField(String fieldId, int dimension, BlockPos origin, FieldPriority priority,
            Collection<FieldCell> cells) {
        this(fieldId, dimension, origin, priority, false, cells);
    }

    public String fieldId() {
        return fieldId;
    }

    public int dimension() {
        return dimension;
    }

    public BlockPos origin() {
        return origin;
    }

    public FieldPriority priority() {
        return priority;
    }

    public boolean disabled() {
        return disabled;
    }

    public List<FieldCell> cells() {
        return cells;
    }

    public List<FieldCell> cropCells() {
        List<FieldCell> crops = new ArrayList<>();
        for (FieldCell cell : cells) {
            if (cell.role() == FieldCell.Role.CROP) {
                crops.add(cell);
            }
        }
        return Collections.unmodifiableList(crops);
    }

    public CropField disabledCopy(boolean value) {
        return new CropField(fieldId, dimension, origin, priority, value, cells);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof CropField field)) {
            return false;
        }
        return fieldId.equals(field.fieldId) && dimension == field.dimension && origin.equals(field.origin)
                && priority.equals(field.priority) && disabled == field.disabled && cells.equals(field.cells);
    }

    @Override
    public int hashCode() {
        return Objects.hash(fieldId, dimension, origin, priority, disabled, cells);
    }

    @Override
    public String toString() {
        return "CropField[" + fieldId + " dim=" + dimension + " origin=" + origin + " priority="
                + priority.value() + " disabled=" + disabled + " cells=" + cells.size() + "]";
    }
}
