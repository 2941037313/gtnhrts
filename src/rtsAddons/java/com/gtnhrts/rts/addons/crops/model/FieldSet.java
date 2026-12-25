package com.gtnhrts.rts.addons.crops.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Immutable collection of raw field definitions; structural validity is decided in one batch. */
public final class FieldSet {

    private final List<CropField> fields;

    public FieldSet(Collection<CropField> fields) {
        Objects.requireNonNull(fields, "fields");
        List<CropField> copy = new ArrayList<>();
        for (CropField field : fields) {
            copy.add(Objects.requireNonNull(field, "field"));
        }
        this.fields = Collections.unmodifiableList(copy);
    }

    public static FieldSet of(CropField... fields) {
        Objects.requireNonNull(fields, "fields");
        return new FieldSet(List.of(fields));
    }

    public static FieldSet empty() {
        return new FieldSet(List.of());
    }

    public List<CropField> fields() {
        return fields;
    }

    public int size() {
        return fields.size();
    }

    public boolean isEmpty() {
        return fields.isEmpty();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FieldSet set && fields.equals(set.fields);
    }

    @Override
    public int hashCode() {
        return fields.hashCode();
    }

    @Override
    public String toString() {
        return "FieldSet" + fields;
    }
}
