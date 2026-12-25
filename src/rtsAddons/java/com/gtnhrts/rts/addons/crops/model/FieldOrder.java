package com.gtnhrts.rts.addons.crops.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Pure deterministic order of structurally valid fields: priority ascending (smaller first), then
 * {@code fieldId} natural lexicographic order. Disabled fields are retained in the FieldSet but
 * skipped here. Ordering never changes field validity and never executes anything.
 */
public final class FieldOrder {

    private final List<CropField> ordered;

    public FieldOrder(FieldSet set) {
        Objects.requireNonNull(set, "set");
        FieldSetValidator.Result validation = FieldSetValidator.validate(set);
        if (!validation.valid()) {
            throw new IllegalArgumentException("cannot order structurally invalid field set: "
                    + validation.reasonCodes());
        }
        List<CropField> copy = new ArrayList<>();
        for (CropField field : set.fields()) {
            if (!field.disabled()) {
                copy.add(field);
            }
        }
        copy.sort(Comparator.comparingInt((CropField field) -> field.priority().value())
                .thenComparing(CropField::fieldId));
        this.ordered = Collections.unmodifiableList(copy);
    }

    public List<CropField> fields() {
        return ordered;
    }

    public List<String> fieldIds() {
        List<String> ids = new ArrayList<>();
        for (CropField field : ordered) {
            ids.add(field.fieldId());
        }
        return List.copyOf(ids);
    }

    public int size() {
        return ordered.size();
    }

    public boolean isEmpty() {
        return ordered.isEmpty();
    }
}
